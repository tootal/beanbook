package io.github.pintofi.beanbook.app.web

import io.github.pintofi.beanbook.app.R

import androidx.compose.ui.res.stringResource

import android.annotation.SuppressLint
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.net.http.SslError
import android.webkit.HttpAuthHandler
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.pintofi.beanbook.app.diagnostics.Diagnostics
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.viewinterop.AndroidView
import io.github.pintofi.beanbook.core.engine.OriginAllowlist
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.github.pintofi.beanbook.app.Strings

private const val TAG = "FavaWebView"
private const val TIMING_TAG = "FavaTiming"

/** Prefix for page-side timings relayed to the app log without exposing a JS bridge. */
internal const val BEANBOOK_TIMING_PREFIX = "BeanbookTiming "

/** The JSON part of a timing console message, or null for every other console line. */
internal fun timingConsolePayload(message: String?): String? {
    val text = message ?: return null
    if (!text.startsWith(BEANBOOK_TIMING_PREFIX)) return null
    return text.removePrefix(BEANBOOK_TIMING_PREFIX).trim().take(800).ifEmpty { null }
}

/** Prefix for the dashboards chart fullscreen marker; still a console line, never a bridge. */
internal const val BEANBOOK_FULLSCREEN_PREFIX = "BeanbookFullscreen "

/** Parses `BeanbookFullscreen 1/0` from a page console line. */
internal fun fullscreenConsoleState(message: String?): Boolean? {
    val text = message?.trim() ?: return null
    if (!text.startsWith(BEANBOOK_FULLSCREEN_PREFIX)) return null
    return when (text.removePrefix(BEANBOOK_FULLSCREEN_PREFIX).trim()) {
        "1" -> true
        "0" -> false
        else -> null
    }
}

private const val EXIT_CHART_FULLSCREEN_JS =
    "(function(){var c=document.querySelector('.MuiCard-root.fd-chart-expanded');" +
        "if(!c)return false;var b=c.querySelector(':scope > .fd-chart-expand');" +
        "if(b){b.click();return true;}return false;})()"

/** Parses the JSON-encoded boolean returned by evaluateJavascript, accepting quoted variants. */
internal fun probeBoolean(answer: String?): Boolean? = when (answer?.trim()?.trim('"')) {
    "true" -> true
    "false" -> false
    else -> null
}

/** A page served by the fava-dashboards extension, including its dashboard query. */
internal fun isDashboardPage(url: String?): Boolean =
    DashboardNavigation.documentKey(url) != null || url?.contains("/extension/") == true

/** A short page label for timing logs; never includes the ledger path or query values. */
internal fun timingPageLabel(url: String?): String {
    val clean = url?.trim().orEmpty()
    if (clean.isEmpty()) return "(none)"
    val uri = runCatching { java.net.URI(clean) }.getOrNull() ?: return "(invalid)"
    val query = uri.rawQuery?.split('&').orEmpty()
    val dashboard = query.firstOrNull { it.substringBefore('=') == "dashboard" }
        ?.substringAfter('=', "")
        ?.takeIf { it.isNotBlank() }
    if (dashboard != null) return "dashboard=$dashboard"
    val path = uri.rawPath.orEmpty().trimEnd('/')
    if (path.endsWith("/extension/FavaDashboards", ignoreCase = true)) return "dashboard"
    return path.substringAfterLast('/').ifBlank { "/" }
}

/**
 * Blocks every navigation and subresource that is not on an allowed origin.
 *
 * This is a security control, so it is a named class with injectable callbacks rather
 * than an anonymous object: it has to be testable.
 */
