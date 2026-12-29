package com.kingzcheung.xime.service

import com.kingzcheung.xime.speech.models.TINYASR_ENGINE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAsrSessionControllerTest {

    private class FakeEngine(
        override val engineType: String,
        private val liveCount: MutableList<Int>
    ) : LocalAsrEngine {
        var resetCount = 0
        var finishCount = 0
        var released = false

        init {
            liveCount[0] += 1
        }

        override fun reset(): Boolean {
            resetCount++
            return true
        }

        override fun acceptPcm(pcm: ByteArray): String = "部分"

        override fun finish(): String {
            finishCount++
            return "最终结果。"
        }

        override fun release() {
            if (!released) {
                released = true
                liveCount[0] -= 1
            }
        }
    }

    private class FakeCallback : IInferenceAsrCallback {
        val partials = mutableListOf<String>()
        override fun asBinder(): android.os.IBinder = throw UnsupportedOperationException()
        override fun onPartialResult(text: String) { partials.add(text) }
        override fun onFinalResult(text: String) = Unit
        override fun onError(message: String) = Unit
    }

    private class Harness(private val engineType: String) {
        val live = mutableListOf(0)
        var maxLive = 0
        val created = mutableListOf<FakeEngine>()
        val controller = LocalAsrSessionController {
            FakeEngine(engineType, live).also {
                created.add(it)
                maxLive = maxOf(maxLive, live[0])
            }
        }
    }

    @Test
    fun `fresh tiny engine is not reset again on first start`() {
        val h = Harness(TINYASR_ENGINE)
        assertTrue(h.controller.start("/m/tiny", FakeCallback()))
        assertEquals(1, h.created.size)
        assertEquals(0, h.created[0].resetCount)
    }

    @Test
    fun `tiny model releases immediately after stop when keepAlive is off`() {
        val h = Harness(TINYASR_ENGINE)
        val cb = FakeCallback()
        h.controller.start("/m/tiny", cb)
        h.controller.pushAudio(byteArrayOf(1, 0))
        assertEquals(listOf("部分"), cb.partials)
        assertEquals("最终结果。", h.controller.stop())
        assertTrue(h.created[0].released)
        assertEquals(0, h.live[0])
        assertFalse(h.controller.shouldScheduleIdleRelease())
        assertEquals("", h.controller.stop())
        assertEquals(1, h.created[0].finishCount)
    }

    @Test
    fun `tiny model stays loaded and reuses session when keepAlive is on`() {
        val h = Harness(TINYASR_ENGINE)
        assertFalse(h.controller.setKeepModelAlive(true))
        h.controller.start("/m/tiny", FakeCallback())
        assertEquals("最终结果。", h.controller.stop())
        assertFalse(h.created[0].released)
        assertFalse(h.controller.shouldScheduleIdleRelease())
        assertTrue(h.controller.start("/m/tiny", FakeCallback()))
        assertEquals(1, h.created.size)
        assertEquals(1, h.created[0].resetCount)
    }

    @Test
    fun `switching model dir releases old model before creating new`() {
        val h = Harness("zipformer")
        h.controller.setKeepModelAlive(true)
        h.controller.start("/m/a", FakeCallback())
        h.controller.start("/m/b", FakeCallback())
        assertEquals(1, h.maxLive)
        assertTrue(h.created[0].released)
        assertEquals(2, h.created.size)
    }

    @Test
    fun `idle release never frees a model during active recording`() {
        val h = Harness("zipformer")
        h.controller.start("/m/a", FakeCallback())
        h.controller.releaseIdle()
        assertFalse(h.created[0].released)
        assertTrue(h.controller.shouldScheduleIdleRelease())
        h.controller.stop()
        h.controller.releaseIdle()
        assertTrue(h.created[0].released)
    }

    @Test
    fun `cancel stops delivering partial results`() {
        val h = Harness(TINYASR_ENGINE)
        val cb = FakeCallback()
        h.controller.start("/m/tiny", cb)
        h.controller.cancel()
        assertEquals(0, h.live[0])
        h.controller.pushAudio(byteArrayOf(1, 0))
        assertTrue(cb.partials.isEmpty())
    }
}
