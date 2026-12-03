package com.feelime.ime

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 笔画序列手写模型（ochwpro）的纯函数层，无 Android 依赖，JVM 单测直接覆盖。
 *
 * 移植自 CyIME（GPL-3.0，https://github.com/Cyletix/CyIME，
 * handwriting/HandwritingInference.kt 与 jni/handwriting_jni.cc）；模型 ochwpro
 * 来自 ModelScope bikeand/ochwpro（MIT），见 third_party/NOTICE.md。
 *
 * 与图像路径（Melnyk-Net）不同：这里不渲染位图，直接把笔画点序列喂给模型，
 * 连笔、草书、字表外的字（>3755）都比图像路径友好。
 *
 * 模型契约：输入 0 = float [1,200,5]（x、y 归一到 0..1，dx、dy，抬笔标志），
 * 输入 1 = bool [1,200] 有效点掩码，输出 = logits [1,N]，softmax 后按字表下标取字。
 */
object HandwritingSeq {
    const val FIXED_LEN = 200
    const val FEAT_DIM = 5
    private const val MAX_POINTS_PER_STROKE = 8

    /** 连笔时一笔最多取这么多点。 */
    private const val MAX_POINTS_CURSIVE = 40
    /** 拐点数（Douglas-Peucker，容差为字大小的 [CORNER_TOLERANCE]）超过这个数的笔算连笔。 */
    private const val CURSIVE_CORNERS = 5
    /** 连笔每多这么多个拐点多给 8 个点。 */
    private const val CORNERS_PER_8_POINTS = 4
    private const val CORNER_TOLERANCE = 0.05f

    /** 序列数据：[data] 为 FIXED_LEN×FEAT_DIM 的行主序数组，[length] 为有效点数。 */
    class SequenceData(val data: FloatArray, val length: Int)

    /** 每笔均匀取 8 点。 */
    fun simplify(strokes: List<List<HandwritingInk.InkPoint>>): List<List<HandwritingInk.InkPoint>> = strokes.map { sample(it, MAX_POINTS_PER_STROKE) }

    /**
     * 普通的笔均匀取 8 点；几笔连成一笔、拐点多的笔多取点（每 4 个拐点 8 点，最多 40 点），
     * 不然拐角全被丢掉，连笔字认不出。总点数超过模型输入长度时退回每笔 8 点。
     */
    fun simplifyCursive(strokes: List<List<HandwritingInk.InkPoint>>): List<List<HandwritingInk.InkPoint>> {
        val all = strokes.flatten()
        if (all.isEmpty()) return simplify(strokes)
        val size = max(
            max(all.maxOf { it.x } - all.minOf { it.x }, all.maxOf { it.y } - all.minOf { it.y }),
            1f,
        )
        val out = strokes.map { stroke ->
            val corners = if (stroke.size > 2) cornerCount(stroke, CORNER_TOLERANCE * size) else stroke.size
            if (corners <= CURSIVE_CORNERS) {
                sample(stroke, MAX_POINTS_PER_STROKE)
            } else {
                val k = min(
                    MAX_POINTS_CURSIVE,
                    8 * ((corners - 1 + CORNERS_PER_8_POINTS - 1) / CORNERS_PER_8_POINTS),
                )
                sample(stroke, k)
            }
        }
        return if (out.sumOf { it.size } > FIXED_LEN) simplify(strokes) else out
    }

    /** 按下标均匀取 [k] 个点。 */
    private fun sample(stroke: List<HandwritingInk.InkPoint>, k: Int): List<HandwritingInk.InkPoint> {
        if (stroke.size <= k) return stroke
        val step = (stroke.size - 1).toFloat() / (k - 1)
        return (0 until k).map { i -> stroke[(i * step).roundToInt().coerceIn(0, stroke.size - 1)] }
    }

