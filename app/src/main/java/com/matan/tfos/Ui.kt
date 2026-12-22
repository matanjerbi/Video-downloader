package com.matan.tfos

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

val Ink = Color(0xFF0E1F22)
val Panel = Color(0xFF183235)
val Line = Color(0xFF2C4B4E)
val Mango = Color(0xFFFFB03A)
val Cream = Color(0xFFF3EBDD)
val Mist = Color(0xFFA9BFBB)
val Coral = Color(0xFFFF8A73)
/** Post titles come in any language, so each one follows its own direction. */
private val AnyDir = TextStyle(textDirection = TextDirection.Content, textAlign = TextAlign.Start)
val Display = FontFamily(Font(R.font.secular_one))

@Composable
fun TfosTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Mango, onPrimary = Ink, background = Ink, onBackground = Cream, surface = Ink, onSurface = Cream,
            surfaceVariant = Panel, onSurfaceVariant = Mist, outline = Line, error = Coral, secondaryContainer = Panel, onSecondaryContainer = Mango,
            surfaceContainer = Panel, surfaceContainerHigh = Panel,
        ),
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, LocalContentColor provides Cream, content = content)
    }
}

private fun Context.toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

@Composable
fun Root(tab: MutableIntState, shared: MutableState<String>) {
    val items by Store.items.collectAsState()
    var toolUri by remember { mutableStateOf<Uri?>(null) }
    Scaffold(
        containerColor = Ink,
        bottomBar = {
            NavigationBar(containerColor = Panel) {
                listOf(
                    "הורדה" to Icons.Rounded.Download, "ספרייה" to Icons.Rounded.VideoLibrary,
                    "כלים" to Icons.Rounded.ContentCut, "הגדרות" to Icons.Rounded.Settings,
                ).forEachIndexed { n, (t, ic) ->
                    NavigationBarItem(
                        selected = tab.intValue == n, onClick = { tab.intValue = n },
                        icon = {
                            val busy = items.count { it.active }
                            BadgedBox(badge = { if (n == 1 && busy > 0) Badge(containerColor = Mango, contentColor = Ink) { Text("$busy") } }) { Icon(ic, null) }
                        },
                        label = { Text(t) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = Ink, selectedTextColor = Mango, indicatorColor = Mango, unselectedIconColor = Mist, unselectedTextColor = Mist),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab.intValue) {
                0 -> DownloadScreen(shared) { tab.intValue = 1 }
                1 -> LibraryScreen(items) { toolUri = it; tab.intValue = 2 }
                2 -> ToolsScreen(toolUri, { toolUri = it }) { tab.intValue = 1 }
                else -> SettingsScreen()
            }
        }
    }
}

@Composable
private fun Title(t: String) = Text(t, fontFamily = Display, fontSize = 32.sp, color = Cream)

@Composable
private fun Head(t: String) = Text(t, fontFamily = Display, fontSize = 19.sp, color = Cream)

@Composable
private fun Hint(t: String, m: Modifier = Modifier) = Text(t, fontSize = 15.sp, lineHeight = 22.sp, color = Mist, modifier = m)

@Composable
private fun Big(t: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick, Modifier.fillMaxWidth().heightIn(min = 54.dp), enabled, shape = RoundedCornerShape(14.dp),
    colors = ButtonDefaults.buttonColors(disabledContainerColor = Line, disabledContentColor = Mist),
) { Icon(icon, null); Spacer(Modifier.width(10.dp)); Text(t, fontFamily = Display, fontSize = 18.sp) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Picks(all: List<Pair<String, String>>, value: String, set: (String) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { (id, t) ->
            FilterChip(
                selected = id == value, onClick = { set(id) }, label = { Text(t, fontSize = 15.sp) },
                colors = FilterChipDefaults.filterChipColors(containerColor = Ink, labelColor = Cream, selectedContainerColor = Mango, selectedLabelColor = Ink),
            )
        }
    }

@Composable
private fun TimeRange(from: String, to: String, setFrom: (String) -> Unit, setTo: (String) -> Unit) =
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(Triple("מ־ (דקות:שניות)", from, setFrom), Triple("עד", to, setTo)).forEach { (l, v, s) ->
            OutlinedTextField(
                v, { s(it.filter { c -> c.isDigit() || c == ':' }) }, Modifier.weight(1f), label = { Text(l, maxLines = 1) },
                placeholder = { Text(if (s === setFrom) "0:10" else "0:30") }, singleLine = true, isError = parseClock(v) == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text), textStyle = TextStyle(color = Cream, textDirection = TextDirection.Ltr),
            )
        }
    }

private fun rangeOk(a: String, b: String): Boolean {
    val f = parseClock(a) ?: return false
    val t = parseClock(b) ?: return false
    return if (t < 0) f < 0 else t > maxOf(f, 0)
}

// ---------- download ----------

@Composable
private fun DownloadScreen(shared: MutableState<String>, toLibrary: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine by Engine.state.collectAsState()
    var text by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<Info?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var quality by remember { mutableStateOf("h264") }
    var clip by remember { mutableStateOf(false) }
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    val links = Links.find(text)

    fun inspect(url: String) {
        info = null; error = ""; busy = true
        scope.launch {
            try {
                val i = withContext(Dispatchers.IO) { Engine.inspect(url) }
                if (Links.find(text).firstOrNull() == url) info = i
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = Engine.explain(e, url)
            } finally { busy = false }
        }
    }
    LaunchedEffect(shared.value, engine) {
        if (shared.value.isNotBlank() && engine == Engine.State.Ready) {
            text = shared.value; shared.value = ""
            val l = Links.find(text)
            if (l.size == 1) inspect(l[0]) else { info = null; error = if (l.isEmpty()) "אין קישור בטקסט ששיתפת" else "" }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Title("מה תופסים?")
        OutlinedTextField(
            text, { text = it; info = null; error = "" }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
            placeholder = { Text("הדבק קישור, או כמה קישורים יחד", color = Mist) }, shape = RoundedCornerShape(14.dp),
            textStyle = TextStyle(color = Cream, fontSize = 16.sp, textDirection = TextDirection.Content),
            trailingIcon = { if (text.isNotEmpty()) IconButton({ text = ""; info = null; error = "" }) { Icon(Icons.Rounded.Close, "נקה") } },
        )
        when (val e = engine) {
            Engine.State.Loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp); Spacer(Modifier.width(12.dp))
                Hint("מכין את המנוע. בפעם הראשונה זה לוקח כמה שניות")
            }
            is Engine.State.Broken -> Text("מנוע ההורדה לא עלה: ${e.why}", color = Coral)
            Engine.State.Ready -> when {
                links.isEmpty() -> Big("הדבק מהלוח", Icons.Rounded.ContentPaste) {
                    val t = c.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(c)?.toString() ?: ""
                    val l = Links.find(t)
                    if (l.isEmpty()) c.toast("אין קישור בלוח") else { text = l.joinToString("\n"); if (l.size == 1) inspect(l[0]) }
                }
                busy -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp); Spacer(Modifier.width(12.dp))
                    Hint("בודק את הסרטון ב${Site.of(links[0]).label}")
                }
                else -> {
                    info?.let { Preview(it) }
                    if (error.isNotEmpty()) Text(error, color = Coral, fontSize = 16.sp, lineHeight = 23.sp)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Head("איכות")
                        Picks(Quality.all, quality) { quality = it }
                        Hint(
                            when (quality) {
                                "h264" -> "נפתח בכל מקום, כולל וואטסאפ"
                                "max" -> "עד 4K. ייתכן שלא ייפתח בכל אפליקציה"
                                "mp3" -> "קובץ MP3 בתיקיית המוזיקה"
                                else -> "קובץ קטן יותר"
                            },
                        )
                    }
                    if (links.size == 1) {
                        Row(Modifier.fillMaxWidth().clickable { clip = !clip }, verticalAlignment = Alignment.CenterVertically) {
                            Text("רק קטע מהסרטון", Modifier.weight(1f), fontSize = 16.sp); Switch(clip, { clip = it })
                        }
                        if (clip) TimeRange(from, to, { from = it }, { to = it })
                    }
                    val cut = clip && links.size == 1
                    Big(if (links.size > 1) "הורד ${links.size} סרטונים" else "הורד", Icons.Rounded.Download, !cut || (to.isNotBlank() && rangeOk(from, to))) {
                        links.forEach {
                            Queue.download(c, it, quality, info?.takeIf { _ -> links.size == 1 }, if (cut) maxOf(parseClock(from)!!, 0) else -1, if (cut) parseClock(to)!! else -1)
                        }
                        text = ""; info = null; error = ""; clip = false; from = ""; to = ""
                        toLibrary()
                    }
                    if (info == null && links.size == 1) TextButton({ inspect(links[0]) }) { Text("הצג פרטים לפני ההורדה") }
                }
            }
        }
        if (text.isEmpty()) Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Head("בלי להעתיק קישור")
            Hint("באינסטגרם, בטיקטוק או בפייסבוק לחץ על שיתוף ובחר ״תפוס מיד״. הסרטון יירד ברקע ואתה ממשיך לגלול.")
        }
    }
}

