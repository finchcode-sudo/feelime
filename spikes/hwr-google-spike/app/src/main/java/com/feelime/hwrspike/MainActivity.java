package com.feelime.hwrspike;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Intent;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.libraries.handwriting.classifiers.ScribeRecognizerJNI;
import com.google.android.libraries.handwriting.classifiers.ScribeRecognizerJNI.ScribeContext;
import com.google.android.libraries.handwriting.classifiers.ScribeRecognizerJNI.ScribeRecognitionCandidate;
import com.google.android.libraries.handwriting.classifiers.ScribeRecognizerJNI.ScribeRecognitionResult;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.List;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 验证 Gboard 的手写引擎（Scribe）能否脱离原 App 被调用，以及识别质量如何。
 *
 * 1) 自检（三个变体按钮）：复制模型 → 加载 libintegrated_shared_object.so →
 *    initNativeRecognizer。变体只差「手势」两个路径怎么填，因为发布包里没有手势模型：
 *      A 留空  B 复用书写模型  C 用 recospec + pack_mapping
 * 2) 选 Feelime 导出的手写样本，把笔迹回放给引擎，对比候选排名。
 *
 * native 崩溃会直接杀进程，所以每一步前先把日志同步写文件；重启 App 会先显示上次日志。
 */
public class MainActivity extends Activity {
    private static final String TAG = "HwrSpike";
    private static final int REQ_PICK = 1;
    private static final String LIB = "integrated_shared_object";
    /** 样本只有 x、y，时间与压力是合成的：同笔点间隔 10ms，笔间 120ms。 */
    private static final float POINT_DT_MS = 10f;
    private static final float STROKE_GAP_MS = 120f;
    private static final float PRESSURE = 1.0f;

