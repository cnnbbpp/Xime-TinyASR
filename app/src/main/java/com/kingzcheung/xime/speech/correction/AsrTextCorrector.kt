package com.kingzcheung.xime.speech.correction

import com.kingzcheung.xime.util.FileLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** 终稿纠错上下文：后续纠错模型可按引擎/语言选择词表或提示策略。 */
data class AsrCorrectionContext(
    val engine: String,
    val language: String,
)

/**
 * 语音终稿纠错接口（仅处理终稿，不参与流式 partial，避免上屏闪烁与额外算力占用）。
 * 后续接入本地纠错模型时实现本接口并赋给 [AsrTextCorrectionPipeline.corrector]。
 */
fun interface AsrTextCorrector {
    suspend fun correct(text: String, context: AsrCorrectionContext): String
}

/**
 * 默认无纠错模型，原样透传，零常驻模型内存。
 * 纠错器异常、超时或返回空白时回退原始识别文本，不影响语音上屏。
 */
object AsrTextCorrectionPipeline {
    private const val TAG = "AsrTextCorrection"
    const val DEFAULT_TIMEOUT_MS: Long = 2000L

    @Volatile
    var corrector: AsrTextCorrector = AsrTextCorrector { text, _ -> text }

    suspend fun correctFinal(
        text: String,
        engine: String,
        language: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): String {
        if (text.isBlank()) return text
        val active = corrector
        return try {
            withTimeoutOrNull(timeoutMs) {
                val corrected = active.correct(text, AsrCorrectionContext(engine, language))
                corrected.ifBlank { text }
            } ?: text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "corrector failed, fallback to raw text: ${e.message}")
            text
        }
    }
}
