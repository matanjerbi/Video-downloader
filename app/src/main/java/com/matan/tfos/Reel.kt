package com.matan.tfos

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.isActive

val Item.isVideo get() = status == Status.DONE && files.isNotEmpty() && quality != "mp3" && kind != "mp3" && kind != "gif"

/** What the reel plays: file uris in library order, and where to begin. */
data class ReelStart(val files: List<String>, val first: String)

@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
fun Reel(start: ReelStart, items: List<Item>, close: () -> Unit, edit: (Uri) -> Unit) {
    val owner = remember(items) { items.flatMap { i -> i.files.map { it to i } }.toMap() }
    // Files deleted while watching drop out of the run; new downloads do not shift it.
    val files = start.files.filter { it in owner }
    LaunchedEffect(files.isEmpty()) { if (files.isEmpty()) close() }
    BackHandler { close() }
    val pager = rememberPagerState(start.files.indexOf(start.first).coerceAtLeast(0)) { files.size }
    var ask by remember { mutableStateOf<Item?>(null) }
    // The empty click target keeps touches from reaching the library underneath.
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, null) {}) {
        VerticalPager(pager, Modifier.fillMaxSize(), beyondBoundsPageCount = 1, key = { files.getOrElse(it) { _ -> "gone$it" } }) { n ->
            val f = files.getOrNull(n) ?: return@VerticalPager
            val i = owner[f] ?: return@VerticalPager
            Page(f, i, pager.settledPage == n && ask == null, { edit(Uri.parse(f)) }) { ask = i }
        }
        IconButton(close, Modifier.align(Alignment.TopStart).padding(8.dp).background(Color.Black.copy(alpha = .4f), CircleShape)) { Icon(Icons.Rounded.Close, "סגור", tint = Color.White) }
    }
    ask?.let { i -> ConfirmDelete(listOf(i), { ask = null }) { ask = null } }
}

@OptIn(UnstableApi::class)
@Composable
private fun Page(file: String, item: Item, current: Boolean, edit: () -> Unit, delete: () -> Unit) {
    val c = LocalContext.current
    val view = LocalView.current
    val life = LocalLifecycleOwner.current
    var ratio by remember { mutableFloatStateOf(9 / 16f) }
    var playing by remember { mutableStateOf(false) }
    var broken by remember { mutableStateOf(false) }
    var at by remember { mutableFloatStateOf(0f) }
    var drag by remember { mutableStateOf<Float?>(null) }
    val player = remember(file) {
        ExoPlayer.Builder(c.applicationContext).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            repeatMode = Player.REPEAT_MODE_ONE
            addListener(object : Player.Listener {
                override fun onVideoSizeChanged(v: VideoSize) { if (v.width > 0 && v.height > 0) ratio = v.width * v.pixelWidthHeightRatio / v.height }
                override fun onIsPlayingChanged(on: Boolean) { playing = on }
                override fun onPlayerError(e: PlaybackException) { broken = true }
            })
            setMediaItem(MediaItem.fromUri(file))
            prepare()
        }
    }
    DisposableEffect(player, life) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) player.pause() }
        life.lifecycle.addObserver(o)
        onDispose { life.lifecycle.removeObserver(o); player.release() }
    }
    LaunchedEffect(player, current) {
        if (current) player.play() else { player.pause(); player.seekTo(0) }
    }
    if (current) DisposableEffect(playing) { view.keepScreenOn = playing; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(player, current) {
        while (current && isActive) {
            withFrameMillis { }
            if (player.duration > 0) at = player.currentPosition.toFloat() / player.duration
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { if (player.isPlaying) player.pause() else player.play() }, Alignment.Center) {
        val w = minOf(maxWidth, maxHeight * ratio)
        AndroidView({ TextureView(it).also(player::setVideoTextureView) }, Modifier.size(w, w / ratio))
        if (broken) Text("הסרטון נמחק מהגלריה או שאי אפשר לנגן אותו", color = Color.White, modifier = Modifier.padding(40.dp))
        else if (current && !playing && drag == null) Box(Modifier.size(68.dp).clip(CircleShape).background(Color.Black.copy(alpha = .45f)), Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, "נגן", Modifier.size(44.dp), tint = Color.White)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .75f)))).padding(top = 40.dp),
        ) {
            Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f).padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (item.kind == "download") SiteTag(item.source)
                    var open by remember { mutableStateOf(false) }
                    Text(
                        if (open && item.caption.isNotBlank()) item.caption else item.title, color = Color.White, fontSize = 16.sp, lineHeight = 22.sp,
                        fontWeight = FontWeight.Medium, maxLines = if (open) 12 else 2, overflow = TextOverflow.Ellipsis, style = AnyDir,
                        modifier = Modifier.clickable { open = !open },
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Side(Icons.Rounded.Share, "שתף") { share(c, listOf(file)) }
                    Side(Icons.Rounded.ContentCut, "ערוך", edit)
                    if (item.caption.isNotBlank()) Side(Icons.Rounded.ContentCopy, "טקסט") {
                        c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("caption", item.caption)); c.toast("הטקסט הועתק")
                    }
                    Side(Icons.Rounded.Delete, "מחק", delete)
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(
                    Modifier.fillMaxWidth().height(34.dp).pointerInput(player) {
                        awaitEachGesture {
                            val d = awaitFirstDown(); d.consume()
                            val was = player.isPlaying
                            fun go(x: Float) { val p = (x / size.width).coerceIn(0f, 1f); drag = p; if (player.duration > 0) player.seekTo((p * player.duration).toLong()) }
                            player.pause(); go(d.position.x)
                            while (true) {
                                val ch = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break
                                ch.consume()
                                if (!ch.pressed) break
                                go(ch.position.x)
                            }
                            drag = null
                            if (was) player.play()
                        }
                    },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val p = (drag ?: at).coerceIn(0f, 1f)
                    val h = if (drag != null) 7.dp else 3.dp
                    Box(Modifier.fillMaxWidth().height(h).background(Color.White.copy(alpha = .3f)))
                    Box(Modifier.fillMaxWidth(p).height(h).background(Mango))
                }
            }
        }
    }
}

@Composable
private fun Side(icon: ImageVector, name: String, f: () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = f).padding(horizontal = 8.dp, vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(28.dp), tint = Color.White)
    Text(name, fontSize = 12.sp, color = Color.White)
}
