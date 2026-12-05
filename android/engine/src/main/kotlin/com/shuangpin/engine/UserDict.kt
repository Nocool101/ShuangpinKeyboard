package com.shuangpin.engine

import java.io.File

/**
 * 一条用户学到的词。
 *
 * @param pinyin  拼音串（不带声调，如 "lianqishi"）
 * @param word    文字（如 "炼气士"）
 * @param count   打过几次
 * @param lastUsed 最后一次用的时间戳（毫秒）
 */
data class UserEntry(
    val pinyin: String,
    val word: String,
    val count: Int,
    val lastUsed: Long,
)

/**
 * **用户自学习词库**。
 *
 * ## 它解决什么问题
 *
 * 词库里没有的词——游戏专有名词（「炼气士」）、人名、缩写、网络用语——
 * 用户每次都得从选字面板里一个字一个字地挑，打完就忘。
 *
 * 这个词库把用户**真正打出来过**的词记下来：
 * 打过一次，之后再打同样的拼音，它就排在候选栏**第一位**。
 *
 * ## 为什么不直接改词库
 *
 * 词库是静态资源（23 MB，随 APK 分发），改不动也不该改——
 * 一个用户的需求凭什么塞进所有人的 APK 里。
 * 用户词库是**每台设备自己的**，存在应用私有目录里。
 *
 * ## 排序规则
 *
 * 1. 打得多的在前（`count` 降序）
 * 2. 次数一样时，最近打的在前（`lastUsed` 降序）
 *
 * 第 2 条很重要：用户先打了「炼气是」（引擎的默认切分），
 * 后来在选字面板里挑出了「炼气士」，两条次数都是 1，
 * 靠「最近打的」才能让「炼气士」排到前面。
 */
interface UserDict {

    /** 记一笔：这个拼音打出了这个词。 */
    fun learn(pinyin: String, word: String)

    /**
     * 查这个拼音下用户学过的词。
     *
     * @return 按「次数多 → 最近用」排序；没有就是空表
     */
    fun lookup(pinyin: String): List<UserEntry>

    /** 全部词条（按同样的规则排序）。给设置页「查看已学词条」用。 */
    fun all(): List<UserEntry>

    /** 词条总数。 */
    val size: Int

    /** 清空。 */
    fun clear()
}

/**
 * 落在文件里的用户词库。
 *
 * 格式是 TSV，一行一条：
 *
 * ```
 * lianqishi	炼气士	3	1763700000000
 * lianqi	炼气	1	1763699000000
 * ```
 *
 * ## 写盘策略
 *
 * `learn()` **只动内存**，一个字都不写盘——上屏一次写一次文件的话，
 * 打字会一顿一顿的。写盘由 [flush] 负责，调用方（App 层）在后台线程里做。
 *
 * 落盘用「先写临时文件再改名」：写到一半掉电，原文件还在，
 * 不会留下一个半截的词库。
 */
