package com.matan.tfos

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).apply {
            createNotificationChannel(NotificationChannel("work", "הורדות פעילות", NotificationManager.IMPORTANCE_LOW))
            createNotificationChannel(NotificationChannel("done", "הורדות שהסתיימו", NotificationManager.IMPORTANCE_DEFAULT))
        }
        Store.load(this)
        Engine.start(this)
    }
}

/** Sites with their own name and colour; anything else is shown by host name. */
enum class Site(val label: String, val color: Long, val hosts: List<String>, val login: String?) {
    INSTAGRAM("אינסטגרם", 0xFFE4508F, listOf("instagram.com"), "https://www.instagram.com/accounts/login/"),
    TIKTOK("טיקטוק", 0xFF4FE0DC, listOf("tiktok.com"), "https://www.tiktok.com/login"),
    FACEBOOK("פייסבוק", 0xFF6FA2FF, listOf("facebook.com", "fb.watch"), "https://m.facebook.com/login"),
    YOUTUBE("יוטיוב", 0xFFFF6B5E, listOf("youtube.com", "youtu.be"), null),
    X("X", 0xFFE6E6E6, listOf("x.com", "twitter.com"), "https://x.com/i/flow/login"),
    OTHER("אתר אחר", 0xFFB6C7C0, emptyList(), null);

    companion object {
        fun of(url: String): Site {
            val h = host(url)
            return entries.firstOrNull { s -> s.hosts.any { h == it || h.endsWith(".$it") } } ?: OTHER
        }
        fun host(url: String) = (Uri.parse(url).host ?: "").lowercase().removePrefix("www.")
    }
}

object Links {
    private val re = Regex("""https?://[^\s<>"'\u200e\u200f]+""")
    fun find(text: String): List<String> =
        re.findAll(text).map { it.value.trimEnd('.', ',', ')', ']', '!', '?', ';') }.distinct().toList()
}

object Quality {
    val all = listOf("h264" to "מומלץ", "max" to "מקסימום", "720" to "720p", "480" to "קטן", "mp3" to "רק סאונד")
    fun label(id: String) = all.firstOrNull { it.first == id }?.second ?: id
}

enum class Status { WAITING, RUNNING, DONE, FAILED, CANCELLED }

data class Item(
    val id: String,
    val kind: String,               // download / mp3 / gif / compress / trim
    val source: String,             // web link or content uri
    val title: String,
    val quality: String = "h264",
    val startMs: Long = -1,
    val endMs: Long = -1,
    val thumb: String = "",
    val caption: String = "",
    val status: Status = Status.WAITING,
    val progress: Float = 0f,
    val stage: String = "ממתין בתור",
    val error: String = "",
    val detail: String = "",        // the engine's own words, for finding out what broke
    val files: List<String> = emptyList(),
    val time: Long = System.currentTimeMillis(),
) {
    val active get() = status == Status.WAITING || status == Status.RUNNING

    fun json(): JSONObject = JSONObject().put("id", id).put("kind", kind).put("source", source).put("title", title)
        .put("quality", quality).put("startMs", startMs).put("endMs", endMs).put("thumb", thumb).put("caption", caption)
        .put("status", status.name).put("error", error).put("detail", detail).put("files", JSONArray(files)).put("time", time)

    companion object {
        fun parse(o: JSONObject): Item {
            val st = Status.valueOf(o.getString("status"))
            val cut = st == Status.WAITING || st == Status.RUNNING
            val f = o.getJSONArray("files")
            return Item(
                o.getString("id"), o.getString("kind"), o.getString("source"), o.getString("title"),
                o.optString("quality", "h264"), o.optLong("startMs", -1), o.optLong("endMs", -1),
                o.optString("thumb"), o.optString("caption"),
                if (cut) Status.FAILED else st, 0f, "",
                if (cut) "ההורדה נקטעה כשהאפליקציה נסגרה" else o.optString("error"),
                o.optString("detail"), (0 until f.length()).map { f.getString(it) }, o.optLong("time"),
            )
        }
    }
}

object Store {
    val items = MutableStateFlow<List<Item>>(emptyList())
    private lateinit var file: File
    private val lock = Any()

