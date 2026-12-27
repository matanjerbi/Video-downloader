package com.matan.tfos

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class Cancelled : Exception()

object Queue {
    val stop: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile var ffmpeg: Pair<String, Process>? = null

    fun add(c: Context, item: Item) {
        Store.add(item)
        wake(c)
    }

    fun download(c: Context, url: String, quality: String, info: Info? = null): String {
        val i = Item(
            UUID.randomUUID().toString(), "download", url, info?.title ?: "סרטון מ${Site.of(url).label}", quality,
            thumb = info?.thumb ?: "", caption = info?.caption ?: "",
        )
        add(c, i)
        return i.id
    }

    fun retry(c: Context, id: String) {
        stop.remove(id)
        Store.update(id, true) { it.copy(status = Status.WAITING, error = "", detail = "", progress = 0f, stage = "ממתין בתור") }
        wake(c)
    }

    fun cancel(id: String) {
        stop.add(id)
        if (Store.get(id)?.status == Status.WAITING) {
            Store.update(id, true) { it.copy(status = Status.CANCELLED) }
        } else {
            ffmpeg?.takeIf { it.first == id }?.second?.destroy()
            Engine.scope.launch { YoutubeDL.destroyProcessById(id) }
        }
    }

    private fun wake(c: Context) = ContextCompat.startForegroundService(c, Intent(c, WorkService::class.java))
}

