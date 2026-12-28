package org.nova

import android.content.Context
import android.os.SystemClock
import com.arm.aichat.AiChat
import com.arm.aichat.InferenceEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * App-scoped holder for the llama.cpp inference engine.
 *
 * IMPORTANT: model loading runs in [scope], which lives as long as the
 * process — NOT in any Activity's scope. That way leaving the Models
 * screen or rotating the phone never cancels a load halfway through
 * (that was the "job cancelled" bug). UIs observe [loadState].
 */
/** v9.13.3 "No-Thinking for 1B+": the model's parameter count, parsed from
 *  its label / file name (the same rule as NcieChat.MODEL_PARAMS). A model
 *  whose size is 1B or larger gets the no-thinking system hint below. */
private val MODEL_PARAMS = Regex("(\\d+(?:\\.\\d+)?)\\s*b\\b")

object NovaEngine {

    /** Lifecycle of a model load, for the UI to observe. */
    sealed class LoadState {
        object Idle : LoadState()
        data class Loading(val label: String) : LoadState()
        object Ready : LoadState()
        data class Failed(val label: String, val error: String?) : LoadState()
    }

    private val _loadState = MutableStateFlow<LoadState>(LoadState.Idle)
    val loadState: StateFlow<LoadState> = _loadState.asStateFlow()

    /** Dismiss a terminal (Ready/Failed) state back to Idle. */
    fun acknowledgeLoad() {
        val s = _loadState.value
        if (s is LoadState.Ready || s is LoadState.Failed) _loadState.value = LoadState.Idle
    }

    /** App-lifetime scope: model loads run here so they survive navigation. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile
    private var engineRef: InferenceEngine? = null

    @Volatile
    var activeModelPath: String? = null
        private set

    @Volatile
    var activeModelLabel: String = ""
        private set

    /**
     * v9.33.79 "GGUF card": what the loaded model says about itself - its
     * architecture, real size label, context length and chat template, read
     * from the GGUF header. Null when the file could not be read, which is
     * never fatal: every decision below falls back to the old label rule.
     */
    @Volatile
    var activeModelCard: org.nova.ncie.GgufMeta.Card? = null
        private set

    /** The model's own size label ("0.6B"), or null when it does not carry one. */
    val activeModelSizeLabel: String?
        get() = activeModelCard?.sizeLabel?.takeIf { it.isNotBlank() }

    /** True after any send() - the conversation context is no longer clean.
     *  Cleared by load() (fresh model = fresh context). Callers use it to
     *  skip a wasteful multi-second reload when the engine is already clean. */
    @Volatile
    var contextDirty: Boolean = false
        private set

    /** v9.33.34: set when something OUTSIDE the chat clears the engine (the
     *  speed test), so the next chat turn re-sends its own history instead of
     *  answering into an empty context. A benchmark must not cost the user
     *  their conversation. Deliberately settable from outside NovaEngine. */
    @Volatile var contextResetExternally: Boolean = false

    suspend fun get(context: Context): InferenceEngine =
        engineRef ?: AiChat.getInferenceEngine(context.applicationContext).also { engineRef = it }

    /**
     * Waits until the native library is initialized and no other engine
     * operation is in flight, then makes sure no model is loaded.
     */
    private suspend fun ensureReady(engine: InferenceEngine) {
        val start = SystemClock.elapsedRealtime()
        while (true) {
            val timeout = when (engine.state.value) {
                is InferenceEngine.State.Uninitialized,
                is InferenceEngine.State.Initializing -> 60_000L
                else -> 120_000L
            }
            if (SystemClock.elapsedRealtime() - start > timeout) {
                throw IllegalStateException("engine busy or init timed out")
            }
            when (engine.state.value) {
                is InferenceEngine.State.Uninitialized,
                is InferenceEngine.State.Initializing,
                is InferenceEngine.State.LoadingModel,
                is InferenceEngine.State.UnloadingModel,
                is InferenceEngine.State.ProcessingSystemPrompt,
                is InferenceEngine.State.ProcessingUserPrompt,
                is InferenceEngine.State.Generating,
                is InferenceEngine.State.Benchmarking -> delay(200)

                is InferenceEngine.State.ModelReady -> engine.cleanUp()
                is InferenceEngine.State.Error -> engine.cleanUp()
                else -> return // Initialized
            }
        }
    }