    private TextView outView;
    private ScrollView scroll;
    private File logFile;
    private boolean logFresh = true;
    private ScribeRecognizerJNI jni;
    private long handle;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        logFile = new File(getFilesDir(), "hwr-spike.log");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(24, 24, 24, 24);
        // Android 15 强制边到边：内容会被画到状态栏/导航栏下面，按系统栏 insets 垫开。
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                v.setPadding(24 + in.getSystemWindowInsetLeft(),
                        24 + in.getSystemWindowInsetTop(),
                        24 + in.getSystemWindowInsetRight(),
                        24 + in.getSystemWindowInsetBottom());
                return in;
            }
        });

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final String[] names = {"A 留空", "B 复用", "C 映射", "D 真手势"};
        for (int i = 0; i < 4; i++) {
            final int v = i;
            Button b = new Button(this);
            b.setText("1" + names[i]);
            b.setTextSize(11f);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View x) {
                    new Thread(new Runnable() {
                        @Override public void run() { selfCheck(v); }
                    }, "hwr-selfcheck").start();
                }
            });
            row.addView(b, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        Button b3 = new Button(this);
        b3.setText("3  再试两种手势recospec（约20秒，保持亮屏）");
        b3.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) {
                new Thread(new Runnable() {
                    @Override public void run() { probeAll(); }
                }, "hwr-probe").start();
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

        root.addView(row);
        root.addView(b3);
        root.addView(b2);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        // 上次若在 native 里崩了，这里能看到崩在哪一行之后。
        try {
            if (logFile.exists()) {
                byte[] prev = readAll(new FileInputStream(logFile));
                if (prev.length > 0) {
                    outView.append("---- 上次日志 ----\n" + new String(prev, StandardCharsets.UTF_8)
                            + "---- 本次开始 ----\n");
                }
            }
        } catch (Throwable ignored) {
        }
        dumpCrashInfo();
    }

    /** 上次进程怎么死的（退出原因）+ 本应用相关的 logcat 尾部，用来定位 native 崩溃。 */
    private void dumpCrashInfo() {
        final StringBuilder sb = new StringBuilder("---- 上次退出原因 ----\n");
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            List<ApplicationExitInfo> l = am.getHistoricalProcessExitReasons(getPackageName(), 0, 3);
            for (ApplicationExitInfo e : l) {
                sb.append("reason=").append(e.getReason()).append(" status=").append(e.getStatus())
                        .append(" desc=").append(e.getDescription()).append('\n');
            }
        } catch (Throwable t) {
            sb.append("exitinfo失败: ").append(t).append('\n');
        }
        try {
            Process pr = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-v", "brief", "-t", "3000"});
            BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            java.util.ArrayList<String> keep = new java.util.ArrayList<>();
            String ln;
            while ((ln = br.readLine()) != null) {
                String lo = ln.toLowerCase();
                if (ln.startsWith("F/") || ln.startsWith("E/") || lo.contains("libc") || lo.contains("debug")
                        || lo.contains("hwrspike") || lo.contains("tflite") || lo.contains("scribe")
                        || lo.contains("check") || lo.contains("abort") || lo.contains("signal")
                        || lo.contains("handwriting") || lo.contains("fst") || lo.contains("backtrace")
                        || lo.contains("#0") || lo.contains("#1")) {
                    keep.add(ln);
                    if (keep.size() > 80) keep.remove(0);
                }
            }
            sb.append("---- logcat 尾部 ----\n");
            for (String k : keep) sb.append(k).append('\n');
        } catch (Throwable t) {
            sb.append("logcat失败: ").append(t).append('\n');
        }
        outView.append(sb.toString());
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
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }

    // ---------------------------------------------------------------- 模型文件

    /** 把 assets/hwr 整个目录树复制到 filesDir/hwr（native 要真实文件路径）。 */
    private File stageModels() throws Exception {
        File dst = new File(getFilesDir(), "hwr");
        AssetManager am = getAssets();
        copyTree(am, "hwr", dst);
        return dst;
    }

    private void copyTree(AssetManager am, String asset, File dst) throws Exception {
        String[] kids = am.list(asset);
        if (kids != null && kids.length > 0) {
            dst.mkdirs();
            for (String k : kids) copyTree(am, asset + "/" + k, new File(dst, k));
            return;
        }
        // 叶子文件：大小一致就跳过
        long want = -1;
        try {
            android.content.res.AssetFileDescriptor fd = am.openFd(asset);
            want = fd.getLength();
            fd.close();
        } catch (Throwable ignored) {
            // 压缩资产无法 openFd，照常复制
        }
        if (want >= 0 && dst.isFile() && dst.length() == want) return;
        InputStream in = am.open(asset);
        OutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
    }

    private static File find(File dir, String contains, String suffix, String notContains) {
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        for (File f : kids) {
            if (f.isDirectory()) {
                File r = find(f, contains, suffix, notContains);
                if (r != null) return r;
            } else {
                String n = f.getName();
                if (n.contains(contains) && (suffix == null || n.endsWith(suffix))
                        && (notContains == null || !n.contains(notContains))) return f;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 自检

    private synchronized boolean selfCheck(int variant) {
        if (handle != 0) {
            log("识别器已创建（handle=" + handle + "），跳过自检；要换变体请先重启 App");
            return true;
        }
        log("ABI: " + Arrays.toString(Build.SUPPORTED_ABIS) + "  SDK " + Build.VERSION.SDK_INT
                + "  变体 " + "ABCD".charAt(variant));
        File dir;
        try {
            log("复制模型到 filesDir/hwr ...");
            dir = stageModels();
            log("  OK");
        } catch (Throwable t) {
            log("  失败: " + t + "（assets/hwr 是否已放入模型？见 README）");
            return false;
        }
        File fst = find(dir, "compact.fst", ".local", null);
        File reco = find(dir, ".recospec", ".local", null);
        File conf = find(dir, ".conf.tflite", null, null);
        File seg = find(dir, ".seg.tflite", null, null);
        File main = find(dir, "transformer.chinese", ".tflite.local", ".conf.");
        if (main != null && main.getName().contains(".seg.")) main = null;
        if (main == null) main = findMain(dir);
        File map = find(dir, "pack_mapping", null, null);
        log("fst=" + p(fst) + "\nrecospec=" + p(reco) + "\nlstm(main)=" + p(main)
                + "\nseg=" + p(seg) + "\nconf=" + p(conf) + "\nmapping=" + p(map));
        if (fst == null || reco == null || main == null) {
            log("缺少必需模型文件，停止");
            return false;
        }

        try {
            log("System.loadLibrary(" + LIB + ") ...");
            System.loadLibrary(LIB);
            log("  OK");
        } catch (Throwable t) {
            log("  失败: " + t);
            return false;
        }

        String gReco, gLstm;
        if (variant == 0) {
            gReco = "";
            gLstm = "";
        } else if (variant == 1) {
            gReco = reco.getAbsolutePath();
            gLstm = main.getAbsolutePath();
        } else if (variant == 2) {
            gReco = reco.getAbsolutePath();
            gLstm = map == null ? "" : map.getAbsolutePath();
        } else {
            // D：用 Gboard 下载的真·手势包（scribe_chinese_...）
            File gr = findScribe(dir, "recospec");
            File gl = findScribe(dir, "tflite");
            log("gesture recospec=" + p(gr) + "\ngesture lstm=" + p(gl));
            if (gr == null || gl == null) {
                log("没找到 scribe 手势包（assets/hwr 里需要 scribe_chinese_* 文件夹），停止");
                return false;
            }
            gReco = gr.getAbsolutePath();
            gLstm = gl.getAbsolutePath();
        }
        try {
            log("initNativeRecognizer(\n  gestureRecospec=" + gReco + "\n  gestureLstm=" + gLstm
                    + "\n  writingRecospec=" + reco.getName() + "\n  writingLstm=" + main.getName()
                    + "\n  writingFst=" + fst.getName() + ") ...");
            jni = new ScribeRecognizerJNI();
            // 参数顺序取自 Gboard 日志串：gesture recospec, gesture lstm, writing recospec,
            // confidence model, writing segmentor, writing lstm, writing fst
            handle = jni.initNativeRecognizer(gReco, gLstm, reco.getAbsolutePath(),
                    conf == null ? "" : conf.getAbsolutePath(),
                    seg == null ? "" : seg.getAbsolutePath(),
                    main.getAbsolutePath(), fst.getAbsolutePath());
            jni.a.set(handle);
            log("  返回 handle=" + handle);
            if (handle == 0) log("  handle 为 0，初始化没成功，换一个变体重启 App 再试");
            return handle != 0;
        } catch (Throwable t) {
            log("  失败: " + t);
            handle = 0;
            return false;
        }
    }

    // ---------------------------------------------------------------- 自动试参数顺序

    private static void perms(java.util.ArrayList<String> rest, String pre, java.util.List<String> out) {
        if (rest.isEmpty()) { out.add(pre); return; }
        for (int i = 0; i < rest.size(); i++) {
            java.util.ArrayList<String> r = new java.util.ArrayList<>(rest);
            String c = r.remove(i);
            perms(r, pre + c, out);
        }
    }

    private boolean probeAlive() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            for (ActivityManager.RunningAppProcessInfo i : am.getRunningAppProcesses()) {
                if (i.processName.endsWith(":probe")) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 子进程崩溃原因：logcat 里最近的 Abort message / 空指针信息。 */
    private String lastAbort() {
        try {
            Process pr = Runtime.getRuntime().exec(new String[]{"logcat", "-d", "-v", "brief", "-t", "400"});
            BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            String ln, hit = "(无)";
            while ((ln = br.readLine()) != null) {
                if (ln.contains("Abort message") || ln.contains("Cause:") || ln.contains("Check failed")) {
                    hit = ln.length() > 260 ? ln.substring(0, 260) : ln;
                }
            }
            return hit;
        } catch (Throwable t) {
            return "logcat失败 " + t;
        }
    }

    private String probeOne(int n, String[] args) {
        File d = new File(getFilesDir(), "probe");
        d.mkdirs();
        File st = new File(d, "start-" + n), dn = new File(d, "done-" + n);
        st.delete();
        dn.delete();
        try {
            startService(new Intent(this, ProbeService.class).putExtra("args", args).putExtra("n", n));
        } catch (Throwable t) {
            return "启动失败 " + t;
        }
        long t0 = System.currentTimeMillis();
        boolean started = false;
        while (System.currentTimeMillis() - t0 < 60000) {
            try { Thread.sleep(200); } catch (InterruptedException e) { return "中断"; }
            if (dn.exists()) {
                try { return new String(readAll(new FileInputStream(dn)), StandardCharsets.UTF_8); }
                catch (Throwable t) { return "读结果失败"; }
            }
            if (st.exists()) started = true;
            if (started && !probeAlive()) return "CRASH";
            if (!started && System.currentTimeMillis() - t0 > 15000) return "NOSTART";
        }
        return "TIMEOUT";
    }

    private void probeAll() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        });
        try {
            log("== 自动试参数顺序 ==");
            File dir = stageModels();
            File fst = find(dir, "compact.fst", ".local", null);
            File reco = find(dir, ".recospec", ".local", null);
            File conf = find(dir, ".conf.tflite", null, null);
            File seg = find(dir, ".seg.tflite", null, null);
            File main = find(dir, "transformer.chinese", ".tflite.local", ".conf.");
            if (main != null && main.getName().contains(".seg.")) main = null;
            if (main == null) main = findMain(dir);
            if (fst == null || reco == null || main == null || seg == null || conf == null) {
                log("缺模型文件，停止");
                return;
            }
            // R=recospec M=主tflite F=fst S=seg C=conf
            java.util.HashMap<Character, String> m = new java.util.HashMap<>();
            m.put('R', reco.getAbsolutePath());
            m.put('M', main.getAbsolutePath());
            m.put('F', fst.getAbsolutePath());
            m.put('S', seg.getAbsolutePath());
            m.put('C', conf.getAbsolutePath());
            // 参数顺序（取自 Gboard 日志串）：gesture recospec, gesture lstm, writing recospec,
            // confidence, segmentor, writing lstm, writing fst。后 5 位固定为 RCSMF，
            // 只变前两位（手势 recospec / 手势 lstm），'-' 表示空串。
            // 上一轮结论：手势 recospec 用写字的 recospec 会报 BUNDLED_LM_FST not found（它内嵌了 LM FST，
            // 手势识别器没有这个 FST）。这里把内嵌 FST 那一段删掉，做成 G，顶替手势 recospec。
            // 上一轮：手势 lstm 用主 tflite（M）时模型本身加载通过，卡在语言模型：
            //   原 recospec      -> BUNDLED_LM_FST not found（没人注册这个 FST）
            //   整段删掉 LM      -> Unable to parse language model
            // 所以这轮试：G=只删 LM 的名字（保留内嵌的 120KB 数据当内联 FST），
            //            H=只删 #6 里除参数外的 LM 以外字段不动、改删整个 #6，
            //            I=只把 LM 名字改成空串。
            byte[] rb = readAll(new FileInputStream(reco));
            writeFile(new File(dir, "gesture-g.recospec"),
                    ProtoStrip.drop(rb, new long[]{158518157L, 4, 6, 3, 1}));
            writeFile(new File(dir, "gesture-h.recospec"),
                    ProtoStrip.drop(rb, new long[]{158518157L, 4, 6}));
            m.put('G', new File(dir, "gesture-g.recospec").getAbsolutePath());
            m.put('H', new File(dir, "gesture-h.recospec").getAbsolutePath());
            java.util.ArrayList<String> codes = new java.util.ArrayList<>();
            codes.add("GMRCSMF");
            codes.add("HMRCSMF");
            int n = 0;
            for (String code : codes) {
                n++;
                String[] a = new String[7];
                for (int i = 0; i < 7; i++) {
                    char c = code.charAt(i);
                    a[i] = c == '-' ? "" : m.get(c);
                }
                String r = probeOne(n, a);
                log("#" + n + " " + code + " -> " + r);
                if (r.equals("CRASH")) log("   " + lastAbort());
                if (r.startsWith("OK") && !r.contains("handle=0")) {
                    log("**找到可用顺序：" + code + "（7个参数依次对应字母）**");
                    return;
                }
            }
            log("全部试完，没有一个成功");
        } catch (Throwable t) {
            log("probe 出错: " + t);
        } finally {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            });
        }
    }

    /** 找 scribe 手势包里的文件：路径含 scribe，文件名含 key（recospec / tflite）。 */
    private static File findScribe(File dir, String key) {
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        for (File f : kids) {
            if (f.isDirectory()) {
                File r = findScribe(f, key);
                if (r != null) return r;
            } else if (f.getAbsolutePath().toLowerCase().contains("scribe")
                    && f.getName().toLowerCase().contains(key)) {
                return f;
            }
        }
        return null;
    }

    private static void writeFile(File f, byte[] d) throws Exception {
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(d);
        }
    }

    private static File findMain(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        for (File f : kids) {
            if (f.isDirectory()) {
                File r = findMain(f);
                if (r != null) return r;
            } else {
                String n = f.getName();
                if (n.startsWith("transformer.chinese") && n.endsWith(".tflite.local")
                        && !n.contains(".conf.") && !n.contains(".seg.")) return f;
            }
        }
        return null;
    }

    private static String p(File f) {
        return f == null ? "(无)" : f.getName() + " " + f.length();
    }

    // ---------------------------------------------------------------- 回放样本

    private void runSamples(String text) {
        if (handle == 0) {
            log("还没自检成功，先点上面 1A/1B/1C 之一");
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

        int n = 0, fTop1 = 0, sTop1 = 0, sTop5 = 0, fail = 0;
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject s = arr.getJSONObject(i);
                String truth = s.getString("truth");
                int fRank = s.optInt("rank", -1);
                JSONObject ink = s.getJSONObject("ink");
                float[][][] strokes = toStrokes(ink.getJSONArray("strokes"));
                n++;
                if (fRank == 0) fTop1++;

                int rank = -1;
                String desc;
                try {
                    ScribeContext ctx = new ScribeContext();
                    ctx.scaledHandwritingSlop = 8;
                    ScribeRecognitionResult r = jni.callNativeRecognizer(handle, strokes, ctx);
                    String[] top = firstTexts(r);
                    rank = indexOf(top, truth);
                    desc = describe(r);
                } catch (Throwable t) {
                    fail++;
                    desc = "ERR " + t;
                }
                if (rank == 0) sTop1++;
                if (rank >= 0 && rank < 5) sTop5++;
                log("[" + i + "] " + truth + "  feelime#" + fRank + "  scribe#" + rank + " " + desc);
            } catch (Throwable e) {
                log("[" + i + "] 样本处理失败: " + e);
            }
        }
        log("==== 汇总 n=" + n + " ====");
        log("Feelime 当前  top1=" + pct(fTop1, n));
        log("Gboard Scribe top1=" + pct(sTop1, n) + " top5=" + pct(sTop5, n) + " 异常=" + fail);
        log("注：Feelime 的排名只在你点选了候选时才记录，真正没出现的字不在样本里，所以它偏乐观；"
                + "scribe 的 #-1 表示正确字不在输出里。");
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

    /** 第一个带文字的候选的 results。 */
    private static String[] firstTexts(ScribeRecognitionResult r) {
        if (r == null) return new String[0];
        for (ScribeRecognitionCandidate c : r.candidates) {
            if (c != null && c.text != null && c.text.results != null && c.text.results.length > 0) {
                return c.text.results;
            }
        }
        return new String[0];
    }

    private static int indexOf(String[] a, String truth) {
        for (int i = 0; i < a.length; i++) if (truth.equals(a[i])) return i;
        return -1;
    }

    private static String describe(ScribeRecognitionResult r) {
        if (r == null) return "(null)";
        StringBuilder sb = new StringBuilder();
        int ci = 0;
        for (ScribeRecognitionCandidate c : r.candidates) {
            sb.append("[g").append(c == null ? -1 : c.gesture).append(':');
            if (c != null && c.text != null && c.text.results != null) {
                for (int i = 0; i < Math.min(6, c.text.results.length); i++) {
                    sb.append(c.text.results[i]);
                }
                if (c.text.scores != null && c.text.scores.length > 0) {
                    sb.append(" s0=").append(c.text.scores[0]);
                }
            }
            sb.append(']');
            if (++ci >= 3) break;
        }
        return sb.length() == 0 ? "(无候选)" : sb.toString();
    }

    private static String pct(int a, int n) {
        return a + "/" + n + (n > 0 ? " (" + Math.round(100.0 * a / n) + "%)" : "");
    }
}
