package app.cartv

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.util.Xml
import android.widget.EditText
import android.widget.Toast
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

data class Channel(val city: String, val name: String, val logo: String?, val url: String, val id: String? = null)
data class Prog(val start: Long, val stop: Long, val title: String, val sport: Boolean)

/** Cached guide (see guideToJson): {"ch": {id: [[startMs, stopMs, title, sport0/1], ...]}} */
fun parseGuide(text: String): Map<String, List<Prog>> {
    val ch = JSONObject(text).getJSONObject("ch")
    return ch.keys().asSequence().associateWith { id ->
        val a = ch.getJSONArray(id)
        (0 until a.length()).map { a.getJSONArray(it).let { p -> Prog(p.getLong(0), p.getLong(1), p.getString(2), p.getInt(3) == 1) } }
    }
}

/**
 * Car TV: pick a city (or Sport), tap a channel, it plays full screen. Android Auto shows this on the car display only
 * when parked. Channel list + guide come from i.mjh.nz (see Sources) and are cached for when there is no internet.
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(4)
    private val logos = HashMap<String, Bitmap?>()
    private val prefs by lazy { getSharedPreferences("tv", MODE_PRIVATE) }
    private fun cityCache(city: String) = File(filesDir, "city-$city.m3u")
    private fun guideCache(city: String) = File(filesDir, "guide-$city.json")
    private val guides = HashMap<String, Map<String, List<Prog>>>() // per city
    private val frigate get() = prefs.getString("frigate", BuildConfig.FRIGATE_URL)!!.trim().trimEnd('/')
    private val hm = SimpleDateFormat("h:mm a", Locale.getDefault())

    private lateinit var cities: LinearLayout
    private lateinit var grid: GridLayout
    private lateinit var status: TextView
    private lateinit var playerView: PlayerView
    private lateinit var playerBar: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var overlay: LinearLayout
    private lateinit var overlayText: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var overlayButtons: LinearLayout
    private var player: ExoPlayer? = null
    private var channels = listOf<Channel>()
    private val guide get() = guides.values.fold(emptyMap<String, List<Prog>>()) { a, b -> a + b }
    private var playing: Channel? = null
    private var listNote: String? = null
    private val stuck = Runnable { problem("${playing?.name} is taking too long to start. The stream may be down.") }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        val browse = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), 0) }
        // Android Auto draws its own Back (left) and Exit (right) buttons over the top of the app: keep the row clear of them.
        cities = LinearLayout(this)
        browse.addView(FrameLayout(this).apply {
            setPadding(dp(150), 0, dp(150), 0)
            addView(HorizontalScrollView(this@MainActivity).apply { isHorizontalScrollBarEnabled = false; addView(cities) },
                FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        status = TextView(this).apply { setTextColor(Color.LTGRAY); textSize = 17f; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) }
        browse.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        grid = GridLayout(this)
        browse.addView(ScrollView(this).apply { addView(grid) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(browse, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        playerView = PlayerView(this).apply { visibility = View.GONE; setBackgroundColor(Color.BLACK); controllerAutoShow = false }
        root.addView(playerView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        playerTitle = TextView(this).apply { setTextColor(Color.WHITE); textSize = 18f; setPadding(dp(16), 0, 0, 0) }
        playerBar = LinearLayout(this).apply {
            visibility = View.GONE; gravity = Gravity.CENTER; setPadding(dp(150), dp(8), dp(150), dp(8))
            setBackgroundColor(0x88000000.toInt())
            addView(button("◀  Channels") { stop() })
            addView(playerTitle)
        }
        root.addView(playerBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        playerView.setOnClickListener { playerBar.visibility = if (playerBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE }

        // Loading / problem message over the player
        spinner = ProgressBar(this)
        overlayText = TextView(this).apply { setTextColor(Color.WHITE); textSize = 22f; gravity = Gravity.CENTER; setPadding(dp(24), dp(16), dp(24), dp(16)) }
        overlayButtons = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(button("Try again") { playing?.let { play(it) } }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(16) })
            addView(button("Channels") { stop() })
        }
        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; visibility = View.GONE
            addView(spinner); addView(overlayText); addView(overlayButtons)
        }
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(root)
        // Full screen: no phone status bar over the city row (Android Auto has its own bars anyway)
        if (android.os.Build.VERSION.SDK_INT >= 30) window.insetsController?.hide(android.view.WindowInsets.Type.statusBars())
        load()
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; textSize = 18f; setTextColor(Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(0xFF333333.toInt()) }
        setPadding(dp(20), 0, dp(20), 0); minHeight = dp(52)
        setOnClickListener { onClick() }
    }

    private fun fetch(url: String) = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 15000
        c.inputStream.bufferedReader().readText()
    }.getOrNull()

    private fun load() {
        channels = Sources.CITIES.flatMap { c -> cityCache(c).takeIf { it.exists() }?.let { parseCity(it.readText(), c) } ?: emptyList() }
        if (channels.isEmpty()) status.text = "Loading channels…" else { listNote = "Updating…"; show() }
        io.execute {
            val fresh = Sources.CITIES.map { c -> io.submit<Pair<String, String?>> { c to fetch(Sources.cityList(c))?.takeIf { parseCity(it, c).isNotEmpty() } } }.map { it.get() }
            fresh.forEach { (c, text) -> text?.let { cityCache(c).writeText(it) } }
            val ok = fresh.count { it.second != null }
            main.post {
                channels = Sources.CITIES.flatMap { c -> cityCache(c).takeIf { it.exists() }?.let { parseCity(it.readText(), c) } ?: emptyList() }
                listNote = when {
                    ok > 0 -> null
                    channels.isNotEmpty() -> "No internet right now. Showing the saved channel list."
                    else -> "Couldn't load the channels. Check the phone has internet, then reopen."
                }
                show(); loadGuide(currentCity())
            }
        }
        refreshCameras()
    }

    /** A city's programme guide, cached for 6 hours (Matt's XMLTV is a ~1 MB download per city). */
    private fun loadGuide(city: String?) {
        if (city == null || city !in Sources.CITIES) return
        val cache = guideCache(city)
        if (city !in guides && cache.exists()) runCatching { guides[city] = parseGuide(cache.readText()); if (playing == null) show() }
        if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 6 * 3600_000) return
        val ids = channels.filter { it.city == city }.mapNotNull { it.id }.toSet()
        io.execute {
            val g = runCatching {
                val c = URL(Sources.cityGuide(city)).openConnection() as HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 30000
                GZIPInputStream(c.inputStream).use { input ->
                    val p = Xml.newPullParser(); p.setInput(input, "UTF-8")
                    val now = System.currentTimeMillis()
                    parseXmltv(p, ids, now - 3600_000, now + 36 * 3600_000)
                }
            }.getOrNull()
            if (g != null) { cache.writeText(guideToJson(g)); main.post { guides[city] = g; if (playing == null) show() } }
        }
    }

    // Home cameras from Frigate (set in ⚙): its API lists the cameras, its RTSP restream (port 8554) plays them.
    private fun cameras(): List<Channel> {
        val f = frigate.takeIf { it.startsWith("http") } ?: return emptyList()
        val host = runCatching { URL(f).host }.getOrNull() ?: return emptyList()
        return prefs.getString("cams", "")!!.split(',').filter { it.isNotBlank() }.map { id ->
            Channel(CAMS, id.replace('_', ' ').replaceFirstChar { it.uppercase() }, "$f/api/$id/latest.jpg?h=240", "rtsp://$host:8554/$id")
        }
    }

    private fun refreshCameras() {
        val f = frigate.takeIf { it.startsWith("http") } ?: return
        io.execute {
            fetch("$f/api/config")?.let { runCatching { frigateCameras(it) }.getOrNull() }?.let { cams ->
                prefs.edit().putString("cams", cams.joinToString(",")).apply()
                main.post { if (playing == null) show() }
            }
        }
    }

    private fun settings() {
        val pad = dp(20)
        val addr = EditText(this).apply { hint = "Frigate address, e.g. http://192.168.1.10:5000"; setText(frigate); inputType = InputType.TYPE_TEXT_VARIATION_URI }
        AlertDialog.Builder(this).setTitle("Settings")
            .setMessage("Home cameras: enter your Frigate NVR's address (its port 5000 API). Leave blank to hide Cameras. They play when the phone can reach home (home Wi-Fi or VPN).")
            .setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, 0, pad, 0); addView(addr) })
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("frigate", addr.text.toString().trim()).putString("cams", "").apply()
                show(); refreshCameras()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun currentCity(): String? = prefs.getString("city", null) ?: Sources.CITIES.first()

    // "My channels": streams the user adds themselves, saved on the phone only.
    private fun mine(): List<Channel> = runCatching {
        val a = JSONArray(prefs.getString("mine", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Channel(MINE, o.getString("name"), null, o.getString("url")) } }
    }.getOrDefault(emptyList())

    private fun saveMine(list: List<Channel>) = prefs.edit().putString("mine",
        JSONArray(list.map { JSONObject().put("name", it.name).put("url", it.url) }).toString()).apply()

    private fun addChannel() {
        val pad = dp(20)
        val name = EditText(this).apply { hint = "Name"; inputType = InputType.TYPE_CLASS_TEXT }
        val url = EditText(this).apply { hint = "Stream address (https://…m3u8)"; inputType = InputType.TYPE_TEXT_VARIATION_URI }
        AlertDialog.Builder(this).setTitle("Add a channel")
            .setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, 0, pad, 0); addView(name); addView(url) })
            .setPositiveButton("Add") { _, _ ->
                val n = name.text.toString().trim(); val u = url.text.toString().trim()
                if (n.isEmpty() || !listOf("http://", "https://", "rtsp://").any { u.startsWith(it) })
                    Toast.makeText(this, "Needs a name and an address starting with http, https or rtsp", Toast.LENGTH_LONG).show()
                else { saveMine(mine() + Channel(MINE, n, null, u)); show() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun removeChannel(ch: Channel) = AlertDialog.Builder(this).setTitle("Remove ${ch.name}?")
        .setPositiveButton("Remove") { _, _ -> saveMine(mine().filterNot { it.name == ch.name && it.url == ch.url }); show() }
        .setNegativeButton("Cancel", null).show()

    private fun now(ch: Channel): Prog? {
        val t = System.currentTimeMillis()
        return guide[ch.id]?.firstOrNull { it.start <= t && t < it.stop }
    }

    private fun show() {
        val cams = cameras()
        val all = channels + mine() + cams
        val names = (if (cams.isNotEmpty()) listOf(CAMS) else emptyList()) + channels.map { it.city }.distinct() + MINE
        if (channels.isEmpty() && mine().isEmpty()) { status.text = listNote ?: "No channels" }
        val city = prefs.getString("city", null)?.takeIf { it in names } ?: names.firstOrNull { it != CAMS } ?: names.first()
        // Sport is a tab like the others: it shows sport on now in the last TV city picked, and any other tab turns it off.
        val sport = prefs.getBoolean("sport", false) && city != CAMS && city != MINE
        cities.removeAllViews()
        fun pill(label: String, on: Boolean, click: () -> Unit) = cities.addView(button(label, click).apply {
            (background as GradientDrawable).setColor(if (on) 0xFFD97757.toInt() else 0xFF333333.toInt())
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        pill("⚽ Sport", sport) {
            val tv = prefs.getString("tvcity", null)?.takeIf { it in names } ?: names.first { it != CAMS }
            prefs.edit().putBoolean("sport", true).putString("city", tv).apply(); show(); loadGuide(tv)
        }
        for (c in names) pill(if (c == CAMS) "📷 $c" else c, c == city && !sport) {
            prefs.edit().putBoolean("sport", false).putString("city", c).apply()
            if (c != CAMS && c != MINE) prefs.edit().putString("tvcity", c).apply()
            show(); loadGuide(c)
        }
        pill("⚙", false) { settings() }

        val inCity = all.filter { it.city == city }
        val shown = if (sport && city != MINE && city != CAMS) inCity.filter { now(it)?.sport == true } else inCity
        status.text = listNote ?: when {
            city == CAMS -> "Live from home. Needs home Wi-Fi or a VPN."
            sport && guides[city] == null -> "Loading the programme guide…"
            city == MINE -> if (inCity.isEmpty()) "Add your own streams with ＋. They're saved on this phone only." else "Tap to play · hold to remove"
            !sport -> "$city · tap a channel"
            guide.isEmpty() -> "No programme guide yet, so sport can't be picked out. Check the phone has internet."
            shown.isNotEmpty() -> "Sport on now in $city"
            else -> {
                val t = System.currentTimeMillis()
                val next = inCity.flatMap { ch -> guide[ch.id].orEmpty().filter { it.sport && it.start > t }.map { ch to it } }.minByOrNull { it.second.start }
                "No sport on right now in $city." + (next?.let { (ch, p) -> " Next: ${p.title} on ${ch.name} at ${hm.format(Date(p.start))}" } ?: "")
            }
        }
        val cols = maxOf(3, resources.displayMetrics.widthPixels / dp(170))
        grid.removeAllViews(); grid.columnCount = cols
        val w = (resources.displayMetrics.widthPixels - dp(24)) / cols
        for (ch in shown) grid.addView(tile(ch), GridLayout.LayoutParams().apply { width = w; height = dp(150) })
        if (city == MINE) grid.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(TextView(this@MainActivity).apply { text = "＋"; textSize = 48f; setTextColor(Color.WHITE); gravity = Gravity.CENTER })
            addView(TextView(this@MainActivity).apply { text = "Add channel"; textSize = 16f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER })
            setOnClickListener { addChannel() }
        }, GridLayout.LayoutParams().apply { width = w; height = dp(150) })
    }

    private fun tile(ch: Channel) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(6), dp(6), dp(6), dp(6))
        val img = ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        addView(img, LinearLayout.LayoutParams(MATCH_PARENT, dp(72)))
        addView(TextView(this@MainActivity).apply { text = ch.name; setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER; maxLines = 1 })
        now(ch)?.let { p ->
            addView(TextView(this@MainActivity).apply { text = p.title; setTextColor(if (p.sport) 0xFFF0A07A.toInt() else Color.GRAY); textSize = 13f; gravity = Gravity.CENTER; maxLines = 1 })
        }
        setOnClickListener { play(ch) }
        if (ch.city == MINE) setOnLongClickListener { removeChannel(ch); true }
        ch.logo?.let { logo(it, img) }
    }

    private fun logo(url: String, into: ImageView) {
        if (logos.containsKey(url) && !url.contains("/latest.jpg")) { into.setImageBitmap(logos[url]); return }
        io.execute {
            val bmp = runCatching { URL(url).openStream().use { BitmapFactory.decodeStream(it) } }.getOrNull()
            main.post { logos[url] = bmp; into.setImageBitmap(bmp) }
        }
    }

    private fun overlay(text: String, loading: Boolean) {
        overlay.visibility = View.VISIBLE; overlayText.text = text
        spinner.visibility = if (loading) View.VISIBLE else View.GONE
        overlayButtons.visibility = if (loading) View.GONE else View.VISIBLE
    }

    private fun problem(text: String) { main.removeCallbacks(stuck); overlay(text, loading = false); playerBar.visibility = View.VISIBLE }

    private fun play(ch: Channel) {
        playing = ch
        val p = player ?: ExoPlayer.Builder(this).build().also { np ->
            player = np; playerView.player = np
            np.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) { main.removeCallbacks(stuck); overlay.visibility = View.GONE }
                    if (state == Player.STATE_BUFFERING && overlay.visibility != View.VISIBLE) overlay("Loading ${playing?.name}…", loading = true)
                }
                override fun onPlayerError(error: PlaybackException) {
                    val why = when (error.errorCode) {
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                            if (playing?.city == CAMS) "Can't reach home. Is your VPN on?" else "No internet connection."
                        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "The broadcaster's stream isn't available right now."
                        else -> error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
                    }
                    problem("${playing?.name} isn't playing. $why")
                }
            })
        }
        overlay("Loading ${ch.name}…", loading = true)
        main.removeCallbacks(stuck); main.postDelayed(stuck, 20_000)
        val item = MediaItem.fromUri(ch.url)
        // RTSP over TCP: UDP often fails over VPNs and mobile networks
        if (ch.url.startsWith("rtsp")) p.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).createMediaSource(item))
        else p.setMediaItem(item)
        p.prepare(); p.playWhenReady = true
        playerTitle.text = now(ch)?.let { "${ch.name} · ${it.title}" } ?: ch.name
        playerView.visibility = View.VISIBLE; playerBar.visibility = View.VISIBLE
        main.postDelayed({ if (player?.isPlaying == true) playerBar.visibility = View.GONE }, 4000)
    }

    private fun stop() {
        playing = null
        main.removeCallbacks(stuck)
        player?.release(); player = null; playerView.player = null
        playerView.visibility = View.GONE; playerBar.visibility = View.GONE; overlay.visibility = View.GONE
        show() // refresh "now" titles
    }

    @Deprecated("Back returns from the player to the channel grid")
    override fun onBackPressed() { if (playing != null) stop() else super.onBackPressed() }

    override fun onStop() { super.onStop(); val ch = playing; stop(); playing = ch }
    override fun onStart() { super.onStart(); playing?.let { play(it) } }

    companion object {
        const val MINE = "My channels"
        const val CAMS = "Cameras"
    }
}
