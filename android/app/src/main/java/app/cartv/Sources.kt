package app.cartv

import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Where Car TV gets its data. No server of ours is needed:
 *  - channels + guide: Matt Huisman's free-to-air lists (i.mjh.nz), which redirect to each broadcaster's own free stream
 *  - home cameras: an optional Frigate address set in the app's settings
 */
object Sources {
    val CITIES = listOf("Adelaide", "Brisbane", "Canberra", "Darwin", "Hobart", "Melbourne", "Perth", "Sydney")
    fun cityList(city: String) = "https://i.mjh.nz/au/$city/raw-tv.m3u8"
    fun cityGuide(city: String) = "https://i.mjh.nz/au/$city/epg.xml.gz"
}

/** Matt's city list → just the numbered TV channels (drops radio 300+ and unnumbered FAST channels), in channel order. */
fun parseCity(text: String, city: String): List<Channel> {
    val out = mutableListOf<Pair<Int, Channel>>()
    var inf: String? = null
    for (raw in text.lineSequence()) {
        val l = raw.trim()
        if (l.startsWith("#EXTINF")) inf = l
        else if (l.startsWith("http") && inf != null) {
            fun attr(k: String) = Regex("""$k="([^"]*)"""").find(inf!!)?.groupValues?.get(1)
            val no = attr("tvg-chno")?.toIntOrNull()
            if (no != null && no < 300) out += no to Channel(city, inf.substringAfterLast(',').trim(), attr("tvg-logo"), l, attr("tvg-id"))
            inf = null
        }
    }
    return out.sortedBy { it.first }.map { it.second }
}

private val XMLTV_TIME = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)

/** XMLTV guide → per channel id, programmes overlapping [from, to]. Sport = any <category> containing "sport". */
fun parseXmltv(p: XmlPullParser, ids: Set<String>, from: Long, to: Long): Map<String, List<Prog>> {
    val out = HashMap<String, MutableList<Prog>>()
    var ch: String? = null; var start = 0L; var stop = 0L; var title = ""; var sport = false; var tag = ""
    while (p.next() != XmlPullParser.END_DOCUMENT) {
        when (p.eventType) {
            XmlPullParser.START_TAG -> {
                tag = p.name
                if (tag == "programme") {
                    ch = p.getAttributeValue(null, "channel")?.takeIf { it in ids }
                    if (ch != null) {
                        start = XMLTV_TIME.parse(p.getAttributeValue(null, "start"))!!.time
                        stop = XMLTV_TIME.parse(p.getAttributeValue(null, "stop"))!!.time
                        title = ""; sport = false
                    }
                }
            }
            XmlPullParser.TEXT -> if (ch != null) when (tag) {
                "title" -> if (title.isEmpty()) title = p.text.trim()
                "category" -> if (p.text.contains("sport", ignoreCase = true)) sport = true
            }
            XmlPullParser.END_TAG -> {
                if (p.name == "programme" && ch != null && stop >= from && start <= to) out.getOrPut(ch) { mutableListOf() } += Prog(start, stop, title, sport)
                if (p.name == "programme") ch = null
                tag = ""
            }
        }
    }
    return out
}

/** Compact cache format for a city's guide: {"ch": {id: [[startMs, stopMs, title, sport0/1], ...]}} */
fun guideToJson(g: Map<String, List<Prog>>) = JSONObject().put("ch", JSONObject().apply {
    for ((id, ps) in g) put(id, JSONArray(ps.map { JSONArray(listOf(it.start, it.stop, it.title, if (it.sport) 1 else 0)) }))
}).toString()

/** Frigate's /api/config → enabled camera names. */
fun frigateCameras(configJson: String): List<String> {
    val cams = JSONObject(configJson).getJSONObject("cameras")
    return cams.keys().asSequence().filter { cams.getJSONObject(it).optBoolean("enabled", true) }.toList().sorted()
}