class WorkService : Service() {
    private var job: Job? = null
    private var lastNote = 0L
    private val notes by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, note("מתחיל", 0f), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (job?.isActive != true) job = Engine.scope.launch { loop() }
        return START_NOT_STICKY
    }

    private suspend fun loop() {
        val wl = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tfos:work")
        wl.acquire(3 * 3600_000L)
        try {
            val s = Engine.state.first { it != Engine.State.Loading }
            while (true) {
                val next = Store.items.value.lastOrNull { it.status == Status.WAITING } ?: break
                if (s is Engine.State.Broken) {
                    Store.update(next.id, true) { it.copy(status = Status.FAILED, error = "מנוע ההורדה לא עלה: ${s.why}") }
                    continue
                }
                run(next)
            }
        } finally {
            if (wl.isHeld) wl.release()
            job = null
            // An item added in the last moment has already called onStartCommand; pick it up here.
            if (Store.items.value.any { it.status == Status.WAITING }) job = Engine.scope.launch { loop() }
            else { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }
    }

    private suspend fun run(start: Item) {
        val id = start.id
        val dir = File(cacheDir, "jobs/$id").apply { deleteRecursively(); mkdirs() }
        Store.update(id) { it.copy(status = Status.RUNNING, stage = "מתחבר") }
        try {
            if (start.kind == "download") {
                try {
                    download(start, dir)
                } catch (e: com.yausername.youtubedl_android.YoutubeDLException) {
                    if (id in Queue.stop || !Engine.unknown(e, start.source)) throw e
                    show(id, 0f, "מעדכן את המנוע ומנסה שוב")
                    if (!Engine.refreshed() || id in Queue.stop) throw e
                    File(dir, "out").deleteRecursively()
                    download(start, dir)
                }
            } else Tools.run(this, start, dir) { p, s -> show(id, p, s) }
            if (id in Queue.stop) throw Cancelled()
            val out = File(dir, "out").listFiles().orEmpty()
                .filter { it.length() > 0 && it.extension !in setOf("part", "ytdl", "json", "temp") }.sortedBy { it.name }
            check(out.isNotEmpty()) { "no video file was produced" }
            show(id, 1f, "שומר לגלריה")
            val title = Store.get(id)?.title ?: start.title
            val uris = out.mapIndexed { n, f ->
                Gallery.publish(this, f, if (out.size > 1) "$title ${n + 1}" else title).toString()
            }
            Store.update(id, true) { it.copy(status = Status.DONE, files = uris, stage = "", progress = 1f, time = System.currentTimeMillis()) }
            android.util.Log.i("TFOS", "DONE ${start.kind} ${start.source} -> ${out.map { it.name + ":" + it.length() }}")
            done(id, title, "נשמר בגלריה")
        } catch (e: Throwable) {
            if (id in Queue.stop || e is Cancelled || e is YoutubeDL.CanceledException) {
                Store.update(id, true) { it.copy(status = Status.CANCELLED, stage = "") }
            } else {
                val why = if (start.kind == "download") Engine.explain(e, start.source) else {
                    android.util.Log.w("TFOS", "tool ${start.kind}", e)
                    e.message?.takeIf { it.startsWith("!") }?.drop(1) ?: "העיבוד נכשל. ייתכן שהקובץ פגום או שאין מספיק מקום"
                }
                Store.update(id, true) { it.copy(status = Status.FAILED, error = why, detail = (e.message ?: e.toString()).trim().takeLast(1500), stage = "") }
                done(id, Store.get(id)?.title ?: start.title, why)
            }
        } finally {
            Queue.stop.remove(id)
            dir.deleteRecursively()
        }
    }

    private suspend fun download(i: Item, dir: File) {
        // Quick share arrives without details, so fetch them first; the download itself does not depend on it.
        if (i.thumb.isBlank() && i.caption.isBlank()) {
            show(i.id, 0f, "קורא פרטים")
            runCatching { Engine.inspect(i.source) }.onSuccess { n ->
                Store.update(i.id, true) { it.copy(title = n.title, thumb = n.thumb, caption = n.caption) }
            }
            if (i.id in Queue.stop) throw Cancelled()
        }
        // Some mirrors (TikTok's mostly) answer with an empty body, so a hollow result moves on to another source.
        val sources = listOf(null, "b[format_id\$=-0]/b", "w[vcodec!=none][acodec!=none]/w")
        for ((n, forced) in sources.withIndex()) {
            val last = n == sources.lastIndex
            try {
                fetch(i, dir, forced)
                if (File(dir, "out").listFiles().orEmpty().any { it.length() > 4096 }) break
                android.util.Log.w("TFOS", "empty file, source $n ${i.source}")
                if (last) error("the site returned an empty file")
            } catch (e: com.yausername.youtubedl_android.YoutubeDLException) {
                val m = e.message ?: ""
                if (last || !("Postprocessing" in m || "file is empty" in m || "Invalid data" in m)) throw e
            }
            if (i.id in Queue.stop) throw Cancelled()
            File(dir, "out").deleteRecursively()
            show(i.id, 0f, "מנסה מקור אחר")
        }
    }

    private suspend fun fetch(i: Item, dir: File, forced: String?) = Engine.using {
        val r = Engine.request(i.source, dir)
        r.addOption("-o", File(dir, "out").path + "/%(autonumber)03d_%(id).40B.%(ext)s")
        val sort = when (i.quality) {
            "max" -> "res,fps"
            "720", "480" -> "res:${i.quality},vcodec:h264,acodec:aac"
            else -> "vcodec:h264,res,acodec:aac"
        }
        if (i.quality == "mp3") {
            r.addOption("-f", forced ?: "ba/b"); r.addOption("-x"); r.addOption("--audio-format", "mp3"); r.addOption("--audio-quality", "0")
        } else {
            r.addOption("-f", forced ?: "bv*+ba/b")
            if (forced == null) r.addOption("-S", sort)
            r.addOption("--merge-output-format", if (i.quality == "max") "mp4/mkv" else "mp4")
        }
        YoutubeDL.execute(r, i.id) { p, eta, line ->
            val stage = when {
                "[Merger]" in line -> "מחבר תמונה וסאונד"
                "[ExtractAudio]" in line -> "ממיר ל-MP3"
                "[download]" in line && eta > 0 -> "מוריד, עוד ${clock(eta.toInt())}"
                else -> "מוריד"
            }
            show(i.id, (p / 100f).coerceIn(0f, 1f), stage)
        }
    }

    private fun show(id: String, p: Float, stage: String) {
        Store.update(id) { it.copy(progress = p, stage = stage) }
        val now = System.currentTimeMillis()
        if (now - lastNote > 700) {
            lastNote = now
            notes.notify(1, note(Store.get(id)?.title ?: "", p, stage))
        }
    }

    private fun open() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).putExtra("tab", 1),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun note(t: String, p: Float, stage: String = ""): Notification =
        NotificationCompat.Builder(this, "work").setSmallIcon(R.drawable.ic_note).setContentTitle(t).setContentText(stage)
            .setProgress(100, (p * 100).toInt(), p <= 0f).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open()).build()

    private fun done(id: String, t: String, s: String) = notes.notify(
        id.hashCode(),
        NotificationCompat.Builder(this, "done").setSmallIcon(R.drawable.ic_note).setContentTitle(t).setContentText(s)
            .setStyle(NotificationCompat.BigTextStyle().bigText(s)).setAutoCancel(true).setContentIntent(open()).build(),
    )
}

/** ffmpeg jobs on a video that is already on the phone. */
object Tools {
    fun seconds(c: Context, uri: Uri): Double = MediaMetadataRetriever().let { m ->
        try {
            m.setDataSource(c, uri)
            (m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull() ?: 0.0) / 1000
        } catch (e: Exception) { 0.0 } finally { m.release() }
    }

