package com.google.android.libraries.handwriting.classifiers;

import android.content.res.AssetFileDescriptor;
import java.io.FileInputStream;

/**
 * native 方法签名逐个对照原 APK 的 dex（参数顺序与类型一致）。
 * JNI 符号名 = Java_com_google_android_libraries_handwriting_classifiers_WordRecognizerJNI_<方法名>，
 * 所以包名、类名、方法名必须与原版完全相同。
 */
public class WordRecognizerJNI extends HandwritingRecognizerJNI {
    /** 原版字段 b：包装层记录首个点的时间戳基准，native 也可能按名字访问，保留。 */
    private long b;

    /** 原版构造：(设置名, 模型库名)，内部以指针参数 0 调 initJNICompiledInputToolsNativePointer。 */
    public WordRecognizerJNI(String settings, String recoName) {
        super();
        this.a = initJNICompiledInputToolsNativePointer(settings, recoName, 0L);
    }

    // ---- 以下为原版 native 方法 ----
    private native void addStroke(long handle, long session, float[][] points);

    private native void decode(long handle, long session, JNIResult out);

    private native void finalizeRecognition(long handle, long session);

    private native long getLattice(long handle, long session);

    private native long getLatticeInterface(long handle, long session);

    private native void setCustomCharacterRestriction(long handle, String a, String b);

    private native long startRecognition(long handle, int width, int height, String s, boolean flag);

    @Override
    public native void deinitJNI(long handle);

    protected native long initJNICompiledInputToolsNativePointer(String settings, String recoName, long pointer);

    protected native long initJNIFromAssetFileDescriptor(
            AssetFileDescriptor f1, long o1, long l1,
            AssetFileDescriptor f2, long o2, long l2,
            AssetFileDescriptor f3, long o3, long l3,
            String s, int i);

    protected native long initJNIFromFileInputStream(
            FileInputStream f1, long o1, long l1,
            FileInputStream f2, long o2, long l2,
            FileInputStream f3, long o3, long l3,
            String s, int i);

    @Override
    protected native void recognizeJNI(
            long handle, float[][][] strokes, int width, int height,
            String s1, String s2, boolean flag, JNIResult out);

    // ---- spike 自用的包装层（对应原版里混淆名为 a 的方法）----

    /** 开始一次识别，返回 session 指针。对应原版 a(int,int,String)。 */
    public long begin(int width, int height) {
        b = -1;
        return startRecognition(a, width, height, "", false);
    }

    /** 每笔一次。点格式 [x, y, 相对首点的毫秒, 压力]，对应原版 a(long, Stroke)。 */
    public void stroke(long session, float[][] points) {
        addStroke(a, session, points);
    }

    public void decodeNow(long session, JNIResult out) {
        decode(a, session, out);
    }

    public void finish(long session) {
        finalizeRecognition(a, session);
    }

    public void recognizeOnce(float[][][] strokes, int width, int height, JNIResult out) {
        recognizeJNI(a, strokes, width, height, "", "", false, out);
    }

    public void release() {
        if (a != 0) {
            deinitJNI(a);
            a = 0;
        }
    }
}
