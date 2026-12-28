#!/usr/bin/env python3
"""NOVA Hybrid Memory patch for the pinned llama.cpp Android binding.

Adds a runtime memory profile:
- GGUF mmap + llama.cpp lazy tensor-row loading where supported
- mlock is normally disabled so Android can reclaim mapped pages
- configurable context and batch sizes to bound KV/temporary memory

This does NOT implement disk-backed KV cache or choose "important" layers.
Android's page cache decides which mapped pages remain resident. All model
layers are still evaluated for every generated token.

Run after patch_engine53/55/56/62/70/71/80.py on NOVA's pinned llama.cpp tree.
The patch is safe to re-run after a failed/partial application.
"""
import os
import sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else "."
CPP = os.path.join(ROOT, "lib/src/main/cpp/ai_chat.cpp")
IMPL = os.path.join(ROOT, "lib/src/main/java/com/arm/aichat/internal/InferenceEngineImpl.kt")
IFACE = os.path.join(ROOT, "lib/src/main/java/com/arm/aichat/InferenceEngine.kt")


def read(path):
    return open(path, encoding="utf-8").read()


def write(path, content):
    open(path, "w", encoding="utf-8").write(content)
    print("patched " + path)


def replace_once(path, old, new):
    src = read(path)
    count = src.count(old)
    assert count == 1, "%s: expected one anchor, found %d: %r" % (path, count, old[:100])
    write(path, src.replace(old, new))


def main():
    src = read(CPP)

    # 1. Runtime defaults. The existing upstream defaults stay in place until
    #    NOVA calls configureMemory() before a load.
    if "static int   g_nova_context_size = 8192;" not in src:
        old = """constexpr int   DEFAULT_CONTEXT_SIZE    = 8192;
constexpr int   OVERFLOW_HEADROOM       = 4;
constexpr int   BATCH_SIZE              = 512;
"""
        new = """// NOVA Hybrid Memory v1: set by configureMemoryNative() before loadModel().
static int   g_nova_context_size = 8192;
constexpr int   OVERFLOW_HEADROOM = 4;
static int   g_nova_batch_size = 512;
static bool  g_nova_use_mmap = true;
static bool  g_nova_use_mlock = false;
"""
        replace_once(CPP, old, new)
        src = read(CPP)

    # 2. Expose a JNI setter and select the actual load_mode/lazy_mode API used
    #    by NOVA's pinned llama.cpp revision (not the removed use_mmap fields).
    if "Java_com_arm_aichat_internal_InferenceEngineImpl_configureMemoryNative" not in src:
        old = """extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_load(JNIEnv *env, jobject, jstring jmodel_path) {
    llama_model_params model_params = llama_model_default_params();
"""
        new = """// NOVA Hybrid Memory v1: configure the next model load. mmap maps GGUF
// weights from the model file; Android pages data into RAM on demand and
// may reclaim clean pages under memory pressure. Do not mlock on phones.
extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_configureMemoryNative(
        JNIEnv * /*env*/, jobject /*unused*/,
        jint contextSize, jint batchSize, jboolean useMmap, jboolean useMlock) {
    g_nova_context_size = std::max(512, std::min(8192, (int) contextSize));
    g_nova_batch_size = std::max(32, std::min(512, (int) batchSize));
    g_nova_batch_size = std::min(g_nova_batch_size, g_nova_context_size);
    g_nova_use_mmap = useMmap == JNI_TRUE;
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
    // Pinned llama.cpp uses load_mode/lazy_mode. Lazy mode reads supported
    // tensor rows on demand from the mmap'd GGUF instead of eagerly reading
    // every supported tensor. Android remains free to reclaim mapped pages.
    model_params.load_mode = g_nova_use_mmap
        ? (g_nova_use_mlock ? LLAMA_LOAD_MODE_MMAP_MLOCK : LLAMA_LOAD_MODE_MMAP)
        : (g_nova_use_mlock ? LLAMA_LOAD_MODE_MLOCK : LLAMA_LOAD_MODE_NONE);
    model_params.lazy_mode = (g_nova_use_mmap && !g_nova_use_mlock)
        ? LLAMA_LAZY_MODE_ON : LLAMA_LAZY_MODE_OFF;
"""
        replace_once(CPP, old, new)
        src = read(CPP)

    # 3. Insert the trained-context clamp into the target model loader. The
    #    v5.7 draft-model JNI function follows this block in NOVA's patched
    #    source, so do not anchor against init_context().
    if "NOVA Hybrid Memory v1: clamp context to model training length" not in src:
        old = """    g_model = model;
    return 0;
}
"""
        new = """    g_model = model;
    // NOVA Hybrid Memory v1: clamp context to the model's trained limit.
    const int trained_context = (int) llama_model_n_ctx_train(model);
    if (trained_context > 0) {
        g_nova_context_size = std::min(g_nova_context_size, trained_context);
    }
    return 0;
}
"""
        replace_once(CPP, old, new)
        src = read(CPP)

    # 4. Replace the fixed context/batch references, including the draft
    #    context and prefill loop, with the runtime profile.
    if "DEFAULT_CONTEXT_SIZE" in src:
        src = src.replace("DEFAULT_CONTEXT_SIZE", "g_nova_context_size")
    if "BATCH_SIZE" in src:
        src = src.replace("BATCH_SIZE", "g_nova_batch_size")
    write(CPP, src)

    # 5. Kotlin JNI declaration.
    impl = read(IMPL)
    if "private external fun configureMemoryNative(" not in impl:
        old = """    @FastNative
    private external fun load(modelPath: String): Int
"""
        new = """    @FastNative
    private external fun load(modelPath: String): Int

    // NOVA Hybrid Memory v1: set mmap/context/batch before load().
    @FastNative
    private external fun configureMemoryNative(
        contextSize: Int, batchSize: Int, useMmap: Boolean, useMlock: Boolean
    )
"""
        replace_once(IMPL, old, new)
        impl = read(IMPL)

    # 6. Public Kotlin implementation. Must run before loadModel().
    if "override suspend fun configureMemory(" not in impl:
        old = """    /**
     * Load the LLM
     */
    override suspend fun loadModel(pathToModel: String) =
"""
        new = """    /**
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
"""
        replace_once(IMPL, old, new)
        impl = read(IMPL)

    # 7. Public interface method.
    iface = read(IFACE)
    if "suspend fun configureMemory(" not in iface:
        old = """    /**
     * Load a model from the given path.
"""
        new = """    /**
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
"""
        replace_once(IFACE, old, new)

    print("OK - NOVA Hybrid Memory v1 patch applied")


if __name__ == "__main__":
    main()