    fun run(c: Context, i: Item, dir: File, show: (Float, String) -> Unit) {
        val uri = Uri.parse(i.source)
        val src = File(dir, "in")
        show(0f, "קורא את הקובץ")
        (c.contentResolver.openInputStream(uri) ?: error("!הקובץ המקורי כבר לא קיים")).use { s -> src.outputStream().use { s.copyTo(it, 1 shl 16) } }
        val out = File(dir, "out").apply { mkdirs() }
        val total = seconds(c, uri)
        val from = i.startMs.coerceAtLeast(0) / 1000.0
        val len = if (i.endMs > i.startMs) i.endMs / 1000.0 - from else (total - from).coerceAtLeast(0.1)
        val cut = listOf("-ss", sec(from), "-t", sec(len), "-i", src.path)
        val aac = listOf("-c:a", "aac", "-b:a", "128k")
        when (i.kind) {
            "mp3" -> exec(c, i.id, cut + listOf("-vn", "-c:a", "libmp3lame", "-q:a", "2", "$out/a.mp3"), len) { show(it, "ממיר ל-MP3") }
            "trim" -> exec(c, i.id, cut + listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p") + aac + listOf("-movflags", "+faststart", "$out/a.mp4"), len) { show(it, "חותך") }
            "gif" -> exec(
                c, i.id,
                listOf("-ss", sec(from), "-t", sec(minOf(len, 15.0)), "-i", src.path, "-filter_complex",
                    "fps=12,scale=w='min(420,iw)':h=-2:flags=lanczos,split[a][b];[a]palettegen=max_colors=128[p];[b][p]paletteuse=dither=bayer:bayer_scale=4", "$out/a.gif"),
                minOf(len, 15.0),
            ) { show(it, "יוצר GIF") }
            "compress" -> {
                // Aim below 16 MB: 15.2 MB total, minus sound.
                val kbps = (15.2 * 8 * 1024 * 1.024 / len - 72).toInt()
                if (kbps < 90) error("!הסרטון ארוך מדי ל-16MB. חתוך אותו קודם")
                val side = when { kbps > 1400 -> 720; kbps > 500 -> 480; else -> 360 }
                // Never spend more bits than the original had, or a small file would grow.
                val had = (src.length() * 8 / 1000 / total.coerceAtLeast(0.1)).toInt()
                if (i.endMs < 0 && src.length() < 15_500_000) error("!הסרטון כבר קטן מ-16MB, אפשר לשלוח אותו כמו שהוא")
                val rate = minOf(kbps, 3500, had.coerceAtLeast(150))
                exec(
                    c, i.id,
                    cut + listOf("-vf", "scale='if(gt(iw,ih),-2,min($side,iw))':'if(gt(iw,ih),min($side,ih),-2)'",
                        "-c:v", "libx264", "-preset", "veryfast", "-pix_fmt", "yuv420p", "-b:v", "${rate}k", "-maxrate", "${rate}k", "-bufsize", "${rate * 2}k",
                        "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart", "$out/a.mp4"),
                    len,
                ) { show(it, "דוחס") }
            }
            else -> error("unknown tool ${i.kind}")
        }
        src.delete()
    }

    private fun sec(v: Double) = "%.3f".format(java.util.Locale.US, v)

    private val time = Regex("""time=(\d+):(\d+):(\d+)""")

    private fun exec(c: Context, id: String, args: List<String>, len: Double, show: (Float) -> Unit) {
        val pk = File(c.noBackupFilesDir, "youtubedl-android/packages")
        val bin = File(c.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val pb = ProcessBuilder(listOf(bin.path, "-y", "-hide_banner", "-nostdin") + args).redirectErrorStream(true)
        pb.environment()["LD_LIBRARY_PATH"] = "$pk/python/usr/lib:$pk/ffmpeg/usr/lib"
        pb.environment()["TMPDIR"] = c.cacheDir.path
        val p = pb.start()
        Queue.ffmpeg = id to p
        val tail = ArrayDeque<String>()
        try {
            // ffmpeg ends its progress lines with \r, which readLine also treats as a line end.
            p.inputStream.bufferedReader().forEachLine { l ->
                tail.addLast(l); if (tail.size > 12) tail.removeFirst()
                time.find(l)?.destructured?.let { (h, m, s) ->
                    show(((h.toInt() * 3600 + m.toInt() * 60 + s.toInt()) / len).toFloat().coerceIn(0f, 1f))
                }
            }
        } catch (e: java.io.IOException) {
            if (id !in Queue.stop) throw e
        }
        val code = p.waitFor()
        Queue.ffmpeg = null
        if (id in Queue.stop) throw Cancelled()
        if (code != 0) error("ffmpeg $code: ${tail.joinToString("\n")}")
    }
}

fun clock(s: Int): String =
    if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
