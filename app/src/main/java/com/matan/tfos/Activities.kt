package com.matan.tfos

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

class MainActivity : ComponentActivity() {
    private val shared = mutableStateOf("")
    private val tab = mutableIntStateOf(0)
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (b == null) read(intent)
        if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { TfosTheme { Root(tab, shared) } }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        read(i)
    }

    private fun read(i: Intent?) {
        i ?: return
        if (i.action == Intent.ACTION_SEND) {
            shared.value = i.getStringExtra(Intent.EXTRA_TEXT) ?: ""
            tab.intValue = 0
        } else if (i.hasExtra("tab")) tab.intValue = i.getIntExtra("tab", 0)
    }
}

/** Share target that queues the links and gets out of the way. */
class QuickShareActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        take(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        take(i)
    }

    private fun take(i: Intent) {
        val links = Links.find(i.getStringExtra(Intent.EXTRA_TEXT) ?: "")
        android.util.Log.i("TFOS", "SHARE $links")
        links.forEach { Queue.download(this, it, "h264") }
        Toast.makeText(this, if (links.isEmpty()) "לא מצאתי קישור בשיתוף" else "תפסתי! הסרטון יורד לגלריה", Toast.LENGTH_SHORT).show()
        // A leftover empty task would swallow the next share, so it goes away together with the activity.
        if (isTaskRoot) finishAndRemoveTask() else finish()
    }
}

/** Opens the site's own login page; only the resulting session cookies are kept, inside the app. */
class LoginActivity : ComponentActivity() {
    private var web: WebView? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val site = Site.valueOf(intent.getStringExtra("site") ?: return finish())
        val progress = mutableIntStateOf(0)
        val problem = mutableStateOf("")
        setContent {
            TfosTheme {
                BackHandler { if (web?.canGoBack() == true) web?.goBack() else finish() }
                Column(Modifier.fillMaxSize().background(Ink)) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("התחבר ל${site.label}. החלון ייסגר לבד בסיום", color = Cream, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(vertical = 16.dp))
                        IconButton({ problem.value = ""; web?.loadUrl(site.login!!) }) { Icon(Icons.Rounded.Refresh, "טען מחדש", tint = Mango) }
                    }
                    if (progress.intValue < 100) LinearProgressIndicator({ progress.intValue / 100f }, Modifier.fillMaxWidth(), color = Mango, trackColor = Ink)
                    if (problem.value.isNotBlank()) Text(problem.value, color = Coral, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().padding(16.dp))
                    AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { c -> page(c, site, progress, problem) })
                }
            }
        }
    }

    private fun page(c: Context, site: Site, progress: MutableIntState, problem: MutableState<String>) = WebView(c).apply {
        web = this
        // Without an explicit size the page is told its window has no height, and full-height sites draw nothing.
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        // Present the page as the phone's regular browser; some sites serve in-app windows a reduced page.
        settings.userAgentString = settings.userAgentString.replace("; wv", "").replace(Regex("""Version/\S+ """), "")
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) { progress.intValue = p }
        }
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(v: WebView, url: String) {
                v.evaluateJavascript("innerHeight + ' ' + document.querySelectorAll('input').length") { android.util.Log.i("TFOS", "login ${site.name} $it") }
                check()
            }
            override fun doUpdateVisitedHistory(v: WebView, url: String, r: Boolean) = check()
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) problem.value = "הדף לא נטען. בדוק את החיבור לאינטרנט ולחץ על טעינה מחדש"
            }
            private fun check() {
                if (!isFinishing && Cookies.save(this@LoginActivity, site)) {
                    CookieManager.getInstance().flush()
                    Toast.makeText(this@LoginActivity, "התחברת ל${site.label}", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }
        loadUrl(site.login!!)
    }

    override fun onDestroy() {
        web?.destroy(); web = null
        super.onDestroy()
    }
}
