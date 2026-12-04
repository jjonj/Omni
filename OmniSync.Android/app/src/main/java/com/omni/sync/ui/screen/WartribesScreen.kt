package com.omni.sync.ui.screen

import androidx.compose.ui.graphics.lerp
import com.omni.sync.ui.components.OmniFormField
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant
import omni.ui.OmniColors
import omni.ui.OmniIconButton

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.widget.FrameLayout
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.omni.sync.data.wartribes.AtlasOfflineStore
import com.omni.sync.data.wartribes.WartribesOfflineCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wartribes screen: Development Dashboard (WDD) and Asset Review (WAR) tabs.
 *
 * Both are the existing web UIs, reached through the authenticated Hub Gateway
 * launcher (`<hub>/<tool-id>`), because the tool servers only listen on the PC's
 * loopback. Sync model:
 * - The PC is the only source of truth (TaskBoard / WAR SQLite). The pages keep
 *   their own polling (WDD every 30s; WAR reloads after each action), and WDD's
 *   read/unread state is already shared server-side across devices.
 * - Every GET the phone sees is mirrored to [WartribesOfflineCache]; "Save for
 *   offline" additionally pulls state, task details and media in one go.
 * - Offline the pages open read-only from that cache. Writes are never queued:
 *   they fail with an explicit "offline" error instead (no merge conflicts).
 */
/** Keep web form input inline in landscape rather than opening an extract editor. */
internal class WartribesWebView(context: Context) : WebView(context) {
    override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        outAttrs.imeOptions = outAttrs.imeOptions or
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN
        return connection
    }
}

private enum class WartribesTab(val title: String, val toolId: String) {
    DASHBOARD("Dashboard", "wartribes-development-dashboard"),
    ASSETS("Asset Review", "wartribes-asset-review"),
    ATLAS("Atlas", "")
}

private const val PREFS = "wartribes"
private const val DEFAULT_HUB = "https://hub.rancorous.online"

private fun dashboardToolBase(hubBase: String): String = AtlasOfflineStore.toolBase(hubBase)

