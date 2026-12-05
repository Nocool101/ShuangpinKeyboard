package com.shuangpin.engine

import java.io.File

/**
 * 一条单字偏好：某个音节下，用户选过哪个字、选了几次。
 *
 * @param syllable 音节（如 "guo"）
 * @param ch       用户选中的那个字（如 "果"）
 * @param count    选中过几次
 * @param lastUsed 最后一次选中的时间戳（毫秒）
 */
data class CharEntry(
    val syllable: String,
    val ch: String,
    val count: Int,
    val lastUsed: Long,
)

/**
 * **单字偏好**：音节 → 用户选过的那几个字。
 *
 * ## 它解决什么问题
 *
 * 词库里的候选字顺序是**静态**的（`chars.txt` 按词频排死），而 [UserDict]
 * 只学「两个及以上字的词」——单字永远记不住。
 *
 * 于是：一个人的名字、游戏里的单字技能、单位简称里的那个怪字，
 * 每次都要翻好几页再点。**每次输入都付一遍这个税**。
 *
 * 这里把「用户确实主动挑过这个字」记下来，下次同一音节先给这个字。
 *
 * ## 为什么不能直接改词频
 *
 * 词库是所有用户共用的静态资源，改不动也不该改。
 * 而且单字的全局词频本来就是对的——「果」在 `guo` 里排第三，不是错。
 * 错的只是**这个用户**的偏好，所以只记在本机。
 *
 * ## 什么才算「用户确实挑过」
 *
 * 只记**明确的选择**：
 * - 候选栏里点了某个单字
 * - 选字面板里挑出了某个字
 * - 滑到别的候选再按空格（说明不是默认第一条）
 *
 * **不记**按空格上屏第一候选——那是默认行为，没有选择信号。
 *
 * ## 为什么只留 5 条
 *
 * 一个音节下记太多等于没排序。5 条能覆盖「常用 + 私用」两种情况，
 * 而且按「最近选择」排序后，用户连续选过的那几个字都还看得见。
 */
interface CharPreference {

    /** 记一笔：这个音节下的这个字，用户主动选过。 */
    fun learn(syllable: String, ch: String)

    /**
     * 查这个音节下用户挑过的字。
     *
     * @return 按**最近选择**排序（最多 [FileCharPreference.MAX_PER_SYLLABLE] 个）。
     *         用户要求「第一个是上次选的，第二个是上上次选的」——这是栈语义，
     *         次数只作同一时刻的次序。
     */
    fun lookup(syllable: String): List<String>

    /** 条目总数。 */
    val size: Int

    /** 全部条目（给设置页和单测用）。 */
    fun all(): List<CharEntry>

    /** 清空。 */
    fun clear()
}

/**
 * 落在文件里的单字偏好。
 *
 * 格式跟用户词库一样是 TSV，一行一条：
 *
 * ```
 * guo	果	3	1763700000000
 * guo	过	1	1763699000000
 * ```
 *
 * 落盘策略跟 [FileUserDict] 一样：`learn()` 只动内存，由 App 层攒批写盘。
 */
