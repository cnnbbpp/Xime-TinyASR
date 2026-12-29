package com.kingzcheung.xime.service

import com.kingzcheung.xime.speech.AsrNative
import com.kingzcheung.xime.speech.TinyAsrSession
import com.kingzcheung.xime.speech.models.TINYASR_ENGINE

internal interface LocalAsrEngine {
    val engineType: String
    fun reset(): Boolean
    fun acceptPcm(pcm: ByteArray): String
    fun finish(): String
    fun release()
}

private class ZipformerLocalEngine(private var handle: Long) : LocalAsrEngine {
    override val engineType: String = "zipformer"

    override fun reset(): Boolean {
        if (handle == 0L) return false
        AsrNative.nativeReset(handle)
        return true
    }

    override fun acceptPcm(pcm: ByteArray): String {
        if (handle == 0L) return ""
        AsrNative.nativeAcceptPcm(handle, pcm)
        return AsrNative.nativeGetPartial(handle)
    }

    override fun finish(): String =
        if (handle == 0L) "" else AsrNative.nativeFinalize(handle)

    override fun release() {
        if (handle != 0L) {
            AsrNative.nativeRelease(handle)
            handle = 0L
        }
    }
}

private class TinyAsrLocalEngine(private val session: TinyAsrSession) : LocalAsrEngine {
    override val engineType: String = TINYASR_ENGINE

    override fun reset(): Boolean = session.reset()
    override fun acceptPcm(pcm: ByteArray): String = session.acceptPcm(pcm)
    override fun finish(): String = session.finish()
    override fun release() = session.release()
}

internal fun createTinyAsrLocalEngine(asr: java.io.File, vad: java.io.File): LocalAsrEngine? {
    if (!asr.isFile || !vad.isFile) return null
    return TinyAsrSession.create(asr, vad, "zh-Hans")?.let(::TinyAsrLocalEngine)
}

internal fun createZipformerLocalEngine(
    asr: java.io.File,
    decoder: java.io.File,
    joiner: java.io.File,
    tokens: java.io.File,
    encoderMeta: java.io.File
): LocalAsrEngine? {
    if (!asr.isFile || !decoder.isFile || !joiner.isFile ||
        !tokens.isFile || !encoderMeta.isFile
    ) {
        return null
    }
    val handle = AsrNative.nativeCreate(
        asr.absolutePath, decoder.absolutePath, joiner.absolutePath, tokens.absolutePath
    )
    return if (handle == 0L) null else ZipformerLocalEngine(handle)
}

/**
 * Serializes ASR engine/model lifecycle inside :asr without holding two models
 * in memory during a model switch. Pure JVM so lifecycle rules are unit-testable.
 *
 * Low-memory policy for TinyASR: when [keepModelAlive] is false, model weights
 * are released immediately at stop/cancel instead of staying resident for 60s.
 */
internal class LocalAsrSessionController(
    private val engineFactory: (modelDir: String) -> LocalAsrEngine?
) {
    private val lock = Any()
    private var engine: LocalAsrEngine? = null
    private var loadedModelDir: String? = null
    private var callback: IInferenceAsrCallback? = null
    private var sessionActive = false
    private var keepModelAlive = false

    fun start(modelDir: String, cb: IInferenceAsrCallback): Boolean {
        synchronized(lock) {
            val current = engine
            if (current != null && loadedModelDir == modelDir) {
                if (current.reset()) {
                    callback = cb
                    sessionActive = true
                    return true
                }
            }
            // Always free a previous model before allocating the next one.
            releaseEngineLocked()
            val created = engineFactory(modelDir) ?: return false
            engine = created
            loadedModelDir = modelDir
            callback = cb
            sessionActive = true
            return true
        }
    }

    fun pushAudio(pcm: ByteArray) {
        val partial: String
        val cb: IInferenceAsrCallback?
        synchronized(lock) {
            val current = engine ?: return
            if (!sessionActive) return
            partial = runCatching { current.acceptPcm(pcm) }.getOrDefault("")
            cb = callback
        }
        if (cb != null && partial.isNotEmpty()) {
            try {
                cb.onPartialResult(partial)
            } catch (_: Exception) {
            }
        }
    }

    fun stop(): String {
        synchronized(lock) {
            val current = engine
            if (current == null || !sessionActive) {
                callback = null
                return ""
            }
            sessionActive = false
            callback = null
            val text = try {
                current.finish()
            } catch (_: Exception) {
                ""
            }
            if (!keepModelAlive && current.engineType == TINYASR_ENGINE) {
                releaseEngineLocked()
            }
            return text
        }
    }

    fun cancel() {
        synchronized(lock) {
            val current = engine ?: return
            val wasActive = sessionActive
            sessionActive = false
            callback = null
            if (!wasActive) return
            if (!keepModelAlive && current.engineType == TINYASR_ENGINE) {
                releaseEngineLocked()
            } else {
                runCatching { current.reset() }
            }
        }
    }

    fun release() {
        synchronized(lock) {
            releaseEngineLocked()
        }
    }

    /** Returns true if a loaded idle model should use the legacy idle-release timer. */
    fun setKeepModelAlive(keep: Boolean): Boolean = synchronized(lock) {
        keepModelAlive = keep
        shouldScheduleIdleReleaseLocked()
    }

    fun shouldScheduleIdleRelease(): Boolean = synchronized(lock) {
        shouldScheduleIdleReleaseLocked()
    }

    fun releaseIdle() {
        synchronized(lock) {
            if (!sessionActive && !keepModelAlive) {
                releaseEngineLocked()
            }
        }
    }

    private fun shouldScheduleIdleReleaseLocked(): Boolean =
        engine != null && !keepModelAlive

    private fun releaseEngineLocked() {
        runCatching { engine?.release() }
        engine = null
        loadedModelDir = null
        callback = null
        sessionActive = false
    }
}