/** A disconnected phone can start from its cached Atlas instead of the remote launcher. */
private fun hasInternet(context: Context): Boolean {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/** Only the selected tool owns a live WebView. A failed renderer must never kill Omni. */
private class TabHost(val tab: WartribesTab) {
    var webView: WebView? = null
    @Volatile var atlasSnapshot: AtlasOfflineStore.Snapshot? = null
    @Volatile var toolPrefix: String? = null
    var disposed = false
    var retryCount = 0
    var retryTask: Runnable? = null
    var failedNavigation = false
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WartribesScreen(parentPadding: PaddingValues = PaddingValues(), onExit: () -> Unit = {}) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var hubBase by remember { mutableStateOf(prefs.getString("hub_base", DEFAULT_HUB) ?: DEFAULT_HUB) }
    val cache = remember { WartribesOfflineCache(context.applicationContext) }
    val atlasStore = remember { AtlasOfflineStore(context.applicationContext) }
    var selected by remember { mutableIntStateOf(
        if (!hasInternet(context)) WartribesTab.ATLAS.ordinal
        else prefs.getInt("tab", 0).coerceIn(0, WartribesTab.values().lastIndex)
    ) }
    var offline by remember { mutableStateOf(false) }
    var cachedAt by remember { mutableStateOf<Long?>(null) }
    var saveStatus by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    var atlasRefreshRequest by remember { mutableIntStateOf(0) }
    cache.onStatus = { isOffline, savedAt ->
        mainHandler.post {
            offline = isOffline
            cachedAt = if (isOffline) savedAt ?: cachedAt else null
        }
    }

    fun launcherUrl(tab: WartribesTab) = hubBase.trimEnd('/') + "/" + tab.toolId
    fun lastToolUrl(tab: WartribesTab) = prefs.getString("last_${tab.name}", null)

    var generation by remember { mutableIntStateOf(0) }
    val current = remember(selected, hubBase, generation) { TabHost(WartribesTab.values()[selected]) }
    var pageError by remember(current) { mutableStateOf<String?>(null) }
    val opened = remember(hubBase) { mutableSetOf<WartribesTab>() }
    val atlasCacheQueued = remember(hubBase) { AtomicBoolean(false) }

    fun reportFailure(error: Throwable) {
        android.util.Log.e("Wartribes", "WebView failure", error)
        runCatching {
            (context.applicationContext as? com.omni.sync.OmniSyncApplication)?.androidDiagnostics
                ?.record("app", "failed", error = error, source = "CrashReportingTree",
                    eventName = "timber_exception", scope = "wartribes")
        }
    }

    fun cancelRetry(host: TabHost) {
        host.retryTask?.let { mainHandler.removeCallbacks(it) }
        host.retryTask = null
    }

    fun retryNavigation(host: TabHost, view: WebView, reason: String) {
        if (host.disposed || host.webView !== view || host.retryTask != null) return
        host.failedNavigation = true
        val seconds = (2 shl host.retryCount.coerceAtMost(4)).coerceAtMost(30)
        host.retryCount++
        pageError = "$reason. Reconnecting automatically in ${seconds}s…"
        val retry = Runnable {
            host.retryTask = null
            if (!host.disposed && host.webView === view) {
                // Always restart through a GET launcher, never replay a login or mutation POST.
                view.loadUrl(launcherUrl(host.tab))
            }
        }
        host.retryTask = retry
        mainHandler.postDelayed(retry, seconds * 1000L)
    }

    fun createView(host: TabHost, viewContext: Context): FrameLayout {
        val container = FrameLayout(viewContext)
        val tab = host.tab
        try {
            val web = WartribesWebView(viewContext)
            host.webView = web
            container.addView(web, FrameLayout.LayoutParams(-1, -1))
            web.apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true // honour each page's mobile viewport meta
                    settings.loadWithOverviewMode = false
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    CookieManager.getInstance().setAcceptCookie(true)
                    // A WebView implementation may advertise this extension but fail to install it.
                    // Offline scripting is optional; normal navigation must still work.
                    val documentStartInstalled = runCatching {
                        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) false
                        else {
                            WebViewCompat.addDocumentStartJavaScript(this, WartribesOfflineCache.OFFLINE_FETCH_SHIM, setOf("*"))
                            true
                        }
                    }.getOrElse { reportFailure(it); false }
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            if (request.isForMainFrame) host.toolPrefix = toolPrefixOf(request.url)
                            val path = request.url.path.orEmpty()
                            val hubHost = Uri.parse(hubBase).host ?: return null
                            val atlasAsset = if (tab == WartribesTab.DASHBOARD &&
                                request.url.host.equals(hubHost, ignoreCase = true))
                                atlasStore.embeddedAtlasRelativePath(path) else null
                            // The iframe can live under either Gateway path. Capture all Atlas
                            // files once; the iframe itself always reads from the phone.
                            if (atlasAsset in setOf("magazine.html", "map.html") &&
                                atlasCacheQueued.compareAndSet(false, true)) {
                                mainHandler.post {
                                    scope.launch {
                                        saveStatus = "Caching Atlas for offline..."
                                        val result = withContext(Dispatchers.IO) {
                                            atlasStore.sync(hubBase) { message ->
                                                mainHandler.post { saveStatus = message }
                                            }.fold(onSuccess = { "Saved Atlas for offline reading" },
                                                onFailure = { "Atlas update unavailable: ${it.message}" })
                                        }
                                        saveStatus = result
                                        if (result.startsWith("Atlas update unavailable")) {
                                            atlasCacheQueued.set(false)
                                        } else {
                                            // Publish the complete new snapshot and reload both the
                                            // visible reader and hidden Atlas index, without a Hub iframe.
                                            synchronized(host) {
                                                host.atlasSnapshot?.let(atlasStore::unpin)
                                                host.atlasSnapshot = null
                                            }
                                            host.webView?.evaluateJavascript(
                                                "document.querySelectorAll('iframe[src*=\"atlas/\"]').forEach(f=>f.src=f.src)", null)
                                        }
                                    }
                                }
                            }
                            if (atlasAsset != null) {
                                return try {
                                    val snapshot = synchronized(host) {
                                        host.atlasSnapshot ?: atlasStore.current()?.also {
                                            host.atlasSnapshot = it
                                            atlasStore.pin(it)
                                        }
                                    }
                                    if (snapshot != null) atlasStore.serveEmbedded(snapshot, atlasAsset)
                                    else if (atlasAsset.endsWith(".html")) atlasStore.embeddedNotSaved()
                                    else atlasStore.embeddedMissing()
                                } catch (error: Exception) {
                                    android.util.Log.w("Wartribes", "Could not serve saved Atlas", error)
                                    atlasStore.embeddedMissing()
                                }
                            }
                            return try {
                                cache.intercept(request, hubHost, host.toolPrefix, lastToolUrl(tab))
                            } catch (e: Exception) {
                                android.util.Log.w("Wartribes", "WebView interception failed; using native request", e)
                                null
                            }
                        }

                        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                            cancelRetry(host)
                            host.failedNavigation = false
                            if (!documentStartInstalled)
                                runCatching { view.evaluateJavascript(WartribesOfflineCache.OFFLINE_FETCH_SHIM, null) }
                                    .onFailure(::reportFailure)
                        }

                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                            if (request.isForMainFrame && request.url.host == Uri.parse(hubBase).host &&
                                errorResponse.statusCode in setOf(502, 503, 504, 520, 521, 522, 523, 524)) {
                                retryNavigation(host, view, "Gateway temporarily unavailable (HTTP ${errorResponse.statusCode})")
                            }
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (request.isForMainFrame && request.url.host == Uri.parse(hubBase).host &&
                                error.errorCode in setOf(ERROR_CONNECT, ERROR_TIMEOUT, ERROR_HOST_LOOKUP, ERROR_IO)) {
                                retryNavigation(host, view, "Connection interrupted")
                            }
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (!host.failedNavigation && !cache.offline) {
                                host.retryCount = 0
                                cancelRetry(host)
                                pageError = null
                            }
                            // Remember the real tool page so offline starts can skip the launcher.
                            if (toolPrefixOf(Uri.parse(url)) != null && cache.isCached(url))
                                prefs.edit().putString("last_${tab.name}", url).apply()
                            runCatching { CookieManager.getInstance().flush() }.onFailure(::reportFailure)
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            // Android otherwise terminates the entire hosting app when Chromium dies.
                            reportFailure(IllegalStateException("Wartribes WebView renderer stopped"))
                            cancelRetry(host)
                            synchronized(host) {
                                host.atlasSnapshot?.let(atlasStore::unpin)
                                host.atlasSnapshot = null
                            }
                            (view.parent as? ViewGroup)?.removeView(view)
                            view.destroy()
                            host.webView = null
                            if (!host.disposed) pageError = "The web renderer stopped. Tap Retry to reopen this tool."
                            return true
                        }
                    }
                    val resume = if (tab in opened) lastToolUrl(tab) else null
                    opened.add(tab)
                    val entry = resume?.takeIf { Uri.parse(it).host == Uri.parse(hubBase).host } ?: launcherUrl(tab)
                    loadUrl(entry)
                }
        } catch (error: Exception) {
            reportFailure(error)
            container.removeAllViews()
            host.webView?.let { runCatching { it.destroy() } }
            host.webView = null
            container.post { if (!host.disposed) pageError = "Could not open WebView (${error.javaClass.simpleName})." }
        } catch (error: LinkageError) {
            reportFailure(error)
            container.removeAllViews()
            host.webView?.let { runCatching { it.destroy() } }
            host.webView = null
            container.post { if (!host.disposed) pageError = "Android WebView is unavailable (${error.javaClass.simpleName})." }
        }
        return container
    }

    DisposableEffect(Unit) {
        onDispose { cache.onStatus = null }
    }

    // WAR navigates with history.pushState, so Back walks its own views first.
    BackHandler { current.webView?.let { if (it.canGoBack()) { it.goBack(); return@BackHandler } }; onExit() }

    Column(Modifier.fillMaxSize().padding(parentPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TabRow(selectedTabIndex = selected, modifier = Modifier.weight(1f)) {
                WartribesTab.values().forEachIndexed { i, tab ->
                    Tab(selected = selected == i, onClick = {
                        selected = i
                        prefs.edit().putInt("tab", i).apply()
                    }, text = { Text(tab.title, maxLines = 1) })
                }
            }
            OmniIconButton(onClick = {
                if (current.tab == WartribesTab.ATLAS) atlasRefreshRequest++
                else current.webView?.reload() ?: run { generation++ }
            }) { Icon(Icons.Default.Refresh, "Reload") }
            Box {
                OmniIconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Save both for offline") },
                        leadingIcon = { Icon(Icons.Default.CloudDownload, null) },
                        enabled = saveStatus == null ||
                            !(saveStatus!!.startsWith("Saving") || saveStatus!!.startsWith("Caching")),
                        onClick = {
                            menuOpen = false
                            scope.launch {
                                saveStatus = "Saving…"
                                saveStatus = withContext(Dispatchers.IO) {
                                    saveForOffline(cache, atlasStore, hubBase) { msg -> mainHandler.post { saveStatus = msg } }
                                }
                            }
                        }
                    )
                    if (current.tab != WartribesTab.ATLAS) {
                        DropdownMenuItem(text = { Text("Open launcher (restart tool)") }, onClick = {
                            menuOpen = false
                            opened.remove(current.tab)
                            generation++
                        })
                    }
                    DropdownMenuItem(text = { Text("Settings & cache") }, onClick = {
                        menuOpen = false; showSettings = true
                    })
                }
            }
        }
        if (current.tab != WartribesTab.ATLAS) StatusStrip(offline, cachedAt, saveStatus)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (current.tab == WartribesTab.ATLAS) {
                AtlasOfflineScreen(atlasStore, hubBase, atlasRefreshRequest, onExit)
            } else key(current) {
                AndroidView(
                    factory = { createView(current, it) },
                    onReset = null,
                    onRelease = { container ->
                        current.disposed = true
                        cancelRetry(current)
                        synchronized(current) {
                            current.atlasSnapshot?.let(atlasStore::unpin)
                            current.atlasSnapshot = null
                        }
                        container.removeAllViews()
                        current.webView?.let { runCatching { it.destroy() }.onFailure(::reportFailure) }
                        current.webView = null
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            pageError?.let { error ->
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    OmniButton(onClick = { opened.remove(current.tab); generation++ }, variant = OmniButtonVariant.Primary) { Text("Retry") }
                }
            }
        }
    }

    if (showSettings) {
        var draft by remember { mutableStateOf(hubBase) }
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Wartribes") },
            text = {
                Column {
                    Text("Hub address. The tools are opened through its Gateway (login once in the page; the session is kept).",
                        style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OmniFormField(value = draft, onValueChange = { draft = it }, singleLine = true,
                        modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(12.dp))
                    Text("Offline cache: ${cache.sizeBytes() / (1024 * 1024)} MB (max ${WartribesOfflineCache.MAX_TOTAL_BYTES / (1024 * 1024)} MB)",
                        style = MaterialTheme.typography.bodySmall)
                    OmniButton(onClick = {
                        cache.clear()
                        atlasStore.clear()
                        selected = WartribesTab.DASHBOARD.ordinal
                        prefs.edit().putInt("tab", selected).apply()
                        showSettings = false
                        opened.remove(WartribesTab.DASHBOARD)
                        generation++
                    }, variant = OmniButtonVariant.Danger) { Text("Clear offline cache") }
                }
            },
            confirmButton = {
                OmniButton(onClick = {
                    val cleaned = draft.trim().trimEnd('/').ifBlank { DEFAULT_HUB }
                    prefs.edit().putString("hub_base", cleaned).apply()
                    hubBase = cleaned
                    showSettings = false
                    generation++
                }, variant = OmniButtonVariant.Primary) { Text("Save") }
            },
            dismissButton = { OmniButton(onClick = { showSettings = false }, variant = OmniButtonVariant.Ghost) { Text("Cancel") } }
        )
    }
}

