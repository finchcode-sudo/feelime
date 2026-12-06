package com.feelime.hwrspike;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.apps.inputmethod.libs.hmmgesture.JniUtil;
import com.google.android.libraries.handwriting.classifiers.HandwritingRecognizerJNI.JNIResult;
import com.google.android.libraries.handwriting.classifiers.WordRecognizerJNI;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 验证 Google 拼音的手写库能否脱离原 App 被调用，以及识别质量如何。
 *
 * 分两步，按钮 1 先自检（加载 .so、JniUtil.init、创建识别器），按钮 2 选 Feelime
 * 导出的「手写样本」文件，把笔迹回放给 Google 库，对比候选排名。
 *
 * native 崩溃会直接杀进程，所以每一步前先把日志同步写文件；重启 App 会先显示上次日志。
 */
public class MainActivity extends Activity {
    private static final String TAG = "HwrSpike";
    private static final int REQ_PICK = 1;
    /** 原版传给构造函数的设置名（来自 res 字符串 0x7f11012a）。 */
    private static final String SETTINGS = "zh20160527_wemoji_i18n_bundle";
    /** 原版传的是 "lib" + "hwr_zh_model" + ".so"；该 APK 里没有这个文件，先照原样传。 */
    private static final String MODEL_LIB = "libhwr_zh_model.so";
    /** 笔迹样本只有 x、y，时间与压力是合成的：同笔点间隔 10ms，笔间隔 120ms。 */
    private static final float POINT_DT_MS = 10f;
    private static final float STROKE_GAP_MS = 120f;
    private static final float PRESSURE = 1.0f;