    /** Douglas-Peucker 保留的点数（含两端），偏离连线超过 [eps] 的点才算拐点。 */
    fun cornerCount(stroke: List<HandwritingInk.InkPoint>, eps: Float): Int {
        if (stroke.size < 2) return stroke.size
        val keep = BooleanArray(stroke.size)
        keep[0] = true
        keep[stroke.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to stroke.size - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b - a < 2) continue
            val vx = stroke[b].x - stroke[a].x
            val vy = stroke[b].y - stroke[a].y
            val len = hypot(vx, vy).takeIf { it > 0f } ?: 1f
            var best = -1f
            var at = -1
            for (i in a + 1 until b) {
                val d = abs(vx * (stroke[i].y - stroke[a].y) - vy * (stroke[i].x - stroke[a].x)) / len
                if (d > best) {
                    best = d
                    at = i
                }
            }
            if (best > eps) {
                keep[at] = true
                stack.addLast(a to at)
                stack.addLast(at to b)
            }
        }
        return keep.count { it }
    }

    /** 笔画 → 模型输入序列：归一化坐标 + 差分 + 抬笔标志，超过 [FIXED_LEN] 的点截断。 */
    fun toSequence(strokes: List<List<HandwritingInk.InkPoint>>): SequenceData {
        val points = ArrayList<HandwritingInk.InkPoint>()
        val penDown = ArrayList<Int>()
        for (stroke in strokes) {
            for (point in stroke) {
                points.add(point)
                penDown.add(1)
            }
            if (penDown.isNotEmpty()) penDown[penDown.size - 1] = 0
        }
        val total = points.size
        val padded = FloatArray(FIXED_LEN * FEAT_DIM)
        if (total == 0) return SequenceData(padded, 0)
        val minX = points.minOf { it.x }
        val minY = points.minOf { it.y }
        val rangeX = max(points.maxOf { it.x } - minX, 1f)
        val rangeY = max(points.maxOf { it.y } - minY, 1f)
        val used = min(total, FIXED_LEN)
        for (i in 0 until used) {
            val base = i * FEAT_DIM
            padded[base] = (points[i].x - minX) / rangeX
            padded[base + 1] = (points[i].y - minY) / rangeY
            padded[base + 2] = if (i == 0) 0f else (points[i].x - points[i - 1].x) / rangeX
            padded[base + 3] = if (i == 0) 0f else (points[i].y - points[i - 1].y) / rangeY
            padded[base + 4] = penDown[i].toFloat()
        }
        return SequenceData(padded, used)
    }

    /** 有效点掩码：前 [length] 个为 1（bool 张量按字节存）。 */
    fun mask(length: Int): ByteArray = ByteArray(FIXED_LEN) { if (it < length) 1 else 0 }

    /** logits → 概率（数值稳定的 softmax）。 */
    fun softmax(logits: FloatArray): FloatArray {
        require(logits.isNotEmpty() && logits.all { it.isFinite() }) { "non-finite model output" }
        val peak = logits.max()
        val exps = FloatArray(logits.size) { exp(logits[it] - peak) }
        val sum = exps.sum()
        return FloatArray(exps.size) { exps[it] / sum }
    }

    /** 字表下标 → 汉字。只收 CJK 统一表意文字、兼容表意文字与〇；字表外/空串返回 false。 */
    fun isHan(text: String): Boolean {
        if (text.isEmpty() || text.codePointCount(0, text.length) != 1) return false
        val cp = text.codePointAt(0)
        return cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0xF900..0xFAFF || cp == 0x3007
    }

    /** 概率降序取前 [limit] 个汉字候选（非汉字——字母、数字、符号、假名——整体跳过）。 */
    fun rankHan(probs: FloatArray, vocabulary: List<String>, limit: Int): List<InkCandidate> {
        val order = (0 until min(probs.size, vocabulary.size)).sortedByDescending { probs[it] }
        val out = ArrayList<InkCandidate>(limit)
        val seen = HashSet<String>()
        for (index in order) {
            val text = vocabulary[index]
            if (!isHan(text) || !seen.add(text)) continue
            out.add(InkCandidate(text, probs[index]))
            if (out.size >= limit) break
        }
        return out
    }

    /** 解析 char_index.json：支持 chars 数组、char_index 对象、labels 数组与顶层「字→下标」对象。 */
    fun parseCharIndex(text: String): List<String> {
        val json = org.json.JSONObject(text.trimStart('﻿'))
        fun fromObject(obj: org.json.JSONObject): List<String> {
            val indexed = HashMap<Int, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                indexed[obj.getInt(key)] = key
            }
            val size = (indexed.keys.maxOrNull() ?: -1) + 1
            return List(size) { indexed[it].orEmpty() }
        }
        fun fromArray(arr: org.json.JSONArray): List<String> = List(arr.length()) { arr.optString(it, "") }
        return when {
            json.has("chars") -> fromArray(json.getJSONArray("chars"))
            json.has("char_index") -> fromObject(json.getJSONObject("char_index"))
            json.has("labels") -> fromArray(json.getJSONArray("labels"))
            else -> fromObject(json)
        }
    }
}