class FileCharPreference(
    private val file: File,
    private val maxEntries: Int = MAX_ENTRIES,
    private val now: () -> Long = { System.currentTimeMillis() },
) : CharPreference {

    private class Entry(
        val syllable: String,
        val ch: String,
        var count: Int,
        var lastUsed: Long,
    )

    private val lock = Any()

    /** 主索引：key → 条目。 */
    private val entries = LinkedHashMap<String, Entry>()

    /** 倒排索引：音节 → 条目 key。 */
    private val bySyllable = HashMap<String, MutableList<String>>()

    private var dirty = false

    init {
        load()
    }

    private fun keyOf(syllable: String, ch: String): String = "$syllable\u0001$ch"

    override fun learn(syllable: String, ch: String) {
        if (syllable.isEmpty() || ch.isEmpty()) return
        // 只记**单个汉字**（一个字一个码元）。
        // 扩展区那些两码元的字（𫘪）不记：长度判断会和「一个音节一个字」对不上，
        // 记错了比不记更糟。
        if (ch.length != 1) return
        synchronized(lock) {
            val key = keyOf(syllable, ch)
            val existing = entries[key]
            if (existing != null) {
                existing.count++
                existing.lastUsed = now()
            } else {
                entries[key] = Entry(syllable, ch, 1, now())
                bySyllable.getOrPut(syllable) { mutableListOf() } += key
                evictIfNeeded()
            }
            dirty = true
        }
    }

    override fun lookup(syllable: String): List<String> = synchronized(lock) {
        val keys = bySyllable[syllable] ?: return emptyList()
        keys.mapNotNull { entries[it] }
            .sortedWith(ORDER)
            .take(MAX_PER_SYLLABLE)
            .map { it.ch }
    }

    override fun all(): List<CharEntry> = synchronized(lock) {
        entries.values
            .map { CharEntry(it.syllable, it.ch, it.count, it.lastUsed) }
            .sortedWith(compareBy({ it.syllable }, { -it.lastUsed }, { -it.count }))
    }

    override val size: Int
        get() = synchronized(lock) { entries.size }

    override fun clear() {
        synchronized(lock) {
            entries.clear()
            bySyllable.clear()
            dirty = true
        }
        flush()
    }

    /**
     * 落盘。
     *
     * 跟用户词库一样：先写临时文件再改名，中途掉电不会留下半截文件。
     */
    fun flush() {
        val snapshot: List<String>
        synchronized(lock) {
            if (!dirty) return
            snapshot = entries.values.map { "${it.syllable}\t${it.ch}\t${it.count}\t${it.lastUsed}" }
            dirty = false
        }
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(snapshot.joinToString("\n", postfix = if (snapshot.isEmpty()) "" else "\n"))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (ignored: Throwable) {
            // 落盘失败不致命：偏好还在内存里，这次会话照样生效
        }
    }

    private fun load() {
        try {
            if (!file.exists()) return
            for (line in file.readLines()) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                if (parts.size < 2) continue
                val syllable = parts[0]
                val ch = parts[1]
                if (syllable.isEmpty() || ch.length != 1) continue
                val count = parts.getOrNull(2)?.toIntOrNull() ?: 1
                val lastUsed = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                val key = keyOf(syllable, ch)
                if (entries.containsKey(key)) continue
                entries[key] = Entry(syllable, ch, count, lastUsed)
                bySyllable.getOrPut(syllable) { mutableListOf() } += key
            }
        } catch (ignored: Throwable) {
            // 文件坏了就当空的：输入法不能因为一个偏好文件起不来
        }
    }

    /**
     * 条目太多就淘汰：**选得少 + 最久没选**的先走。
     *
     * 淘汰后一个音节下可能超过 [MAX_PER_SYLLABLE] 条——
     * 没关系，[lookup] 只给前几条，多出来的永远不会被用到，下次淘汰接着清。
     */
    private fun evictIfNeeded() {
        if (entries.size <= maxEntries) return
        val victims = entries.entries
            .sortedWith(compareBy({ it.value.count }, { it.value.lastUsed }))
            .take(entries.size - maxEntries)
        for (v in victims) {
            entries.remove(v.key)
            bySyllable[v.value.syllable]?.remove(v.key)
        }
        bySyllable.entries.removeAll { it.value.isEmpty() }
    }

    companion object {
        /** 总共最多留多少条（一个音节最多 3 条，够覆盖几百个音节）。 */
        const val MAX_ENTRIES = 3000

        /** 一个音节下最多给几个偏好字。 */
        /**
         * 一个音节下最多留几条偏好字。
         *
         * 3 条是原来「选得多优先」时代的数；现在按「最近选择」栈排，
         * 用户连续选 4~5 个不同字时也该都看得见（用户要求「以此类推」）。
         */
        const val MAX_PER_SYLLABLE = 5

        /** 排序：选得多的在前；次数一样时最近选的在前。 */
        /** 最近选的排前面（跟用户词库同一条规则：栈语义，不是词频）。 */
        private val ORDER = compareByDescending<Entry> { it.lastUsed }
            .thenByDescending { it.count }
    }
}