    private TextView outView;
    private ScrollView scroll;
    private File logFile;
    private boolean logFresh = true;
    private WordRecognizerJNI rec;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        logFile = new File(getFilesDir(), "hwr-spike.log");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);

        Button b1 = new Button(this);
        b1.setText("1  自检：加载库并创建识别器");
        b1.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new Thread(new Runnable() {
                    @Override public void run() { selfCheck(); }
                }, "hwr-selfcheck").start();
            }
        });
        Button b2 = new Button(this);
        b2.setText("2  选样本文件并识别");
        b2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_PICK);
            }
        });
        outView = new TextView(this);
        outView.setTextIsSelectable(true);
        outView.setTextSize(12f);
        scroll = new ScrollView(this);
        scroll.addView(outView);

        root.addView(b1);
        root.addView(b2);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        // 上次若在 native 里崩了，这里能看到崩在哪一行之后。
        try {
            if (logFile.exists()) {
                byte[] prev = readAll(new java.io.FileInputStream(logFile));
                if (prev.length > 0) {
                    outView.append("---- 上次日志 ----\n" + new String(prev, StandardCharsets.UTF_8)
                            + "---- 本次开始 ----\n");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onActivityResult(int req, int res, final Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String text = new String(readAll(getContentResolver().openInputStream(uri)),
                            StandardCharsets.UTF_8);
                    runSamples(text);
                } catch (Throwable t) {
                    log("读取样本失败: " + t);
                }
            }
        }, "hwr-run").start();
    }

    // ---------------------------------------------------------------- 日志

    private synchronized void log(final String line) {
        Log.i(TAG, line);
        try {
            FileOutputStream fo = new FileOutputStream(logFile, !logFresh);
            logFresh = false;
            fo.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            fo.getFD().sync();
            fo.close();
        } catch (Throwable ignored) {
        }
        runOnUiThread(new Runnable() {
            @Override public void run() {
                outView.append(line + "\n");
                scroll.post(new Runnable() {
                    @Override public void run() { scroll.fullScroll(View.FOCUS_DOWN); }
                });
            }
        });
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    // ---------------------------------------------------------------- 自检

    private synchronized boolean selfCheck() {
        if (rec != null) {
            log("识别器已创建，跳过自检");
            return true;
        }
        log("ABI: " + Arrays.toString(Build.SUPPORTED_ABIS) + "  SDK " + Build.VERSION.SDK_INT);
        try {
            log("loadLibrary(hmm_gesture_hwr_zh) ...");
            System.loadLibrary("hmm_gesture_hwr_zh");
            log("  OK");
        } catch (Throwable t) {
            log("  失败: " + t);
            return false;
        }
        try {
            log("JniUtil.init() ...");
            log("  返回 " + JniUtil.init());
        } catch (Throwable t) {
            log("  失败: " + t);
            // 不中止：有些版本不需要这一步
        }
        try {
            log("new WordRecognizerJNI(\"" + SETTINGS + "\", \"" + MODEL_LIB + "\") ...");
            rec = new WordRecognizerJNI(SETTINGS, MODEL_LIB);
            log("  OK，handle=" + rec.a);
            if (rec.a == 0) {
                log("  handle 为 0，初始化大概率没成功");
            }
            return rec.a != 0;
        } catch (Throwable t) {
            log("  失败: " + t);
            rec = null;
            return false;
        }
    }

    // ---------------------------------------------------------------- 回放样本

    private void runSamples(String text) {
        if (!selfCheck()) {
            log("自检未通过，不继续");
            return;
        }
        JSONArray arr;
        try {
            String t = text.trim();
            if (t.startsWith("[")) {
                arr = new JSONArray(t);
            } else if (t.startsWith("{") && t.contains("\"samples\"") && !t.contains("\n{")) {
                arr = new JSONObject(t).getJSONArray("samples");
            } else {
                arr = new JSONArray();
                for (String line : t.split("\n")) {
                    if (!line.trim().isEmpty()) arr.put(new JSONObject(line));
                }
            }
        } catch (Throwable e) {
            log("样本解析失败: " + e);
            return;
        }
        log("样本 " + arr.length() + " 条");

        int n = 0, fTop1 = 0, aTop1 = 0, aTop5 = 0, bTop1 = 0, bTop5 = 0, aFail = 0, bFail = 0;
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject s = arr.getJSONObject(i);
                String truth = s.getString("truth");
                int fRank = s.optInt("rank", -1);
                JSONObject ink = s.getJSONObject("ink");
                int w = (int) Math.round(ink.getDouble("w"));
                int h = (int) Math.round(ink.getDouble("h"));
                float[][][] strokes = toStrokes(ink.getJSONArray("strokes"));
                n++;
                if (fRank == 0) fTop1++;

                String aDesc;
                int aRank = -1;
                try {
                    JNIResult r = new JNIResult();
                    long sess = rec.begin(w, h);
                    for (float[][] st : strokes) rec.stroke(sess, st);
                    rec.decodeNow(sess, r);
                    rec.finish(sess);
                    aRank = rankOf(r, truth);
                    aDesc = describe(r);
                } catch (Throwable t) {
                    aFail++;
                    aDesc = "ERR " + t;
                }

                String bDesc;
                int bRank = -1;
                try {
                    JNIResult r = new JNIResult();
                    rec.recognizeOnce(strokes, w, h, r);
                    bRank = rankOf(r, truth);
                    bDesc = describe(r);
                } catch (Throwable t) {
                    bFail++;
                    bDesc = "ERR " + t;
                }

                if (aRank == 0) aTop1++;
                if (aRank >= 0 && aRank < 5) aTop5++;
                if (bRank == 0) bTop1++;
                if (bRank >= 0 && bRank < 5) bTop5++;
                log("[" + i + "] " + truth + "  feelime#" + fRank
                        + "  A#" + aRank + " " + aDesc + "  B#" + bRank + " " + bDesc);
            } catch (Throwable e) {
                log("[" + i + "] 样本处理失败: " + e);
            }
        }
        log("==== 汇总 n=" + n + " ====");
        log("Feelime 当前   top1=" + pct(fTop1, n));
        log("方式A decode   top1=" + pct(aTop1, n) + " top5=" + pct(aTop5, n) + " 异常=" + aFail);
        log("方式B recognize top1=" + pct(bTop1, n) + " top5=" + pct(bTop5, n) + " 异常=" + bFail);
        log("注：Feelime 的排名只在你点选了候选时才记录，真正没出现的字不在样本里，所以它偏乐观；"
                + "A/B 的 #-1 表示正确字不在输出里。");
    }

    /** x、y 来自样本；时间与压力合成（样本里没有）。 */
    private static float[][][] toStrokes(JSONArray strokes) throws Exception {
        float[][][] out = new float[strokes.length()][][];
        float t = 0f;
        for (int k = 0; k < strokes.length(); k++) {
            JSONArray pts = strokes.getJSONArray(k);
            out[k] = new float[pts.length()][];
            for (int j = 0; j < pts.length(); j++) {
                JSONArray p = pts.getJSONArray(j);
                out[k][j] = new float[]{(float) p.getDouble(0), (float) p.getDouble(1), t, PRESSURE};
                t += POINT_DT_MS;
            }
            t += STROKE_GAP_MS;
        }
        return out;
    }

    private static int rankOf(JNIResult r, String truth) {
        if (r == null || r.results == null) return -1;
        for (int i = 0; i < r.results.length; i++) {
            if (truth.equals(r.results[i])) return i;
        }
        return -1;
    }

    private static String describe(JNIResult r) {
        if (r == null || r.results == null) return "(null)";
        StringBuilder sb = new StringBuilder();
        int n = Math.min(r.results.length, 6);
        for (int i = 0; i < n; i++) sb.append(r.results[i]);
        if (r.scores != null && r.scores.length > 0) sb.append(" s0=").append(r.scores[0]);
        return sb.toString();
    }

    private static String pct(int a, int n) {
        return a + "/" + n + (n > 0 ? " (" + Math.round(100.0 * a / n) + "%)" : "");
    }
}
