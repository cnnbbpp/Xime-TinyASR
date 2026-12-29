package com.kingzcheung.xime.speech

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Holds TinyASR's native handle and accumulates its JSON events.
 *
 * commit: append final words; partial: replace the words still being decoded.
 * finish() is idempotent and nativeFinish frees the native decoding session
 * immediately while keeping model weights hot until [release].
 */
internal class TinyAsrSession private constructor(private val handle: Long) {

    internal data class Word(val text: String, val join: Boolean)

    private val committed = ArrayList<Word>()
    private val partial = ArrayList<Word>()
    private var finished = false
    private var released = false
    private var finalText = ""

    val rawHandle: Long
        get() = handle

    fun reset(): Boolean {
        if (released) return false
        committed.clear()
        partial.clear()
        finalText = ""
        val ok = TinyAsrNative.nativeReset(handle)
        if (ok) finished = false
        return ok
    }

    fun acceptPcm(pcm: ByteArray): String {
        if (released || pcm.isEmpty()) return currentText()
        if (finished) return finalText
        applyEvents(TinyAsrNative.nativePush(handle, pcm))
        return currentText()
    }

    fun finish(): String {
        if (released) return ""
        if (finished) return finalText
        applyEvents(TinyAsrNative.nativeFinish(handle))
        partial.clear()
        finalText = buildText(committed)
        finished = true
        return finalText
    }

    fun release() {
        if (released) return
        released = true
        TinyAsrNative.nativeRelease(handle)
        committed.clear()
        partial.clear()
        finalText = ""
    }

    private fun currentText(): String = if (finished) finalText else buildText(committed + partial)

    private fun applyEvents(json: String) {
        if (json.isBlank()) return
        try {
            val events = JSONArray(json)
            for (i in 0 until events.length()) {
                val event = events.optJSONObject(i) ?: continue
                when (event.optString("type")) {
                    "commit" -> committed.addAll(parseWords(event.optJSONArray("words")))
                    "replace" -> {
                        committed.clear()
                        committed.addAll(parseWords(event.optJSONArray("words")))
                    }
                    "partial" -> {
                        partial.clear()
                        partial.addAll(parseWords(event.optJSONArray("open")))
                        partial.addAll(parseWords(event.optJSONArray("tail")))
                    }
                }
            }
        } catch (_: Exception) {
            // Malformed events must not break the keyboard; keep the last good text.
        }
    }

    private fun parseWords(array: JSONArray?): List<Word> {
        if (array == null) return emptyList()
        val result = ArrayList<Word>(array.length())
        for (i in 0 until array.length()) {
            val obj: JSONObject = array.optJSONObject(i) ?: continue
            result.add(Word(obj.optString("text"), obj.optBoolean("join", false)))
        }
        return result
    }

    companion object {
        fun create(asr: File, vad: File, lang: String): TinyAsrSession? {
            val handle = TinyAsrNative.nativeCreate(
                asr.absolutePath,
                vad.absolutePath,
                lang
            )
            return if (handle != 0L) TinyAsrSession(handle) else null
        }

        internal fun buildText(words: List<Word>): String {
            val sb = StringBuilder()
            for (word in words) {
                if (word.text.isEmpty()) continue
                if (sb.isNotEmpty() && !word.join && !sb.endsWith(" ") && !word.text.startsWith(" ")) {
                    sb.append(' ')
                }
                sb.append(word.text)
            }
            return sb.toString()
        }
    }
}
