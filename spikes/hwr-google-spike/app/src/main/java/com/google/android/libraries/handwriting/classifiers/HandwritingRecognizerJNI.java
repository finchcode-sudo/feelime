package com.google.android.libraries.handwriting.classifiers;

/**
 * 与 Google 拼音 4.5.2 里同名类的 JNI 契约保持一致（反编译自原 APK）：
 * 包名/类名/字段名/字段类型都不能改，native 代码按名字解析。
 * 只用于本 spike，不属于 Feelime 产品代码。
 */
public abstract class HandwritingRecognizerJNI {
    /** native 识别器句柄。原版字段名就叫 a。 */
    public long a;

    /** decode / recognizeJNI 的输出载体，四个字段由 native 按名字写入。 */
    public static class JNIResult {
        public String[] results;
        public float[] scores;
        public int[][][][] segmentationPoints;
        public String[][] segmentationStrings;

        public JNIResult() {}

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder("JNIResult{");
            int n = results == null ? 0 : results.length;
            for (int i = 0; i < n && i < 8; i++) {
                sb.append(results[i]);
                if (scores != null && i < scores.length) sb.append('(').append(scores[i]).append(')');
                sb.append(' ');
            }
            return sb.append('}').toString();
        }
    }

    public abstract void deinitJNI(long handle);

    protected abstract void recognizeJNI(
            long handle, float[][][] strokes, int width, int height,
            String s1, String s2, boolean flag, JNIResult out);
}