class AllowlistWebViewClient(
    /**
     * What may be loaded. A variable because the retained Reports page outlives the engine process
     * it was opened on: a restarted engine listens on a new port, and a list fixed when the page was
     * first built blocked the new address, so Reports showed ERR_INVALID_RESPONSE until the app was
     * closed. [FavaWebView] sets it to the current origin whenever it is composed.
     */
    @Volatile var allowlist: OriginAllowlist,
    private val onBlocked: (String) -> Unit = {},
    private val onPageLoaded: (String) -> Unit = {},
    private val onExternalLink: (Uri) -> Unit = {},
    private val httpAuth: (() -> HttpAuth?)? = null,
    private val onLoadProblem: (String) -> Unit = {},
    // A provider, not a value: the WebViewClient is created once by AndroidView's factory,
    // so a captured string would freeze the palette at whatever it was then and switching to
    // dark would not re-skin the reports until the WebView was rebuilt.
    private val themeScript: () -> String? = { null },
    /** Every address the page moves to, including Fava's in-page navigation. */
    private val onUrlChanged: (String) -> Unit = {},
    /** A document load began; [onPageLoaded] says when it ended (the native progress rule). */
    private val onPageBegan: (String) -> Unit = {},
    /** The page's renderer process died or was killed; the view is no longer usable. */
    private val onRendererGone: () -> Unit = {},
    /**
     * How many times a main-frame load that failed is tried again, after a short wait, before
     * it is reported. The local server can be a moment behind the WebView, or on a new
     * port after Android revived the app, and the first load then fails; Android shows its own
     * error page and *still* calls `onPageFinished`, which counted as "loaded" and took the
     * loading cover away, leaving that page on screen.
     */
    private val retries: Int = 0,
) : WebViewClient() {

    private var attemptsLeft = retries
    private var failedUrl: String? = null
    private var failedMessage: String? = null

    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
        onPageBegan(url)
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
        // Fava moves between reports without loading a new document, so onPageFinished does
        // not see it; the history update does.
        onUrlChanged(url)
    }

    /** Credentials for a server that sits behind a reverse proxy's login. */
    class HttpAuth(val username: String, val password: CharArray) {
        // A credential that prints itself is a credential in a bug report.
        override fun toString(): String = "HttpAuth(username=<redacted>, password=<redacted>)"
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url.toString()
        if (allowlist.isAllowed(url)) return false

        Log.i(TAG, "navigation blocked: ${request.url.scheme}://${request.url.host}")
        onBlocked(url)
        // A user tapping a genuine external link should still be able to follow it, but
        // only through the browser, after an explicit confirmation the caller shows.
        if (request.hasGesture() && request.isForMainFrame) onExternalLink(request.url)
        return true
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val url = request.url.toString()
        if (allowlist.isAllowed(url)) return null

        Log.i(TAG, "subresource blocked: ${request.url.scheme}://${request.url.host}")
        onBlocked(url)
        // An empty response, not null: null would let the request proceed.
        return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), null)
    }

    /**
     * Answers the reverse proxy's Basic-auth challenge, and only that proxy's.
     *
     * Fava has no login of its own, so a challenge can only come from something in front of
     * it. The check is the same allowlist the rest of this class uses: a redirect to another
     * host that asks for a password must get nothing, because handing credentials to
     * whoever asks is how they end up somewhere else.
     */
    override fun onReceivedHttpAuthRequest(
        view: WebView,
        handler: HttpAuthHandler,
        host: String,
        realm: String?,
    ) {
        val credentials = httpAuth?.invoke()
        if (credentials == null || !allowlist.allowsHost(host)) {
            Log.i(TAG, "auth challenge not answered for an unexpected host")
            handler.cancel()
            return
        }
        handler.proceed(credentials.username, String(credentials.password))
    }

    /**
     * Refuses a certificate that does not check out, and says so.
     *
     * The default `WebViewClient` already cancels, which is the safe half. The missing half
     * was telling anyone: a cancelled load leaves a blank white page and no explanation, so
     * a server with an expired certificate looked identical to a server with no reports.
     * There is deliberately no `proceed()` anywhere in this file.
     */
    override fun onReceivedSslError(
        view: WebView,
        handler: SslErrorHandler,
        error: SslError,
    ) {
        handler.cancel()
        onLoadProblem(
            Strings.get(R.string.web_cert_not_verified, describe(error)),
        )
    }

    /**
     * The renderer process behind the page is gone: Android reclaimed its memory, or it crashed.
     *
     * Not handling this takes the whole app down with it, and the system does this to a
     * WebView in the background more often than to almost anything else. Returning true says
     * the app has dealt with it, and obliges it to stop using this view: [onRendererGone]
     * drops it and builds another.
     */
    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
        Log.w(TAG, "the report renderer ended (crashed=${detail.didCrash()})")
        onRendererGone()
        return true
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        if (!request.isForMainFrame) return
        // Not reported yet: onPageFinished decides, after a retry or two, so the person sees
        // the loading cover and not a browser error page.
        failedUrl = request.url.toString()
        failedMessage = Strings.get(R.string.web_server_unreachable, error.description)
    }

    private fun describe(error: SslError): String = when (error.primaryError) {
        SslError.SSL_UNTRUSTED -> Strings.get(R.string.web_ssl_untrusted)
        SslError.SSL_EXPIRED -> Strings.get(R.string.web_ssl_expired)
        SslError.SSL_IDMISMATCH -> Strings.get(R.string.web_ssl_idmismatch)
        SslError.SSL_NOTYETVALID -> Strings.get(R.string.web_ssl_notyetvalid)
        SslError.SSL_DATE_INVALID -> Strings.get(R.string.web_ssl_date_invalid)
        else -> Strings.get(R.string.web_ssl_rejected)
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: android.webkit.WebResourceResponse,
    ) {
        // Only for the local server, which answers 401 until the session cookie is in place
        // and 5xx while Fava is still starting: those pages are plain text, not a report.
        if (retries == 0 || !request.isForMainFrame) return
        val status = errorResponse.statusCode
        if (status == 401 || status == 403 || status >= 500) {
            failedUrl = request.url.toString()
            failedMessage = Strings.get(R.string.web_reports_error, status)
        }
    }

    override fun onPageFinished(view: WebView, url: String) {
        val failed = failedUrl
        if (failed != null) {
            // This "page" is Android's error page, not a report: it is neither themed nor
            // counted as loaded, so the native cover stays up while the load is tried again.
            val message = failedMessage.orEmpty()
            failedUrl = null
            failedMessage = null
            if (attemptsLeft > 0) {
                attemptsLeft -= 1
                val wait = RETRY_WAIT_MS * (retries - attemptsLeft)
                view.postDelayed({ view.loadUrl(failed) }, wait)
            } else {
                attemptsLeft = retries
                onLoadProblem(message)
            }
            return
        }
        attemptsLeft = retries
        // Applied per page rather than once: Fava serves a fresh document for each report,
        // so a style injected into one page is gone by the next.
        //
        // The page counts as loaded, and the native cover goes, only after the style has run
        // *and* the WebView has drawn a frame that includes it. Calling onPageLoaded
        // straight after the asynchronous evaluateJavascript uncovered Fava's own layout and
        // colours for a moment before the app's were applied.
        val script = themeScript()
        if (script == null) {
            onPageLoaded(url)
            return
        }
        view.evaluateJavascript(script) {
            view.postVisualStateCallback(
                url.hashCode().toLong(),
                object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        onPageLoaded(url)
                    }
                },
            )
        }
    }

    private companion object {
        const val RETRY_WAIT_MS = 600L
    }
}

/**
 * Applies every WebView hardening rule from docs/architecture.md §4 and
 * docs/threat-model.md §3.4. Kept separate from the composable so instrumentation tests
 * can assert the settings directly.
 */
@SuppressLint("SetJavaScriptEnabled")
fun WebView.applyBeancountHardening(debuggingAllowed: Boolean = false) {
    settings.apply {
        // Fava renders every report client-side, so JavaScript is not optional.
        javaScriptEnabled = true
        domStorageEnabled = true

        allowFileAccess = false
        allowContentAccess = false
        @Suppress("DEPRECATION")
        allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        allowUniversalAccessFromFileURLs = false

        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        setGeolocationEnabled(false)
        // A no-op since API 26, so at minSdk 29 this changes nothing. Kept and
        // suppressed rather than deleted: WebViewHardeningTest asserts the posture,
        // and the line is where a reader looks to see that form data was considered.
        @Suppress("DEPRECATION")
        saveFormData = false
        cacheMode = WebSettings.LOAD_DEFAULT
    }
    // Deliberately no addJavascriptInterface: the Fava WebView gets no bridge into the
    // app, in either edition.
    WebView.setWebContentsDebuggingEnabled(debuggingAllowed)

    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
}

