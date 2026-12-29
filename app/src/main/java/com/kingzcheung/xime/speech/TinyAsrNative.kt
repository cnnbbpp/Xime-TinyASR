package com.kingzcheung.xime.speech

/** JNI bridge to libtinyasr_jni.so (TinyASR streaming session). */
internal object TinyAsrNative {
    init {
        System.loadLibrary("tinyasr_jni")
    }

    external fun nativeCreate(
        asrPath: String,
        vadPath: String,
        lang: String
    ): Long

    external fun nativeReset(handle: Long): Boolean

    external fun nativePush(handle: Long, pcm: ByteArray): String

    external fun nativeFinish(handle: Long): String

    external fun nativeRelease(handle: Long)
}
