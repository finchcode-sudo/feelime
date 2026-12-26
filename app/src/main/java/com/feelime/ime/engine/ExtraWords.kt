package com.feelime.ime.engine

import android.content.Context

/**
 * 诗人名、诗句：量大，不进 custom_phrase（纯文本表，塞两万条打字会卡）。
 * 启动时后台读进内存，按 T9 数字码索引，打字时整串精确查一次。
 */
internal object ExtraWords {
    @Volatile private var index: Map<String, List<Pair<String, String>>> = emptyMap()

    /** [index] 的键排好序，给「诗句只打了前半截」做前缀查找。 */
    @Volatile private var keys: Array<String> = emptyArray()
    /** 打够这么多字母才按前缀补整句（约四个字）。 */
    private const val PREFIX_MIN = 10

    /** 点名词（extra-first.tsv）：靠前放；其余短人名靠后，不挤常用词。 */
    @Volatile private var first: Set<String> = emptySet()

    fun isNear(word: String) = word.length >= 4 || word in first

    fun load(context: Context) {
        if (index.isNotEmpty()) return
        val app = context.applicationContext
        Thread {
            val map = read(app)
            keys = map.keys.toTypedArray().apply { sort() }
            index = map
        }.start()
    }

    private fun read(context: Context): Map<String, List<Pair<String, String>>> =
        runCatching {
            val out = HashMap<String, MutableList<Pair<String, String>>>()
            for (asset in listOf("extra-first.tsv", "poet-names.tsv", "poem-lines.tsv")) {
                context.assets.open(asset).bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        if (line.startsWith("#") || '\t' !in line) continue
                        val code = line.substringAfter('\t')
                        val word = line.substringBefore('\t')
                        if (asset == "extra-first.tsv") first = first + word
                        out.getOrPut(digits(code)) { ArrayList(1) }.add(word to code)
                    }
                }
            }
            out
        }.getOrDefault(HashMap())

    /** [preedit] 是引擎回显的拼音；九宫格按数字匹配，其余按字母匹配。 */
    fun lookup(preedit: String, t9: Boolean): List<String> {
        val typed = preedit.filter { it != ' ' && it != '\'' }
        if (typed.length < 4) return emptyList()
        val code = digits(typed)
        val exact = index[code].orEmpty().filter { t9 || it.second == typed }.map { it.first }
        if (typed.length < PREFIX_MIN) return exact.take(5)
        val longer = ArrayList<String>()
        var i = keys.binarySearch(code).let { if (it < 0) -it - 1 else it + 1 }
        while (longer.size < 3 && i < keys.size && keys[i].startsWith(code)) {
            index[keys[i++]].orEmpty()
                .filter { it.first.length >= 5 && (t9 || it.second.startsWith(typed)) }
                .forEach { longer.add(it.first) }
        }
        return (exact + longer).distinct().take(5)
    }

    private fun digits(code: String): String =
        buildString { for (c in code) append(if (c in 'a'..'z') "22233344455566677778889999"[c - 'a'] else c) }
}