@Composable
private fun SiteTag(url: String) {
    val s = Site.of(url)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(RoundedCornerShape(5.dp)).background(Color(s.color)))
        Spacer(Modifier.width(6.dp))
        Text(if (s == Site.OTHER) Site.host(url) else s.label, fontSize = 13.sp, color = Mist, maxLines = 1)
    }
}

@Composable
private fun Preview(i: Info) {
    val c = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel)) {
        if (i.thumb.isNotBlank()) AsyncImage(i.thumb, null, Modifier.fillMaxWidth().height(190.dp), contentScale = ContentScale.Crop)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SiteTag(i.url)
            Text(i.title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, style = AnyDir)
            val bits = listOfNotNull(
                i.author.ifBlank { null }, if (i.seconds > 0) clock(i.seconds) else null,
                if (i.count > 1) "${i.count} סרטונים" else null, if (i.maxHeight > 0) "עד ${i.maxHeight}p" else null,
            )
            if (bits.isNotEmpty()) Hint(bits.joinToString(", "))
            if (i.caption.isNotBlank()) CopyCaption(c, i.caption)
        }
    }
}

@Composable
private fun CopyCaption(c: Context, t: String) = TextButton({
    c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("caption", t)); c.toast("הטקסט הועתק")
}, contentPadding = PaddingValues(0.dp)) { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("העתק את טקסט הפוסט") }

