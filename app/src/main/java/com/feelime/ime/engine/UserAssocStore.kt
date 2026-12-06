package com.feelime.ime.engine

import android.content.Context
import java.io.File

/**
 * 用户联想学习（docs/design/association.md §2b）：用户自己上屏过的「前文→后文」，
 * 次数越多越靠前，排在静态词表（bigram / 词库前缀）之前。
 *
 * 学两种信号：① 相邻两次中文上屏（操 + 你妈 → 操→你妈）；② 一次上屏的词本身
 * 拆开（操你妈 → 操→你妈、操你→妈）。前缀 1-2 字、后文 1-4 字，纯汉字。
 * 只存本机 `files/user-assoc.tsv`（`前缀<TAB>后文<TAB>次数`），不上传；敏感框/自家
 * 输入框的上屏不学（调用方把关）。
 */
object UserAssocStore {
    private const val FILE_NAME = "user-assoc.tsv"
    private const val MAX_PREFIX = 2
    private const val MAX_REST = 4
    private const val MAX_RESTS_PER_PREFIX = 12
    private const val MAX_PREFIXES = 6000
    private const val SAVE_EVERY = 8

    private val lock = Any()
    private var map: HashMap<String, LinkedHashMap<String, Int>>? = null
    private var dirty = 0

    private fun isCjk(text: String) =
        text.isNotEmpty() && text.all { it in '一'..'鿿' }

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    private fun loaded(context: Context): HashMap<String, LinkedHashMap<String, Int>> {
        map?.let { return it }
        val loaded = HashMap<String, LinkedHashMap<String, Int>>()
        runCatching {
            val f = file(context)
            if (f.exists()) f.forEachLine { line ->
                val p = line.split('\t')
                val n = p.getOrNull(2)?.toIntOrNull() ?: return@forEachLine
                if (p.size >= 3 && isCjk(p[0]) && isCjk(p[1])) {
                    loaded.getOrPut(p[0]) { LinkedHashMap() }[p[1]] = n
                }
            }
        }
        map = loaded
        return loaded
    }

    private fun add(table: HashMap<String, LinkedHashMap<String, Int>>, prefix: String, rest: String) {
        if (prefix.length !in 1..MAX_PREFIX || rest.length !in 1..MAX_REST) return
        if (!isCjk(prefix) || !isCjk(rest)) return
        if (!table.containsKey(prefix) && table.size >= MAX_PREFIXES) return
        val rests = table.getOrPut(prefix) { LinkedHashMap() }
        rests[rest] = (rests[rest] ?: 0) + 1
        if (rests.size > MAX_RESTS_PER_PREFIX) {
            rests.minByOrNull { it.value }?.key?.let { rests.remove(it) }
        }
        dirty++
    }

    /** 记一次中文上屏：[previous] 是上一次上屏文本（可为空），[committed] 是这次。 */
    fun learnCommit(context: Context, previous: String?, committed: String) {
        if (!isCjk(committed)) return
        synchronized(lock) {
            val table = loaded(context)
            if (!previous.isNullOrEmpty() && isCjk(previous) && committed.length <= MAX_REST) {
                for (k in 1..minOf(MAX_PREFIX, previous.length)) {
                    add(table, previous.takeLast(k), committed)
                }
            }
            if (committed.length in 2..(MAX_PREFIX + MAX_REST)) {
                for (k in 1..minOf(MAX_PREFIX, committed.length - 1)) {
                    add(table, committed.substring(0, k), committed.substring(k))
                }
            }
            if (dirty >= SAVE_EVERY) saveLocked(context)
        }
    }

    /** [committed] 的最长后缀（2→1 字）命中的后文，次数降序；没学过返回空。 */
    fun suggest(context: Context, committed: String): List<String> = synchronized(lock) {
        val table = loaded(context)
        for (k in minOf(MAX_PREFIX, committed.length) downTo 1) {
            val rests = table[committed.takeLast(k)] ?: continue
            if (rests.isNotEmpty()) {
                return@synchronized rests.entries.sortedByDescending { it.value }.map { it.key }
            }
        }
        emptyList()
    }

    /** 收键盘时落盘。 */
    fun flush(context: Context) = synchronized(lock) { if (dirty > 0) saveLocked(context) }

    private fun saveLocked(context: Context) {
        val table = map ?: return
        dirty = 0
        runCatching {
            val text = StringBuilder()
            for ((prefix, rests) in table) for ((rest, n) in rests) {
                text.append(prefix).append('\t').append(rest).append('\t').append(n).append('\n')
            }
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(text.toString())
            tmp.renameTo(file(context))
        }
    }
}
