#!/usr/bin/env python3
"""NOVA Hybrid Memory patch for the pinned llama.cpp Android binding.

Adds a runtime memory profile to the Android binding:
- explicit GGUF mmap on/off (mmap is the storage-backed weight path)
- mlock remains off so Android may reclaim clean mapped pages
- configurable context and batch sizes to bound KV/temporary memory

This does NOT implement disk-backed KV cache or choose "important" layers.
llama.cpp/Android's OS page cache decides which mapped weight pages remain
resident. All model layers are still evaluated for every generated token.

Run after patch_engine53/55/56/62/70/71/80.py on NOVA's pinned llama.cpp tree.
"""
import os
import sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else "."
CPP = os.path.join(ROOT, "lib/src/main/cpp/ai_chat.cpp")
IMPL = os.path.join(ROOT, "lib/src/main/java/com/arm/aichat/internal/InferenceEngineImpl.kt")
IFACE = os.path.join(ROOT, "lib/src/main/java/com/arm/aichat/InferenceEngine.kt")


def replace_once(path, old, new):
    src = open(path, encoding="utf-8").read()
    count = src.count(old)
    assert count == 1, "%s: expected one anchor, found %d: %r" % (path, count, old[:100])
    open(path, "w", encoding="utf-8").write(src.replace(old, new))
    print("patched " + path)


def main():
    cpp = open(CPP, encoding="utf-8").read()
    if "NOVA Hybrid Memory v1" in cpp:
        print("ai_chat.cpp: hybrid memory patch already applied")
        return

    # 1. Runtime memory defaults. Keep upstream defaults until NOVA configures
    #    a device-aware profile before loading a model.
    replace_once(CPP, """constexpr int   DEFAULT_CONTEXT_SIZE    = 8192;
constexpr int   OVERFLOW_HEADROOM       = 4;
constexpr int   BATCH_SIZE              = 512;
""", """// NOVA Hybrid Memory v1: values are set by configureMemoryNative()
// before loadModel(). Defaults preserve the original upstream binding.
static int   g_nova_context_size = 8192;
constexpr int   OVERFLOW_HEADROOM = 4;
static int   g_nova_batch_size = 512;
static bool  g_nova_use_mmap = true;
static bool  g_nova_use_mlock = false;
""")

    # 2. Runtime setter must be called while the engine is initialized and
    #    before loadModel(), because llama_model_params are consumed at load.
    replace_once(CPP, """extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_load(JNIEnv *env, jobject, jstring jmodel_path) {
    llama_model_params model_params = llama_model_default_params();
""", """// NOVA Hybrid Memory v1: configure the next model load. mmap maps GGUF
// weights from the model file; the Android kernel pages data into RAM on
// demand and reclaims clean pages under pressure. mlock deliberately stays
// false so those pages are reclaimable.
extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_configureMemoryNative(
        JNIEnv * /*env*/, jobject /*unused*/,
        jint contextSize, jint batchSize, jboolean useMmap, jboolean useMlock) {
    g_nova_context_size = std::max(512, std::min(8192, (int) contextSize));
    g_nova_batch_size = std::max(32, std::min(512, (int) batchSize));
    g_nova_batch_size = std::min(g_nova_batch_size, g_nova_context_size);
    g_nova_use_mmap = useMmap == JNI_TRUE;
    // Do not lock model pages on Android low-memory devices.
    g_nova_use_mlock = useMlock == JNI_TRUE;
    LOGi("NOVA Hybrid Memory v1: mmap=%s mlock=%s context=%d batch=%d",
         g_nova_use_mmap ? "on" : "off",
         g_nova_use_mlock ? "on" : "off",
         g_nova_context_size, g_nova_batch_size);
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_load(JNIEnv *env, jobject, jstring jmodel_path) {
    llama_model_params model_params = llama_model_default_params();
    // llama.cpp at the pinned revision uses load_mode/lazy_mode (the older
    // use_mmap/use_mlock fields no longer exist). Lazy mode reads supported
    // tensor rows on demand from the mmap'd GGUF instead of eagerly reading
    // every supported tensor. Do not mlock: Android must reclaim pages.
    model_params.load_mode = g_nova_use_mmap
        ? (g_nova_use_mlock ? LLAMA_LOAD_MODE_MMAP_MLOCK : LLAMA_LOAD_MODE_MMAP)
        : (g_nova_use_mlock ? LLAMA_LOAD_MODE_MLOCK : LLAMA_LOAD_MODE_NONE);
    model_params.lazy_mode = (g_nova_use_mmap && !g_nova_use_mlock)
        ? LLAMA_LAZY_MODE_ON : LLAMA_LAZY_MODE_OFF;
""")

    # 3. Once model metadata is available, do not request more context than
    #    the model was trained for. Runtime context and batch are mutable.
    replace_once(CPP, """    g_model = model;
    return 0;
}

static llama_context *init_context(llama_model *model, const int n_ctx = DEFAULT_CONTEXT_SIZE) {
""", """    g_model = model;
    const int trained_context = llama_model_n_ctx_train(model);
    if (trained_context > 0) {
        g_nova_context_size = std::min(g_nova_context_size, (int) trained_context);
    }
    return 0;
}

static llama_context *init_context(llama_model *model, const int n_ctx = g_nova_context_size) {
""")

    # 4. Replace fixed context/batch constants with configured runtime values.
    src = open(CPP, encoding="utf-8").read()
    src = src.replace("DEFAULT_CONTEXT_SIZE", "g_nova_context_size")
    src = src.replace("BATCH_SIZE", "g_nova_batch_size")
    open(CPP, "w", encoding="utf-8").write(src)
    print("patched runtime context/batch references in " + CPP)

    # 5. JNI declaration and public configureMemory API.
    replace_once(IMPL, """    @FastNative
    private external fun load(modelPath: String): Int
""", """    @FastNative
    private external fun load(modelPath: String): Int

    // NOVA Hybrid Memory v1: set model mmap/context/batch before load().
    @FastNative
    private external fun configureMemoryNative(
        contextSize: Int, batchSize: Int, useMmap: Boolean, useMlock: Boolean
    )
""")

    replace_once(IMPL, """    /**
     * Load the LLM
     */
    override suspend fun loadModel(pathToModel: String) =
""", """    /**
     * NOVA Hybrid Memory v1: configure memory use before the next model load.
     * Mapped pages remain reclaimable; useMlock should normally be false on
     * Android. Context/batch are bounded again in native code.
     */
    override suspend fun configureMemory(
        contextSize: Int,
        batchSize: Int,
        useMmap: Boolean,
        useMlock: Boolean,
    ) = withContext(llamaDispatcher) {
        check(_state.value is InferenceEngine.State.Initialized) {
            "Memory profile can only be changed before loading a model"
        }
        configureMemoryNative(contextSize, batchSize, useMmap, useMlock)
    }

    /**
     * Load the LLM
     */
    override suspend fun loadModel(pathToModel: String) =
""")

    replace_once(IFACE, """    /**
     * Load a model from the given path.
""", """    /**
     * Configure model memory behavior before loadModel(). Hybrid mode uses
     * llama.cpp mmap for GGUF weights; Android manages the resident page cache.
     * This does not move KV cache to disk or skip transformer layers.
     */
    suspend fun configureMemory(
        contextSize: Int,
        batchSize: Int,
        useMmap: Boolean,
        useMlock: Boolean = false,
    )

    /**
     * Load a model from the given path.
""")

    print("OK - NOVA Hybrid Memory v1 patch applied")


if __name__ == "__main__":
    main()
