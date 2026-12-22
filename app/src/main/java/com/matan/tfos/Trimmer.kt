package com.matan.tfos

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Shortest piece that can be selected. */
private const val MIN = 300L

fun fine(ms: Long): String = clock((ms / 1000).toInt()) + "." + (ms % 1000 / 100)

/** A video, the playhead and the selected piece. Dragging anything shows the exact frame under it. */
@OptIn(UnstableApi::class)
class TrimState(c: Context, uri: Uri) {
    val player: ExoPlayer = ExoPlayer.Builder(c).build()
    var length by mutableLongStateOf(0L)
    var start by mutableLongStateOf(0L)
    var end by mutableLongStateOf(0L)
    var head by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    var ratio by mutableFloatStateOf(16 / 9f)
    var broken by mutableStateOf(false)
    private var wanted = -1L
    private var stopAtEnd = false

    val whole get() = start <= 0 && end >= length

    init {
        player.setSeekParameters(SeekParameters.EXACT)
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(v: VideoSize) {
                if (v.width > 0 && v.height > 0) ratio = v.width * v.pixelWidthHeightRatio / v.height
            }
            override fun onPlaybackStateChanged(s: Int) {
                if (s == Player.STATE_READY && length == 0L && player.duration != C.TIME_UNSET) {
                    length = player.duration; end = length; show(0)
                }
                if (s == Player.STATE_ENDED && playing) { pause(); show(start) }
            }
            override fun onPlayerError(e: PlaybackException) { broken = true; playing = false }
        })
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
    }

    fun show(ms: Long) { head = ms.coerceIn(0, length); wanted = head }
    fun pause() { player.pause(); playing = false }

    fun toggle() {
        if (playing) return pause()
        if (head >= length - 50) show(start)
        // Inside the selection it previews the cut; outside it just plays on, to look for a new point.
        stopAtEnd = head < end - 50
        flush()
        player.play(); playing = true
    }

    fun moveStart(ms: Long) { start = ms.coerceIn(0, (end - MIN).coerceAtLeast(0)); show(start) }
    fun moveEnd(ms: Long) { end = ms.coerceIn((start + MIN).coerceAtMost(length), length); show(end) }

    /** Marking a point past the other edge drops that edge instead of refusing. */
    fun startHere() { val h = head.coerceAtMost((length - MIN).coerceAtLeast(0)); if (h > end - MIN) end = length; start = h }
    fun endHere() { val h = head.coerceAtLeast(MIN.coerceAtMost(length)); if (h < start + MIN) start = 0; end = h }

    private fun flush() { if (wanted >= 0) { player.seekTo(wanted); wanted = -1 } }

    /** Called every frame. A new seek waits for the previous frame to appear, so scrubbing stays smooth. */
    fun tick() {
        if (playing) {
            head = player.currentPosition.coerceIn(0, length)
            if (stopAtEnd && head >= end) { pause(); show(start) }
        } else if (player.playbackState != Player.STATE_BUFFERING) flush()
    }
}

@Composable
fun rememberTrim(uri: Uri): TrimState {
    val c = LocalContext.current
    val t = remember(uri) { TrimState(c.applicationContext, uri) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(t, owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) t.pause() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o); t.player.release() }
    }
    LaunchedEffect(t) { while (isActive) { withFrameMillis { }; t.tick() } }
    return t
}

@Composable
fun Trimmer(t: TrimState, uri: Uri) {
    val c = LocalContext.current
    val frames = remember(uri) { mutableStateListOf<Bitmap>() }
    LaunchedEffect(uri, t.length) {
        if (t.length <= 0) return@LaunchedEffect
        frames.clear()
        withContext(Dispatchers.IO) {
            val m = MediaMetadataRetriever()
            try {
                m.setDataSource(c, uri)
                for (n in 0 until 9) {
                    if (!isActive) break
                    val at = (t.length * (n + 0.5) / 9 * 1000).toLong()
                    val b = m.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 200, 200) ?: continue
                    withContext(Dispatchers.Main) { frames.add(b) }
                }
            } catch (e: Exception) {
                android.util.Log.w("TFOS", "frames", e)
            } finally { m.release() }
        }
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().height(340.dp).clip(RoundedCornerShape(14.dp)).background(Color.Black).clickable { t.toggle() },
                contentAlignment = Alignment.Center,
            ) {
                val w = minOf(maxWidth, maxHeight * t.ratio)
                AndroidView({ TextureView(it).also(t.player::setVideoTextureView) }, Modifier.size(w, w / t.ratio))
                if (!t.playing) Box(Modifier.size(60.dp).clip(CircleShape).background(Ink.copy(alpha = .72f)), Alignment.Center) {
                    Icon(Icons.Rounded.PlayArrow, "נגן", Modifier.size(38.dp), tint = Mango)
                }
                Text(
                    fine(t.head), Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(RoundedCornerShape(8.dp))
                        .background(Ink.copy(alpha = .8f)).padding(horizontal = 10.dp, vertical = 3.dp), fontSize = 15.sp, color = Cream,
                )
            }
            Strip(t, frames)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        // Laid out right to left, so the end comes first to sit under its own handle.
        Edge("סוף", t.end, Modifier.weight(1f), { t.endHere() }) { t.pause(); t.moveEnd(t.end + it) }
        Edge("התחלה", t.start, Modifier.weight(1f), { t.startHere() }) { t.pause(); t.moveStart(t.start + it) }
    }
}

