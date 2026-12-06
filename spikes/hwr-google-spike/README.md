# hwr-google-spike

验证 **Google 拼音 4.5.2 的手写库**（`libhmm_gesture_hwr_zh.so`）能否脱离原 App 被调用，
以及它对 Feelime 导出的真实笔迹样本识别得怎么样。独立 Gradle 工程，不影响主 App。

> 这是实验，不是产品代码。Google 的 `.so` 是闭源二进制：**只放本机，不要提交进仓库，
> 不要放进公开 Release。** 验证有价值再单独评估授权与分发方式。

## 它做了什么

Java 里按原 APK 的 dex 反编译结果重建了 JNI 契约（类名、字段名、native 方法签名必须与
原版一致，native 代码按名字解析）：

- `com.google.android.libraries.handwriting.classifiers.WordRecognizerJNI`
- `…classifiers.HandwritingRecognizerJNI`（含 `JNIResult`：`results` `scores`
  `segmentationPoints` `segmentationStrings`）
- `com.google.android.apps.inputmethod.libs.hmmgesture.JniUtil`

识别调用有两种方式，会同时试并对比：

- **A**：`startRecognition` → 每笔 `addStroke` → `decode` → `finalizeRecognition`。
  接近原版流程，但原版把词格交给拼音引擎解码，这里只读 `decode` 的直接结果。
- **B**：`recognizeJNI(handle, 笔画, 宽, 高, "", "", false, 结果)`。原版 dex 里没有调用点，
  参数含义是猜的。

点格式为 `[x, y, 相对首点毫秒, 压力]`。样本里只有 x、y，时间（同笔 10ms，笔间 120ms）
和压力（1.0）是合成的，见 `MainActivity` 顶部常量。

## 用法

1. 取库（APK 在 `huaxianyan/ComebackGooglePinyinInput` 的 `original/` 目录）：
   ```bash
   ./fetch-libs.sh /path/to/google-pinyin-input-4.5.2.193126728-arm64-v8a.apk
   ```
2. 构建并安装（用仓库根的 wrapper）：
   ```bash
   cd spikes/hwr-google-spike && ../../gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. 在 Feelime 设置里打开「记录手写样本」，写一批字，再「导出样本」。
4. 打开 App：先点 **1 自检**，看日志里 `handle=` 是否非 0；再点 **2 选样本文件并识别**。
5. `adb logcat -s HwrSpike` 或直接看屏幕；崩溃后重开 App 会先显示上次日志。

## 怎么读结果

每行 `[i] 字  feelime#排名  A#排名 候选…  B#排名 候选…`，`#-1` 表示正确字没出现。
末尾有 top1/top5 汇总。注意 Feelime 的排名只在你点选候选时记录，天然偏乐观。

## 已知未知数

- 初始化第二个参数 `libhwr_zh_model.so`：该 APK 里没有这个文件，原版加载失败会被捕获，
  不清楚 native 是否真的需要它。
- 方式 B 的 `int/int/String/String/boolean` 参数含义未确认。
- `decode` 直接给出的候选，可能不等于原版经词格 + 语言模型解码后的结果。
