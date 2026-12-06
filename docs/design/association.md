# 中文联想（bigram 统计表）

选词上屏后，候选条给出「下一个词」的联想候选（issue #2，2026-09 立项）。

## 1. 数据

- `engine-data/assoc/zh_bigram.tsv`：裸 TSV，`prev<TAB>next<TAB>count`。
  不用 .gz 交付——aapt2 打包会解压 .gz 资产并去掉后缀，运行时按原路径
  找不到文件会让整条部署链路静默失败；APK 对条目本身做 DEFLATE，体积不吃亏。
- 语料：LCCC 对话语料（预分词，标点独立成 token，标点断链）。
- 生成：`scripts/build-association-data.py`（确定性剪枝/排序，重跑字节稳定）。
  参数：每前词 top-8、单对 ≥3 次、前词总计 ≥12 次、纯中文 1-4 字词。
- 部署：进 `engine-data/MANIFEST.json`（bytes+sha256），随 EngineDataStore
  的版本目录哈希校验部署，与其他引擎资产同一通道。

## 2. 查询（AssociationStore）

- 加载：hello/开关变化时后台预热（裸 TSV 解析为 `HashMap<prev,
  List<next>>`，文件内序即质量序，直接截断 TOP_K）；预热未完成时
  `next()` 同步解析兜底（双检锁，首次约 0.5s）——联想表查询不阻塞
  输入主链路，宁可首查慢一次也不返回假空。
- 命中：取上屏文本的**最长可用后缀**（4→1 字）查表。上屏可能是整句，
  不需要分词器。

## 2a. 词库前缀补全（2026-12-06，用户：「操」后面应像谷歌拼音那样出 作/控/场/纵）

bigram 只回答「下一个词」，语料是对话，查「操」这类词首字一条都没有。谷歌拼音的联想
本质是**词库前缀补全**：词库里以已上屏文本开头的词，只显示剩余部分，按词频排。

- 数据：`engine-data/assoc/zh_prefix.tsv`，`前缀<TAB>剩余<TAB>词频`。由
  `scripts/build-association-prefix.py` 从 rime-essay 的 `essay.txt`（词频，LGPL-3.0）
  生成，繁→简用 OpenCC TSPhrases/TSCharacters；词频≥150、前缀 1-3 字、剩余 1-4 字、
  每前缀 top-8。词库更新只需换 essay.txt 重跑，不手工补词。
- 查询：`AssociationStore.next` 两张表各取最长后缀命中；合并时前缀补全在前（至多 5 条），
  再接 bigram 的下一词，去重后截断 8 条。前缀表没命中时结果与原来完全一致。

## 2b. 用户联想学习（2026-12-06，用户：打了那么多「操你妈」，操后面还是 作/控/纵）

静态表不会随用户变。`UserAssocStore` 记用户自己的上屏：相邻两次中文上屏
（操＋你妈 → 操→你妈）和一次上屏的词拆开（操你妈 → 操→你妈、操你→妈）。前缀 1-2 字、
后文 1-4 字、纯汉字；存 `files/user-assoc.tsv`（`前缀<TAB>后文<TAB>次数`），每 8 次
和收键盘时落盘，只在本机。敏感框（密码）和自家输入框的上屏不学；联想被清（换框、
非中文上屏、光标离开）即断链，不会把隔了很久的两次上屏拼成一对。

合并顺序：用户学过的（至多 3 条，次数降序）→ 词库前缀补全 → bigram 下一词。

## 3. 触发与展示

- 挂点在 service 的 engine listener：`event.state.commit` 非空且模式为
  全拼/双拼/T9/笔画且开关开启时，commit 事件尾部经独立的
  `Feelime.onAssoc` 通道推送词列表。其他事件不推，键盘保留现有联想
  直到组合开始。
- **跟随编辑框真实内容（2026-11-02，用户反馈「联想不变」）**：只靠中文
  commit 事件推联想的话，英文/直出/符号上屏、退格、粘贴、点选移动光标都不
  触发推送，联想词会一直停在上一次中文上屏的后继上。两处兜底：① 非中文
  模式的 commit 事件直接推空清联想；② `onUpdateSelection`（非组合区、
  选区变化）合并 60ms 后按 `getTextBeforeCursor(4)` 重算——以汉字词结尾给
  后继，否则清空；选区非空清空；敏感框/终端型框/面板输入不读编辑框；宿主
  返回 null 时保持现状。键盘侧 `onAssoc` 在组合期间丢弃迟到的联想词。
- 键盘：组合（composing）非空时联想让位给引擎候选；组合为空时展示联想词，
  样式与引擎候选完全同款（用户定稿 2026-09-20：不做灰字/圆点等降调标识，
  class `candidate assoc` 仅作测试定位用）。
- 清空时机：组合开始、编辑器切换（onStartInput 推空列表）、**键盘收起**
  （onFinishInputView 推空，onStartInputView 再兜一次——同编辑器收起再弹出
  不走 onStartInput，不清的话联想词与工具栏让位态原样残留，device 复现
  2026-09-20）、模式切换、关闭开关。
- 点击联想词：`Native.commitAssoc(word, token)` → coordinator.pasteExternal
  写入编辑器 → 立即以该词为前词计算下一轮联想并推送（连续联想）。

## 3a. 英文补全与学习（2026-11-02，用户：「Gboard 都知道我的喜好」）