@Composable
private fun Edge(name: String, at: Long, m: Modifier, here: () -> Unit, nudge: (Long) -> Unit) =
    Column(m.clip(RoundedCornerShape(14.dp)).background(Panel).padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, fontSize = 14.sp, color = Mist)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ nudge(-100) }) { Icon(Icons.Rounded.Remove, "$name, עשירית שנייה אחורה") }
                Text(fine(at), Modifier.widthIn(min = 52.dp), fontSize = 17.sp, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                IconButton({ nudge(100) }) { Icon(Icons.Rounded.Add, "$name, עשירית שנייה קדימה") }
            }
        }
        FilledTonalButton(here, Modifier.fillMaxWidth(), contentPadding = PaddingValues(4.dp), colors = ButtonDefaults.filledTonalButtonColors(containerColor = Line, contentColor = Cream)) {
            Text("$name כאן", fontSize = 15.sp)
        }
    }

private enum class Grab { START, END, HEAD }

@Composable
private fun Strip(t: TrimState, frames: List<Bitmap>) {
    val grip = 20.dp
    BoxWithConstraints(Modifier.fillMaxWidth().height(68.dp).semantics { contentDescription = "ציר הזמן" }) {
        Row(Modifier.fillMaxSize().padding(horizontal = grip, vertical = 6.dp).clip(RoundedCornerShape(4.dp)).background(Panel)) {
            for (n in 0 until 9) Box(Modifier.weight(1f).fillMaxHeight()) {
                frames.getOrNull(n)?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }
        Canvas(
            Modifier.fillMaxSize().pointerInput(t) {
                val g = grip.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val len = t.length
                    if (len <= 0) return@awaitEachGesture
                    down.consume()
                    val inner = size.width - 2 * g
                    fun x(ms: Long) = g + ms.toFloat() / len * inner
                    fun ms(px: Float) = ((px - g) / inner * len).toLong()
                    val p = down.position.x
                    val toStart = abs(p - (x(t.start) - g / 2))
                    val toEnd = abs(p - (x(t.end) + g / 2))
                    val grab = when {
                        minOf(toStart, toEnd) > g * 1.3f -> Grab.HEAD
                        toStart <= toEnd -> Grab.START
                        else -> Grab.END
                    }
                    // Keeps the edge under the finger where it was touched, so it never jumps.
                    val off = when (grab) { Grab.START -> x(t.start) - p; Grab.END -> x(t.end) - p; Grab.HEAD -> 0f }
                    t.pause()
                    when (grab) { Grab.START -> t.show(t.start); Grab.END -> t.show(t.end); Grab.HEAD -> t.show(ms(p)) }
                    while (true) {
                        val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        if (ch.position.x != ch.previousPosition.x) {
                            val v = ms(ch.position.x + off)
                            when (grab) { Grab.START -> t.moveStart(v); Grab.END -> t.moveEnd(v); Grab.HEAD -> t.show(v) }
                        }
                        ch.consume()
                    }
                }
            },
        ) {
            if (t.length <= 0) return@Canvas
            val g = grip.toPx()
            val inner = size.width - 2 * g
            val a = g + t.start.toFloat() / t.length * inner
            val b = g + t.end.toFloat() / t.length * inner
            val pad = 6.dp.toPx()
            drawRect(Ink.copy(alpha = .74f), Offset(g, pad), Size(a - g, size.height - 2 * pad))
            drawRect(Ink.copy(alpha = .74f), Offset(b, pad), Size(size.width - g - b, size.height - 2 * pad))
            val bar = 4.dp.toPx()
            drawRect(Mango, Offset(a - 1, 2.dp.toPx()), Size(b - a + 2, bar))
            drawRect(Mango, Offset(a - 1, size.height - bar - 2.dp.toPx()), Size(b - a + 2, bar))
            for (l in listOf(a - g, b)) {
                drawRoundRect(Mango, Offset(l, 2.dp.toPx()), Size(g, size.height - 4.dp.toPx()), CornerRadius(6.dp.toPx()))
                drawRoundRect(Ink, Offset(l + g / 2 - 1.5.dp.toPx(), size.height / 2 - 9.dp.toPx()), Size(3.dp.toPx(), 18.dp.toPx()), CornerRadius(2.dp.toPx()))
            }
            val h = g + t.head.toFloat() / t.length * inner
            drawRoundRect(Ink, Offset(h - 3.dp.toPx(), 0f), Size(6.dp.toPx(), size.height), CornerRadius(3.dp.toPx()))
            drawRoundRect(Color.White, Offset(h - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), size.height), CornerRadius(2.dp.toPx()))
        }
    }
}