/**
 * Hands the per-process token to the WebView as a cookie scoped to the loopback origin.
 * The token never appears in a URL, so it cannot leak through history, logs, or a
 * `Referer` header.
 */
fun installSessionToken(origin: String, token: String) {
    CookieManager.getInstance().apply {
        setAcceptCookie(true)
        // HttpOnly: the token authenticates requests to the loopback engine, and nothing on
        // the page has any reason to read it. Without the flag, script running in the Fava
        // document could — and the page renders a ledger, so it is not a place to be generous.
        // The browser still sends the cookie; only script is shut out.
        setCookie(origin, "bca_token=$token; Path=/; SameSite=Strict; HttpOnly")
        flush()
    }
}

fun clearSessionToken(origin: String) {
    CookieManager.getInstance().apply {
        setCookie(origin, "bca_token=; Path=/; Max-Age=0")
        flush()
    }
}

/**
 * Identifies pages hosted by the same fava-dashboards extension document.
 *
 * The extension is a single-page app: `/extension/FavaDashboards/?dashboard=…` is one
 * document whose `dashboard` query selects the visible dashboard. Moving between two such
 * URLs within an already-loaded document can be done in the page, without asking the WebView
 * to reload the bundle and recompile its configuration.
 */
internal object DashboardNavigation {
    private data class Target(val document: String, val dashboard: String)

    private fun parse(url: String?): Target? {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val uri = runCatching { java.net.URI(clean) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val authority = uri.authority?.lowercase() ?: return null
        // Decode percent-encoding before comparing: WebView may report the same Chinese
        // ledger slug decoded while the app builds the target URL encoded.
        val path = (uri.path ?: "").trimEnd('/')
        if (!path.endsWith("/extension/FavaDashboards", ignoreCase = true)) return null
        val dashboard = uri.rawQuery
            ?.split('&')
            ?.firstOrNull { it.substringBefore('=') == "dashboard" }
            ?.substringAfter('=', "")
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            .orEmpty()
        return Target("$scheme://$authority$path", dashboard)
    }

    /** A stable key for the document hosting fava-dashboards, or null for other pages. */
    fun documentKey(url: String?): String? = parse(url)?.document

    /** The selected dashboard id in one of the extension's URLs, or null for other pages. */
    fun dashboardId(url: String?): String? = parse(url)?.dashboard?.takeIf { it.isNotBlank() }

    /** True when [to] names another dashboard inside the same extension document as [from]. */
    fun canSwitchInPage(from: String?, to: String?): Boolean {
        val source = parse(from) ?: return false
        val target = parse(to) ?: return false
        return source.document == target.document &&
            source.dashboard.isNotBlank() &&
            target.dashboard.isNotBlank()
    }

    /** True when [to] points at the same page and dashboard as [from], decoded or not. */
    fun sameDestination(from: String?, to: String?): Boolean {
        val source = parse(from)
        val target = parse(to)
        if (source != null && target != null) return source == target
        return from?.trim()?.trimEnd('/') == to?.trim()?.trimEnd('/')
    }
}

/**
 * A report WebView that outlives the Reports tab.
 *
 * Leaving Reports used to dispose of the WebView, so every visit started Fava again from its
 * first page -- slow on a large ledger, and it forgot the report the person was reading.
 * Held by the app's composition, it is only moved from one parent to the next, and it loads
 * nothing unless the address the app asks for changes.
 */
class RetainedWebView {
    internal var view: WebView? = null
    internal var requested: String? = null

    /**
     * Which local engine session [requested] was loaded from.
     *
     * The replacement server can land on the same ephemeral port with a new session token;
     * comparing only the URL would keep showing the old page, whose next request answers with
     * a connection error or 401 instead of the rebuilt report.
     */
    internal var requestedKey: Any? = null
    /** A target queued while the document was still loading; consumed by the next load. */
    internal var pendingRequest: String? = null
    internal var loaded: Boolean = false

    /** Where the page is now, including in-page moves. */
    var currentUrl by androidx.compose.runtime.mutableStateOf<String?>(null)
        internal set

    /**
     * The page the app's own request landed on -- for the ledger's index, the report the
     * file's `default-page` Fava option names -- which Back returns to before leaving Reports.
     */
    var landing by androidx.compose.runtime.mutableStateOf<String?>(null)
        internal set

    /** Whether the page is somewhere other than where it landed. */
    val awayFromLanding: Boolean
        get() {
            val here = currentUrl?.trimEnd('/') ?: return false
            val home = landing?.trimEnd('/') ?: return false
            return here != home
        }

    /** Loads [url] in the retained page, if there is one. */
    fun load(url: String) {
        view?.loadUrl(url)
    }
}

/** The report page kept for the app's Reports tab; provided by the app's composition. */
val LocalReportsPage = androidx.compose.runtime.staticCompositionLocalOf<RetainedWebView?> { null }

/**
 * The Reports top bar's way into Fava's sidebar.
 *
 * A small handle rather than a callback threaded through every layer: the native bar lives
 * above the surface, while the WebView that owns Fava is inside it. [FavaWebView] registers
 * the one-way script here while its page is on screen; the bar calls [toggle]. Still no
 * JavaScript bridge -- the app calls a script into the page, never the other way round.
 */
class ReportsSidebarHandle {
    internal var onToggle: (() -> Unit)? = null
    internal var onToggleFilters: (() -> Unit)? = null
    internal var onOpenAddEntry: (() -> Unit)? = null

    fun toggle() {
        onToggle?.invoke()
    }

    fun toggleFilters() {
        onToggleFilters?.invoke()
    }