英文 Direct 模式逐键上屏、没有组合，原来候选条空着。复用联想候选条通道：

- **候选**：`refreshAssociationFromEditor` 在当前模式为 DIRECT 时，取光标前
  48 字（`EnglishSuggestStore.WINDOW`），`trailingPrefix` 提取正在输入的单词
  前缀（≥2 字母；邮箱/网址/数字/文件名里的不算，汉字、空白、引号、括号、
  连字符之后算），`suggest` 排序：已学词（次数降序）→ 内置技术词
  （`DEFAULT_ENGLISH_WORDS`）→ `english-words.txt` 高频词，至多 6 条，大小写
  跟随前缀（首字母大写→首字母大写，全大写→全大写）。经 `onAssoc` 推送，
  payload 带 `kind:"english"` 和当时的 `prefix`。
- **点选**：键盘调 `Native.commitEnglishSuggestion(word, prefix, token)`；原生
  先核对光标前文本的前缀仍是 `prefix`（候选条可能是上一键的残影，对不上就
  忽略），再 `coordinator.replaceBeforeCursor` 删前缀、上屏「词 + 空格」。
- **学习**：打字（选区向前正好走一个字符）使光标前文本以空格/标点收尾时，
  记下刚收尾的单词（`finishedWord`）；点补全候选也记一次。词存
  `files/english-learned.tsv`（key、次数、词形），上限 3000，超出删次数最低
  的 10%；不进备份、不外传。词形：带内部大写（iPhone/GitHub）或短全大写
  （APK）原样记，其余小写，句首大写不污染。
- **不做**：密码框/终端框、URL/邮箱/过滤类输入框、声明
  `TYPE_TEXT_FLAG_NO_SUGGESTIONS` 的输入框——既不补全也不学习。
- **键盘侧**：英文候选与中文联想共用 `assocWords`，× 清除、工具栏让位同口径；
  「退格清联想」开关（#46）**不拦**英文候选——它跟着光标前的字走，退格要
  照常删字。
- **开关**：沿用「中文联想」开关（`association_on`，默认关），没有单独入口；
  关掉即不补全、不学习。

### 3b. 邮箱记忆（2026-11-26 用户：「记住我打过的邮箱」）

在英文补全的同一条候选条通道上，补全用户以前打过的完整邮箱（对标 Gboard）。
只做英文直输模式；中文拼音等模式不学不补。

- **存储**：`EmailSuggestStore`，`files/email-learned.tsv`（邮箱小写、次数、
  最近使用毫秒），上限 200，超出删「次数最低、最久未用」的 10%；不进备份、
  不外传。
- **学习**（都要求逐键敲出来：选区向前正好一个字符；粘贴不学）：
  1. 完整邮箱后紧跟空格/常见标点（句点不算，免得把 `a@b.com.cn` 敲到一半的
     `a@b.com` 记下来）；
  2. 点了 @ 域名候选，光标前恰好是个完整邮箱；
  3. 离开邮箱类输入框（`onFinishInputView`）时，整个框的内容恰好是一个邮箱
     ——覆盖没有收尾字符的「敲完直接点下一步」。
- **补全**：光标前末尾一串（字母数字和 `._%+-@`，≥2 字符）是某个已存邮箱的真
  前缀（不分大小写）就出，次数多、最近用的在前，至多 3 条。邮箱排在英文词
  前面；英文词只在两边前缀相同时并进来，否则只给邮箱。payload 仍是
  `kind:"english"`，`prefix` 是邮箱那串，点选通道不变。
- **显示**：候选里含 `@` 的邮箱仿 Gboard 两行——上面 `@` 之前的前缀，下面
  小字 `@域名`（`keyboard.js` `fillAssocLabel` + `.candidate.email`，两行总高
  塞进 40px 候选条，字号缩放封顶 1.2 倍）；按钮文字合起来仍是整条邮箱，
  点选提交整条。英文词仍是单行。
- **点选**：仍走 `commitEnglishSuggestion(word, prefix, token)`；原生发现
  `word` 含 `@` 就走邮箱分支：核对光标前那串仍等于 `prefix` 且 `word` 以它
  开头，再整串替换；邮箱输入框里不补空格，其余输入框补一个空格；点选也学一次。
- **闸门**：文本输入框、没有 `TYPE_TEXT_FLAG_NO_SUGGESTIONS`、邮箱记忆开关
  开着；密码/终端/面板输入不读不学。邮箱/网址类输入框**允许**邮箱记忆（它
  们是英文词补全的禁区，却是邮箱的主场）。宿主带
  `IME_FLAG_NO_PERSONALIZED_LEARNING`（浏览器无痕等）时只补全、不学习。
- **开关**：设置页「输入」卡「邮箱记忆」（`email_memory_on`，默认开）
  → `setEmailMemory(on, token)`；「清除已记住的邮箱」两击确认 →
  `clearEmailMemory(token)`。注意候选条通道仍受「中文联想」开关
  （`association_on`）总闸控制，与英文补全一致。

## 4. 开关

- `feelime_keyboard` 偏好 `association_on`，**默认关**（不惊扰现有用户，
  设备套件行为保持确定性）。
- 设置页「输入」卡「中文联想」开关 → `setAssociation(on, token)` →
  ACTION_KEYBOARD_PREFS_CHANGED 广播 → IME 重推 hello（带 associationOn）。
