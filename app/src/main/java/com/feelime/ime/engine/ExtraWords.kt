package com.feelime.ime.engine

import android.content.Context

/**
 * 诗人名、诗句：量大，不进 custom_phrase（纯文本表，塞两万条打字会卡）。
 * 启动时后台读进内存，按 T9 数字码索引，打字时整串精确查一次。
 */
internal object ExtraWords {
    @Volatile private var index: Map<String, List<Pair<String, String>>> = emptyMap()

    fun load(context: Context) {
        if (index.isNotEmpty()) return
        val app = context.applicationContext
        Thread { index = read(app) }.start()
    }

    private fun read(context: Context): Map<String, List<Pair<String, String>>> =
        runCatching {
            val out = HashMap<String, MutableList<Pair<String, String>>>()
            for (asset in listOf("poet-names.tsv", "poem-lines.tsv")) {
                context.assets.open(asset).bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (line.startsWith("#") || '\t' !in line) continue
                        val code = line.substringAfter('\t')
                        out.getOrPut(digits(code)) { ArrayList(1) }.add(line.substringBefore('\t') to code)
                    }
                }
            }
            out
        }.getOrDefault(HashMap())

    /** [preedit] 是引擎回显的拼音；九宫格按数字匹配，其余按字母匹配。 */
    fun lookup(preedit: String, t9: Boolean): List<String> {
        val typed = preedit.filter { it != ' ' && it != '\'' }
        if (typed.length < 4) return emptyList()
        val hits = index[digits(typed)] ?: return emptyList()
        return hits.filter { t9 || it.second == typed }.map { it.first }.take(5)
    }

    private fun digits(code: String): String =
        buildString { for (c in code) append(if (c in 'a'..'z') "22233344455566677778889999"[c - 'a'] else c) }
}