    fun openAddEntry(): Boolean {
        val action = onOpenAddEntry ?: return false
        action()
        return true
    }
}

@Composable
fun FavaWebView(
    url: String,
    allowlist: OriginAllowlist,
    modifier: Modifier = Modifier,
    debuggingAllowed: Boolean = false,
    onBlocked: (String) -> Unit = {},
    onExternalLink: (Uri) -> Unit = {},
    httpAuth: (() -> AllowlistWebViewClient.HttpAuth?)? = null,
    onLoadProblem: (String) -> Unit = {},
    /** Keeps the page across leaving and returning; null for a page of its own. */
    retained: RetainedWebView? = null,
    /**
     * Changes whenever the server identity changes (for the local engine, its session token).
     * A retained page reloads when this changes even if the URL, including its port, is the same.
     */
    reloadKey: Any? = null,
    /** Lets the native Reports bar toggle Fava's sidebar; null where the bar is absent. */
    sidebarHandle: ReportsSidebarHandle? = null,
    /** Receives chart fullscreen enter/exit markers so the app shell can hide its chrome. */
    fullscreenHost: ChartFullscreenHost? = null,
    /** Ordered URLs of the custom dashboard tabs, enabling horizontal swipe between them. */
    swipeUrls: List<String> = emptyList(),
) {
    // Whether the page has ever finished loading, so the native shell can hold something in
    // front of a blank WebView. A report takes a moment to render and Fava paints white
    // until it does, which read as the app having lost the screen. Nothing is injected into
    // the page and nothing about the WebView's security changes: this is a native cover over
    // a native slot, removed when Fava says it is ready.
    //
    // Dashboard switches happen inside the same document, so they share one loading state:
    // keying it by the full URL would drop the already-loaded page back behind the native
    // cover each time the person moved between Overview, Investments and Expenses.
    // This state object is deliberately stable across recompositions and URL changes. The
    // long-lived probe effect below closes over this delegate; a keyed rememberSaveable
    // replaced the state object when the URL or session changed, leaving the effect updating
    // an orphaned state while the UI kept showing the loading cover forever.
    var loaded by androidx.compose.runtime.remember {
        val page = retained
        androidx.compose.runtime.mutableStateOf(
            page != null &&
                page.loaded &&
                page.requestedKey == reloadKey &&
                (page.requested == url ||
                    DashboardNavigation.canSwitchInPage(page.currentUrl ?: page.requested, url)),
        )
    }
    // Recomputed when the palette changes, so switching theme re-skins the reports on their
    // next load without restarting anything.
    val scheme = androidx.compose.material3.MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    // The same green and amber the journal draws movements in, so a figure keeps its colour
    // across the boundary between the app's own screens and Fava's.
    val ledger = io.github.pintofi.beanbook.app.ui.theme.BeancountTheme.ledger
    val filterTitle = stringResource(R.string.reports_filters_title)
    val filterClose = stringResource(R.string.reports_filters_close_cd)
    val filterReset = stringResource(R.string.reports_filters_reset)
    val filterApply = stringResource(R.string.reports_filters_apply)
    val swipeScript = androidx.compose.runtime.remember(swipeUrls) {
        FavaTheme.tabSwipeScript(swipeUrls)
    }
    val themeScript = androidx.compose.runtime.remember(
        scheme,
        dark,
        ledger,
        filterTitle,
        filterClose,
        filterReset,
        filterApply,
        swipeScript,
    ) {
        FavaTheme.script(scheme, dark, ledger, filterTitle, filterClose, filterReset, filterApply) +
            "\n" + swipeScript
    }
    val currentTheme = androidx.compose.runtime.rememberUpdatedState(themeScript)
    val currentFullscreenHost = androidx.compose.runtime.rememberUpdatedState(fullscreenHost)

    // Whether Fava is working on something right now: a document load,
    // from onPageStarted to onPageFinished, or one of Fava's own in-page navigations, which load
    // no document and are read from its header spinner. A 30 s report used to show no native
    // sign of life at all (device audit 2026-10-10).
    var documentLoading by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var favaBusy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // Whether the page's JavaScript has stopped answering our probe. Fava's dashboards extension
    // parses its bundled app and config on the WebView's main thread; while that runs, even a
    // timer or a probe callback waits behind it, so a missing answer is itself the sign of work.
    var rendererStalled by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // Where the page is now, kept locally even for a page that is not retained, so the progress
    // label can say "dashboard" for an extension route.
    var pageUrl by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(retained?.currentUrl ?: url)
    }
    val webRef = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<WebView?>(null) }
    // Bumped when the page's renderer dies, which discards the WebView and builds a new one.
    val rebuilds = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // Timing anchors for the diagnostic log: document load start and the page it belongs to.
    val traceStartedAt = androidx.compose.runtime.remember { AtomicLong(0L) }
    val tracePage = androidx.compose.runtime.remember { AtomicReference("(none)") }
    val traceStallStartedAt = androidx.compose.runtime.remember { AtomicLong(0L) }
    val traceLoadedAt = androidx.compose.runtime.remember { AtomicLong(0L) }
    // Bumped for every full document load, so a probe answered by the previous document can
    // never reveal the new one or mark it idle.
    val navigationEpoch = androidx.compose.runtime.remember { AtomicLong(0L) }

    // The native Reports bar drives Fava's hidden sidebar button and its filter panel through
    // one-way scripts. Registered with the live WebView and cleared when that same page
    // leaves, so a tap can never aim at a destroyed view or the previous screen's page.
    androidx.compose.runtime.DisposableEffect(webRef.value, sidebarHandle) {
        val web = webRef.value
        val handle = sidebarHandle
        if (web != null && handle != null) {
            val sidebarAction = { web.evaluateJavascript(FavaTheme.TOGGLE_SIDEBAR, null) }
            val filtersAction = { web.evaluateJavascript(FavaTheme.TOGGLE_FILTERS, null) }
            val addAction = { web.evaluateJavascript(FavaTheme.OPEN_ADD_TRANSACTION, null) }
            handle.onToggle = sidebarAction
            handle.onToggleFilters = filtersAction
            handle.onOpenAddEntry = addAction
            onDispose {
                if (handle.onToggle === sidebarAction) handle.onToggle = null
                if (handle.onToggleFilters === filtersAction) handle.onToggleFilters = null
                if (handle.onOpenAddEntry === addAction) handle.onOpenAddEntry = null
                // The retained WebView outlives the Reports tab; close a panel it left open
                // so returning to Reports does not land on a scrim.
                runCatching { web.evaluateJavascript(FavaTheme.CLOSE_FILTERS, null) }
            }
        } else {
            onDispose {}
        }
    }

    // System Back (or any host-side exit) asks the page to close its expanded chart; the page
    // answers with the matching `BeanbookFullscreen 0` marker, which puts the app chrome back.
    androidx.compose.runtime.DisposableEffect(webRef.value, fullscreenHost) {
        val web = webRef.value
        val host = fullscreenHost
        if (web != null && host != null) {
            val exitAction = {
                web.evaluateJavascript(EXIT_CHART_FULLSCREEN_JS) { answer ->
                    if (probeBoolean(answer) == false) host.onChange(false)
                }
            }
            host.onExit = exitAction
            onDispose {
                if (host.onExit === exitAction) host.onExit = null
                runCatching { host.onChange(false) }
            }
        } else {
            onDispose {}
        }
    }

    val onLoaded = androidx.compose.runtime.rememberUpdatedState { at: String ->
        currentFullscreenHost.value?.onChange?.invoke(false)
        documentLoading = false
        val page = retained
        // A dashboard switch made while an earlier document was still finishing must not be
        // overwritten by the older document's landing URL.
        val queued = page?.pendingRequest
        page?.pendingRequest = null
        val pending = queued?.takeIf {
            !DashboardNavigation.sameDestination(at, it) && page.requestedKey == reloadKey
        }
        val pendingSwitch = pending?.takeIf {
            DashboardNavigation.canSwitchInPage(at, it)
        }
        val pendingFull = pending?.takeIf {
            pendingSwitch == null && page?.view != null
        }
        if (pendingFull != null) {
            // The previous document finished after the user already asked for another one
            // that cannot be reached from it (for example a dashboard requested while the
            // bare ledger root was loading). Start that document now instead of leaving the
            // old page marked as the new one.
            navigationEpoch.incrementAndGet()
            traceStartedAt.set(SystemClock.elapsedRealtime())
            tracePage.set(timingPageLabel(pendingFull))
            traceLoadedAt.set(0L)
            documentLoading = true
            page?.loaded = false
            page?.landing = null
            loaded = false
            pageUrl = pendingFull
            Diagnostics.i(
                TIMING_TAG,
                "request full ${timingPageLabel(pendingFull)} reason=superseded from=${timingPageLabel(at)}",
            )
            page?.view?.loadUrl(pendingFull)
        } else {
        val shown = pendingSwitch ?: at
        // An extension page is only its empty mount node until Fava's module has built it.
        // Keep the full cover over it until the probe below has seen its content, instead of
        // uncovering a blank shell (or a browser error page) before the dashboard appears.
        val extension = at.contains("/extension/")
        pageUrl = shown
        val elapsed = if (traceStartedAt.get() > 0L) {
            SystemClock.elapsedRealtime() - traceStartedAt.get()
        } else {
            -1L
        }
        Diagnostics.i(TIMING_TAG, "page loaded ${timingPageLabel(shown)} elapsed=${elapsed}ms")
        traceLoadedAt.set(if (extension) SystemClock.elapsedRealtime() else 0L)
        if (!extension) loaded = true
        page?.let {
            if (!it.loaded || it.landing == null) it.landing = shown
            it.loaded = !extension
            it.currentUrl = shown
        }
        if (pendingSwitch != null) {
            val view = page?.view
            if (view != null) {
                Diagnostics.i(
                    TIMING_TAG,
                    "pending in-page ${timingPageLabel(pendingSwitch)}",
                )
                view.evaluateJavascript(FavaTheme.navigateInPage(pendingSwitch)) { answer ->
                    if (answer != "true" && page.requested == pendingSwitch &&
                        page.requestedKey == reloadKey && page.view === view
                    ) {
                        navigationEpoch.incrementAndGet()
                        traceStartedAt.set(SystemClock.elapsedRealtime())
                        tracePage.set(timingPageLabel(pendingSwitch))
                        traceLoadedAt.set(0L)
                        documentLoading = true
                        page.loaded = false
                        page.landing = null
                        loaded = false
                        pageUrl = pendingSwitch
                        Diagnostics.w(
                            TIMING_TAG,
                            "pending in-page failed, full load ${timingPageLabel(pendingSwitch)}",
                        )
                        view.loadUrl(pendingSwitch)
                    }
                }
            }
        }
        }
    }.value

    androidx.compose.foundation.layout.Box(modifier) {
    androidx.compose.runtime.key(rebuilds.intValue) {
    AndroidView(
        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
        factory = { context ->
            // A FrameLayout around the WebView, not the WebView on its own. `AndroidView`
            // measures its view once with an unconstrained height, and a WebView measured
            // that way tells Chromium its viewport height is zero -- so `100vh` resolves to
            // **0** and stays there. Reports laid out in ordinary flow were unaffected and
            // looked right; Fava's editor sizes itself entirely in viewport units, so it
            // collapsed into nothing and the page came up blank with the whole document
            // present in the DOM. The wrapper absorbs that measure pass and the WebView is
            // laid out MATCH_PARENT inside it, which is what makes `vh` mean something
            // (`ViewportUnitsTest`).
            android.widget.FrameLayout(context).apply {
                val kept = retained?.view
                (kept?.parent as? android.view.ViewGroup)?.removeView(kept)
                val web = (kept ?: WebView(context).apply { applyBeancountHardening(debuggingAllowed) }).apply {
                    retained?.view = this
                    webRef.value = this
                    // Reading console messages is not a bridge: it only relays the page's
                    // own timing markers to Diagnostics, and in debug builds the rest too.
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                            timingConsolePayload(message.message())?.let { payload ->
                                Diagnostics.i(TIMING_TAG, "page $payload")
                                return true
                            }
                            fullscreenConsoleState(message.message())?.let { active ->
                                currentFullscreenHost.value?.onChange?.invoke(active)
                                return true
                            }
                            if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                val text = message.message().orEmpty()
                                    .replace('\n', ' ')
                                    .take(300)
                                Diagnostics.w(TIMING_TAG, "page console error $text")
                            }
                            if (!debuggingAllowed) return false
                            Log.i(
                                TAG,
                                "console ${message.messageLevel()}: ${message.message()} " +
                                    "(${message.sourceId()}:${message.lineNumber()})",
                            )
                            return true
                        }
                    }
                    webViewClient = AllowlistWebViewClient(
                        allowlist = allowlist,
                        onBlocked = onBlocked,
                        onExternalLink = onExternalLink,
                        httpAuth = httpAuth,
                        onLoadProblem = onLoadProblem,
                        onPageLoaded = { onLoaded(it) },
                        themeScript = { currentTheme.value },
                        onUrlChanged = {
                            pageUrl = it
                            retained?.currentUrl = it
                        },
                        onPageBegan = { beganUrl ->
                            val label = timingPageLabel(beganUrl)
                            navigationEpoch.incrementAndGet()
                            traceStartedAt.set(SystemClock.elapsedRealtime())
                            tracePage.set(label)
                            traceLoadedAt.set(0L)
                            Diagnostics.i(TIMING_TAG, "page begin $label")
                            documentLoading = true
                            pageUrl = beganUrl
                            retained?.currentUrl = beganUrl
                            // A new document (a retry or another report) must stay behind the
                            // native cover until it succeeds; otherwise the previous page's
                            // loaded state exposes the browser's error page during retries.
                            loaded = false
                            retained?.loaded = false
                        },
                        onRendererGone = {
                            navigationEpoch.incrementAndGet()
                            Diagnostics.w(TIMING_TAG, "renderer gone at ${timingPageLabel(pageUrl)}")
                            // A dead WebView cannot be used again. It leaves the retained slot
                            // and the screen, and a new one is built in its place and loads
                            // the same address.
                            webRef.value = null
                            retained?.view = null
                            retained?.requested = null
                            retained?.requestedKey = null
                            retained?.pendingRequest = null
                            retained?.loaded = false
                            loaded = false
                            (parent as? android.view.ViewGroup)?.removeView(this)
                            destroy()
                            rebuilds.intValue += 1
                            // A server the user hosts has no retry of its own to fall back on.
                            if (retained == null) {
                                onLoadProblem(
                                    Strings.get(R.string.web_view_closed),
                                )
                            }
                        },
                        // The local server is retried; a server the user hosts is reported at once.
                        retries = if (retained != null) 4 else 0,
                    )
                }
                addView(
                    web,
                    android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        },
        update = { host ->
            val view = host.getChildAt(0) as? WebView ?: return@AndroidView
            val page = retained
            val sessionChanged = page != null && page.requestedKey != reloadKey
            // A retained page loads only when the app asks for a different address or a new
            // engine session, never because the person moved to another report inside it.
            val requestChanged = if (page != null) {
                page.requested != url
            } else {
                view.url != url
            }
            // Before the load, so the first request to a new origin is already allowed.
            (view.webViewClient as? AllowlistWebViewClient)?.allowlist = allowlist
            if (requestChanged || sessionChanged) {
                // The extension route is what identifies the retained dashboard document. A
                // late history callback from Fava can overwrite `currentUrl` with a route
                // that has no dashboard query, so fall back to the last address this app
                // requested and the WebView's own URL before deciding to reload everything.
                val currentPage = listOf(page?.currentUrl, view.url, page?.requested)
                    .firstOrNull { DashboardNavigation.documentKey(it) != null }
                    ?: page?.currentUrl ?: page?.requested ?: view.url
                val inPage = page != null &&
                    !sessionChanged &&
                    !documentLoading &&
                    DashboardNavigation.canSwitchInPage(currentPage, url)
                if (page != null && !sessionChanged && documentLoading) {
                    // A full document load is still in flight. Evaluating navigateInPage now
                    // would run against the outgoing document and get wiped when the load
                    // commits; queue the target and let onLoaded continue from the new page.
                    page.requested = url
                    page.requestedKey = reloadKey
                    page.pendingRequest = url
                    pageUrl = url
                    Diagnostics.i(
                        TIMING_TAG,
                        "request queued ${timingPageLabel(url)} while loading ${timingPageLabel(currentPage)}",
                    )
                } else if (inPage) {
                    // Same fava-dashboards document: update its router in the page instead of
                    // reloading the WebView, so the compiled dashboard config is kept.
                    page.requested = url
                    page.requestedKey = reloadKey
                    page.pendingRequest = null
                    page.currentUrl = url
                    pageUrl = url
                    if (page.loaded) loaded = true
                    // An in-page switch is a fresh wait for the report's next frame. Without
                    // resetting the trace anchor the next onPageFinished reports the whole
                    // session age (hours) instead of how long this switch actually took.
                    traceStartedAt.set(SystemClock.elapsedRealtime())
                    tracePage.set(timingPageLabel(url))
                    traceLoadedAt.set(0L)
                    Diagnostics.i(TIMING_TAG, "request in-page ${timingPageLabel(url)}")
                    val fallbackToFullLoad = {
                        if (page.requested == url &&
                            page.requestedKey == reloadKey &&
                            page.view === view
                        ) {
                            Diagnostics.w(TIMING_TAG, "in-page failed, full load ${timingPageLabel(url)}")
                            navigationEpoch.incrementAndGet()
                            documentLoading = true
                            page.loaded = false
                            page.landing = null
                            loaded = false
                            pageUrl = url
                            view.loadUrl(url)
                        }
                    }
                    val asked = runCatching {
                        view.evaluateJavascript(FavaTheme.navigateInPage(url)) { answer ->
                            if (answer != "true") fallbackToFullLoad()
                        }
                    }.isSuccess
                    if (!asked) fallbackToFullLoad()
                } else {
                    page?.let {
                        it.requested = url
                        it.requestedKey = reloadKey
                        it.pendingRequest = null
                        it.loaded = false
                        it.landing = null
                    }
                    navigationEpoch.incrementAndGet()
                    documentLoading = true
                    pageUrl = url
                    loaded = false
                    val why = when {
                        page == null -> "unretained"
                        sessionChanged -> "session"
                        DashboardNavigation.documentKey(url) == null -> "not-dashboard"
                        else -> "different-document"
                    }
                    Diagnostics.i(
                        TIMING_TAG,
                        "request full ${timingPageLabel(url)} reason=$why from=${timingPageLabel(currentPage)}",
                    )
                    view.loadUrl(url)
                }
            } else {
                // Same page, new palette: re-skin what is already on screen instead of
                // waiting for the user to navigate somewhere.
                view.evaluateJavascript(currentTheme.value, null)
            }
        },
    )
    }

    // The report fading up over the shell's own loading rule, rather than a white page
    // becoming a report between two frames. An instant swap with animations off (design-
    // direction §9): the audit found this fade running regardless.
    val motion = io.github.pintofi.beanbook.app.ui.theme.LocalMotionEnabled.current
    androidx.compose.animation.AnimatedVisibility(
        visible = !loaded,
        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
        enter = androidx.compose.animation.fadeIn(
            if (motion) {
                io.github.pintofi.beanbook.app.ui.theme.MotionRole.fade()
            } else {
                androidx.compose.animation.core.snap()
            },
        ),
        exit = androidx.compose.animation.fadeOut(
            if (motion) {
                io.github.pintofi.beanbook.app.ui.theme.MotionRole.replace()
            } else {
                androidx.compose.animation.core.snap()
            },
        ),
        label = stringResource(R.string.report),
    ) {
        ReportLoading(
            dashboard = pageUrl.contains("/extension/"),
            resetKey = url,
        )
    }

    // Fava's own state, read while Reports is on screen. evaluateJavascript hands the result to
    // the app's callback; the page is given nothing and can call nothing (no JS bridge).
    androidx.compose.runtime.LaunchedEffect(webRef.value) {
        val web = webRef.value ?: return@LaunchedEffect
        fun elapsedMs(): Long =
            if (traceStartedAt.get() <= 0L) 0L else SystemClock.elapsedRealtime() - traceStartedAt.get()
        fun revealDashboard(source: String) {
            loaded = true
            retained?.loaded = true
            Diagnostics.i(
                TIMING_TAG,
                "dashboard visible ${timingPageLabel(pageUrl)} source=$source elapsed=${elapsedMs()}ms",
            )
        }
        fun applyProbe(answer: String?, source: String, epoch: Long) {
            if (epoch != navigationEpoch.get() || documentLoading) return
            val busy = probeBoolean(answer)
            if (busy == null) {
                Diagnostics.w(
                    TIMING_TAG,
                    "probe unreadable ${timingPageLabel(pageUrl)} answer=${answer?.take(40)}",
                )
                return
            }
            if (busy != favaBusy) {
                Diagnostics.i(TIMING_TAG, "fava busy=$busy elapsed=${elapsedMs()}ms")
            }
            favaBusy = busy
            if (loaded || !isDashboardPage(pageUrl)) return
            if (!busy) {
                revealDashboard(source)
                return
            }
            val loadedAt = traceLoadedAt.get()
            if (loadedAt > 0L &&
                SystemClock.elapsedRealtime() - loadedAt >= DASHBOARD_REVEAL_DEADLINE_MS
            ) {
                Diagnostics.w(
                    TIMING_TAG,
                    "dashboard deadline ${timingPageLabel(pageUrl)} elapsed=${elapsedMs()}ms",
                )
                revealDashboard("deadline")
            }
        }
        while (true) {
            if (!documentLoading) {
                val epoch = navigationEpoch.get()
                val answered = kotlinx.coroutines.CompletableDeferred<String?>()
                val asked = runCatching {
                    web.evaluateJavascript(FavaTheme.BUSY_PROBE) { answer -> answered.complete(answer) }
                }.isSuccess
                if (!asked) {
                    rendererStalled = false
                    favaBusy = false
                } else {
                    val first = kotlinx.coroutines.withTimeoutOrNull(BUSY_PROBE_TIMEOUT_MS) {
                        answered.await()
                    }
                    if (first == null) {
                        // The renderer did not answer in time: its main thread is busy. Wait for
                        // the same answer to arrive before probing again, so no callbacks pile up
                        // behind a long parse; the answer itself says whether Fava is still busy.
                        if (navigationEpoch.get() != epoch) {
                            rendererStalled = false
                        } else {
                            if (!rendererStalled) {
                                traceStallStartedAt.set(SystemClock.elapsedRealtime())
                                Diagnostics.i(
                                    TIMING_TAG,
                                    "probe timeout ${timingPageLabel(pageUrl)} elapsed=${elapsedMs()}ms",
                                )
                            }
                            rendererStalled = true
                            val late = kotlinx.coroutines.withTimeoutOrNull(BUSY_PROBE_LATE_MS) {
                                answered.await()
                            }
                            if (late != null) {
                                if (navigationEpoch.get() != epoch) {
                                    rendererStalled = false
                                } else {
                                    val stalledFor =
                                        SystemClock.elapsedRealtime() - traceStallStartedAt.get()
                                    Diagnostics.i(
                                        TIMING_TAG,
                                        "probe resumed ${timingPageLabel(pageUrl)} stalled=${stalledFor}ms elapsed=${elapsedMs()}ms",
                                    )
                                    rendererStalled = false
                                    applyProbe(late, "late-probe", epoch)
                                }
                            }
                        }
                        // Still no answer: leave rendererStalled true so the progress mark does
                        // not blink off while the renderer remains blocked; the next probe asks
                        // again until a late answer finally arrives.
                    } else if (navigationEpoch.get() == epoch) {
                        rendererStalled = false
                        applyProbe(first, "probe", epoch)
                    }
                }
            } else {
                rendererStalled = false
            }
            kotlinx.coroutines.delay(BUSY_POLL_MS)
        }
    }
    if (loaded) {
        ReportWorking(
            busy = documentLoading || favaBusy || rendererStalled,
            dashboard = pageUrl.contains("/extension/"),
            resetKey = url,
        )
    }
    }
}

