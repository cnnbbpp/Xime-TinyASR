package com.kingzcheung.xime.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class TinyAsrSessionTest {

    @Test
    fun `buildText joins Chinese words and spaces English words`() {
        val words = listOf(
            TinyAsrSession.Word("Hello", false),
            TinyAsrSession.Word("world,", false),
            TinyAsrSession.Word("你好", true),
            TinyAsrSession.Word("啊，", true),
        )
        assertEquals("Hello world,你好啊，", TinyAsrSession.buildText(words))
    }

    @Test
    fun `buildText skips empty words and leading spaces`() {
        val words = listOf(
            TinyAsrSession.Word("", false),
            TinyAsrSession.Word("第一", false),
            TinyAsrSession.Word("", true),
            TinyAsrSession.Word("第二", false),
        )
        assertEquals("第一 第二", TinyAsrSession.buildText(words))
    }
}
