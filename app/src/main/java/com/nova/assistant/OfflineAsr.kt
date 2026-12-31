package com.nova.assistant

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig

/**
 * فهم الكلام جوه التطبيق من غير جوجل ومن غير نت (Whisper عن طريق sherpa-onnx).
 * ملفات النموذج بتتحمّل في خطوة البناء على GitHub وبتتحط في assets/whisper.
 * ده اختبار: بنقيس الدقة والسرعة قبل ما نبني عليه.
 */
object OfflineAsr {
    private const val DIR = "whisper"

    @Volatile
    private var recognizer: OfflineRecognizer? = null

    /** بيحمّل النموذج. بيرجّع null لو تمام، أو رسالة الخطأ. */
    @Synchronized
    fun init(context: Context, language: String = "ar"): String? {
        if (recognizer != null) return null
        return try {
            val whisper = OfflineWhisperModelConfig(
                encoder = "$DIR/encoder.int8.onnx",
                decoder = "$DIR/decoder.int8.onnx",
                language = language,
                task = "transcribe"
            )
            val model = OfflineModelConfig(
                whisper = whisper,
                tokens = "$DIR/tokens.txt",
                numThreads = 3,
                debug = false,
                provider = "cpu"
            )
            val config = OfflineRecognizerConfig(
                modelConfig = model,
                decodingMethod = "greedy_search"
            )
            recognizer = OfflineRecognizer(
                assetManager = context.applicationContext.assets,
                config = config
            )
            null
        } catch (e: Throwable) {
            "مقدرتش أحمّل نموذج فهم الكلام: ${e.message}"
        }
    }

    /** النص اللي اتفهم من مقطع صوت (16kHz أحادي، قيم من -1 لـ 1)، أو null لو فشل. */
    @Synchronized
    fun transcribe(samples: FloatArray): String? {
        val r = recognizer ?: return null
        val stream = r.createStream()
        return try {
            stream.acceptWaveform(samples, SpeakerGate.SAMPLE_RATE)
            r.decode(stream)
            r.getResult(stream).text.trim()
        } catch (e: Throwable) {
            null
        } finally {
            try {
                stream.release()
            } catch (e: Throwable) {
                // نكمل
            }
        }
    }
}
