package com.kingzcheung.xime.speech

import android.content.Context
import com.kingzcheung.xime.model.ModelStorage
import com.kingzcheung.xime.speech.models.TINYASR_ZH_MODEL_ID
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Copies the TinyASR models bundled in the APK to filesDir/models/tinyasr-zh.
 * Streaming copy uses a 64KB buffer and a cross-process file lock so the main
 * and :asr processes never extract concurrently; target renames are atomic.
 */
internal object TinyAsrModelProvisioner {

    private const val ZH_TZF = "zh.tzf"
    private const val VAD_ONNX = "silero_vad.onnx"

    private val EXPECTED_SIZES = mapOf(
        ZH_TZF to 49_852_403L,
        VAD_ONNX to 2_204_103L,
    )

    @Volatile
    private var provisioned = false

    fun ensureInstalled(context: Context): Boolean {
        if (provisioned && filesPresent(context)) return true
        synchronized(this) {
            val appContext = context.applicationContext
            if (provisioned && filesPresent(appContext)) return true
            return try {
                val lockFile = File(appContext.filesDir, "tinyasr-provision.lock")
                FileChannel.open(
                    lockFile.toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE
                ).use { channel ->
                    channel.lock().use {
                        if (filesPresent(appContext)) {
                            provisioned = true
                            return true
                        }
                        provisionLocked(appContext)
                    }
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun provisionLocked(context: Context): Boolean {
        val dir = ModelStorage.getModelDir(context, TINYASR_ZH_MODEL_ID)
        if (!dir.isDirectory && !dir.mkdirs()) return false
        for ((name, expectedSize) in EXPECTED_SIZES) {
            val target = File(dir, name)
            if (isExpectedSize(target, expectedSize)) continue
            val temp = File(dir, "$name.part")
            temp.delete()
            try {
                context.assets.open("tinyasr/$name").use { input ->
                    temp.outputStream().buffered(64 * 1024).use { output ->
                        input.copyTo(output, 64 * 1024)
                    }
                }
                if (!isExpectedSize(temp, expectedSize)) {
                    temp.delete()
                    return false
                }
                if (!temp.renameTo(target) && !isExpectedSize(target, expectedSize)) {
                    temp.delete()
                    return false
                }
            } catch (_: Exception) {
                temp.delete()
                return false
            } finally {
                temp.delete()
            }
        }
        val ok = filesPresent(context)
        if (ok) {
            // 清理旧版并存版解压过的分段模型（不再加载，避免残留占盘）
            File(dir, "tinypar.tpar").delete()
        }
        provisioned = ok
        return ok
    }

    private fun filesPresent(context: Context): Boolean {
        val dir = ModelStorage.getModelDir(context, TINYASR_ZH_MODEL_ID)
        return EXPECTED_SIZES.all { (name, size) ->
            isExpectedSize(File(dir, name), size)
        }
    }

    private fun isExpectedSize(file: File, expectedSize: Long): Boolean =
        file.isFile && file.length() == expectedSize
}
