package com.caesiumstudio.bitstream.webview

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.caesiumstudio.bitstream.MainFragment
import com.caesiumstudio.bitstream.R
import com.caesiumstudio.bitstream.data.Analytics
import kotlinx.coroutines.launch

class WebViewFragment : Fragment() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var cursor: View
    private var siteUrl: String = ""

    private var cachedUserAgent: String = ""

    // Cached prefs values — read once in onViewCreated, not on every D-pad event
    private var cursorSpeedPref: Float = 1.0f
    private var scrollSpeedPref: Float = 1.0f

    // Cursor position in pixels
    private var cursorX = 0f
    private var cursorY = 0f

    // How fast the cursor moves per D-pad repeat event (dp converted to px at runtime)
    private val CURSOR_STEP_DP = 8f

    // Speed multipliers read from settings on each move (so changes take effect immediately)
    private fun cursorSpeedMultiplier(): Float = cursorSpeedPref

    private fun scrollSpeedMultiplier(): Float = scrollSpeedPref

    // Auto-repeat while key held: fires every REPEAT_INTERVAL_MS after REPEAT_DELAY_MS
    private val REPEAT_DELAY_MS = 300L
    private val REPEAT_INTERVAL_MS = 50L  // ~20fps

    // Edge scroll: fires every EDGE_SCROLL_INTERVAL_MS while key held at edge
    private val EDGE_SCROLL_DELAY_MS = 500L   // wait before first scroll when edge is reached
    private val EDGE_SCROLL_INTERVAL_MS = 300L

    private var atTopEdge = false
    private var atBottomEdge = false

    // Acceleration: track when the current direction was first pressed
    private var pressStartTime: Long = 0L
    private val MAX_ACCEL = 4f   // top speed is 4× base at full acceleration

    // Mode toggle: pointer (default) vs DOM element selection
    private var isDomMode = false
    private var centerKeyDownTime = 0L
    private val LONG_PRESS_MS = 600L

    // Fullscreen video view (non-null while in fullscreen)
    private var fullscreenView: View? = null
    private var fullscreenViewCallback: WebChromeClient.CustomViewCallback? = null

    private val handler = Handler(Looper.getMainLooper())
    private var activeDirection: Int = 0

    private val repeatRunnable = object : Runnable {
        override fun run() {
            if (activeDirection != 0) {
                moveCursor(activeDirection)
                handler.postDelayed(this, REPEAT_INTERVAL_MS)
            }
        }
    }

    private val edgeScrollRunnable = object : Runnable {
        override fun run() {
            when {
                activeDirection == KeyEvent.KEYCODE_DPAD_DOWN && atBottomEdge -> {
                    simulateScroll(scrollDown = true)
                    handler.postDelayed(this, EDGE_SCROLL_INTERVAL_MS)
                }

                activeDirection == KeyEvent.KEYCODE_DPAD_UP && atTopEdge -> {
                    simulateScroll(scrollDown = false)
                    handler.postDelayed(this, EDGE_SCROLL_INTERVAL_MS)
                }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_webview, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        siteUrl = arguments?.getString(ARG_URL) ?: return
        webView = view.findViewById(R.id.web_view)
        progressBar = view.findViewById(R.id.progress_bar)
        cursor = view.findViewById(R.id.cursor)

        // Cache prefs once here instead of reading on every D-pad event
        val prefs = requireContext().getSharedPreferences(MainFragment.PREFS_NAME, Context.MODE_PRIVATE)
        cursorSpeedPref = prefs.getFloat(MainFragment.KEY_CURSOR_SPEED, 1.5f)
        scrollSpeedPref = prefs.getFloat(MainFragment.KEY_SCROLL_SPEED, 1.5f)

        lifecycleScope.launch {
            AdBlocker.initialize(requireContext())
        }

        configureWebView()
        webView.loadUrl(siteUrl)

        // Position cursor at center on first layout
        view.post {
            cursorX = view.width / 2f
            cursorY = view.height / 2f
            updateCursorPosition()
        }
    }

    private fun configureWebView() {
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
            setSupportZoom(false)
            builtInZoomControls = false
            setGeolocationEnabled(false)
            allowFileAccess = false
            // Pop-up / new-window defense: reject scripted window.open at the engine level.
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            @Suppress("DEPRECATION")
            mediaPlaybackRequiresUserGesture = false
            userAgentString =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        }

        cachedUserAgent = webView.settings.userAgentString
        webView.webViewClient = BitStreamWebViewClient()
        webView.webChromeClient = BitStreamWebChromeClient()

        // WebView must NOT steal focus — cursor view handles key events via Activity
        webView.isFocusable = false
        webView.isFocusableInTouchMode = false
    }

    // Called by WebViewActivity on every key event
    fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (isDomMode) {
                    if (event.repeatCount == 0) moveFocusDom(keyCode)
                    return true
                }
                if (activeDirection != keyCode) {
                    activeDirection = keyCode
                    pressStartTime = System.currentTimeMillis()
                    handler.removeCallbacks(repeatRunnable)
                    handler.postDelayed(repeatRunnable, REPEAT_DELAY_MS)
                }
                moveCursor(keyCode)
                return true
            }

            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> {
                if (event.repeatCount == 0) centerKeyDownTime = System.currentTimeMillis()
                return true
            }
        }
        return false
    }

    fun onKeyUp(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> {
                val held = System.currentTimeMillis() - centerKeyDownTime
                if (held >= LONG_PRESS_MS) {
                    toggleDomMode()
                } else {
                    if (isDomMode) clickFocusedElement() else simulateClick()
                }
                return true
            }
        }
        if (keyCode == activeDirection) {
            activeDirection = 0
            handler.removeCallbacks(repeatRunnable)
            handler.removeCallbacks(edgeScrollRunnable)
            // Fire one scroll immediately on key release if at edge
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && atTopEdge) {
                simulateScroll(scrollDown = false)
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && atBottomEdge) {
                simulateScroll(scrollDown = true)
            }
            return true
        }
        return false
    }

    private fun moveCursor(keyCode: Int) {
        val density = resources.displayMetrics.density
        val elapsed = System.currentTimeMillis() - pressStartTime
        val accel = (elapsed / 1000f).coerceIn(0f, 1f)
        val multiplier = 1f + accel * (MAX_ACCEL - 1f)
        val step = CURSOR_STEP_DP * density * cursorSpeedMultiplier() * multiplier
        val parent = view ?: return

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> cursorY -= step
            KeyEvent.KEYCODE_DPAD_DOWN -> cursorY += step
            KeyEvent.KEYCODE_DPAD_LEFT -> cursorX -= step
            KeyEvent.KEYCODE_DPAD_RIGHT -> cursorX += step
        }
        cursorX = cursorX.coerceIn(0f, parent.width.toFloat())
        cursorY = cursorY.coerceIn(0f, parent.height.toFloat())
        updateCursorPosition()

        val wasAtTopEdge = atTopEdge
        val wasAtBottomEdge = atBottomEdge
        atTopEdge = cursorY <= step
        atBottomEdge = cursorY >= parent.height - step

        // Start edge scroll timer when cursor newly reaches an edge
        if (atBottomEdge && !wasAtBottomEdge && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            handler.removeCallbacks(edgeScrollRunnable)
            handler.postDelayed(edgeScrollRunnable, EDGE_SCROLL_DELAY_MS)
        } else if (atTopEdge && !wasAtTopEdge && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            handler.removeCallbacks(edgeScrollRunnable)
            handler.postDelayed(edgeScrollRunnable, EDGE_SCROLL_DELAY_MS)
        } else if (!atBottomEdge && !atTopEdge) {
            handler.removeCallbacks(edgeScrollRunnable)
        }
    }

    private fun updateCursorPosition() {
        cursor.x = cursorX - cursor.width / 2f
        cursor.y = cursorY - cursor.height / 2f
    }

    private fun simulateClick() {
        val downTime = android.os.SystemClock.uptimeMillis()
        val down =
            MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0)
        val up =
            MotionEvent.obtain(downTime, downTime + 50, MotionEvent.ACTION_UP, cursorX, cursorY, 0)
        val target = fullscreenView ?: webView
        target.dispatchTouchEvent(down)
        target.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()

        if (fullscreenView != null) {
            // Return focus to the cursor so key events keep flowing after the click
            cursor.isFocusable = true
            cursor.isFocusableInTouchMode = true
            cursor.requestFocus()
            return
        }

        // After touch lands, check if an input/textarea received focus
        handler.postDelayed({
            webView.evaluateJavascript(
                "(document.activeElement && (document.activeElement.tagName === 'INPUT' || document.activeElement.tagName === 'TEXTAREA' || document.activeElement.isContentEditable)) ? 'true' : 'false'"
            ) { result ->
                if (result == "\"true\"") {
                    webView.isFocusable = true
                    webView.isFocusableInTouchMode = true
                    webView.requestFocus()
                    val imm =
                        requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
                                as android.view.inputmethod.InputMethodManager
                    imm.showSoftInput(
                        webView,
                        android.view.inputmethod.InputMethodManager.SHOW_FORCED
                    )
                    val domain = android.net.Uri.parse(siteUrl).host?.removePrefix("www.") ?: siteUrl
                    Analytics.track("keyboard_shown", domain)
                }
            }
        }, 500)
    }

    private fun simulateScroll(scrollDown: Boolean) {
        val density = resources.displayMetrics.density
        val scrollPx = (50f * density * scrollSpeedMultiplier()).toInt()
        val amount = if (scrollDown) scrollPx else -scrollPx
        webView.evaluateJavascript("window.scrollBy(0, $amount)", null)
    }

    private fun toggleDomMode() {
        if (fullscreenView != null) return  // no mode switch during fullscreen video
        isDomMode = !isDomMode
        if (isDomMode) {
            cursor.visibility = View.GONE
            Toast.makeText(requireContext(), "Selection mode", Toast.LENGTH_SHORT).show()
            // Focus the first visible focusable element immediately
            moveFocusDom(0)
        } else {
            val parent = view ?: return
            cursorX = parent.width / 2f
            cursorY = parent.height / 2f
            updateCursorPosition()
            cursor.visibility = View.VISIBLE
            Toast.makeText(requireContext(), "Pointer mode", Toast.LENGTH_SHORT).show()
        }
    }

    private fun moveFocusDom(keyCode: Int) {
        val dir = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            else -> ""
        }
        // Pass dir as a properly-escaped JS string literal rather than raw interpolation.
        val dirLiteral = org.json.JSONObject.quote(dir)
        val js = """
            (function() {
                var DIR = $dirLiteral;
                var focusable = Array.from(document.querySelectorAll(
                    'a[href], button, input, select, textarea, [tabindex]:not([tabindex="-1"]), [role="button"], [role="link"], [role="gridcell"], [role="menuitem"], [role="option"]'
                )).filter(function(el) {
                    var r = el.getBoundingClientRect();
                    return r.width > 0 && r.height > 0;
                });
                if (!focusable.length) return;
                var cur = document.activeElement;
                var cr = (cur && cur !== document.body) ? cur.getBoundingClientRect() : null;
                if (!cr || DIR === '') {
                    focusable[0].focus();
                    focusable[0].scrollIntoView({block:'nearest', behavior:'smooth'});
                    return;
                }
                var best = null, bestScore = Infinity;
                var ocx = cr.left + cr.width / 2, ocy = cr.top + cr.height / 2;
                focusable.forEach(function(el) {
                    if (el === cur) return;
                    var r = el.getBoundingClientRect();
                    var cx = r.left + r.width / 2, cy = r.top + r.height / 2;
                    var dx = cx - ocx, dy = cy - ocy;
                    var inDir = (DIR === 'down' && dy > 0) || (DIR === 'up' && dy < 0) ||
                                (DIR === 'right' && dx > 0) || (DIR === 'left' && dx < 0);
                    if (!inDir) return;
                    var dist = dx * dx + dy * dy;
                    if (dist < bestScore) { bestScore = dist; best = el; }
                });
                if (best) {
                    best.focus();
                    best.scrollIntoView({block:'nearest', behavior:'smooth'});
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun clickFocusedElement() {
        webView.evaluateJavascript(
            "(function(){ var el=document.activeElement; if(el && el!==document.body) el.click(); })();",
            null
        )
    }

    fun canGoBack(): Boolean = webView.canGoBack()
    fun goBack() = webView.goBack()

    fun dismissKeyboardAndRestoreFocus() {
        webView.evaluateJavascript(
            "(function(){ if (document.activeElement && document.activeElement.blur) document.activeElement.blur(); })();",
            null
        )
    }

    private inner class BitStreamWebViewClient : WebViewClient() {

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            val url = request.url.toString()
            if (AdBlocker.shouldBlock(url)) {
                return AdBlocker.emptyResponse()
            }
            return null
        }

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean {
            val url = request.url.toString()

            // 1. Known ad/tracker destination — always block.
            if (AdBlocker.shouldBlock(url)) return true

            // 2. Main-frame navigation with no user gesture = scripted redirect /
            //    pop-under. Block it; genuine clicks carry a gesture.
            val isRedirect = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                request.isRedirect
            if (request.isForMainFrame && !request.hasGesture() && isRedirect) {
                // Only block when it leaves the current site — in-site redirects
                // (login hops, CDN shuffles) are legitimate and stay allowed.
                val current = view.url?.let { host(it) }
                val target = host(url)
                if (current != null && target != null && !sameSite(current, target)) {
                    Analytics.track("popup_blocked", target)
                    return true
                }
            }
            return false
        }

        private fun host(url: String): String? =
            try { android.net.Uri.parse(url).host?.lowercase()?.removePrefix("www.") } catch (_: Exception) { null }

        // Compare the registrable-ish domain (last two labels) so sub.example.com
        // and example.com count as the same site.
        private fun sameSite(a: String, b: String): Boolean {
            if (a == b) return true
            val ap = a.split(".").takeLast(2).joinToString(".")
            val bp = b.split(".").takeLast(2).joinToString(".")
            return ap == bp
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            progressBar.visibility = View.VISIBLE
            // Ensure WebView never intercepts D-pad on new page loads
            webView.isFocusable = false
            webView.isFocusableInTouchMode = false
            // Inject scriptlets early — before page scripts run (best effort)
            injectScriptlets()
            val domain = android.net.Uri.parse(url).host?.removePrefix("www.") ?: url
            Analytics.track("site_view", domain)
        }

        override fun onPageFinished(view: WebView, url: String) {
            progressBar.visibility = View.GONE
            injectAdBlockCss()
            injectScriptlets()
        }

        // Catch SPA navigations that don't trigger onPageStarted/onPageFinished
        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            super.doUpdateVisitedHistory(view, url, isReload)
            injectAdBlockCss()
        }
    }

    private inner class BitStreamWebChromeClient : WebChromeClient() {

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            fullscreenView = view
            fullscreenViewCallback = callback
            val decor = requireActivity().window.decorView as ViewGroup
            decor.addView(
                view, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            // Move cursor into the fullscreen container so it stays visible and interactive
            (cursor.parent as? ViewGroup)?.removeView(cursor)
            cursor.isFocusable = true
            cursor.isFocusableInTouchMode = true
            decor.addView(cursor)
            cursor.requestFocus()
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
            webView.visibility = View.GONE
            val domain = android.net.Uri.parse(siteUrl).host?.removePrefix("www.") ?: siteUrl
            Analytics.track("fullscreen_enter", domain)
        }

        override fun onHideCustomView() {
            val decor = requireActivity().window.decorView as ViewGroup
            fullscreenView?.let { decor.removeView(it) }
            fullscreenView = null
            fullscreenViewCallback?.onCustomViewHidden()
            fullscreenViewCallback = null
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
            webView.visibility = View.VISIBLE
            // Move cursor back into the fragment's layout
            decor.removeView(cursor)
            cursor.isFocusable = false
            cursor.isFocusableInTouchMode = false
            (view as? ViewGroup)?.addView(cursor)
            cursor.visibility = View.VISIBLE
            val domain = android.net.Uri.parse(siteUrl).host?.removePrefix("www.") ?: siteUrl
            Analytics.track("fullscreen_exit", domain)
        }

        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?
        ): Boolean = false

        // --- Suppress native JS dialogs that ad/redirect scripts fire on click ---
        // We auto-dismiss rather than show the system dialog, so a tap on a video
        // tile can't be hijacked by alert()/confirm()/prompt()/onbeforeunload pop-ups.

        override fun onJsAlert(
            view: WebView?, url: String?, message: String?, result: JsResult?
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsConfirm(
            view: WebView?, url: String?, message: String?, result: JsResult?
        ): Boolean {
            // Deny by default — an unprompted confirm() on click is almost always an ad gate.
            result?.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView?, url: String?, message: String?, defaultValue: String?,
            result: JsPromptResult?
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsBeforeUnload(
            view: WebView?, url: String?, message: String?, result: JsResult?
        ): Boolean {
            // Allow the page to leave without the "Are you sure?" interrupt.
            result?.confirm()
            return true
        }
    }

    private fun injectScriptlets() {
        val js = """
            (function() {
                if (window.__psScriptletsInjected) return;
                window.__psScriptletsInjected = true;

                // Block pop-ups and new windows. Lock the property so pages can't
                // restore their own window.open by reassigning it.
                try {
                    Object.defineProperty(window, 'open', {
                        value: function() { return null; },
                        writable: false, configurable: false
                    });
                } catch(e) { window.open = function() { return null; }; }

                // Neutralize onbeforeunload "Are you sure you want to leave?" dialogs.
                try {
                    Object.defineProperty(window, 'onbeforeunload', {
                        get: function() { return null; },
                        set: function() {},
                        configurable: false
                    });
                } catch(e) {}
                // Also swallow beforeunload listeners added via addEventListener.
                var _origAdd = window.addEventListener;
                window.addEventListener = function(type) {
                    if (type === 'beforeunload') return;
                    return _origAdd.apply(this, arguments);
                };

                // Neutralize document.write (used to inject ad iframes)
                var _origWrite = document.write.bind(document);
                document.write = function(s) {
                    if (typeof s === 'string' && (
                        s.indexOf('googlesyndication') !== -1 ||
                        s.indexOf('doubleclick') !== -1 ||
                        s.indexOf('adservice') !== -1 ||
                        s.indexOf('adnxs') !== -1 ||
                        s.indexOf('<script') !== -1 && s.indexOf('ad') !== -1
                    )) return;
                    _origWrite(s);
                };

                // Freeze anti-adblock property reads
                var noopFn = function() {};
                try { Object.defineProperty(window, 'googletag', { get: function() { return { cmd: { push: noopFn }, defineSlot: noopFn, pubads: function() { return { enableSingleRequest: noopFn, collapseEmptyDivs: noopFn, addEventListener: noopFn, setTargeting: noopFn, refresh: noopFn, disableInitialLoad: noopFn }; }, enableServices: noopFn, display: noopFn }; }, configurable: true }); } catch(e) {}
                try { Object.defineProperty(window, '__cmp', { get: function() { return noopFn; }, configurable: true }); } catch(e) {}
                try { Object.defineProperty(window, '__tcfapi', { get: function() { return noopFn; }, configurable: true }); } catch(e) {}

                // Block setInterval/setTimeout used by anti-adblock detectors
                var _origSetInterval = window.setInterval;
                window.setInterval = function(fn, delay) {
                    if (typeof fn === 'function') {
                        var src = fn.toString();
                        if (src.indexOf('adblock') !== -1 || src.indexOf('AdBlock') !== -1 ||
                            src.indexOf('adblocker') !== -1 || src.indexOf('ad_blocker') !== -1) {
                            return 0;
                        }
                    }
                    return _origSetInterval.apply(this, arguments);
                };
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun injectAdBlockCss() {
        val css = """
            (function() {
                if (document.getElementById('__ps_adblock_css')) return;
                var style = document.createElement('style');
                style.id = '__ps_adblock_css';
                style.innerHTML = `
                    /* Generic ad containers by attribute patterns */
                    [id*="ad-"],[class*="ad-"],[id*="-ad"],[class*="-ad"],
                    [id*="ads-"],[class*="ads-"],[id*="-ads"],[class*="-ads"],
                    [id*="advert"],[class*="advert"],
                    [id*="banner"],[class*="banner-ad"],[class*="ad-banner"],
                    [id*="sponsor"],[class*="sponsor"],
                    [data-ad],[data-ad-unit],[data-adslot],[data-google-query-id],

                    /* Common ad classes */
                    .advertisement,.ad-banner,.banner-ad,.ad-container,
                    .ad-wrapper,.ad-slot,.ad-unit,.ad-block,.ad-box,
                    .adsbygoogle,.ads-container,.ads-wrapper,.ads-block,
                    .adsbox,.ad_unit,.ad_container,.ad_wrapper,
                    ins.adsbygoogle,

                    /* Google Ads */
                    [id*="google_ads"],[id*="GoogleAd"],[id*="google-ad"],
                    [class*="google-ad"],[class*="GoogleAd"],
                    iframe[src*="doubleclick"],iframe[src*="googlesyndication"],
                    iframe[src*="adservice"],iframe[src*="googleadservices"],
                    iframe[src*="google_ads"],iframe[src*="tpc.googlesyndication"],

                    /* Taboola / Outbrain / content recommendation widgets */
                    [id*="taboola"],[class*="taboola"],
                    [id*="outbrain"],[class*="outbrain"],
                    [id*="revcontent"],[class*="revcontent"],
                    [class*="trc_related"],[id*="trc_related"],
                    .OUTBRAIN,.taboola-widget,

                    /* Overlays, popups, modals used for ads */
                    .popup-overlay,.modal-overlay,.sticky-ad,.fixed-ad,
                    [class*="popup-"],[class*="overlay-ad"],
                    [class*="interstitial"],[id*="interstitial"],
                    [class*="adoverlay"],[class*="ad-overlay"],

                    /* Sticky / floating ad bars */
                    [class*="sticky-bottom"],[id*="sticky-bottom"],
                    [class*="floating-ad"],[class*="float-ad"],
                    [class*="adhesion"],[id*="adhesion"],

                    /* YouTube-specific */
                    ytd-promoted-sparkles-web-renderer,
                    ytd-ad-slot-renderer,
                    ytd-in-feed-ad-layout-renderer,
                    ytd-display-ad-renderer,
                    .ytd-promoted-video-renderer,
                    #player-ads,#masthead-ad,
                    .ytp-ad-module,.ytp-ad-overlay-container,
                    .ytp-ad-text-overlay,

                    /* Reddit-specific */
                    [data-adtype],[class*="promoted-link"],
                    .promoted,.promoted-post,

                    /* Twitter/X-specific */
                    [data-testid="placementTracking"],
                    article[data-testid*="ad"],

                    /* Amazon-specific */
                    [cel_widget_id*="ad"],[data-component-type*="ad"],
                    .AdHolder,.s-sponsored-list-header,

                    /* Generic tracker pixels */
                    img[width="1"][height="1"],
                    img[src*="pixel"],img[src*="beacon"],
                    img[src*="track"],

                    /* Cookie consent / GDPR popups (often block content) */
                    #onetrust-consent-sdk,#cookieConsent,
                    .cookie-notice,.cookie-banner,.cookie-overlay,
                    [class*="gdpr-"],[id*="gdpr-"],
                    [class*="cookie-wall"],[id*="cookie-wall"] {
                        display: none !important;
                        visibility: hidden !important;
                        height: 0 !important;
                        max-height: 0 !important;
                        overflow: hidden !important;
                        pointer-events: none !important;
                    }

                    /* Prevent layout shift from removed elements */
                    body { overflow-x: hidden !important; }
                `;
                (document.head || document.documentElement).appendChild(style);
            })();
        """.trimIndent()
        webView.evaluateJavascript(css, null)
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
        handler.removeCallbacks(repeatRunnable)
        handler.removeCallbacks(edgeScrollRunnable)
        activeDirection = 0
        atTopEdge = false
        atBottomEdge = false
        if (isDomMode) {
            isDomMode = false
            cursor.visibility = View.VISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroyView() {
        handler.removeCallbacks(repeatRunnable)
        handler.removeCallbacks(edgeScrollRunnable)
        // Detach and tear down the WebView safely before destroying it to avoid
        // "WebView.destroy() called while still attached" crashes/leaks.
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.removeAllViews()
        webView.destroy()
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "WebViewFragment"
        private const val ARG_URL = "arg_url"

        fun newInstance(url: String) = WebViewFragment().apply {
            arguments = Bundle().also { it.putString(ARG_URL, url) }
        }
    }
}