    /** The memory settings applied on the most recent model load. */
    @Volatile
    var activeMemoryPlan: HybridMemory.Plan? = null
        private set

    @Volatile
    private var activeSpecDecoding: Boolean? = null

    @Volatile
    private var loading = false

    /** True while a model load/reload is in progress. */
    val isLoading: Boolean get() = loading

    /**
     * Starts loading a model in the app scope (survives navigation).
     * Observe [loadState] for the result.
     */
    fun loadAsync(context: Context, path: String, label: String, systemPrompt: String,
                  onDone: ((Boolean) -> Unit)? = null) {
        // v9.16.1: a caller that needs the outcome (the Models screen) can
        // now get it - and the loading guard always trips, so a second
        // load can never start concurrently.
        if (loading) { onDone?.invoke(false); return }
        loading = true
        _loadState.value = LoadState.Loading(label)
        val appContext = context.applicationContext
        scope.launch {
            try {
                load(appContext, path, label, systemPrompt)
                Settings(appContext).let {
                    it.lastModelPath = path
                    it.lastModelLabel = label
                }
                _loadState.value = LoadState.Ready
                onDone?.invoke(true)
            } catch (e: CancellationException) {
                _loadState.value = LoadState.Failed(label, "cancelled")
                onDone?.invoke(false)
            } catch (e: Exception) {
                _loadState.value = LoadState.Failed(label, e.message ?: "unknown error")
                onDone?.invoke(false)
            } finally {
                loading = false
            }
        }
    }

    suspend fun load(context: Context, path: String, label: String, systemPrompt: String) {
        val engine = get(context)
        // Re-selecting the resident model must not tear down and reload its weights.
        // setSystemPrompt below still applies the current prompt and resets chat context.
        val requestedHybridMemory = Settings(context.applicationContext).hybridMemory
        val sameMemoryMode = activeMemoryPlan?.useMmap == requestedHybridMemory
        val reuseLoadedModel = sameMemoryMode &&
            org.nova.ncie.ModelReusePolicy.canReuse(
                activeModelPath,
                path,
                engine.state.value is InferenceEngine.State.ModelReady
            )
        if (!reuseLoadedModel) {
            ensureReady(engine)
            val memoryPlan = HybridMemory.forModel(
                context.applicationContext,
                path,
                Settings(context.applicationContext).hybridMemory
            )
            // The JNI setter must run before loadModel(), because mmap and
            // model parameters are consumed while llama.cpp loads the GGUF.
            engine.configureMemory(
                memoryPlan.contextSize,
                memoryPlan.batchSize,
                memoryPlan.useMmap,
                memoryPlan.useMlock
            )
            activeMemoryPlan = memoryPlan
            memoryPlan.warning?.let { NovaLog.quiet("HybridMemory", IllegalStateException(it)) }
            engine.loadModel(path)
        }
        // v9.33.79: read the model's own card, off the main thread. This is a
        // header walk (never the weights) and it is cached per load, so the
        // cost is a few milliseconds once per model - not per turn.
        activeModelCard = try {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                org.nova.ncie.GgufMeta.read(path)
            }
        } catch (e: Exception) {
            NovaLog.quiet("NovaEngine", e)
            null
        }
        val identity = modelIdentity(label)
        // v9.11.0 "Inference Quality": a blank prompt (the user cleared
        // it in Settings) falls back to the strong concise base prompt -
        // the model always gets a system turn.
        val prompt = Settings(context).styledPrompt(systemPrompt) +
            // v9.33.62: the standing rules ride in the system prompt, encoded
            // once per model load - not re-prefilled on every turn.
            Settings.RULEBOOK +
            thinkingHint(path, identity) + tinyHint(path, identity)
        if (prompt.isNotBlank()) {
            try {
                engine.setSystemPrompt(prompt)
            } catch (e: Exception) {
                // Not fatal: model still works without a system prompt
                NovaLog.quiet("NovaEngine", e)
            }
        }
        activeModelPath = path
        activeModelLabel = label
        contextDirty = false

