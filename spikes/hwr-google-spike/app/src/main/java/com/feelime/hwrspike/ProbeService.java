package com.feelime.hwrspike;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

import com.google.android.libraries.handwriting.classifiers.ScribeRecognizerJNI;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 运行在独立进程 :probe 里，只做一件事：用给定的 7 个路径调一次 initNativeRecognizer。
 * 引擎在 native 里崩了只会带走这个进程，主界面进程不受影响；主界面靠 start/done 文件判断结果。
 */
public class ProbeService extends Service {
    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        final String[] a = intent.getStringArrayExtra("args");
        final int n = intent.getIntExtra("n", 0);
        new Thread(new Runnable() {
            @Override public void run() {
                File d = new File(getFilesDir(), "probe");
                d.mkdirs();
                put(new File(d, "start-" + n), "1");
                String res;
                try {
                    System.loadLibrary("integrated_shared_object");
                    long h = new ScribeRecognizerJNI().initNativeRecognizer(
                            a[0], a[1], a[2], a[3], a[4], a[5], a[6]);
                    res = "OK handle=" + h;
                } catch (Throwable t) {
                    res = "EXC " + t;
                }
                put(new File(d, "done-" + n), res);
                stopSelf();
            }
        }, "probe").start();
        return START_NOT_STICKY;
    }

    private static void put(File f, String s) {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(s.getBytes("UTF-8"));
            o.getFD().sync();
        } catch (Throwable ignored) {
        }
    }
}
