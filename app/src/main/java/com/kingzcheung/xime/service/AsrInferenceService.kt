package com.kingzcheung.xime.service

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.kingzcheung.xime.model.ModelStorage
import com.kingzcheung.xime.speech.AsrModelManager
import com.kingzcheung.xime.speech.TinyAsrModelProvisioner
import com.kingzcheung.xime.speech.models.TINYASR_ENGINE
import com.kingzcheung.xime.util.FileLogger
import java.io.File

/**
 * 离线语音识别服务，运行在 :asr 独立进程。
 *
 * 模型加载与推理全部在此进程完成，输入法主进程仅负责音频采集与结果回调，
 * 不占用输入法进程内存。TinyASR 在“保持引擎常驻”关闭时于会话结束立即释放
 * 模型权重，避免约 75MB 常驻内存长期占用；开启常驻后按空闲超时/常驻设置处理。
 */
class AsrInferenceService : Service() {

    companion object {
        private const val TAG = "AsrInferenceService"
        private const val IDLE_RELEASE_DELAY_MS = 60_000L
    }

    private val controller = LocalAsrSessionController(::createAsrEngine)
    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleReleaseRunnable = Runnable {
        controller.releaseIdle()
        FileLogger.i(TAG, "ASR model released after idle timeout")
    }

    private fun syncIdleRelease(shouldSchedule: Boolean) {
        idleHandler.removeCallbacks(idleReleaseRunnable)
        if (shouldSchedule) {
            idleHandler.postDelayed(idleReleaseRunnable, IDLE_RELEASE_DELAY_MS)
        }
    }

    private val binder = object : IInferenceAsrService.Stub() {

        override fun startAsr(modelDir: String, callback: IInferenceAsrCallback): Boolean {
            idleHandler.removeCallbacks(idleReleaseRunnable)
            val ok = controller.start(modelDir, callback)
            if (ok) {
                FileLogger.i(TAG, "ASR session started, modelDir=$modelDir")
            } else {
                Log.e(TAG, "Failed to create ASR recognizer from $modelDir")
            }
            return ok
        }

        override fun pushAsrAudio(audioData: ByteArray) {
            controller.pushAudio(audioData)
        }

        override fun stopAsr(): String {
            val text = controller.stop()
            syncIdleRelease(controller.shouldScheduleIdleRelease())
            return text
        }

        override fun cancelAsr() {
            controller.cancel()
            syncIdleRelease(controller.shouldScheduleIdleRelease())
        }

        override fun releaseAsr() {
            syncIdleRelease(false)
            controller.release()
        }

        override fun setKeepModelAlive(keepAlive: Boolean) {
            syncIdleRelease(controller.setKeepModelAlive(keepAlive))
            FileLogger.i(TAG, "setKeepModelAlive: $keepAlive")
        }
    }

    private fun createAsrEngine(modelDir: String): LocalAsrEngine? {
        return try {
            val dir = File(modelDir)
            ModelStorage.removeObsoleteFiles(this, dir.name)
            val modelManager = AsrModelManager(this)
            val info = modelManager.getModelInfo(dir.name)
            if (info.engine == TINYASR_ENGINE) {
                TinyAsrModelProvisioner.ensureInstalled(this)
            }
            val encoder = modelManager.findFile(dir, info.encoderFile) ?: File(dir, info.encoderFile)
            val decoder = modelManager.findFile(dir, info.decoderFile) ?: File(dir, info.decoderFile)
            val joiner = File(dir, info.joinerFile)
            val tokens = File(dir, "tokens.txt")
            val encoderMeta = File(dir, "${info.encoderFile}.meta")
            if (info.engine == TINYASR_ENGINE) {
                createTinyAsrLocalEngine(encoder, decoder)
            } else {
                createZipformerLocalEngine(encoder, decoder, joiner, tokens, encoderMeta)
            }
        } catch (e: Exception) {
            Log.e(TAG, "createAsrEngine failed", e)
            null
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        syncIdleRelease(false)
        controller.release()
        super.onDestroy()
    }
}