// ---------- library ----------

@Composable
private fun LibraryScreen(items: List<Item>, edit: (Uri) -> Unit) {
    val c = LocalContext.current
    val loader = remember { ImageLoader.Builder(c).components { add(VideoFrameDecoder.Factory()) }.build() }
    var q by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<Item?>(null) }
    val list = items.filter { q.isBlank() || it.title.contains(q, true) || it.caption.contains(q, true) || Site.of(it.source).label.contains(q) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Title("הספרייה") }
        if (items.size > 6) item {
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text("חפש לפי שם, טקסט או אתר") }, singleLine = true, shape = RoundedCornerShape(14.dp))
        }
        if (list.isEmpty()) item { Hint(if (items.isEmpty()) "עוד לא הורדת כלום. כל סרטון שתתפוס יופיע כאן וגם בגלריה." else "אין תוצאות לחיפוש", Modifier.padding(top = 12.dp)) }
        items(list, key = { it.id }) { i ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel)
                    .clickable { if (i.status == Status.DONE && i.files.size == 1) view(c, i.files[0]) else open = i }.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val icon = when (i.quality.takeIf { i.kind == "download" } ?: i.kind) { "mp3" -> Icons.Rounded.MusicNote; else -> Icons.Rounded.Movie }
                Box(Modifier.size(76.dp).clip(RoundedCornerShape(10.dp)).background(Ink), Alignment.Center) {
                    Icon(icon, null, tint = Mist)
                    val model = i.files.firstOrNull()?.takeIf { icon == Icons.Rounded.Movie } ?: i.thumb.ifBlank { null }
                    if (model != null) AsyncImage(if (model.startsWith("content")) Uri.parse(model) else model, null, loader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(i.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, lineHeight = 20.sp, style = AnyDir)
                    when (i.status) {
                        Status.WAITING, Status.RUNNING -> {
                            if (i.progress > 0) LinearProgressIndicator({ i.progress }, Modifier.fillMaxWidth(), trackColor = Ink)
                            else if (i.status == Status.RUNNING) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Ink)
                            Text(i.stage, fontSize = 13.sp, color = Mango)
                        }
                        Status.FAILED -> Text(i.error, fontSize = 13.sp, lineHeight = 18.sp, color = Coral)
                        Status.CANCELLED -> Text("בוטל", fontSize = 13.sp, color = Mist)
                        Status.DONE -> if (i.kind == "download") SiteTag(i.source) else Text(ToolKind.label(i.kind), fontSize = 13.sp, color = Mist)
                    }
                }
                when {
                    i.active -> IconButton({ Queue.cancel(i.id) }) { Icon(Icons.Rounded.Close, "בטל") }
                    i.status == Status.DONE -> {
                        IconButton({ share(c, i.files) }) { Icon(Icons.Rounded.Share, "שתף") }
                        IconButton({ open = i }) { Icon(Icons.Rounded.MoreVert, "עוד") }
                    }
                    else -> IconButton({ Queue.retry(c, i.id) }) { Icon(Icons.Rounded.Refresh, "נסה שוב") }
                }
            }
        }
    }
    open?.let { o -> Actions(o, { open = null }, edit) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Actions(i: Item, close: () -> Unit, edit: (Uri) -> Unit) {
    val c = LocalContext.current
    ModalBottomSheet(close, containerColor = Panel) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
                Text(i.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 8.dp), style = AnyDir)
                @Composable
                fun row(ic: ImageVector, t: String, tint: Color = Cream, f: () -> Unit) = Row(
                    Modifier.fillMaxWidth().clickable { f(); close() }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
                ) { Icon(ic, null, tint = tint); Spacer(Modifier.width(14.dp)); Text(t, color = tint, fontSize = 16.sp) }
                i.files.forEachIndexed { n, f -> row(Icons.Rounded.PlayArrow, if (i.files.size > 1) "נגן סרטון ${n + 1}" else "פתח") { view(c, f) } }
                if (i.files.isNotEmpty()) row(Icons.Rounded.Share, "שתף") { share(c, i.files) }
                if (i.files.size == 1 && i.quality != "mp3" && i.kind !in setOf("mp3", "gif")) row(Icons.Rounded.ContentCut, "חתוך, דחוס או המר") { edit(Uri.parse(i.files[0])) }
                if (i.caption.isNotBlank()) row(Icons.Rounded.ContentCopy, "העתק את טקסט הפוסט") {
                    c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("caption", i.caption)); c.toast("הטקסט הועתק")
                }
                if (i.kind == "download") row(Icons.Rounded.OpenInNew, "פתח את הפוסט המקורי") {
                    runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(i.source))) }.onFailure { c.toast("אין אפליקציה שפותחת את הקישור") }
                }
                row(Icons.Rounded.RemoveCircleOutline, "הסר מהרשימה, השאר בגלריה") { Store.remove(i.id) }
                if (i.files.isNotEmpty()) row(Icons.Rounded.Delete, "מחק גם מהגלריה", Coral) { i.files.forEach { Gallery.delete(c, it) }; Store.remove(i.id) }
            }
        }
    }
}

