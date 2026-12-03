package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 笔画序列模型的纯函数：序列编码、掩码、softmax、汉字过滤、字表解析。 */
class HandwritingSeqTest {
    private fun pt(x: Float, y: Float) = HandwritingInk.InkPoint(x, y)

    @Test
    fun sequenceNormalizesAndMarksPenUp() {
        val seq = HandwritingSeq.toSequence(listOf(listOf(pt(10f, 20f), pt(30f, 20f)), listOf(pt(10f, 60f))))
        assertEquals(3, seq.length)
        assertEquals(HandwritingSeq.FIXED_LEN * HandwritingSeq.FEAT_DIM, seq.data.size)
        // 第 1 点：左上角，笔落；第 2 点：x=1、dx=1，笔抬（一笔结束）
        assertEquals(0f, seq.data[0], 1e-6f)
        assertEquals(0f, seq.data[1], 1e-6f)
        assertEquals(1f, seq.data[4], 1e-6f)
        assertEquals(1f, seq.data[5], 1e-6f)
        assertEquals(1f, seq.data[7], 1e-6f)
        assertEquals(0f, seq.data[9], 1e-6f)
        // 第 3 点：y 归一到 1，整字最后一笔抬笔
        assertEquals(1f, seq.data[11], 1e-6f)
        assertEquals(0f, seq.data[14], 1e-6f)
    }

    @Test
    fun emptyStrokesGiveEmptySequence() {
        assertEquals(0, HandwritingSeq.toSequence(emptyList()).length)
    }

    @Test
    fun overlongInputIsTruncatedToFixedLength() {
        val stroke = (0 until 500).map { pt(it.toFloat(), (it % 7).toFloat()) }
        assertEquals(HandwritingSeq.FIXED_LEN, HandwritingSeq.toSequence(listOf(stroke)).length)
    }

    @Test
    fun maskMarksValidPoints() {
        val mask = HandwritingSeq.mask(3)
        assertEquals(HandwritingSeq.FIXED_LEN, mask.size)
        assertEquals(listOf<Byte>(1, 1, 1, 0), mask.take(4))
    }

    @Test
    fun simplifyKeepsEightPointsPerPlainStroke() {
        val line = (0 until 50).map { pt(it.toFloat(), 0f) }
        assertEquals(8, HandwritingSeq.simplify(listOf(line))[0].size)
        // 直线没有拐点，连笔采样也只取 8 点
        assertEquals(8, HandwritingSeq.simplifyCursive(listOf(line))[0].size)
    }

    @Test
    fun cursiveStrokeKeepsMorePoints() {
        val zigzag = (0 until 60).map { pt(it.toFloat(), if (it % 2 == 0) 0f else 20f) }
        assertTrue(HandwritingSeq.simplifyCursive(listOf(zigzag))[0].size > 8)
    }

    @Test
    fun softmaxSumsToOneAndKeepsOrder() {
        val probs = HandwritingSeq.softmax(floatArrayOf(1f, 3f, 2f))
        assertEquals(1f, probs.sum(), 1e-5f)
        assertTrue(probs[1] > probs[2] && probs[2] > probs[0])
    }

    @Test(expected = IllegalArgumentException::class)
    fun softmaxRejectsNonFinite() {
        HandwritingSeq.softmax(floatArrayOf(1f, Float.NaN))
    }

    @Test
    fun rankHanSkipsNonHanAndDuplicates() {
        val vocab = listOf("a", "你", "7", "你", "好", "")
        val ranked = HandwritingSeq.rankHan(floatArrayOf(0.4f, 0.3f, 0.2f, 0.05f, 0.04f, 0.01f), vocab, 5)
        assertEquals(listOf("你", "好"), ranked.map { it.text })
    }

    @Test
    fun isHanAcceptsIdeographsOnly() {
        assertTrue(HandwritingSeq.isHan("绝"))
        assertTrue(HandwritingSeq.isHan("〇"))
        assertFalse(HandwritingSeq.isHan("a"))
        assertFalse(HandwritingSeq.isHan("あ"))
        assertFalse(HandwritingSeq.isHan("你好"))
    }

    @Test
    fun parseCharIndexHandlesAllFormats() {
        assertEquals(listOf("一", "二"), HandwritingSeq.parseCharIndex("""{"chars":["一","二"]}"""))
        assertEquals(listOf("一", "", "三"), HandwritingSeq.parseCharIndex("""{"char_index":{"一":0,"三":2}}"""))
        assertEquals(listOf("甲", "乙"), HandwritingSeq.parseCharIndex("""{"labels":["甲","乙"]}"""))
        assertEquals(listOf("丙", "丁"), HandwritingSeq.parseCharIndex("﻿" + """{"丙":0,"丁":1}"""))
    }
}
