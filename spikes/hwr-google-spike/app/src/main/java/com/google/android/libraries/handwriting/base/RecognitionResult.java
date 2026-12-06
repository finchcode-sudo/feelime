package com.google.android.libraries.handwriting.base;

/**
 * 与 Gboard 18.6.3 里同名类的构造函数保持一致（native 会按签名反射构造）：
 * ()、([B)、([String;[F;[[String;[[[[I)。原版还实现 Parcelable/Iterable，
 * spike 不需要，只保留结果数组。
 */
public class RecognitionResult {
    public String[] results = new String[0];
    public float[] scores = new float[0];
    public String[][] segmentationStrings;
    public int[][][][] segmentationPoints;

    public RecognitionResult() {}

    public RecognitionResult(byte[] serialized) {}

    public RecognitionResult(String[] results, float[] scores,
                             String[][] segmentationStrings, int[][][][] segmentationPoints) {
        if (results != null) this.results = results;
        if (scores != null) this.scores = scores;
        this.segmentationStrings = segmentationStrings;
        this.segmentationPoints = segmentationPoints;
    }
}
