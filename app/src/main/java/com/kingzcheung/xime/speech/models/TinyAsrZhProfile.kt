package com.kingzcheung.xime.speech.models

const val TINYASR_ENGINE = "tinyasr"
const val TINYASR_ZH_MODEL_ID = "tinyasr-zh"

/**
 * Built-in TinyASR Chinese model bundled in the APK (52.1MB uncompressed).
 * zh.tzf carries zh-Hans with punctuation; silero_vad.onnx filters silence.
 * tinypar is intentionally not loaded: it costs extra RAM and inserts "\n\n"
 * paragraph breaks that are unsuitable for single-line IME input.
 */
val TinyAsrZhProfile = AsrModelProfile(
    id = TINYASR_ZH_MODEL_ID,
    name = "TinyASR 中文（内置）",
    description = "TinyASR 中文离线识别，自带标点，按需加载",
    language = "zh",
    size = "52.1MB",
    downloadUrl = "",
    encoderFile = "zh.tzf",
    decoderFile = "silero_vad.onnx",
    joinerFile = "",
    tokensFile = "",
    engine = TINYASR_ENGINE,
)
