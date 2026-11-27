package app.cartv

import org.junit.Assert.assertEquals
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.StringReader

class ParseTest {
    @Test fun cityListKeepsNumberedTvChannelsInOrder() {
        val m3u = """
            #EXTM3U x-tvg-url="https://i.mjh.nz/au/Sydney/epg.xml.gz"
            #EXTINF:-1 channel-id="mjh-seven-syd" tvg-id="mjh-seven-syd" tvg-logo="https://x/7.png" tvg-chno="71" group-title="Sydney" , Seven
            #EXTVLCOPT:http-user-agent=otg/1.5.1
            https://i.mjh.nz/.r/seven-syd.m3u8
            #EXTINF:-1 tvg-id="mjh-abc-nsw" tvg-chno="21" group-title="Au",ABC TV
            https://c.mjh.nz/abc-nsw.m3u8
            #EXTINF:-1 tvg-id="mjh-radio" tvg-chno="301" group-title="Sydney",SBS Radio 1
            https://x/radio.m3u8
            #EXTINF:-1 tvg-id="mjh-fast" group-title="Au",Judge Judy
            https://x/fast.m3u8
        """.trimIndent()
        val ch = parseCity(m3u, "Sydney")
        assertEquals(listOf("ABC TV", "Seven"), ch.map { it.name })
        assertEquals(Channel("Sydney", "Seven", "https://x/7.png", "https://i.mjh.nz/.r/seven-syd.m3u8", "mjh-seven-syd"), ch[1])
    }

    @Test fun xmltvGuideKeepsWindowAndFlagsSport() {
        val xml = """
            <tv>
              <programme start="20261128000000 +0000" stop="20261128010000 +0000" channel="mjh-seven-syd">
                <title>Supercars</title><category>Sports</category>
              </programme>
              <programme start="20261128010000 +0000" stop="20261128020000 +0000" channel="mjh-seven-syd">
                <title>News</title><category>News</category>
              </programme>
              <programme start="20261128000000 +0000" stop="20261128010000 +0000" channel="not-ours"><title>X</title></programme>
              <programme start="20261201000000 +0000" stop="20261201010000 +0000" channel="mjh-seven-syd"><title>Too late</title></programme>
            </tv>
        """.trimIndent()
        val p = KXmlParser().apply { setInput(StringReader(xml)) }
        val t0 = 1795824000000L // 2026-11-28 00:00 UTC
        val g = parseXmltv(p, setOf("mjh-seven-syd"), t0, t0 + 36 * 3600_000)
        assertEquals(listOf(Prog(t0, t0 + 3600_000, "Supercars", true), Prog(t0 + 3600_000, t0 + 7200_000, "News", false)), g["mjh-seven-syd"])
        assertEquals(g, parseGuide(guideToJson(g))) // cache round trip
    }

    @Test fun frigateListsEnabledCameras() {
        val cfg = """{"cameras":{"front_door":{"enabled":true},"driveway":{},"old":{"enabled":false}}}"""
        assertEquals(listOf("driveway", "front_door"), frigateCameras(cfg))
    }
}
