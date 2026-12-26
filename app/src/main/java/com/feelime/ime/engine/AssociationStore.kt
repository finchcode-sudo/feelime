package com.feelime.ime.engine

import android.content.Context
import java.io.File

/**
 * 中文联想表（docs/design/association.md）：commit 的词 → 高频后继词。
 * 表随引擎数据部署（MANIFEST 哈希校验），首次查询同步解析一次常驻内存；
 * 查询取上屏文本的最长可用后缀（4→1 字），不需要分词器。
 * 表缺失/解析失败一律返回空——联想是增强，绝不阻塞输入主链路。
 *
 * 存的是裸 TSV（不是 .gz）：aapt2 打包会解压 .gz 资产并去掉后缀，
 * 运行时按 .gz 找不到文件会让整个部署链路静默失败（2026-09-13 实录）。
 * APK 本身会对条目做 DEFLATE，体积不吃亏。
 */
object AssociationStore {
    private const val TABLE_PATH = "assoc/zh_bigram.tsv"
    /** 词库前缀补全表（scripts/build-association-prefix.py）：上屏「操」→ 作/控/场/纵。 */
    private const val PREFIX_PATH = "assoc/zh_prefix.tsv"
    /** 合并结果里前缀补全最多占几条，其余留给 bigram 的「下一词」。 */
    private const val PREFIX_SLOTS = 5
    /** 用户学过的最多占几条（排最前）。 */
    private const val USER_SLOTS = 3
    /** 查询取的最长后缀字数；光标前文本刷新联想时按同值取样。 */
    const val MAX_SUFFIX = 4
    /** 诗词上一句的最长字数（poem-next.tsv）。 */
    const val MAX_LINE = 16
    @Volatile private var poemTable: Map<String, String> = emptyMap()
    /** 所有诗句（排好序），给「一句只上了前半截」接后半截。 */
    @Volatile private var poemLines: Array<String> = emptyArray()
    /** poem-verse.tsv 原样字节（按行排好序，直接二分，不建对象）。 */
    @Volatile private var verseBytes = ByteArray(0)
    private const val MAX_HOPS = 8
    /** 加过的人名、词：打了前半截（濑亚），联想接后半截（美莉）。 */
    @Volatile private var names: List<String> = emptyList()

    @Volatile private var table: Map<String, List<String>>? = null
    @Volatile private var prefixTable: Map<String, List<String>>? = null
    private val prewarming = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 联想表文件（随引擎数据版本部署）；未部署返回 null。 */
    fun tableFile(context: Context): File? =
        EngineDataStore.readyFile(context, TABLE_PATH)

    /** 后台预热：服务起来/开关打开时就把表解析好，让首次 commit 的查询
     * 命中暖缓存，主线程不用付整表解析的代价（codex round-1 P2-4）。 */
    fun prewarm(context: Context) {
        if (table != null) return
        if (!prewarming.compareAndSet(false, true)) return
        Thread { loadIntoCache(context) }.apply { isDaemon = true }.start()
    }

    private fun loadIntoCache(context: Context) {
        synchronized(this) {
            if (table != null) return
            poemTable = runCatching {
                context.assets.open("poem-next.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
                }
            }.getOrDefault(emptyMap())
            names = listOf("builtin-words.tsv", "extra-first.tsv", "extra-last.tsv").flatMap { asset ->
                runCatching {
                    context.assets.open(asset).bufferedReader(Charsets.UTF_8).useLines { lines ->
                        lines.filter { '\t' in it && !it.startsWith("#") }
                            .map { it.substringBefore('\t') }
                            .filter { it.length >= 3 }
                            .toList()
                    }
                }.getOrDefault(emptyList())
            }.distinct()
            poemLines = (poemTable.keys + poemTable.values).toTypedArray().apply { sort() }
            val app = context.applicationContext
            Thread {
                verseBytes = runCatching {
                    app.assets.open("poem-verse.tsv").use { it.readBytes() }
                }.getOrDefault(ByteArray(0))
            }.start()
            table = runCatching { parse(tableFile(context)) }.getOrNull().orEmpty()
            prefixTable = runCatching { parse(EngineDataStore.readyFile(context, PREFIX_PATH)) }
                .getOrNull().orEmpty()
        }
    }

    /** [committed] 的最长后缀命中；返回后继词（可能为空）。
     *
     * 表没就绪时**同步**解析兜底（双检锁，一次性 ~0.5s）：prewarm 覆盖
     * 不到的场景（开启联想后立刻 commit）用它保证正确性——之前异步起
     * 线程后紧跟查询，首次 commit 读到的永远是空表（2026-09-13 实录）。
     * 解析失败缓存空表——联想是增强，不值得每次 commit 重读。 */
    fun next(context: Context, committed: String): List<String> {
        val map = table
        val prefixes = prefixTable
        if (map == null || prefixes == null) {
            synchronized(this) {
                if (table == null || prefixTable == null) loadIntoCache(context)
            }
        }
        val bigram = longestSuffixHit(table.orEmpty(), committed)
        val completions = longestSuffixHit(prefixTable.orEmpty(), committed)
        val learned = UserAssocStore.suggest(context, committed)
        val verse = nextLine(committed)
        val rest = nameRest(committed)
        if (completions.isEmpty() && learned.isEmpty() && verse == null && rest.isEmpty()) return bigram
        // 用户自己打过的在最前（次数多的靠前），再是词库前缀补全（操→作/控/场/纵），
        // 再接 bigram 的下一词，去重后截断。
        val merged = LinkedHashSet<String>()
        verse?.let { merged.add(it) }
        rest.forEach { merged.add(it) }
        learned.take(USER_SLOTS).forEach { merged.add(it) }
        val room = if (bigram.isEmpty()) MAX_HOPS else PREFIX_SLOTS
        completions.take(room).forEach { merged.add(it) }
        bigram.forEach { merged.add(it) }
        return merged.take(MAX_HOPS)
    }