class FileUserDict(
    private val file: File,
    /** 最多留多少条词（小的值方便测试淘汰逻辑）。 */
    private val maxEntries: Int = MAX_ENTRIES,
    /** 时间源（测试里可以喂假时间，验证「最近打的在前」）。 */
    private val now: () -> Long = { System.currentTimeMillis() },
) : UserDict {

    private class Entry(
        val pinyin: String,
        val word: String,
        var count: Int,
        var lastUsed: Long,
    )

    private val lock = Any()

    /** 主索引：key → 条目。 */
    private val entries = LinkedHashMap<String, Entry>()

    /** 倒排索引：拼音 → 词条 key 列表。查一个拼音只要看这一张表。 */
    private val byPinyin = HashMap<String, MutableList<String>>()

    /** 有没有改动过（决定要不要落盘）。 */
    private var dirty = false

    init {
        load()
    }

    private fun keyOf(pinyin: String, word: String): String = "$pinyin$word"

    override fun learn(pinyin: String, word: String) {
        if (pinyin.isEmpty() || word.isEmpty()) return
        // 单字不学：字表里本来就有，还占着一条记录不划算。
        if (word.length < 2) return
        synchronized(lock) {
            val key = keyOf(pinyin, word)
            val existing = entries[key]
            if (existing != null) {
                existing.count++
                existing.lastUsed = now()
            } else {
                entries[key] = Entry(pinyin, word, 1, now())
                byPinyin.getOrPut(pinyin) { mutableListOf() } += key
                evictIfNeeded()
            }
            dirty = true
        }
    }

    override fun lookup(pinyin: String): List<UserEntry> = synchronized(lock) {
        val keys = byPinyin[pinyin] ?: return emptyList()
        keys.mapNotNull { k ->
            entries[k]?.let { UserEntry(it.pinyin, it.word, it.count, it.lastUsed) }
        }.sortedWith(ORDER)
    }

    override fun all(): List<UserEntry> = synchronized(lock) {
        entries.values.map { UserEntry(it.pinyin, it.word, it.count, it.lastUsed) }.sortedWith(ORDER)
    }

    override val size: Int
        get() = synchronized(lock) { entries.size }

    override fun clear() {
        synchronized(lock) {
            entries.clear()
            byPinyin.clear()
            dirty = true
        }
        flush()
    }

    /**
     * 落盘。
     *
     * 写临时文件再改名：中途掉电也不会把原词库弄成半截。
     */
    fun flush() {
        val snapshot: List<String>
        synchronized(lock) {
            if (!dirty) return
            snapshot = entries.values.map {
                "${it.pinyin}\t${it.word}\t${it.count}\t${it.lastUsed}"
            }
            dirty = false
        }
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(snapshot.joinToString("\n", postfix = if (snapshot.isEmpty()) "" else "\n"))
            if (!tmp.renameTo(file)) {
                // 跨文件系统时 renameTo 会失败，退化成「删旧的再改名」
                file.delete()
                tmp.renameTo(file)
            }
        } catch (ignored: Throwable) {
            // 落盘失败不是致命错误：词库还在内存里，这次会话照样能用
        }
    }

    /** 读盘。文件不存在就是空库（第一次用而已）。 */
    private fun load() {
        try {
            if (!file.exists()) return
            val lines = file.readLines()
            for (line in lines) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                if (parts.size < 2) continue
                val pinyin = parts[0]
                val word = parts[1]
                val count = parts.getOrNull(2)?.toIntOrNull() ?: 1
                val lastUsed = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                val key = keyOf(pinyin, word)
                if (entries.containsKey(key)) continue
                entries[key] = Entry(pinyin, word, count, lastUsed)
                byPinyin.getOrPut(pinyin) { mutableListOf() } += key
            }
        } catch (ignored: Throwable) {
            // 词库坏了就当空的：输入法不能因为一个文件起不来
        }
    }

    /**
     * 词条太多就淘汰。
     *
     * 淘汰标准：**打得少 + 最久没用**的先走。
     * 常用词永远留着。
     */
    private fun evictIfNeeded() {
        if (entries.size <= maxEntries) return
        val victims = entries.entries.sortedWith(
            compareBy({ it.value.count }, { it.value.lastUsed })
        ).take(entries.size - maxEntries)
        for (v in victims) {
            entries.remove(v.key)
            byPinyin[v.value.pinyin]?.remove(v.key)
        }
        byPinyin.entries.removeAll { it.value.isEmpty() }
    }

    companion object {
        /** 最多留多少条词。 */
        const val MAX_ENTRIES = 20000

        /** 排序：次数多的在前，次数一样时最近用的在前。 */
        /**
         * **最近用的排前面**（次数只作同时间的次序）。
         *
         * 用户要求：「相同拼音第二次打，第一个是上次选的，第二个是上上次选的」。
         * 这是**栈**的语义，不是词频——次数多的旧词不该压住刚选的那个。
         */
        private val ORDER = compareByDescending<UserEntry> { it.lastUsed }
            .thenByDescending { it.count }
    }
}