    fun load(c: Context) {
        file = File(c.filesDir, "items.json")
        runCatching {
            val a = JSONArray(file.readText())
            items.value = (0 until a.length()).map { Item.parse(a.getJSONObject(it)) }
        }
    }

    private fun save() = runCatching {
        val a = JSONArray()
        items.value.take(500).forEach { a.put(it.json()) }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(file)
    }

    fun add(i: Item) = synchronized(lock) { items.value = listOf(i) + items.value; save(); Unit }
    fun remove(id: String) = remove(setOf(id))
    fun remove(ids: Set<String>) = synchronized(lock) { items.value = items.value.filter { it.id !in ids }; save(); Unit }

    fun update(id: String, persist: Boolean = false, f: (Item) -> Item) = synchronized(lock) {
        items.value = items.value.map { if (it.id == id) f(it) else it }
        if (persist) save()
    }

    fun get(id: String) = items.value.firstOrNull { it.id == id }
}

data class Info(
    val url: String, val title: String, val author: String, val thumb: String,
    val caption: String, val seconds: Int, val count: Int, val maxHeight: Int,
)

object Engine {
    sealed interface State {
        data object Loading : State
        data object Ready : State
        data class Broken(val why: String) : State
    }

    val state = MutableStateFlow<State>(State.Loading)
    val version = MutableStateFlow("")
    val updating = MutableStateFlow(false)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Runs share the permits; an update takes all of them, so it never replaces yt-dlp mid-run. */
    private const val PERMITS = 4
    private val permits = Semaphore(PERMITS)
    private val updateLock = Mutex()
    suspend fun <T> using(f: suspend () -> T): T = permits.withPermit { f() }
    private suspend fun <T> alone(f: suspend () -> T): T = updateLock.withLock {
        var got = 0
        try {
            repeat(PERMITS) { permits.acquire(); got++ }
            f()
        } finally {
            repeat(got) { permits.release() }
        }
    }
    private lateinit var app: Context

    fun start(c: Context) {
        app = c.applicationContext
        scope.launch {
            try {
                YoutubeDL.init(app)
                FFmpeg.init(app)
                state.value = State.Ready
                version.value = YoutubeDL.versionName(app) ?: ""
                File(app.cacheDir, "jobs").deleteRecursively()
                val last = prefs().getLong("updated", 0)
                if (System.currentTimeMillis() - last > 24 * 3600_000L) update()
            } catch (e: Throwable) {
                android.util.Log.e("TFOS", "init", e)
                state.value = State.Broken(e.message ?: e.toString())
            }
        }
    }

    fun prefs() = app.getSharedPreferences("tfos", Context.MODE_PRIVATE)!!

    /** Fetches the newest yt-dlp and goes back to the bundled one if it does not run. */
    suspend fun update(): String {
        updating.value = true
        try {
            return alone {
                val r = try {
                    YoutubeDL.updateYoutubeDL(app, YoutubeDL.UpdateChannel.NIGHTLY)
                } catch (e: Exception) {
                    // GitHub limits its API per address, which mobile networks share; the plain download link is not limited.
                    android.util.Log.w("TFOS", "update API: ${e.cause ?: e}")
                    direct()
                    YoutubeDL.UpdateStatus.DONE
                }
                val ok = runCatching {
                    YoutubeDL.execute(YoutubeDLRequest(emptyList<String>()).addOption("--version"), null, null).out.trim()
                }
                if (ok.isFailure) {
                    val dir = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp")
                    dir.deleteRecursively()
                    YoutubeDL.init_ytdlp(app, dir)
                    prefs().edit().putLong("updated", System.currentTimeMillis()).apply()
                    return@alone "העדכון החדש לא רץ, חזרתי לגרסה המקורית"
                }
                version.value = ok.getOrThrow()
                prefs().edit().putLong("updated", System.currentTimeMillis()).apply()
                if (r == YoutubeDL.UpdateStatus.DONE) "המנוע עודכן" else "המנוע כבר מעודכן"
            }
        } catch (e: Exception) {
            android.util.Log.w("TFOS", "update", e)
            return "העדכון נכשל. בדוק חיבור לאינטרנט ונסה שוב"
        } finally {
            updating.value = false
        }
    }

