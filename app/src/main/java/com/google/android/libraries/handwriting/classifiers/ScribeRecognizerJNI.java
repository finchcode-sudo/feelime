package com.google.android.libraries.handwriting.classifiers;

import android.graphics.RectF;

import com.google.android.libraries.handwriting.base.RecognitionResult;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 与 Gboard 18.6.3（libintegrated_shared_object.so）里 ScribeRecognizerJNI 的 JNI 契约
 * 保持一致，来自对其 dex 的反编译：类名、字段名、native 方法签名、嵌套类的构造函数
 * 都不能改，native 代码按名字/签名解析。Feelime 手写接入沿用（见 GboardScribe.kt）。
 */
public class ScribeRecognizerJNI {
    /** native 识别器句柄，原版字段名 a。 */
    public final AtomicLong a = new AtomicLong();

    /** 输入上下文：native 按字段名读取。 */
    public static class ScribeContext {
        public int currentLine;
        public final RectF editTextBounds = new RectF();
        public final ArrayList<RectF> lineBounds = new ArrayList<>();
        public String preContext = "";
        public int scaledHandwritingSlop;

        public ScribeContext() {}

        public RectF[] getLineBoundsArray() {
            return lineBounds.toArray(new RectF[0]);
        }
    }

    /** native 会反射构造并调用 addCandidate。 */
    public static class ScribeRecognitionResult {
        public final ArrayList<ScribeRecognitionCandidate> candidates = new ArrayList<>();

        public ScribeRecognitionResult() {}

        public void addCandidate(ScribeRecognitionCandidate c) {
            candidates.add(c);
        }
    }

    /** native 按这四个构造函数之一创建候选。 */
    public static class ScribeRecognitionCandidate {
        public int gesture;
        public RecognitionResult text;

        public ScribeRecognitionCandidate() {}

        public ScribeRecognitionCandidate(int gesture) {
            this.gesture = gesture;
        }

        public ScribeRecognitionCandidate(int gesture, String[] results, float[] scores) {
            this.gesture = gesture;
            this.text = new RecognitionResult(results, scores, null, null);
        }

        public ScribeRecognitionCandidate(int gesture, String[] results, float[] scores,
                                          String[][] segStrings, int[][][][] segPoints) {
            this.gesture = gesture;
            this.text = new RecognitionResult(results, scores, segStrings, segPoints);
        }
    }

    public ScribeRecognizerJNI() {}

    /** 点格式 [x, y, 相对首点毫秒, 压力]；strokes[笔][点][4]。 */
    public native ScribeRecognitionResult callNativeRecognizer(
            long handle, float[][][] strokes, ScribeContext context);

    public native void deinitNativeRecognizer(long handle);

    /**
     * 7 个都是文件路径，顺序（来自 Gboard 日志与调用点）：
     * 手势 recospec、手势 lstm、书写 recospec、书写 lstm(transformer 主模型)、
     * 书写 fst、书写分割器、置信度模型。
     */
    public native long initNativeRecognizer(
            String gestureRecospec, String gestureLstm,
            String writingRecospec, String writingLstm,
            String writingFst, String writingSegmentor, String confidenceModel);
}
