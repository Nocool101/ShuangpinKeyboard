package com.shuangpin.ime

import java.io.File

/**
 * **用户自己的笔顺习惯**。
 *
 * 形码默认按标准笔顺匹配（先首笔、后末笔）。但每个人的起笔/收笔习惯不一样：
 * 「颖」有人先写撇，有人先写竖弯钩；「及」有人先写撇、有人先写折。
 *
 * 宽松匹配保证了「打得出来」，但习惯不同的字还是排在后面要翻页。
 * 这里把**用户自己点选过的组合**记下来：
 *
 * ```
 *   ying | 乙丿 | 颖
 * ```
 *
 * 下次同样的拼音 + 同样的两笔，就把「颖」提到第一格——等于用户教了输入法一次。
 *
 * ## 只存三元组，不存次数
 *
 * 点过一次就够。重复学不会改变排序（先学的靠前），规则简单、行为可预期。
 * 最多留 [maxEntries] 条，超了淘汰最早学的。
 *
 * ## 写盘
 *
 * `learn()` 只动内存，由调用方延迟 [flush]（跟用户词库一个套路，别每次点击都写文件）。
 * 落盘用「先写临时文件再改名」，写到一半掉电也不会留下半截文件。
 */
class StrokeHabit(
    private val file: File,
    private val maxEntries: Int = MAX_ENTRIES,
) {

    /** `拼音\u0001笔形\u0001字` 的集合，按学习先后排序。 */
    private val keys = LinkedHashSet<String>()

    private var dirty = false

    init {
        load()
    }

    val size: Int get() = keys.size

    fun isPreferred(syllable: String, typed: String, word: String): Boolean =
        keys.contains(keyOf(syllable, typed, word))

    /** 这个「拼音 + 笔形」下用户学过的字（可能为空）。 */
    fun preferredWords(syllable: String, typed: String): Set<String> {
        if (keys.isEmpty() || syllable.isEmpty() || typed.isEmpty()) return emptySet()
        val prefix = "$syllable\u0001$typed\u0001"
        val out = HashSet<String>(8)
        for (k in keys) {
            if (k.startsWith(prefix)) out += k.substring(prefix.length)
        }
        return out
    }

    /** 记一次：用户用这两笔选了这个字。 */
    fun learn(syllable: String, typed: String, word: String) {
        if (syllable.isEmpty() || typed.isEmpty() || word.isEmpty()) return
        if (!keys.add(keyOf(syllable, typed, word))) return
        // 超出上限：淘汰最早学的那条
        while (keys.size > maxEntries) {
            val it = keys.iterator()
            if (!it.hasNext()) break
            it.next()
            it.remove()
        }
        dirty = true
    }

    /** 清空（设置页「清空已学词条」会调）。 */
    fun clear() {
        keys.clear()
        dirty = true
        flush()
    }

    /** 落盘（调用方在后台/延迟线程里调）。 */
    fun flush() {
        if (!dirty) return
        dirty = false
        val tmp = File(file.absolutePath + ".tmp")
        try {
            file.parentFile?.mkdirs()
            tmp.bufferedWriter(Charsets.UTF_8).use { w ->
                for (k in keys) {
                    val parts = k.split('\u0001')
                    if (parts.size == 3) w.write(parts[0] + "\t" + parts[1] + "\t" + parts[2] + "\n")
                }
            }
            if (!tmp.renameTo(file)) {
                // 有些文件系统不支持 rename 覆盖：退一步直接写
                file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (ignored: Throwable) {
            // 写不进去就算了，下次启动会重新学
            tmp.delete()
        }
    }

    private fun load() {
        try {
            if (!file.exists()) return
            file.forEachLine(Charsets.UTF_8) { line ->
                val parts = line.split('\t')
                if (parts.size >= 3 && parts[0].isNotEmpty() && parts[1].isNotEmpty() && parts[2].isNotEmpty()) {
                    keys += keyOf(parts[0], parts[1], parts[2])
                }
            }
        } catch (ignored: Throwable) {
            // 文件坏了就当没学过
        }
    }

    private fun keyOf(syllable: String, typed: String, word: String): String =
        "$syllable\u0001$typed\u0001$word"

    private companion object {
        const val MAX_ENTRIES = 300
    }
}
