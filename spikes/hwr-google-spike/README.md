# hwr-google-spike

验证 **Gboard 的手写引擎（Scribe）** 能否脱离原 App 被调用，以及它对 Feelime 导出的
真实笔迹样本识别得怎么样。独立 Gradle 工程，不影响主 App。

> 这是实验，不是产品代码。引擎库和模型都是 Google 的闭源文件：**只放本机，不要提交进仓库，
> 不要放进公开 Release 以外的地方分发。**

## 来源

- 引擎：Gboard 18.6.3 的 `libintegrated_shared_object.so`（34 MB，arm64）。
- 模型：Gboard 运行时下载的中文手写语言包（`superpacks/handwriting_recognition`），
  含 transformer 主模型、fst、recospec、分割器、置信度模型。
- 两者都在 `finchcode-sudo/feelime` 的 `models` release 里，`fetch-libs.sh` 会下载并校验大小。

## 它做了什么

Java 里按 Gboard dex 的反编译结果重建了 JNI 契约（类名、字段名、native 方法签名、
嵌套类构造函数必须与原版一致，native 代码按名字/签名解析）：

- `…handwriting.classifiers.ScribeRecognizerJNI`
  （`ScribeContext` / `ScribeRecognitionResult` / `ScribeRecognitionCandidate`）
- `…handwriting.base.RecognitionResult`

流程：`initNativeRecognizer(7 个文件路径)` → `callNativeRecognizer(句柄, 笔画, 上下文)`。
笔画点格式 `[x, y, 相对首点毫秒, 压力]`。样本里只有 x、y，时间（同笔 10ms，笔间 120ms）
和压力（1.0）是合成的，见 `MainActivity` 顶部常量。

## 已知未知数

- **手势模型缺失。** 初始化的前两个路径是「手势 recospec / 手势 lstm」，发布的模型包里没有。
  所以做了三个变体：A 留空、B 复用书写模型、C 用 recospec + pack_mapping。哪个能成需实测。
- **`JNI_OnLoad`。** 这是整个 Gboard 的原生库，加载时可能要求别的 Java 类存在；
  失败会在日志里看到 `loadLibrary` 的报错。
- 时间/压力是合成的，对精度的影响未知。

## 用法

1. 取库和模型：
   ```bash
   ./fetch-libs.sh
   ```
2. 构建并安装（用仓库根的 wrapper）：
   ```bash
   cd spikes/hwr-google-spike && ../../gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. 在 Feelime 设置里打开「记录手写样本」，写一批字，再「导出样本」。
4. 打开 App：先点 **1A**（失败再杀进程重开，换 1B、1C），日志里 `handle=` 非 0 即成功；
   再点 **2 选样本文件并识别**。
5. `adb logcat -s HwrSpike` 或直接看屏幕；崩溃后重开 App 会先显示上次日志。

## 怎么读结果

每行 `[i] 字  feelime#排名  scribe#排名 候选…`，`#-1` 表示正确字没出现。
末尾有 top1/top5 汇总。注意 Feelime 的排名只在你点选候选时记录，天然偏乐观。