    /** True when the engine was refreshed and a failed download deserves another try. */
    suspend fun refreshed(): Boolean {
        if (System.currentTimeMillis() - prefs().getLong("updated", 0) < 3600_000L) return false
        val before = version.value
        update()
        return version.value != before
    }

    private fun direct() {
        val tmp = File(app.cacheDir, "yt-dlp.new")
        try {
            val con = java.net.URL("https://github.com/yt-dlp/yt-dlp-nightly-builds/releases/latest/download/yt-dlp").openConnection()
            con.connectTimeout = 15_000; con.readTimeout = 30_000
            con.getInputStream().use { i -> tmp.outputStream().use { i.copyTo(it) } }
            check(tmp.length() > 1_000_000) { "short download" }
            tmp.copyTo(File(app.noBackupFilesDir, "youtubedl-android/yt-dlp/yt-dlp"), overwrite = true)
        } finally { tmp.delete() }
    }

    fun request(url: String, cookieDir: File): YoutubeDLRequest {
        val r = YoutubeDLRequest(url)
        r.addOption("--no-playlist")
        r.addOption("--playlist-end", 30)
        r.addOption("--no-mtime")
        r.addOption("--socket-timeout", 25)
        r.addOption("--retries", 5)
        val saved = Cookies.file(app, Site.of(url))
        if (saved.exists()) {
            // yt-dlp rewrites the jar it is given, so every run gets its own copy.
            cookieDir.mkdirs()
            val copy = File(cookieDir, "cookies.txt")
            saved.copyTo(copy, overwrite = true)
            r.addOption("--cookies", copy.path)
        }
        return r
    }