@Composable
private fun StatusStrip(offline: Boolean, cachedAt: Long?, saveStatus: String?) {
    if (!offline && saveStatus == null) return
    val text = buildString {
        if (offline) {
            append("Offline · read-only")
            cachedAt?.let { append(" · cached " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))) }
        }
        if (saveStatus != null) {
            if (isNotEmpty()) append("  ·  ")
            append(saveStatus)
        }
    }
    Row(
        Modifier.fillMaxWidth().background(if (offline) lerp(OmniColors.Surface, OmniColors.Warn, .18f) else OmniColors.Surface2)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (offline) OmniColors.Warn else OmniColors.Ok))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, color = OmniColors.Text,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun toolPrefixOf(uri: Uri): String? =
    Regex("^/gateway/tools/([a-z0-9][a-z0-9-]{1,49})/").find(uri.path.orEmpty())?.value

/**
 * Pull everything needed to read both tools offline: WDD state, details of
 * active/recent/captured tasks and image captures; WAR state per pipeline and
 * media of attempts awaiting review plus approved images. Runs on Dispatchers.IO.
 */
private fun saveForOffline(cache: WartribesOfflineCache, atlasStore: AtlasOfflineStore,
                           hubBase: String, progress: (String) -> Unit): String {
    val origin = Uri.parse(hubBase).let { "${it.scheme}://${it.encodedAuthority}" }
    val urls = LinkedHashSet<String>()
    try {
        // Cache even the Atlas chapters and images that have not been opened yet.
        val dashboardBase = "$origin/gateway/tools/${WartribesTab.DASHBOARD.toolId}/"
        progress("Saving Atlas for offline...")
        val atlasResult = atlasStore.sync(hubBase, progress).fold(
            onSuccess = { "Saved Atlas offline" },
            onFailure = { "Atlas update unavailable: ${it.message}" }
        )
        // WDD
        val wdd = dashboardBase + "dashboard/"
        progress("Saving dashboard state…")
        if (cache.prefetch(wdd + "api/state") < 0) return "Save failed: can't reach the dashboard (open it once to log in / start it)"
        val state = JSONObject(cache.cachedText(wdd + "api/state") ?: "{}")
        val media = state.optJSONArray("media")
        val taskIds = LinkedHashSet<String>()
        if (media != null) for (i in 0 until media.length()) {
            val m = media.getJSONObject(i)
            taskIds += m.optString("task")
            if (m.optString("mediaType") == "image") urls += wdd + "media/" + Uri.encode(m.optString("filename"))
        }
        val tasks = state.optJSONArray("tasks")
        val recentCutoff = java.time.Instant.now().minus(java.time.Duration.ofDays(14)).toString()
        if (tasks != null) for (i in 0 until tasks.length()) {
            val t = tasks.getJSONObject(i)
            if (t.optString("column") != "done" || t.optString("modifiedAt") > recentCutoff) taskIds += t.optString("id")
        }
        taskIds.filter { it.isNotBlank() }.take(300).forEach { urls += wdd + "api/task/" + Uri.encode(it) }

        // WAR
        val war = "$origin/gateway/tools/${WartribesTab.ASSETS.toolId}/"
        progress("Saving asset review state…")
        if (cache.prefetch(war + "api/catalog") >= 0) {
            val pipelines = JSONObject(cache.cachedText(war + "api/catalog") ?: "{}").optJSONObject("pipelines")
            pipelines?.keys()?.forEach { pipeline ->
                val stateUrl = war + "api/state?pipeline=" + Uri.encode(pipeline)
                if (cache.prefetch(stateUrl) < 0) return@forEach
                val attempts = JSONObject(cache.cachedText(stateUrl) ?: "{}").optJSONArray("attempts") ?: return@forEach
                for (i in 0 until attempts.length()) {
                    val a = attempts.getJSONObject(i)
                    if (a.isNull("file_path")) continue
                    val pending = a.optString("state") == "submitted"
                    val approvedImage = a.optString("state") == "approved" && a.optString("media_type") != "video"
                    if (pending || approvedImage) urls += war + "media/" + Uri.encode(a.optString("id"))
                }
            }
        }

        var done = 0; var failed = 0; var bytes = 0L
        urls.forEach { url ->
            if (!cache.isCached(url) || url.contains("/api/")) {
                val n = cache.prefetch(url)
                if (n < 0) failed++ else bytes += n
            }
            if (++done % 10 == 0) progress("Saving $done/${urls.size}…")
        }
        return "${if (atlasResult.startsWith("Saved")) "Atlas saved. " else "$atlasResult. "}" +
            "Saved ${urls.size - failed}/${urls.size} other items (${bytes / (1024 * 1024)} MB new)"
    } catch (e: Exception) {
        return "Save failed: ${e.message}"
    }
}
