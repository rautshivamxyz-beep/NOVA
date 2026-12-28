package org.nova

import android.app.ActivityManager
import android.content.Context
import java.io.File

/**
 * Conservative llama.cpp memory profile for Android.
 *
 * Hybrid mode uses llama.cpp's GGUF mmap path. Linux/Android manages the
 * mapped file's page cache; this is not a layer-priority cache and it does
 * not mean the full model is resident in physical RAM.
 */
object HybridMemory {
    private const val MB = 1_000_000L
    private const val GB = 1_000_000_000L

    data class Plan(
        val useMmap: Boolean,
        val useMlock: Boolean,
        val contextSize: Int,
        val batchSize: Int,
        val modelBytes: Long,
        val totalRamBytes: Long,
        val availableRamBytes: Long,
        val warning: String?
    ) {
        val description: String
            get() = (if (useMmap) "Hybrid mmap" else "Standard loading") +
                " · context $contextSize · batch $batchSize"
    }

    /** Pure planner, kept separate so its memory tiers can be unit-tested. */
    fun plan(
        totalRamBytes: Long,
        availableRamBytes: Long,
        modelBytes: Long,
        hybridEnabled: Boolean
    ): Plan {
        val total = totalRamBytes.coerceAtLeast(1L)
        val available = availableRamBytes.coerceIn(0L, total)

        val contextAndBatch = when {
            total <= 5L * GB -> when {
                available < 700L * MB -> 512 to 32
                else -> 1024 to 64
            }
            total <= 7L * GB -> when {
                available < 1_200L * MB -> 1024 to 64
                else -> 2048 to 128
            }
            total <= 10L * GB -> when {
                available < 1_500L * MB -> 2048 to 128
                else -> 4096 to 256
            }
            else -> when {
                available < 2_000L * MB -> 2048 to 128
                available < 3_500L * MB -> 4096 to 256
                else -> 8192 to 512
            }
        }

        // A rough warning only: mmap permits the file to be larger than RAM,
        // but a model much larger than RAM left after Android's reserve can
        // cause repeated page-ins and very slow token generation.
        val estimatedUsableForWeights = (total - 1_500L * MB).coerceAtLeast(0L)
        val warning = when {
            !hybridEnabled ->
                "Standard loading may use more physical RAM. On a 4 GB phone, keep hybrid mmap enabled."
            modelBytes > estimatedUsableForWeights ->
                "The model is larger than the rough RAM budget after Android. It may load with mmap, but storage page-ins can make generation very slow or cause Android to stop NOVA."
            available < 500L * MB ->
                "Very little RAM is available before loading. Close other apps and retry."
            else -> null
        }

        return Plan(
            useMmap = hybridEnabled,
            useMlock = false, // Never pin model pages; Android must be free to reclaim them.
            contextSize = contextAndBatch.first,
            batchSize = contextAndBatch.second,
            modelBytes = modelBytes,
            totalRamBytes = total,
            availableRamBytes = available,
            warning = warning
        )
    }

    fun forModel(context: Context, modelPath: String, hybridEnabled: Boolean): Plan {
        val app = context.applicationContext
        val memory = ActivityManager.MemoryInfo()
        val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        manager.getMemoryInfo(memory)

        val file = File(modelPath)
        val bytes = when {
            file.isFile -> file.length()
            file.isDirectory -> try {
                file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            } catch (_: Exception) {
                0L
            }
            else -> 0L
        }

        return plan(
            totalRamBytes = memory.totalMem,
            availableRamBytes = memory.availMem,
            modelBytes = bytes,
            hybridEnabled = hybridEnabled
        )
    }
}
