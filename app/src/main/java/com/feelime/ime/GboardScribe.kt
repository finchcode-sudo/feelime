package com.feelime.ime

import android.content.Context
import android.util.Log
import com.google.android.libraries.handwriting.classifiers.ScribeRecognizerJNI
import java.io.File

/**
 * Gboard Scribe 手写引擎（libintegrated_shared_object.so）封装。
 *
 * 二进制与模型只由 CI 从自有 release 拉进 APK（不入库）；缺任何一个、
 * 加载或初始化失败都返回 null，调用方退回原有 Melnyk 路径。
 * 所有调用在 ink worker 单线程上，无需加锁。
 *
 * init 参数顺序是真机探测所得（gestureRecospec, gestureLstm,
 * writingRecospec, writingLstm, writingFst, writingSegmentor, confidence），
 * 见 spikes/hwr-google-spike。
 */
internal class GboardScribe(private val context: Context) {
    private var jni: ScribeRecognizerJNI? = null
    private var handle = 0L
    private var attempted = false

    /** 返回 Scribe 的全部候选（按引擎顺序、去重、最多 [MAX_CANDIDATES] 个）；引擎不可用/无结果返回 null。 */
    fun recognize(strokes: List<List<HandwritingInk.InkPoint>>): List<String>? {
        if (!ensure()) return null
        val engine = jni ?: return null
        val density = context.resources.displayMetrics.density
        val input = toScribeStrokes(strokes, density)
        if (input.isEmpty()) return null
        val ctx = ScribeRecognizerJNI.ScribeContext().apply { scaledHandwritingSlop = (2 * density).toInt().coerceAtLeast(2) }
        val result = engine.callNativeRecognizer(handle, input, ctx) ?: return null
        val out = LinkedHashSet<String>()
        for (candidate in result.candidates) {
            for (text in candidate.text?.results.orEmpty()) {
                if (!text.isNullOrEmpty()) out.add(text)
                if (out.size >= MAX_CANDIDATES) break
            }
            if (out.size >= MAX_CANDIDATES) break
        }
        Log.d(TAG, "scribe candidates=${out.joinToString("")}")
        return out.toList().ifEmpty { null }
    }

    fun release() {
        val engine = jni ?: return
        val h = handle
        jni = null
        handle = 0L
        if (h != 0L) runCatching { engine.deinitNativeRecognizer(h) }
    }

    private fun ensure(): Boolean {
        if (jni != null) return true
        if (attempted) return false
        attempted = true
        return try {
            val dir = stageModels() ?: return false
            System.loadLibrary("integrated_shared_object")
            val engine = ScribeRecognizerJNI()
            fun path(name: String) = File(dir, name).absolutePath
            val h = engine.initNativeRecognizer(
                path(GESTURE_RECOSPEC), path(GESTURE_LSTM), path(WRITING_RECOSPEC),
                path(WRITING_LSTM), path(WRITING_FST), path(WRITING_SEG), path(CONFIDENCE),
            )
            if (h == 0L) return false
            engine.a.set(h)
            jni = engine
            handle = h
            true
        } catch (t: Throwable) {
            Log.w(TAG, "gboard scribe unavailable", t)
            false
        }
    }

    /** 引擎只认真实文件路径：首次使用时把 assets 拷到 filesDir（按大小校验，缺/不符才重拷）。 */
    private fun stageModels(): File? {
        val dir = File(context.filesDir, "gboard-hwr").apply { mkdirs() }
        for (name in FILES) {
            val target = File(dir, name)
            val expected = runCatching {
                context.assets.openFd("$ASSET_DIR/$name").use { it.length }
            }.getOrNull() ?: return null
            if (target.isFile && target.length() == expected) continue
            val tmp = File(dir, "$name.tmp")
            context.assets.open("$ASSET_DIR/$name").use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            if (tmp.length() != expected || !tmp.renameTo(target)) return null
        }
        return dir
    }

    companion object {
        private const val TAG = "GboardScribe"
        private const val ASSET_DIR = "gboard-hwr"
        private const val GESTURE_RECOSPEC = "gesture-recospec.gbhwr"
        private const val GESTURE_LSTM = "gesture.gbhwr"
        private const val WRITING_RECOSPEC = "writing-recospec.gbhwr"
        private const val WRITING_LSTM = "writing.gbhwr"
        private const val WRITING_FST = "writing-fst.gbhwr"
        private const val WRITING_SEG = "writing-seg.gbhwr"
        private const val CONFIDENCE = "confidence.gbhwr"
        private val FILES = listOf(
            GESTURE_RECOSPEC, GESTURE_LSTM, WRITING_RECOSPEC, WRITING_LSTM,
            WRITING_FST, WRITING_SEG, CONFIDENCE,
        )
        private const val MAX_CANDIDATES = 12
        private const val POINT_DT_MS = 10f
        private const val STROKE_GAP_MS = 120f
        private const val PRESSURE = 1.0f

        /** Feelime 只有 [x,y]（CSS px，按 scale=密度放大成 Gboard 用的物理像素）：补合成时间（点间 10ms、笔间 120ms）与恒定压力，得到 [笔][点][x,y,t,p]。 */
        fun toScribeStrokes(
            strokes: List<List<HandwritingInk.InkPoint>>,
            scale: Float = 1f,
        ): Array<Array<FloatArray>> {
            var t = 0f
            return Array(strokes.size) { s ->
                val stroke = strokes[s]
                val out = Array(stroke.size) { i ->
                    val p = stroke[i]
                    floatArrayOf(p.x * scale, p.y * scale, t + i * POINT_DT_MS, PRESSURE)
                }
                t += stroke.size * POINT_DT_MS + STROKE_GAP_MS
                out
            }
        }

        /** Scribe 全部候选置顶（保序），其后接原候选，去重。 */
        fun merge(scribe: List<String>?, original: List<InkCandidate>): List<InkCandidate> {
            if (scribe.isNullOrEmpty()) return original
            val top = scribe.distinct()
            val seen = top.toSet()
            return top.mapIndexed { i, t -> InkCandidate(t, 1f - i * 0.01f) } +
                original.filter { it.text !in seen }
        }
    }
}