private fun view(c: Context, f: String) {
    val u = Uri.parse(f)
    runCatching {
        c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, c.contentResolver.getType(u) ?: "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.onFailure { c.toast("הקובץ נמחק, או שאין אפליקציה שפותחת אותו") }
}

private fun share(c: Context, files: List<String>) {
    val us = ArrayList(files.map(Uri::parse))
    if (us.isEmpty()) return
    val type = c.contentResolver.getType(us[0]) ?: return c.toast("הקובץ כבר לא בטלפון")
    val i = if (us.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, us[0])
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, us)
    i.type = type
    i.clipData = ClipData.newRawUri("", us[0]).apply { us.drop(1).forEach { addItem(ClipData.Item(it)) } }
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    c.startActivity(Intent.createChooser(i, "שתף"))
}

// ---------- tools ----------

private object ToolKind {
    val all = listOf("trim" to "חיתוך", "compress" to "דחיסה לוואטסאפ", "mp3" to "MP3", "gif" to "GIF")
    fun label(k: String) = all.firstOrNull { it.first == k }?.second ?: k
}

@Composable
private fun ToolsScreen(uri: Uri?, set: (Uri?) -> Unit, toLibrary: () -> Unit) {
    val c = LocalContext.current
    var kind by remember { mutableStateOf("trim") }
    var from by remember(uri) { mutableStateOf("") }
    var to by remember(uri) { mutableStateOf("") }
    var length by remember(uri) { mutableIntStateOf(0) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) {
            runCatching { c.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            set(u)
        }
    }
    LaunchedEffect(uri) { if (uri != null) length = withContext(Dispatchers.IO) { Tools.seconds(c, uri).toInt() } }
    val loader = remember { ImageLoader.Builder(c).components { add(VideoFrameDecoder.Factory()) }.build() }
    val choose = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Title("כלים")
        if (uri == null) {
            Hint("חתוך, דחוס או המר כל סרטון שנמצא בטלפון. הכול קורה במכשיר, בלי להעלות לשום מקום.")
            Big("בחר סרטון", Icons.Rounded.VideoLibrary) { choose() }
        } else {
            Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(14.dp)).background(Panel)) {
                AsyncImage(uri, null, loader, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Hint(if (length > 0) "אורך ${clock(length)}" else "", Modifier.weight(1f))
                TextButton({ choose() }) { Text("החלף סרטון") }
            }
            Picks(ToolKind.all, kind) { kind = it }
            Hint(
                when (kind) {
                    "trim" -> "שומר רק את הקטע שתבחר"
                    "compress" -> "מקטין אל מתחת ל-16MB, כדי שאפשר יהיה לשלוח בוואטסאפ"
                    "mp3" -> "שומר רק את הסאונד"
                    else -> "עד 15 שניות, בלי סאונד"
                },
            )
            if (kind != "trim") Hint("אפשר להשאיר את הזמנים ריקים כדי לעבוד על כל הסרטון")
            TimeRange(from, to, { from = it }, { to = it })
            val need = kind == "trim"
            Big("התחל", Icons.Rounded.Check, rangeOk(from, to) && (!need || to.isNotBlank())) {
                val name = Store.items.value.firstOrNull { uri.toString() in it.files }?.title ?: "סרטון מהטלפון"
                Queue.add(c, Item(UUID.randomUUID().toString(), kind, uri.toString(), "$name (${ToolKind.label(kind)})", from = parseClock(from)!!, to = parseClock(to)!!))
                toLibrary()
            }
        }
    }
}

