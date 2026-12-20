package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Bambu's answers as they came on 13 Dec 2026, its words replaced (the repo keeps none of Bambu's texts). */
class HmsWikiTest {
    private val assist = PrinterAlert("0700_0100_0001_0001", AlertLevel.FATAL)

    @Test
    fun aModelNameGivesTheWikisNumberForIt() {
        assertEquals(12, HmsWiki.modelId("P2S"))
        assertEquals(12, HmsWiki.modelId("Bambu Lab P2S"))
        assertEquals("P2S", HmsWiki.plainModel(" Bambu Lab P2S "))
        assertEquals("H2D Pro", HmsWiki.plainModel("Bambu Lab H2D Pro"))
        assertNull(HmsWiki.plainModel("Bambu Lab"))
        assertEquals(1, HmsWiki.modelId("X1 Carbon"))
        assertEquals(5, HmsWiki.modelId("a1 MINI"))
        assertEquals(13, HmsWiki.modelId("H2D Pro"))
        assertNull(HmsWiki.modelId("Ender 3"))
        assertNull(HmsWiki.modelId(null))
        assertEquals(
            "https://e.bambulab.com/wikijs/GetHmsWikiList.php?size=5&lang=en&id=12&hms=0700010000010001",
            HmsWiki.listUrl(12, assist),
        )
    }

    @Test
    fun theModelsListGivesTheCodesEnglishPage() {
        val answer = """{"result":0,"t":1797172625,"ver":0,"data":{"deviceid":12,"devicecode":"22E","hms":"0700010000010001","lang":"en","page":1,"size":50,"total":1,"records":[{"ecode":"0700010000010001","intro":"(Bambu's words)","wiki_zh":"https:\/\/wiki.bambulab.com\/zh\/x1\/troubleshooting\/hmscode\/0700_0100_0001_0001","wiki_en":"https:\/\/wiki.bambulab.com\/en\/x1\/troubleshooting\/hmscode\/0700_0100_0001_0001","wiki":"https:\/\/wiki.bambulab.com\/x1\/troubleshooting\/hmscode\/0700_0100_0001_0001"}]}}"""
        assertEquals("https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/0700_0100_0001_0001", HmsWiki.pageInList(answer, assist))
    }

    @Test
    fun aCodeTheListHasntGotOrABadAnswerGivesNothing() {
        val none = """{"result":0,"t":1797172625,"ver":0,"data":{"deviceid":12,"devicecode":"22E","hms":"0700010000010001","lang":"en","page":1,"size":50,"total":0,"records":[]}}"""
        assertNull(HmsWiki.pageInList(none, assist))
        assertNull(HmsWiki.pageInList("""{"result":400,"t":1,"ver":0,"msg":""}""", assist))
        assertNull(HmsWiki.pageInList("not json", assist))
        // Another code's record, or a page that isn't Bambu's wiki, doesn't count.
        val other = """{"result":0,"data":{"records":[{"ecode":"0700010000010004","wiki_en":"https:\/\/wiki.bambulab.com\/en\/x1\/troubleshooting\/hmscode\/0700_0100_0001_0004"}]}}"""
        assertNull(HmsWiki.pageInList(other, assist))
        val elsewhere = """{"result":0,"data":{"records":[{"ecode":"0700010000010001","wiki_en":"https:\/\/example.com\/x"}]}}"""
        assertNull(HmsWiki.pageInList(elsewhere, assist))
    }

    @Test
    fun theWikisSearchFindsThePageAboutTheCode() {
        assertTrue(HmsWiki.searchBody(assist).contains("0700 0100 0001 0001"))
        val answer = """{"data":{"pages":{"search":{"results":[
            {"title":"Cannot pull back the filament","path":"x1/troubleshooting/cannot-pull-back-filament"},
            {"title":"HMS_0700-0100-0001-0004: (Bambu's words)","path":"x1/troubleshooting/hmscode/0700_0100_0001_0004"},
            {"title":"HMS_0700-0100-0001-0001: (Bambu's words)","path":"h2/troubleshooting/hmscode/0700_0100_0001_0001"},
            {"title":"HMS_0700-0100-0001-0001: (Bambu's words)","path":"x1/troubleshooting/hmscode/0700_0100_0001_0001"}
        ]}}}}"""
        assertEquals("https://wiki.bambulab.com/en/x1/troubleshooting/hmscode/0700_0100_0001_0001", HmsWiki.pageInSearch(answer, assist))
        val onlyH2 = """{"data":{"pages":{"search":{"results":[{"title":"x","path":"h2/troubleshooting/hmscode/0700_0100_0001_0001"}]}}}}"""
        assertEquals("https://wiki.bambulab.com/en/h2/troubleshooting/hmscode/0700_0100_0001_0001", HmsWiki.pageInSearch(onlyH2, assist))
        assertNull(HmsWiki.pageInSearch("""{"data":{"pages":{"search":{"results":[],"totalHits":0}}}}""", assist))
    }
}