/**
 * What stands in front of a report that has not arrived.
 *
 * The app's own paper and its own rule, filling: the same mark the startup screen draws,
 * because this is the same kind of wait. It covers the WebView rather than replacing it, so
 * Fava is loading underneath the whole time and nothing is torn down when it finishes.
 */
@Composable
private fun ReportLoading(dashboard: Boolean = false, resetKey: Any? = Unit) {
    androidx.compose.foundation.layout.Column(
        modifier = androidx.compose.ui.Modifier
            .fillMaxSize()
            .background(androidx.compose.material3.MaterialTheme.colorScheme.background)
            .padding(horizontal = 20.dp, vertical = 32.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
        // Still when animations are off (LedgerProgressRule).
        io.github.pintofi.beanbook.app.ui.LedgerProgressRule()
        // The elapsed count tells a long first render apart from a stuck screen. It belongs
        // to the page being opened, not to the screen: switching tabs while the first
        // document was still compiling used to carry the old count onto the next tab.
        var waitedSeconds by androidx.compose.runtime.remember(resetKey) {
            androidx.compose.runtime.mutableStateOf(0)
        }
        androidx.compose.runtime.LaunchedEffect(resetKey) {
            waitedSeconds = 0
            val startedAt = android.os.SystemClock.elapsedRealtime()
            while (true) {
                waitedSeconds = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt()
                kotlinx.coroutines.delay(500L)
            }
        }
        val label = stringResource(if (dashboard) R.string.loading_dashboard else R.string.drawing_report)
        androidx.compose.material3.Text(
            if (waitedSeconds > 0) {
                label + " " + stringResource(R.string.report_working_seconds, waitedSeconds)
            } else {
                label
            },
            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (dashboard && waitedSeconds >= SLOW_DASHBOARD_HINT_SECONDS) {
            androidx.compose.material3.Text(
                stringResource(R.string.loading_dashboard_slow),
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** How often Reports asks Fava whether it is busy: often enough to feel immediate, cheap. */
private const val BUSY_POLL_MS = 400L

/**
 * How long the renderer gets to answer a probe before the probe counts as a frozen main thread.
 * A normal answer is a few milliseconds; well past that still catches the dashboard load within
 * the first second while tolerating a hiccup on a slow phone.
 */
private const val BUSY_PROBE_TIMEOUT_MS = 700L

/**
 * How long a stalled probe waits for its late answer. The answer proves the renderer is alive
 * again; if it was dropped (the page navigated underneath it), give up and let the next probe
 * ask afresh rather than leaving the progress mark up forever.
 */
private const val BUSY_PROBE_LATE_MS = 5_000L

/** How long Fava may work before the progress rule appears: a quick page shows no flicker. */
private const val BUSY_SHOW_AFTER_MS = 250L

/** How long it may work before the words appear as well. */
private const val BUSY_WORDS_AFTER_MS = 3_000L

/** After this long on a dashboard page, say that the first render is slow. */
private const val SLOW_DASHBOARD_HINT_SECONDS = 10

/** Never leave the native cover up forever if a dashboard keeps reporting itself busy. */
private const val DASHBOARD_REVEAL_DEADLINE_MS = 20_000L

/**
 * The native sign that a report is on its way, over a page that is already showing
 *: the ledger's rule filling across the top as soon as a wait is
 * noticeable, and after a few seconds a line saying so, announced politely. Both go the moment
 * Fava is done.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ReportWorking(
    busy: Boolean,
    dashboard: Boolean = false,
    resetKey: Any? = Unit,
) {
    var showRule by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var showWords by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var waitedSeconds by androidx.compose.runtime.remember(resetKey) {
        androidx.compose.runtime.mutableStateOf(0)
    }
    androidx.compose.runtime.LaunchedEffect(busy, resetKey) {
        waitedSeconds = 0
        if (busy) {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(BUSY_SHOW_AFTER_MS)
            showRule = true
            kotlinx.coroutines.delay(BUSY_WORDS_AFTER_MS - BUSY_SHOW_AFTER_MS)
            showWords = true
            while (true) {
                waitedSeconds = ((android.os.SystemClock.elapsedRealtime() - startedAt) / 1000L).toInt()
                kotlinx.coroutines.delay(500L)
            }
        } else {
            showRule = false
            showWords = false
        }
    }
    OldWebViewNotice(Modifier.align(androidx.compose.ui.Alignment.TopCenter))
    if (showRule) {
        io.github.pintofi.beanbook.app.ui.LedgerProgressRule(
            modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.TopCenter),
        )
    }
    io.github.pintofi.beanbook.app.ui.LedgerReveal(
        visible = showWords,
        label = stringResource(R.string.reportworking),
        modifier = androidx.compose.ui.Modifier
            .align(androidx.compose.ui.Alignment.BottomCenter)
            .padding(bottom = 24.dp),
    ) {
        androidx.compose.material3.Surface(
            shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
            color = androidx.compose.material3.MaterialTheme.colorScheme.inverseSurface,
            contentColor = androidx.compose.material3.MaterialTheme.colorScheme.inverseOnSurface,
            shadowElevation = 3.dp,
            modifier = androidx.compose.ui.Modifier.semantics {
                liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
            },
        ) {
            androidx.compose.foundation.layout.Row(
                modifier = androidx.compose.ui.Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
            ) {
                io.github.pintofi.beanbook.app.ui.LedgerLoadingIndicator(
                    size = 20.dp,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.inverseOnSurface,
                )
                androidx.compose.material3.Text(
                    stringResource(if (dashboard) R.string.loading_dashboard else R.string.drawing_report),
                    style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
                )
                if (waitedSeconds > 0) {
                    androidx.compose.material3.Text(
                        stringResource(R.string.report_working_seconds, waitedSeconds),
                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.inverseOnSurface
                            .copy(alpha = 0.75f),
                    )
                }
            }
        }
    }
}