// ---------- settings ----------

@Composable
private fun SettingsScreen() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val version by Engine.version.collectAsState()
    val updating by Engine.updating.collectAsState()
    val state by Engine.state.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Title("הגדרות")
        Head("חשבונות")
        Hint("אינסטגרם ופייסבוק מראים חלק מהסרטונים רק למי שמחובר. ההתחברות נעשית בדף של האתר עצמו ונשמרת רק בטלפון. הורדות מרובות מחשבון מחובר עלולות לגרום לאתר להגביל אותו.")
        Column(Modifier.clip(RoundedCornerShape(14.dp)).background(Panel)) {
            Site.entries.filter { it.login != null }.forEach { s ->
                val on = remember(tick) { Cookies.file(c, s).exists() }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(11.dp).clip(RoundedCornerShape(6.dp)).background(Color(s.color)))
                    Text(s.label + if (on) ", מחובר" else "", Modifier.weight(1f).padding(horizontal = 12.dp), fontSize = 16.sp)
                    TextButton({
                        if (on) { Cookies.clear(c, s); tick++ } else c.startActivity(Intent(c, LoginActivity::class.java).putExtra("site", s.name))
                    }) { Text(if (on) "התנתק" else "התחבר", color = if (on) Mist else Mango) }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Head("מנוע ההורדה")
        Hint("האתרים משתנים לעיתים קרובות. המנוע מתעדכן לבד פעם ביום. אם הורדות מתחילות להיכשל, עדכן כאן.")
        Big(if (updating) "מעדכן" else "עדכן עכשיו", Icons.Rounded.Refresh, !updating && state == Engine.State.Ready) {
            scope.launch { c.toast(withContext(Dispatchers.IO) { Engine.update() }) }
        }
        if (version.isNotBlank()) Text("yt-dlp $version", fontSize = 13.sp, color = Mist, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Hint("הורד רק תוכן שמותר לך לשמור, ותן קרדיט ליוצר כשאתה משתף.")
    }
}
