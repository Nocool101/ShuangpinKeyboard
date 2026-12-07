package com.shuangpin.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BigramStoreTest {

    @Test
    fun emptyStoreReturnsZero() {
        assertTrue(BigramStore.EMPTY.isEmpty())
        assertEquals(0, BigramStore.EMPTY.lookupByte("今天天气"))
        assertEquals(0.0, BigramStore.EMPTY.collocationBoost("今天", "天气"), 1e-9)
    }

    @Test
    fun roundTripAndSliceLookupMatchFullKey() {
        val store = BigramStore.fromMap(
            mapOf(
                "今天天气" to 140,
                "的同事" to 120,
                "我的同事" to 96,
                "的同时" to 160,
                "我的同时" to 44,
                "\$我" to 210,
                "了\$" to 208,
            ),
        )
        assertEquals(7, store.size)

        val reloaded = BigramStore.fromBytes(store.toBytes())
        assertEquals(7, reloaded.size)
        assertEquals(140, reloaded.lookupByte("今天天气"))
        assertEquals(140, reloaded.lookupByte("xx今天", 2, 4, "天气yy", 0, 2))
        assertEquals(0, reloaded.lookupByte("不存在的搭配"))
        assertEquals(210, reloaded.lookupByte("\$", 0, 1, "我", 0, 1))
        assertEquals(208, reloaded.lookupByte("到了", 1, 2, "\$", 0, 1))
    }

    @Test
    fun longestContextPreventsShortWordHijack() {
        val store = BigramStore.fromMap(
            mapOf(
                "的同事" to 114,
                "我的同事" to 79,
                "的同时" to 141,
                "我的同时" to 44,
                "以之" to 68,
                "以智能" to 40,
            ),
        )
        // Longest context ("我的") distinguishes 同事 vs 同时 even though "的同时" > "的同事"
        val colleague = store.collocationBoost("我的", "同事")
        val meanwhile = store.collocationBoost("我的", "同时")
        assertTrue("我的同事 ($colleague) should beat 我的同时 ($meanwhile)", colleague > meanwhile)

        // Two-char word "之能" must not match 1-char collocation "以之"
        val wrongZhiNeng = store.collocationBoost("以", "之能")
        val rightZhiNeng = store.collocationBoost("以", "智能")
        assertEquals(0.0, wrongZhiNeng, 1e-9)
        assertTrue("以智能 ($rightZhiNeng) should match positively", rightZhiNeng > 0.0)
    }

    @Test
    fun bundledBigramsResourceLoadsAndScoresCollocations() {
        val t0 = System.nanoTime()
        val dict = DataLoader().loadDictionary()
        val loadMs = (System.nanoTime() - t0) / 1_000_000.0
        val bg = dict.bigrams
        assertEquals(750_000, bg.size)
        assertTrue("Dictionary + bigrams loaded slowly: $loadMs ms", loadMs < 5000.0)

        assertTrue("今天天气 should exist", bg.lookupByte("今天天气") > 0)
        assertTrue("我的同事 should exist", bg.lookupByte("我的同事") > 0)
        assertTrue("解决问题 should exist", bg.lookupByte("解决问题") > 0)
        assertTrue("\$我 should exist", bg.lookupByte("\$我") > 0)
        assertTrue("的\$ should exist", bg.lookupByte("的\$") > 0)
        assertTrue(
            "同事 ($bg) should beat 同时 after 我的",
            bg.collocationBoost("我的", "同事") > bg.collocationBoost("我的", "同时"),
        )
    }

    @Test
    fun bigramImprovesSentenceDecodingAndCrossWordContext() {
        val data = DataLoader().load()
        val engine = data.engine("xiaohe")

        assertEquals(
            "他把书放在桌子上",
            engine.sentence(listOf("ta", "ba", "shu", "fang", "zai", "zhuo", "zi", "shang")),
        )
        assertEquals(
            "我想去成都看看",
            engine.sentence(listOf("wo", "xiang", "qu", "cheng", "dou", "kan", "kan")),
        )
        assertEquals(
            "这件事情很难办",
            engine.sentence(listOf("zhe", "jian", "shi", "qing", "hen", "nan", "ban")),
        )
        assertEquals(
            "仙人抚我顶结发受长生",
            engine.sentence(listOf("xian", "ren", "fu", "wo", "ding", "jie", "fa", "shou", "chang", "sheng")),
        )

        // 上文是「他把书」，接着打「fang」应将「放」提到最前（即使词库无「书放」整词）
        val session = InputSession(engine)
        session.pressKey("f")
        session.pressKey("h") // 小鹤：f + h(ang) -> fang
        val cands = Candidates.build(
            session = session,
            engine = engine,
            contextPinyin = "tabashu",
            contextText = "他把书",
        )
        assertEquals("放", cands.first().text)

        // 上文是「我的」，打「tongshi」应优先给出「同事」而非更高频的「同时」
        val s2 = InputSession(engine)
        for (k in listOf("t", "s", "u", "i")) s2.pressKey(k) // t+s(ong)=tong, u(sh)+i=shi
        val cands2 = Candidates.build(
            session = s2,
            engine = engine,
            contextPinyin = "wode",
            contextText = "我的",
        )
        assertEquals("同事", cands2.first().text)
    }
}
