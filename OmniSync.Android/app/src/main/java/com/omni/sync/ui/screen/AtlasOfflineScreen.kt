package com.omni.sync.ui.screen

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.omni.sync.data.wartribes.AtlasOfflineStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.text.DateFormat
import java.util.Date
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant

private const val ATLAS_LOCAL_URL = "https://appassets.androidplatform.net/wartribes-atlas/magazine.html"
private const val ATLAS_LOCAL_PATH = "/wartribes-atlas/"

private fun isOnline(context: Context): Boolean {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/**
 * Independent offline-first Atlas reader. WebView never loads a Hub URL: every
 * page, image, and chapter script comes from the immutable internal snapshot.
 * The online operation only replaces the snapshot after complete verification.
 */
@Composable
fun AtlasOfflineScreen(
    store: AtlasOfflineStore,
    hubBase: String,
    refreshRequest: Int,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var opened by remember(hubBase) { mutableStateOf(store.current()) }
    var latest by remember(hubBase) { mutableStateOf(store.current()) }
    var status by remember(hubBase) { mutableStateOf<String?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var online by remember { mutableStateOf(isOnline(context)) }
    var retry by remember { mutableIntStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var rendererRestarts by remember { mutableIntStateOf(0) }
    val main = remember { Handler(Looper.getMainLooper()) }

    // Start rendering an existing snapshot without any network, including on a
    // fresh app process after airplane mode is enabled.
    LaunchedEffect(hubBase) {
        if (opened == null) {
            val migrated = withContext(Dispatchers.IO) { store.importLegacy(hubBase) }
            if (migrated != null) {
                latest = migrated
                opened = migrated
                status = "Previous Atlas download restored"
            }
        }
    }

    DisposableEffect(context) {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val main = Handler(Looper.getMainLooper())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post { online = isOnline(context) }
            }
            override fun onLost(network: Network) {
                main.post { online = isOnline(context) }
            }
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                main.post { online = isOnline(context) }
            }
        }
        val registered = runCatching { connectivity?.registerDefaultNetworkCallback(callback); connectivity != null }
            .getOrDefault(false)
        onDispose { if (registered) runCatching { connectivity?.unregisterNetworkCallback(callback) } }
    }

    // Exactly one refresh per entering the tab or regaining Internet; manual
    // refresh works even if Android doesn't declare the network validated.
    LaunchedEffect(hubBase, online, refreshRequest, retry) {
        if (!online && refreshRequest == 0 && retry == 0) return@LaunchedEffect
        if (syncing) return@LaunchedEffect
        syncing = true
        try {
            status = if (latest == null) "Downloading Atlas..." else "Checking for Atlas updates..."
            val outcome = withContext(Dispatchers.IO) {
                store.sync(hubBase) { message -> main.post { status = message } }
            }
            val snapshot = outcome.getOrNull()
            if (snapshot != null) {
                latest = snapshot
                if (opened == null) opened = snapshot
                status = if (opened?.id == snapshot.id) "Saved on this phone · available offline" else
                    "Updated Atlas ready · tap View update"
            } else {
                status = if (latest == null) "Atlas not saved yet. Connect to the Hub, then retry." else
                    "Update unavailable. Your saved Atlas still works offline."
            }
        } finally {
            syncing = false
        }
    }

    BackHandler {
        val view = webView
        if (view?.canGoBack() == true) view.goBack() else onBack()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Text("Atlas · saved on phone", style = MaterialTheme.typography.labelMedium)
                val stamp = opened?.savedAt?.let {
                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
                }
                Text(
                    if (stamp == null) "No offline copy yet" else "Offline-ready · last saved $stamp",
                    style = MaterialTheme.typography.labelSmall
                )
                status?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
            }
            if (latest != null && latest?.id != opened?.id) {
                OmniButton(onClick = { opened = latest }, variant = OmniButtonVariant.Ghost) { Text("View update") }
            } else {
                OmniButton(enabled = !syncing, onClick = { retry++ }, variant = OmniButtonVariant.Ghost) {
                    Text(if (syncing) "Syncing" else "Sync")
                }
            }
        }

        val snapshot = opened
        if (snapshot == null) {
            Column(modifier = Modifier.fillMaxSize().padding(24.dp)) {
                Text("Atlas is not saved yet", style = MaterialTheme.typography.titleMedium)
                Text("Connect once and Atlas will save all chapters and images automatically. Afterwards it opens without your PC or Internet.")
                OmniButton(enabled = !syncing, onClick = { retry++ }, variant = OmniButtonVariant.Primary) { Text("Download Atlas") }
            }
        } else {
            // A change of snapshot only replaces the reader when the user chooses
            // View update; an in-progress chapter isn't interrupted by a sync.
            key(snapshot.id, rendererRestarts) {
                DisposableEffect(snapshot.id) {
                    store.pin(snapshot)
                    onDispose { store.unpin(snapshot) }
                }
                AtlasLocalWebView(snapshot, onView = { webView = it },
                    onRendererCrash = { rendererRestarts++ })
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun AtlasLocalWebView(
    snapshot: AtlasOfflineStore.Snapshot,
    onView: (WebView?) -> Unit,
    onRendererCrash: () -> Unit
) {
    AndroidView(
        factory = { context ->
            val assetLoader = WebViewAssetLoader.Builder()
                .addPathHandler(ATLAS_LOCAL_PATH,
                    WebViewAssetLoader.InternalStoragePathHandler(context, snapshot.directory))
                .build()
            WartribesWebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.useWideViewPort = true
                webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        onView(null)
                        runCatching { view.destroy() }
                        onRendererCrash()
                        return true
                    }
                    override fun shouldInterceptRequest(
                        view: WebView, request: WebResourceRequest
                    ): WebResourceResponse? {
                        val uri = request.url
                        if (uri.scheme == "https" && uri.host == "appassets.androidplatform.net" &&
                            uri.path.orEmpty().startsWith(ATLAS_LOCAL_PATH)) {
                            return assetLoader.shouldInterceptRequest(uri) ?: missingFile()
                        }
                        // Atlas never needs external network requests, not even
                        // when the phone happens to be online.
                        return missingFile()
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url
                        return url.scheme != "https" || url.host != "appassets.androidplatform.net" ||
                            !url.path.orEmpty().startsWith(ATLAS_LOCAL_PATH)
                    }
                }
                onView(this)
                loadUrl(ATLAS_LOCAL_URL)
            }
        },
        onReset = null,
        onRelease = { web -> onView(null); web.destroy() },
        modifier = Modifier.fillMaxSize()
    )
}

private fun missingFile(): WebResourceResponse =
    WebResourceResponse("text/plain", "utf-8", 404, "Not cached", emptyMap(),
        ByteArrayInputStream(ByteArray(0)))
