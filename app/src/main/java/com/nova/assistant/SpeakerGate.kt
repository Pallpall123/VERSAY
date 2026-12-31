package com.nova.assistant

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlin.math.sqrt

/**
 * البصمة الصوتية: بتحوّل أي مقطع صوت لـ "بصمة رقمية" وتقارنها ببصمتك المحفوظة.
 * النموذج (speaker_model.onnx) بيتحمّل في خطوة البناء على GitHub ويتحط في assets.
 */
object SpeakerGate {
    const val MODEL_ASSET = "speaker_model.onnx"
    const val SAMPLE_RATE = 16000
    private const val PREFS = "nova_voice"
    private const val KEY_PRINT = "print"
    private const val KEY_THRESHOLD = "threshold"
    const val DEFAULT_THRESHOLD = 0.5f

    @Volatile
    private var extractor: SpeakerEmbeddingExtractor? = null

    /** بيحمّل النموذج. بيرجّع null لو تمام، أو رسالة الخطأ. */
    @Synchronized
    fun init(context: Context): String? {
        if (extractor != null) return null
        return try {
            val config = SpeakerEmbeddingExtractorConfig(
                model = MODEL_ASSET,
                numThreads = 2,
                debug = false,
                provider = "cpu"
            )
            extractor = SpeakerEmbeddingExtractor(
                assetManager = context.applicationContext.assets,
                config = config
            )
            null
        } catch (e: Throwable) {
            "مقدرتش أحمّل نموذج البصمة: ${e.message}"
        }
    }

    /** بصمة مقطع صوت (16kHz أحادي، قيم من -1 لـ 1). بترجّع null لو فشل. */
    @Synchronized
    fun embed(samples: FloatArray): FloatArray? {
        val ex = extractor ?: return null
        val stream = ex.createStream()
        return try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            stream.inputFinished()
            if (ex.isReady(stream)) l2(ex.compute(stream)) else null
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

    private fun l2(v: FloatArray): FloatArray {
        var s = 0.0
        for (x in v) s += x * x
        val n = sqrt(s).toFloat()
        if (n == 0f) return v
        return FloatArray(v.size) { v[it] / n }
    }

    /** التشابه بين بصمتين (من -1 لـ 1). كل ما قرب من 1 كل ما الصوت أشبه. */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    /** متوسط عدة بصمات = بصمتك النهائية. */
    fun average(list: List<FloatArray>): FloatArray {
        val n = list[0].size
        val sum = FloatArray(n)
        for (e in list) for (i in 0 until n) sum[i] += e[i]
        return l2(sum)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun saveProfile(context: Context, print: FloatArray) {
        prefs(context).edit().putString(KEY_PRINT, print.joinToString(",")).apply()
    }

    fun loadProfile(context: Context): FloatArray? {
        val s = prefs(context).getString(KEY_PRINT, null) ?: return null
        return try {
            val parts = s.split(",")
            FloatArray(parts.size) { parts[it].toFloat() }
        } catch (e: Exception) {
            null
        }
    }

    fun clearProfile(context: Context) {
        prefs(context).edit().remove(KEY_PRINT).apply()
    }

    fun threshold(context: Context): Float =
        prefs(context).getFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD)

    fun setThreshold(context: Context, value: Float) {
        prefs(context).edit().putFloat(KEY_THRESHOLD, value).apply()
    }

    /** درجة تشابه الصوت ببصمتك، أو null لو مفيش بصمة محفوظة. */
    fun score(context: Context, emb: FloatArray): Float? {
        val p = loadProfile(context) ?: return null
        if (p.size != emb.size) return null // بصمة قديمة من نموذج تاني
        return cosine(p, emb)
    }
}