    suspend fun inspect(url: String): Info = using {
        val dir = File(app.cacheDir, "inspect-${System.nanoTime()}")
        try {
            val r = request(url, dir)
            r.addOption("--dump-single-json")
            r.addOption("--flat-playlist")
            val out = YoutubeDL.execute(r, null, null).out
            val o = JSONObject(out.substring(out.indexOf('{')))
            val entries = o.optJSONArray("entries")
            val first = entries?.optJSONObject(0) ?: o
            val formats = first.optJSONArray("formats") ?: JSONArray()
            val thumbs = first.optJSONArray("thumbnails")
            fun s(k: String): String =
                listOf(o, first).firstNotNullOfOrNull { j -> j.optString(k).takeIf { it.isNotBlank() && it != "null" } } ?: ""
            Info(
                url = url,
                title = nice(s("title"), s("description"), url),
                author = s("uploader").ifBlank { s("channel") },
                thumb = s("thumbnail").ifBlank { thumbs?.optJSONObject(thumbs.length() - 1)?.optString("url") ?: "" },
                caption = s("description"),
                seconds = first.optDouble("duration", 0.0).let { if (it.isNaN()) 0 else it.toInt() },
                count = entries?.length() ?: 1,
                maxHeight = (0 until formats.length()).maxOfOrNull {
                    val f = formats.getJSONObject(it); minOf(f.optInt("height"), f.optInt("width"))
                } ?: 0,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Drops Facebook's view counters and swaps Instagram's "Video by x" for the post's first line. */
    private fun nice(title: String, caption: String, url: String): String {
        val t = title.replace(Regex("""^[\d.,]+[KMB]? (views|reactions)[^|]*\|\s*"""), "").trim()
        val line = caption.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        val generic = t.isBlank() || Regex("^(Video|Post|Reel) by ").containsMatchIn(t)
        return (if (generic && line.isNotEmpty()) line.take(90) else t).ifBlank { "סרטון מ${Site.of(url).label}" }
    }

    /** Failures nobody recognises usually mean the site changed and the engine is behind. */
    fun unknown(e: Throwable, url: String) = explain(e, url).startsWith("ההורדה נכשלה")

    fun explain(e: Throwable, url: String): String {
        val m = (e.message ?: "").lowercase()
        android.util.Log.w("TFOS", "failed $url: ${e.message}")
        val site = Site.of(url)
        val canLogin = site.login != null
        val signedIn = Cookies.file(app, site).exists()
        return when {
            "empty file" in m -> "${site.label} החזיר קובץ ריק. נסה שוב בעוד כמה דקות"
            "drm" in m -> "הסרטון מוגן (DRM) ואי אפשר להוריד אותו"
            "unsupported url" in m -> "לא מצאתי סרטון בקישור הזה"
            listOf("login", "log in", "logged", "cookies", "rate-limit", "sign in", "empty media response", "registered users").any { it in m } ->
                if (signedIn) "${site.label} לא קיבל את ההתחברות, או שאין לחשבון גישה לסרטון. התנתק והתחבר מחדש בהגדרות"
                else if (canLogin) "${site.label} דורש חשבון כדי לראות את הסרטון. התחבר בהגדרות ונסה שוב"
                else "${site.label} חוסם כרגע את ההורדה. נסה שוב מאוחר יותר"
            "no video" in m || "no formats" in m -> "אין סרטון בפוסט הזה. תמונות עדיין לא נתמכות"
            "private" in m -> "הסרטון פרטי" + if (canLogin) ". אם יש לך גישה אליו, התחבר בהגדרות" else ""
            "geo" in m || "not available in your country" in m -> "הסרטון חסום לצפייה באזור שלך"
            "removed" in m || "404" in m || "unavailable" in m -> "הסרטון נמחק או לא זמין"
            listOf("resolve", "timed out", "unreachable", "connection").any { it in m } -> "אין חיבור לאתר. בדוק את האינטרנט ונסה שוב"
            "no space" in m || "enospc" in m -> "אין מספיק מקום פנוי בטלפון"
            else -> "ההורדה נכשלה. לחץ כאן לפרטי השגיאה"
        }
    }
}

object Cookies {
    fun file(c: Context, s: Site) = File(File(c.filesDir, "cookies").apply { mkdirs() }, "${s.name}.txt")

    /** Session cookie that exists only after a real sign-in. */
    private val proof = mapOf(
        Site.INSTAGRAM to "sessionid", Site.TIKTOK to "sessionid", Site.FACEBOOK to "c_user", Site.X to "auth_token",
    )

    fun save(c: Context, s: Site): Boolean {
        val host = s.hosts.first()
        val raw = android.webkit.CookieManager.getInstance().getCookie("https://www.$host/") ?: return false
        val pairs = raw.split(';').mapNotNull {
            val i = it.indexOf('=')
            if (i < 1) null else it.substring(0, i).trim() to it.substring(i + 1).trim()
        }
        if (pairs.none { it.first == proof[s] && it.second.isNotBlank() }) return false
        val exp = System.currentTimeMillis() / 1000 + 180L * 24 * 3600
        file(c, s).writeText(
            "# Netscape HTTP Cookie File\n" +
                pairs.joinToString("") { (k, v) -> ".$host\tTRUE\t/\tTRUE\t$exp\t$k\t$v\n" },
        )
        return true
    }

    fun clear(c: Context, s: Site) {
        file(c, s).delete()
        val m = android.webkit.CookieManager.getInstance()
        val url = "https://www.${s.hosts.first()}/"
        m.getCookie(url)?.split(';')?.forEach {
            val k = it.substringBefore('=').trim()
            m.setCookie(url, "$k=; Max-Age=0; Path=/; Domain=.${s.hosts.first()}; Secure")
            m.setCookie(url, "$k=; Max-Age=0; Path=/; Secure")
        }
        m.flush()
    }
}

object Gallery {
    fun mime(f: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: when (f.extension.lowercase()) {
            "mkv" -> "video/x-matroska"
            "m4a" -> "audio/mp4"
            else -> "video/mp4"
        }

    fun publish(c: Context, f: File, name: String): Uri {
        val mime = mime(f)
        val (base, dir) = when {
            mime.startsWith("audio") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "Music/Tfos"
            mime.startsWith("image") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/Tfos"
            else -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/Tfos"
        }
        val clean = name.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").trim().take(70).ifBlank { "video" }
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$clean.${f.extension}")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val r = c.contentResolver
        val uri = r.insert(base, v) ?: error("MediaStore refused the file")
        try {
            (r.openOutputStream(uri) ?: error("no output stream")).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) } }
        } catch (e: Exception) {
            r.delete(uri, null, null); throw e
        }
        r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    fun delete(c: Context, uri: String) { runCatching { c.contentResolver.delete(Uri.parse(uri), null, null) } }
}