    /** [committed] 的结尾是某个加过的词的前半截（至少两个字）时给出后半截。 */
    private fun nameRest(committed: String): List<String> {
        for (length in minOf(MAX_LINE, committed.length) downTo 2) {
            val head = committed.substring(committed.length - length)
            val hits = names.filter { it.length > length && it.startsWith(head) }
            if (hits.isNotEmpty()) return hits.take(USER_SLOTS).map { it.substring(length) }
        }
        return emptyList()
    }

    /** 光标前以某句诗词（或它的前半截）结尾时给出下一句（或后半截）。 */
    private fun nextLine(committed: String): String? {
        val text = committed.trimEnd { !it.isLetterOrDigit() }
        val longest = minOf(MAX_LINE, text.length)
        for (length in longest downTo 3) {
            val at = text.length - length
            // 三个字的句子（莫等闲）只认句首打的，免得撞上日常用语。
            if (length == 3 && at > 0 && text[at - 1].isLetterOrDigit()) continue
            val head = text.substring(at)
            poemTable[head]?.let { return it }
            val row = verseRow(head) ?: continue
            if (row.first == head && row.second.isNotEmpty()) return row.second
        }
        for (length in longest downTo 3) {
            val at = text.length - length
            // 三个字太容易撞上日常用语，只认句首打的。
            if (length == 3 && at > 0 && text[at - 1].isLetterOrDigit()) continue
            val head = text.substring(at)
            if (length >= 4) {
                var i = poemLines.binarySearch(head).let { if (it < 0) -it - 1 else it + 1 }
                while (i < poemLines.size && poemLines[i].startsWith(head)) {
                    if (poemLines[i].length > length) return poemLines[i].substring(length)
                    i++
                }
            }
            val line = verseRow(head)?.first ?: continue
            if (line.length > length && line.startsWith(head)) return line.substring(length)
        }
        return null
    }

    /** 点下一句时要补的标点：[before] 正好以整句结尾、且 [next] 是它的下一句才补；
     *  逗号、句号交替。后半截补全、已经打了标点的都返回空串。 */
    fun poemSeparator(before: String, next: String): String {
        for (length in minOf(MAX_LINE, before.length) downTo 3) {
            val at = before.length - length
            val head = before.substring(at)
            if (length == 3 && at > 0 && before[at - 1].isLetterOrDigit()) continue
            if (poemTable[head] != next && verseRow(head) != (head to next)) continue
            return if (at > 0 && before[at - 1] in "，,；") "。" else "，"
        }
        return ""
    }

    /** 第一条不小于 [head] 且以它开头的行：句子 to 下一句。 */
    private fun verseRow(head: String): Pair<String, String>? {
        if (head.any { !it.isLetterOrDigit() }) return null
        val data = verseBytes
        val key = head.toByteArray(Charsets.UTF_8)
        var low = 0
        var high = data.size
        while (low < high) {
            var start = (low + high) / 2
            while (start > low && data[start - 1] != NEWLINE) start--
            var i = 0
            while (i < key.size && data[start + i] == key[i]) i++
            if (i < key.size && (data[start + i].toInt() and 0xff) < (key[i].toInt() and 0xff)) {
                var end = start
                while (end < data.size && data[end] != NEWLINE) end++
                low = end + 1
            } else {
                high = start
            }
        }
        if (low >= data.size) return null
        var end = low
        while (end < data.size && data[end] != NEWLINE) end++
        val row = String(data, low, end - low, Charsets.UTF_8)
        if (!row.startsWith(head)) return null
        return row.substringBefore('\t') to row.substringAfter('\t', "")
    }

    private const val NEWLINE: Byte = 10

    private fun longestSuffixHit(map: Map<String, List<String>>, committed: String): List<String> {
        for (length in minOf(MAX_SUFFIX, committed.length) downTo 1) {
            val hops = map[committed.substring(committed.length - length)]
            if (!hops.isNullOrEmpty()) return hops
        }
        return emptyList()
    }

    private fun parse(file: File?): Map<String, List<String>> {
        if (file == null) return emptyMap()
        val map = HashMap<String, MutableList<String>>()
        file.forEachLine { line ->
            val parts = line.split('\t')
            if (parts.size < 2) return@forEachLine
            val hops = map[parts[0]]
            if (hops == null) {
                map[parts[0]] = mutableListOf(parts[1])
            } else if (hops.size < MAX_HOPS) {
                hops.add(parts[1])
            }
        }
        return map
    }
}