        // v5.7.0: speculative decoding - a small draft model proposes
        // tokens that the main model verifies in batches. Only Qwen3
        // targets (the draft must share the vocabulary). The binding
        // swallows failures, so speculation just stays off if anything
        // is missing.
        val specDecoding = Settings(context.applicationContext).specDecoding
        // Keep an unchanged draft model resident too. A changed setting is still
        // applied on a same-target reload without reloading the target weights.
        if (!reuseLoadedModel || activeSpecDecoding != specDecoding) {
            try {
                if (specDecoding) {
                    val draft = findDraftModel(context.applicationContext)
                    if (draft != null) engine.loadDraftModel(draft.absolutePath)
                    else engine.unloadDraftModel()
                } else {
                    engine.unloadDraftModel()
                }
                activeSpecDecoding = specDecoding
            } catch (e: Exception) {
                activeSpecDecoding = null
                NovaLog.quiet("NovaEngine", e)
            }
        }
    }

    /**
     * v5.7.0 / v9.13.7: the draft model for speculative decoding. A draft MUST
     * share the target's tokenizer - the target verifies every proposed token,
     * so the output is unchanged, only faster. Two families qualify:
     *  - Qwen (Qwen 2.5 / 3 share the Qwen tokenizer): draft with Qwen3 0.6B
     *  - LFM 2.5: draft with the tiny LFM 2.5 230M
     * A target never drafts with itself, and an absent draft is simply a no-op
     * (the engine unloads any draft), so this can only help, never regress.
     */
    /**
     * v9.33.79: the label, plus the card's size label and name when the label
     * does not state a size itself. A catalog label always wins, so an existing
     * model keeps exactly the hints it had; only a renamed/imported model gains
     * the identity its file already carried.
     */
    private fun modelIdentity(label: String): String {
        if (MODEL_PARAMS.containsMatchIn(label.lowercase())) return label
        val card = activeModelCard ?: return label
        return (label + " " + card.sizeLabel + " " + card.name).trim()
    }

    private fun findDraftModel(ctx: Context): java.io.File? {
        // v9.32.1 "Low-RAM guard": speculative decoding keeps a SECOND model in
        // memory. On a 4 GB phone Android already holds 2-3 GB, so the draft
        // pushes the device into swapping - the draft made those phones slower,
        // not faster. Below 5 GB the draft is skipped entirely.
        // Fail closed: if RAM probing fails, do not load a second model.
        val ramGb = try { org.nova.DeviceCapabilities.totalRamGb(ctx) } catch (e: Exception) { 0.0 }
        if (ramGb < 5.0) return null
        val target = (activeModelLabel + " " + (activeModelPath ?: "")).lowercase()
        val files = ModelCatalog.modelsDir(ctx).listFiles { f: java.io.File ->
            f.extension == "gguf"
        } ?: return null
        return when {
            "qwen" in target && "0.6b" !in target ->
                files.firstOrNull { "qwen3-0.6b" in it.name.lowercase() }
            "lfm" in target && "230m" !in target ->
                files.firstOrNull { "230m" in it.name.lowercase() }
            else -> null
        }
    }

    /**
     * Reasoning models (Qwen3 / LFM Thinking / MiniCPM) burn most of their
     * response time generating hidden thinking chains - often hundreds of
     * tokens on trivial questions.
     *
     * v9.13.3 "No-Thinking for 1B+": the thinking is removed from every model
     * 1B or larger - those models are told to skip hidden reasoning entirely
     * and answer directly, which is both cleaner and much faster. Sub-1B
     * reasoning models keep the older "think briefly" nudge: their chains are
     * short and still help on hard maths.
     */
    private fun thinkingHint(path: String, label: String): String {
        val n = (label + " " + path.substringAfterLast('/')).lowercase()
        val reasoning = "think" in n || "minicpm" in n
        val params = MODEL_PARAMS.find(n)?.groupValues?.get(1)?.toDoubleOrNull()
        val big = params != null && params >= 1.0
        if (!reasoning && !big) return ""
        // v9.33.6: a 1.2B Thinking model is BOTH "reasoning" and "big", and the
        // big branch came first - so NOVA told a thinking model not to think.
        // It thinks anyway, and the thinking then leaks into the visible answer
        // (live log: a calculator reply contained "{subtract(10,8)}? Wait, let's
        // compute properly.}" inside the code block). A model that reasons is
        // now always given the reasoning rule, not the no-thinking one.
        if (reasoning) {
            return "\n\n(You are a reasoning model. THINK BRIEFLY: at most ONE short " +
                "sentence of planning for routine questions; save step-by-step " +
                "reasoning for genuinely hard math or logic only. Never repeat the " +
                "question or restate your plan inside the thinking. Never put " +
                "reasoning, working-out or self-correction inside a code block or " +
                "inside the visible answer. Start the visible answer immediately " +
                "after thinking.)"
        }
        if (big) {
            return "\n\n(Do NOT produce any thinking, reasoning or planning - " +
                "no hidden chain-of-thought, no scratchpad. Answer the user " +
                "directly and concisely, starting with the answer itself.)"
        }
        return ""
    }

    /**
     * v9.16.7 "Smaller-model quality": a sub-1B model follows one short rule
     * far better than a stack of them. This adds a single brevity + grounding
     * rule for the tiny models only, on top of the thin base prompt.
     */
    private fun tinyHint(path: String, label: String): String {
        val n = (label + " " + path.substringAfterLast('/')).lowercase()
        val tiny = "230m" in n || "135m" in n || "360m" in n ||
            ("lfm2" in n && ("230" in n || "135" in n))
        if (!tiny) return ""
        return "\n\n(Keep answers to one or two short sentences. When a CONTEXT " +
            "block is provided, answer only from it - do not add outside facts.)"
    }

    /** Reloads the active model, starting a fresh conversation. */
    fun reloadAsync(context: Context, systemPrompt: String) {
        val path = activeModelPath ?: return
        val label = activeModelLabel
        loadAsync(context, path, label, systemPrompt)
    }

    /**
     * v6.2.0: instant conversation reset ("new chat" without a model reload).
     *
     * The v6.2 engine allows setSystemPrompt() any time the model is ready,
     * not just right after load. Re-processing the system prompt clears the
     * KV cache and chat history inside the engine, so the app no longer has
     * to unload and reload the whole model file from flash (multi-seconds)
     * just to start a fresh conversation. The weights stay resident in RAM
     * and only the short system prompt is re-encoded - the model-in-RAM /
     * KV-cache / prompt-cache optimizations, with no quality change.
     *
     * [resetConversation] suspends until the context is clean and returns
     * success; [resetConversationAsync] is the fire-and-forget wrapper.
     * Both fall back to a full model reload on older engines.
     */
    @Volatile
    var resetting: Boolean = false
        private set

    suspend fun resetConversation(context: Context, systemPrompt: String): Boolean {
        val engine = engineRef ?: return false
        // v7.6: never fight an in-flight model load - "new chat" during a
        // model switch could double-drive the engine
        if (loading) return false
        if (!isModelLoaded) return false
        resetting = true
        try {
            // never fight an in-flight generation - wait, like reloadAsync
            val t0 = SystemClock.elapsedRealtime()
            while (isGenerating && SystemClock.elapsedRealtime() - t0 < 60_000) delay(200)
            // v9.11.0 "Inference Quality": same fallback as load() - a
            // blank prompt never wipes the base prompt off the engine.
            val prompt = Settings(context).styledPrompt(systemPrompt) +
                Settings.RULEBOOK +
                thinkingHint(activeModelPath ?: "", activeModelLabel) +
                tinyHint(activeModelPath ?: "", activeModelLabel)
            engine.setSystemPrompt(prompt)
            contextDirty = false
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // engine too old or not in ModelReady state - full reload
            return try {
                load(context, activeModelPath ?: return false, activeModelLabel, systemPrompt)
                true
            } catch (e2: Exception) {
                false
            }
        } finally {
            resetting = false
        }
    }

    fun resetConversationAsync(context: Context, systemPrompt: String) {
        scope.launch { resetConversation(context, systemPrompt) }
    }

    suspend fun unload(context: Context) {
        activeModelPath = null
        activeModelLabel = ""
        contextDirty = false   // v9.16.1: no model = no context
        val engine = engineRef ?: return
        val s = engine.state.value
        if (s is InferenceEngine.State.ModelReady || s is InferenceEngine.State.Error) {
            try {
                engine.cleanUp()
            } catch (e: Exception) {
                // best effort
                NovaLog.quiet("NovaEngine", e)
            }
        }
    }

    fun send(message: String, predictLength: Int): Flow<String> {
        val engine = requireNotNull(engineRef) { "No model loaded" }
        // v9.16.7 "Smaller-model quality": a 230M-class model fills a long
        // budget with filler. Cap its reply so answers stay tight.
        val budget = if (org.nova.ncie.android.NcieChat.tinyModelFile(
                activeModelPath?.substringAfterLast('/')))
            minOf(predictLength, 320) else predictLength
        // v9.13.9 "No dropped turns": the engine DISCARDS a prompt that
        // arrives while it is still processing the previous one - the user
        // sees "[error: User prompt discarded due to: ProcessingUserPrompt]"
        // and the turn is lost. Wait for the engine to leave the processing
        // states before issuing the prompt, so a retry or continuation can
        // never be dropped.
        // v9.33.42 "Borrowed brain": when a bigger model is reachable on the
        // user's own network, prefer it - and fall back to this phone the moment
        // it is not. A laptop that is asleep, or off the Wi-Fi, must never turn
        // into a chat that does not answer.
        if (RemoteEngine.enabled()) {
            return flow {
                var got = false
                try {
                    // v9.33.88: the loop guard covers the borrowed brain too.
                    // A remote model loops exactly like a small one, and a user
                    // should not wait it out just because the answer came from
                    // a laptop.
                    guardLoops(RemoteEngine.stream(message, budget))
                        .collect { got = true; emit(it) }
                } catch (e: CancellationException) {
                    // Stop/cancel must never launch a second, local generation.
                    throw e
                } catch (e: Exception) {
                    NovaLog.quiet("NovaEngine", e)
                    // A remote failure before the first chunk is safe to retry
                    // locally. After output has started, retrying the whole prompt
                    // would duplicate the answer, so mark the reply incomplete.
                    contextDirty = true
                    if (!got) {
                        awaitEngineReady(engine)
                        emitAll(engine.sendUserPrompt(message, budget))
                    } else {
                        emit("\n\n[Remote connection lost; this reply may be incomplete.]")
                    }
                }
            }
        }
        contextDirty = true   // the conversation context now holds this prompt
        return flow {
            awaitEngineReady(engine)
            emitAll(guardLoops(engine.sendUserPrompt(message, budget)))
        }
    }

    /** What is shown in place of the text a loop would have produced. */
    private const val LOOP_MARKER =
        "\n\n[Stopped early - the reply started repeating itself.]"

    /**
     * v9.33.87 "F4 the loop is cut", v9.33.88 for both engines.
     *
     * A model that loses its thread does not stop: it repeats the same
     * sentence until the generation leash runs out, and the user waits out the
     * whole budget reading text they already have. This watches the TAIL of the
     * stream and, the moment it becomes a loop, cancels the upstream generation
     * and says so.
     *
     * Detection runs every 24 characters rather than on every token, so the
     * guard costs nothing measurable, and it can only ever SHORTEN a reply -
     * it never adds a character to the prompt and never slows a good turn.
     */
    private fun guardLoops(src: Flow<String>): Flow<String> = flow {
        val seen = StringBuilder()
        var lastCheck = 0
        var looped = false
        src.takeWhile { piece ->
            seen.append(piece)
            if (seen.length - lastCheck >= 24) {
                lastCheck = seen.length
                if (org.nova.ncie.NcieRepeat.looped(seen.toString())) {
                    looped = true
                    return@takeWhile false
                }
                // v9.33.92: keep only the tail the detector reads, so the
                // guard costs a bounded copy per check instead of one that
                // grows with the reply. Same verdict: NcieRepeat never looks
                // further back than NcieRepeat.TAIL.
                if (seen.length > org.nova.ncie.NcieRepeat.TAIL) {
                    seen.delete(0, seen.length - org.nova.ncie.NcieRepeat.TAIL)
                    lastCheck = seen.length
                }
            }
            true
        }.collect { emit(it) }
        if (looped) emit(LOOP_MARKER)
    }

    /** v9.13.9 "No dropped turns": suspend until the engine is no longer
     *  mid-processing a prompt (the states that make it discard the next
     *  one). Bounded, so a wedged engine can never hang the caller. */
    private suspend fun awaitEngineReady(engine: InferenceEngine) {
        val start = SystemClock.elapsedRealtime()
        while (true) {
            val s = engine.state.value
            if (s !is InferenceEngine.State.ProcessingUserPrompt &&
                s !is InferenceEngine.State.ProcessingSystemPrompt) return
            // v9.14.1: was 90s - a wedged/lingering engine state could stall
            // every turn for a minute and a half. 5s is plenty for a normal
            // hand-off and can never be felt as a hang.
            if (SystemClock.elapsedRealtime() - start > 5_000L) {
                // Never submit into a still-processing engine: the native
                // binding may silently discard that prompt. Fail this turn
                // clearly so the user can retry instead of losing it silently.
                throw IllegalStateException(
                    "The local model is still busy. Wait a moment, then retry."
                )
            }
            delay(120)
        }
    }

    /**
     * v9.12.0 "Live Tuning": the v8.0 engine AAR exposes live sampling
     * setters (com.arm.aichat.InferenceEngine.setSampling - suspend,
     * ModelReady-guarded, off the main thread inside the impl). Thin
     * pass-through; a missing engine is a silent no-op, and the one-way
     * broken-flag failure policy lives one level up in NovaEngineAdapter.
     */
    suspend fun setSampling(temperature: Float, topP: Float, topK: Int,
                            minP: Float, repeatPenalty: Float) {
        val engine = engineRef ?: return
        engine.setSampling(temperature, topP, topK, minP, repeatPenalty)
    }

    val isModelLoaded: Boolean
        get() {
            val engine = engineRef ?: return false
            val s = engine.state.value
            return s is InferenceEngine.State.ModelReady ||
                s is InferenceEngine.State.Generating ||
                s is InferenceEngine.State.ProcessingSystemPrompt ||
                s is InferenceEngine.State.ProcessingUserPrompt ||
                s is InferenceEngine.State.Benchmarking
        }

    /** True while a generation is running on the engine. */
    val isGenerating: Boolean
        get() = engineRef?.state?.value is InferenceEngine.State.Generating
}
