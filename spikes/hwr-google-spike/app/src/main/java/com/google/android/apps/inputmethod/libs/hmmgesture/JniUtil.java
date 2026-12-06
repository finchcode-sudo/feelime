package com.google.android.apps.inputmethod.libs.hmmgesture;

/**
 * 原版 JniUtil：先 loadLibrary，再调一次 static native initJNI()（大概率用来缓存
 * 反射/类引用）。原版只在静态初始化里调一次。这里单独暴露 init()，便于记录返回值。
 */
public final class JniUtil {
    private JniUtil() {}

    private static native int initJNI();

    private static native void deinitJNI();

    public static int init() {
        return initJNI();
    }
}
