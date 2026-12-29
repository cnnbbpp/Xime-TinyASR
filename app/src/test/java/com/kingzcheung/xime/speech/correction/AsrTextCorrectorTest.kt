package com.kingzcheung.xime.speech.correction

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class AsrTextCorrectorTest {

    @Test
    fun `default corrector passes final text through unchanged`() = runTest {
        val old = AsrTextCorrectionPipeline.corrector
        try {
            AsrTextCorrectionPipeline.corrector = AsrTextCorrector { text, _ -> text }
            assertEquals("你好，世界。", AsrTextCorrectionPipeline.correctFinal("你好，世界。", "tinyasr", "zh"))
            assertEquals("  ", AsrTextCorrectionPipeline.correctFinal("  ", "tinyasr", "zh"))
        } finally {
            AsrTextCorrectionPipeline.corrector = old
        }
    }

    @Test
    fun `injected corrector receives context and replaces final text`() = runTest {
        val old = AsrTextCorrectionPipeline.corrector
        try {
            AsrTextCorrectionPipeline.corrector = AsrTextCorrector { text, ctx ->
                "${ctx.engine}:${ctx.language}:$text"
            }
            assertEquals("tinyasr:zh:测试", AsrTextCorrectionPipeline.correctFinal("测试", "tinyasr", "zh"))
        } finally {
            AsrTextCorrectionPipeline.corrector = old
        }
    }

    @Test
    fun `corrector exception timeout and blank output fall back to raw text`() = runTest {
        val old = AsrTextCorrectionPipeline.corrector
        try {
            AsrTextCorrectionPipeline.corrector = AsrTextCorrector { _, _ -> throw RuntimeException("boom") }
            assertEquals("原文", AsrTextCorrectionPipeline.correctFinal("原文", "tinyasr", "zh"))

            AsrTextCorrectionPipeline.corrector = AsrTextCorrector { _, _ -> "   " }
            assertEquals("原文", AsrTextCorrectionPipeline.correctFinal("原文", "tinyasr", "zh"))

            AsrTextCorrectionPipeline.corrector = AsrTextCorrector { _, _ ->
                delay(10_000)
                "超时后的文本"
            }
            assertEquals("原文", AsrTextCorrectionPipeline.correctFinal("原文", "tinyasr", "zh", timeoutMs = 500))
        } finally {
            AsrTextCorrectionPipeline.corrector = old
        }
    }
}
