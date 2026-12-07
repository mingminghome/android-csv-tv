package com.mmhw.csvtv

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.content.Context
import android.view.inputmethod.InputMethodManager
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.app.AlertDialog
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import org.json.JSONObject
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class WebViewFragment : Fragment(), PipSurface {

    fun interface Closer {
        fun onWebViewClosed()
    }

    private lateinit var webView: WebView
    private lateinit var pointer: ImageView
    private lateinit var container: ViewGroup
    private var isDesktopMode = true
    private var isLoading = false
    private lateinit var btnWebBack: ImageButton
    private lateinit var btnWebForward: ImageButton
    private lateinit var btnWebRefresh: ImageButton
    private lateinit var btnWebDesktopToggle: ImageButton
    private lateinit var btnWebAutoFullscreen: ImageButton
    private lateinit var btnWebClose: ImageButton
    private lateinit var btnWebPip: ImageButton
    private lateinit var btnWebAdblockToggle: ImageButton
    private lateinit var btnWebHome: ImageButton
    private lateinit var webToolbar: View
    private lateinit var webProgress: ProgressBar
    private var isToolbarShowing = false
    private var isBrowserCard = false
    private var skipNativeHandoff = false
    private var urlEditText: EditText? = null
    private var isWebViewDestroyed = false
    private var inCorner = false
    private var audible = true
    private var backCallback: OnBackPressedCallback? = null
    private val cornerScaler = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        if (inCorner) scaleWebViewInto(v)
    }
    private var isAdblockEnabled = true
    private var initialLoadCompleted = false
    private val pointerHideHandler = Handler(Looper.getMainLooper())
    private var pointerX = 0f
    private var pointerY = 0f

    // Track if we recently showed keyboard for a web input via pointer click.
    // Used to avoid immediately stealing focus back to container (which would hide IME).
    private var webInputKeyboardShown = false
    private var contentWidth: Int = 0
    private var contentHeight: Int = 0
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var pointerContainer: FrameLayout
    private var originalOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var isInFullscreen = false
    private var isCursorShowing = false
    private var pageZoomMode = false
    private val zoomModeExpire = Runnable { pageZoomMode = false }
    private val jsHandler = Handler(Looper.getMainLooper())
    private val fullscreenSyncRunnables = arrayOf(
        Runnable { applyFullscreenViewportAndScale() },
        Runnable { applyFullscreenViewportAndScale() },
        Runnable { applyFullscreenViewportAndScale() }
    )
    private val fullscreenLayoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (isInFullscreen && (r - l != or - ol || b - t != ob - ot)) {
            scheduleFullscreenViewportSync()
        }
    }
    private var isOnChallengePage = false
    private var lastChallengeProbeAt = 0L

    private val clickHandler = Handler(Looper.getMainLooper())
    private var clickRunnable: Runnable? = null
    private var clickCount = 0

    private var lastMoveKeyCode = -1
    private var moveStartTime = 0L
    private val keyResetHandler = Handler(Looper.getMainLooper())
    private val keyResetRunnable = Runnable { lastMoveKeyCode = -1 }

    // When a non-browser WebView loads an embed page that fetches HLS, hand off to native player once.
    @Volatile
    private var handedOffToNativePlayer = false
    @Volatile
    private var handoffPlayedSuccessfully = false
    /**
     * Stream URL we just handed off / returned from. Suppress auto re-handoff of the same
     * dead source when the page keeps requesting it (HLS playlist poll, HTML video retry).
     * Cleared on navigation to a different page or explicit refresh.
     */
    @Volatile
    private var suppressHandoffUrl: String? = null
    @Volatile
    private var lastWebPageUrl: String? = null
    /**
     * Hosts where native handoff stalled or failed before rendering a frame.
     * Further video clicks on that site stay in the webpage's own player until refresh or new URL.
     */
    private val handoffSuppressedHosts: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val fullscreenGate = WebFullscreenGate()
    private val handoffGate = WebFullscreenGate()
    private var hidingFullscreenOurselves = false
    private val sslProceedHosts = mutableSetOf<String>()
    private val sslDeniedHosts = mutableSetOf<String>()
    private var sslPromptHost: String? = null
    private val sslPromptHandlers = mutableListOf<android.webkit.SslErrorHandler>()

    // HTML5 video stall recovery (WebView has no ExoPlayer stall detector)
    private val videoStallHandler = Handler(Looper.getMainLooper())
    private var lastHtmlVideoTime = -1.0
    private var htmlVideoStallTicks = 0
    private var htmlVideoRecoverCount = 0
    private val maxHtmlVideoRecovers = 6
    private val htmlVideoStallIntervalMs = 3000L
    private val htmlVideoStallThreshold = 4 // ~12s frozen
    private val videoStallCheckRunnable = object : Runnable {
        override fun run() {
            checkHtmlVideoStall()
            if (!isWebViewDestroyed && isAdded) {
                videoStallHandler.postDelayed(this, htmlVideoStallIntervalMs)
            }
        }
    }


    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_webview, container, false)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val url = arguments?.getString(ARG_URL) ?: return
        isBrowserCard = arguments?.getBoolean(ARG_BROWSER_CARD, false) ?: false
        skipNativeHandoff = arguments?.getBoolean(ARG_SKIP_NATIVE_HANDOFF, false) ?: false
        if (skipNativeHandoff) {
            // This exact URL is not a media container (native player already failed).
            // Still allow handoff if the page later fetches a real playlist.
            suppressHandoffUrl = url
        }
        webView = view.findViewById(R.id.web_view)
        container = view.findViewById(R.id.webview_container)

        val activityContent = requireActivity().findViewById<ViewGroup>(android.R.id.content)

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            if (!imeVisible && webInputKeyboardShown && usesTvPointer()) {
                releaseWebInputFocus(restoreContainerFocus = true)
                if (isStageActive()) {
                    setCursorVisibility(true)
                }
            }
            insets
        }

        // Initialize fullscreen and pointer containers EARLY so that setCursorVisibility
        // and updateToolbarButtonsFocus can safely access the lateinit properties.
        fullscreenContainer = object : FrameLayout(requireContext()) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (isInFullscreen && isStageActive()) {
                    if (handleKeyEvent(event.keyCode, event)) {
                        return true
                    }
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            id = View.generateViewId()
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
            @Suppress("DEPRECATION")
            setBackgroundColor(resources.getColor(android.R.color.black))
        }
        ViewCompat.setOnApplyWindowInsetsListener(fullscreenContainer) { v, _ ->
            v.setPadding(0, 0, 0, 0)
            WindowInsetsCompat.CONSUMED
        }
        activityContent?.addView(fullscreenContainer)

        pointerContainer = FrameLayout(requireContext()).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        setupPointer(pointerContainer)
        if (usesTvPointer()) {
            activityContent?.addView(pointerContainer)
        }

        webToolbar = view.findViewById(R.id.web_toolbar)
        // Use SOFTWARE for toolbar overlay to avoid EGL sync conflicts with WebView
        webToolbar.setLayerType(View.LAYER_TYPE_SOFTWARE, null)

        btnWebBack = view.findViewById(R.id.btn_web_back)
        btnWebForward = view.findViewById(R.id.btn_web_forward)
        btnWebRefresh = view.findViewById(R.id.btn_web_refresh)
        btnWebDesktopToggle = view.findViewById(R.id.btn_web_desktop_toggle)
        updateDesktopToggleUi()
        btnWebAutoFullscreen = view.findViewById(R.id.btn_web_auto_fullscreen)
        btnWebClose = view.findViewById(R.id.btn_web_close)
        btnWebPip = view.findViewById(R.id.btn_web_pip)
        btnWebPip.setOnClickListener {
            (activity as? MainActivity)?.pip?.minimizeIfStage(this)
        }
        syncPipButton()
        btnWebAdblockToggle = view.findViewById(R.id.btn_web_adblock_toggle)
        btnWebHome = view.findViewById(R.id.btn_web_home)
        webProgress = view.findViewById(R.id.web_progress)

        btnWebAdblockToggle.visibility = if (isBrowserCard) View.VISIBLE else View.GONE
        btnWebHome.visibility = if (isBrowserCard) View.VISIBLE else View.GONE

        btnWebClose.setOnClickListener {
            exitToMain()
        }

        // Align system Back with D-pad Back: FS → history → main (same as Close at root).
        // Disabled while this page is the corner; the activity handles that Back.
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (inCorner || isHidden) return
                handleBackNavigation()
            }
        }
        backCallback = callback
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, callback)

        if (isBrowserCard) {
            updateAdblockIcon()
            btnWebAdblockToggle.setOnClickListener {
                isAdblockEnabled = !isAdblockEnabled
                updateAdblockIcon()
                showToast("Adblock ${if (isAdblockEnabled) "enabled" else "disabled"}")
                if (isAdblockEnabled) {
                    injectOverlayCleaner()
                }
            }
            // Long-press: block current page domain (TV-friendly; no file editing)
            btnWebAdblockToggle.setOnLongClickListener {
                promptBlockCurrentDomain()
                true
            }
            btnWebAdblockToggle.tooltipText = "Adblock (long-press: block this site)"
        }

        if (isBrowserCard) {
            setupBrowserUrlBar(view, url)
            // Do not force toolbar visible on load. This keeps the pointer/cursor working
            // on the page content immediately. User moves the pointer up (or uses D-pad nav)
            // to show the toolbar and select the URL bar "button", then press center/click
            // to open the input dialog.
        }

        // TV uses the overlay pointer. Phones tap the page and type with the system keyboard.
        if (usesTvPointer()) {
            if (!isInFullscreen) {
                setCursorVisibility(true)
            }
        } else {
            setCursorVisibility(false)
        }

        btnWebBack.setOnClickListener {
            if (webView.canGoBack()) {
                allowAutoOpenAfterUserNavigation()
                webView.goBack()
                updateNavigationButtons()
            }
        }
        btnWebForward.setOnClickListener {
            if (webView.canGoForward()) {
                allowAutoOpenAfterUserNavigation()
                webView.goForward()
                updateNavigationButtons()
            }
        }
        btnWebRefresh.setOnClickListener {
            // Explicit refresh: allow re-handoff of a previously failed stream.
            allowAutoOpenAfterUserNavigation()
            if (isLoading) {
                webView.stopLoading()
            } else {
                webView.reload()
            }
        }
        btnWebAutoFullscreen.setOnClickListener {
            allowSiteFullscreenForUserRequest()
            detectAndFullscreenMedia()
        }
        btnWebDesktopToggle.setOnClickListener {
            toggleDesktopMode()
        }

        btnWebHome.setOnClickListener {
            goHome()
        }

        originalOrientation = requireActivity().requestedOrientation

        setupWebView(url)

        if (usesTvPointer()) {
            container.isFocusable = true
            container.isFocusableInTouchMode = true
            if (!webInputKeyboardShown) {
                container.requestFocus()
            }
        } else {
            container.isFocusable = false
            container.isFocusableInTouchMode = false
        }

        updateNavigationButtons()

        val buttonKeyListener = View.OnKeyListener { _, keyCode, event ->
            handleKeyEvent(keyCode, event)
        }

        // Set general key listener for all toolbar buttons for uniform D-pad handling (including adblock and URL bar)
        val toolbarKeyButtons = listOf(
            btnWebBack, btnWebForward, btnWebRefresh, btnWebHome,
            btnWebAutoFullscreen, btnWebDesktopToggle, btnWebAdblockToggle, btnWebClose
        )
        for (btn in toolbarKeyButtons) {
            btn.setOnKeyListener(buttonKeyListener)
        }
        if (urlEditText != null) {
            urlEditText!!.setOnKeyListener(buttonKeyListener)
        }

        container.setOnKeyListener { _, keyCode, event ->
            handleKeyEvent(keyCode, event)
        }
    }

    private fun setupBrowserUrlBar(view: View, initialUrl: String) {
        val urlBarEdit = view.findViewById<EditText>(R.id.browser_url_edit)
        if (urlBarEdit == null) return

        urlBarEdit.visibility = View.VISIBLE
        urlBarEdit.setText(initialUrl)
        urlBarEdit.isFocusable = true
        urlBarEdit.isFocusableInTouchMode = true
        urlBarEdit.isClickable = true
        // Make it non-editable directly (acts like a button)
        urlBarEdit.keyListener = null
        urlBarEdit.setCursorVisible(false)
        urlEditText = urlBarEdit

        // Prevent system clipboard/autofill that can log "not in focus" denials
        urlBarEdit.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            urlBarEdit.setAutofillHints()
        }

        urlBarEdit.setBackgroundColor(0x33FFFFFF.toInt())

        // Hover/focus effect like other buttons (brighten on focus for TV)
        urlBarEdit.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            urlBarEdit.setBackgroundColor(if (hasFocus) 0x55FFFFFF.toInt() else 0x33FFFFFF.toInt())
        }

        val openDialog = {
            showUrlInputDialog(urlBarEdit.text.toString())
        }

        urlBarEdit.setOnClickListener {
            openDialog()
        }
    }

    private fun isAdUrl(url: String): Boolean {
        if (!isAdblockEnabled) return false
        return AdBlocker.shouldBlock(url)
    }

    /**
     * Inject CSS + JS to hide spam popups / full-page overlays when adblock is on.
     * Safe to call multiple times; script is re-entry protected.
     */
    private fun injectOverlayCleaner() {
        if (!isAdblockEnabled || isWebViewDestroyed || !::webView.isInitialized) return
        if (isOnChallengePage || WebChallengePolicy.isChallengeUrl(webView.url)) return
        val ctx = context ?: return
        if (!AdBlocker.isOverlayBlockingEnabled(ctx)) return
        try {
            webView.evaluateJavascript(AdBlocker.buildOverlayCleanerScript(), null)
        } catch (e: Exception) {
            android.util.Log.w("WebViewFragment", "injectOverlayCleaner failed", e)
        }
    }

    /** Block the host of the page currently open (stored in My blocked sites). */
    private fun promptBlockCurrentDomain() {
        if (isWebViewDestroyed || !isAdded) return
        val pageUrl = webView.url
        val host = pageUrl?.let { AdBlocker.normalizeUserHostInput(it) }
        if (host.isNullOrBlank()) {
            showToast("No page domain to block")
            return
        }
        val already = AdBlocker.isUserHost(requireContext(), host)
        AlertDialog.Builder(requireContext())
            .setTitle(if (already) "Already blocked" else "Block this site?")
            .setMessage(
                if (already) {
                    "$host is in My blocked sites.\nUnblock it?"
                } else {
                    "Always block $host in the browser?\n\nYou can manage this later in Settings → Adblock."
                }
            )
            .setPositiveButton(if (already) "Unblock" else "Block") { _, _ ->
                if (already) {
                    AdBlocker.removeUserHost(requireContext(), host)
                    showToast("Unblocked $host")
                } else {
                    AdBlocker.addUserHost(requireContext(), host)
                    if (!isAdblockEnabled) {
                        isAdblockEnabled = true
                        updateAdblockIcon()
                    }
                    showToast("Blocking $host")
                    // Reload so in-page ad requests are cut off immediately
                    if (::webView.isInitialized && !isWebViewDestroyed) {
                        webView.reload()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateAdblockIcon() {
        val ctx = btnWebAdblockToggle.context
        val onId = ctx.resources.getIdentifier("ic_speaker_notes", "drawable", ctx.packageName)
        val offId = ctx.resources.getIdentifier("ic_speaker_notes_off", "drawable", ctx.packageName)
        if (isAdblockEnabled) {
            val res = if (onId != 0) onId else R.drawable.ic_check_circle
            btnWebAdblockToggle.setImageResource(res)
            btnWebAdblockToggle.tooltipText = "Adblock on · long-press to block this site"
        } else {
            val res = if (offId != 0) offId else R.drawable.ic_cancel_circle
            btnWebAdblockToggle.setImageResource(res)
            btnWebAdblockToggle.tooltipText = "Adblock off · long-press to block this site"
        }
    }

    private fun updateNavigationButtons() {
        val canBack = webView.canGoBack()
        val canForward = webView.canGoForward()
        btnWebBack.isEnabled = canBack
        btnWebForward.isEnabled = canForward
        btnWebBack.alpha = if (canBack) 1f else 0.5f
        btnWebForward.alpha = if (canForward) 1f else 0.5f
    }

    private fun showUrlInputDialog(currentUrl: String) {
        if (!isBrowserCard || isWebViewDestroyed) return
        val ctx = requireContext()

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setText(currentUrl)
            setSelection(currentUrl.length)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            val margin = (16 * ctx.resources.displayMetrics.density).toInt()
            lp.setMargins(margin, margin, margin, margin)
            layoutParams = lp
            // Prevent system clipboard/autofill access that can trigger "not in focus" denials
            // especially during complex focus states in browser
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                setAutofillHints()
            }
        }
        container.addView(input)

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Enter URL or search")
            .setView(container)
            .setPositiveButton("Go") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    val urlToLoad = if (Utils.isUrlLike(text)) {
                        if (!text.startsWith("http://") && !text.startsWith("https://")) {
                            "https://$text"
                        } else text
                    } else {
                        Utils.buildSearchUrl(Utils.getDefaultBrowserPage(ctx), text)
                    }
                    allowAutoOpenAfterUserNavigation()
                    webView.loadUrl(urlToLoad)
                    urlEditText?.setText(urlToLoad)
                    updateNavigationButtons()
                }
            }
            .setNegativeButton("Cancel", null)
            .create()

        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()
                true
            } else {
                false
            }
        }

        dialog.show()
        input.post {
            input.requestFocus()
            input.selectAll()
        }
    }

    private fun setupPointer(parent: ViewGroup) {
        pointer = ImageView(context).apply {
            id = View.generateViewId()
            setImageResource(R.drawable.cursor)
            visibility = View.VISIBLE
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                WebViewInputPolicy.POINTER_SIZE_PX,
                WebViewInputPolicy.POINTER_SIZE_PX
            )
            // Use SOFTWARE layer for the cursor overlay. This prevents Chromium/WebView from
            // failing to create EGL fence sync objects (EGL_BAD_ATTRIBUTE) when hardware
            // layers are mixed with overlays on emulators.
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
        parent.addView(pointer)

        // Set initial position immediately (post will refine after layout)
        centerPointerOnHost()
        parent.post { centerPointerOnHost() }
        webView.post { centerPointerOnHost() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun setupWebView(url: String) {
        // Load asset + cached remote blocklists; may auto-refresh stale remote sources
        AdBlocker.ensureLoaded(requireContext().applicationContext)

        webView.settings.apply {
            javaScriptEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            // Zoom must stay enabled for overview-mode to shrink wide desktop
            // layouts to the TV view. Hide the +/- chrome; D-pad edge-pan is
            // the user-facing control.
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            mediaPlaybackRequiresUserGesture = false
            domStorageEnabled = true
            // https catalog / browser URLs only; file and content schemes stay closed to page JS.
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            // Disable offscreen pre-raster to reduce EGL fence sync issues on some devices/emulators
            offscreenPreRaster = false
            // Desktop by default so mobile players (auto-fullscreen + tiny episode lists)
            // are not served on TV. Keep the real WebView Chrome/Android tokens so
            // bot-check scripts see a UA that matches this engine.
            userAgentString = if (isDesktopMode) desktopUserAgent(webView.context) else null
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        webView.setInitialScale(0)
        webView.isHorizontalScrollBarEnabled = true
        webView.isVerticalScrollBarEnabled = true
        suppressAppIdentityHeader(webView.settings)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.keepScreenOn = true

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                isLoading = true
                isOnChallengePage = WebChallengePolicy.isChallengeUrl(url)
                if (!isInFullscreen && ::webView.isInitialized && !isWebViewDestroyed) {
                    webView.settings.useWideViewPort = true
                    webView.settings.loadWithOverviewMode = true
                }
                if (!isOnChallengePage) {
                    injectLayoutViewport()
                }
                // Navigating to a different page: allow handoff of streams again.
                if (!url.isNullOrBlank() &&
                    !url.startsWith("about:") &&
                    url != lastWebPageUrl
                ) {
                    lastWebPageUrl = url
                    // Do not unlock auto-fullscreen or native handoff here.
                    // Query-only player hops and verification redirects are not a user address entry.
                }
                activity?.runOnUiThread {
                    if (isAdded) {
                        btnWebRefresh.setImageResource(R.drawable.ic_close)
                        if (!isOnChallengePage) {
                            injectBrowserClipboardGuard()
                        }
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                isLoading = false
                initialLoadCompleted = true
                try {
                    CookieManager.getInstance().flush()
                } catch (_: Exception) {
                }
                activity?.runOnUiThread {
                    if (isAdded) {
                        btnWebRefresh.setImageResource(R.drawable.ic_refresh_icon)
                        if (isBrowserCard && urlEditText != null) {
                            urlEditText?.setText(url ?: "")
                        }
                        updateNavigationButtons()
                        refreshChallengeState(url) { challenge ->
                            if (!isAdded || isWebViewDestroyed) return@refreshChallengeState
                            if (!challenge) {
                                injectBrowserClipboardGuard()
                                injectOverlayCleaner()
                                injectLayoutViewport()
                            }
                            // SPA / reload can replace the document; keep the Back-exit lock.
                            if (fullscreenGate.suppressUntilUserAction) {
                                blockSiteFullscreenApi()
                            }
                            if (!isStageActive()) {
                                if (isHidden || handedOffToNativePlayer) {
                                    pauseHtmlMedia()
                                    setActivityOverlaysVisible(false)
                                }
                                return@refreshChallengeState
                            }
                            if (!isInFullscreen) {
                                setCursorVisibility(true)
                                centerPointerOnHost()
                            }
                        }
                    }
                }

                updateContentDimensions()
                // Stream opened via WebView: keep HTML5 video alive only while this page is the active stage.
                if (!isBrowserCard && isStageActive()) {
                    tryPlayHtmlVideo()
                    startHtmlVideoStallMonitor()
                } else if (isHidden || handedOffToNativePlayer) {
                    pauseHtmlMedia()
                    stopHtmlVideoStallMonitor()
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                val isRedirect = request.isRedirect
                val hasGesture = request.hasGesture()
                val isMainFrame = request.isForMainFrame

                // Verification iframes must load in Chromium.
                if (!isMainFrame) {
                    return false
                }

                // Non-browser: navigating to a direct stream → native player (has reconnect)
                if (!isBrowserCard && Utils.isVideoStream(url, null) && shouldAutoHandoff(url)) {
                    val headers = request.requestHeaders?.let { HashMap(it) }
                    handOffToNativePlayer(url, headers)
                    return true
                }

                // Allow initial page load redirections without alerts
                if (!initialLoadCompleted) {
                    return false
                }

                // Auto-block ad related redirects/force redirects, but never verification URLs
                if (isAdUrl(url) && !WebChallengePolicy.isChallengeUrl(url)) {
                    return true
                }

                val currentUrl = view?.url ?: lastWebPageUrl
                if (WebChallengePolicy.shouldAllowAutoNavigation(
                        currentUrl,
                        url,
                        isRedirect,
                        hasGesture,
                        isMainFrame
                    )
                ) {
                    return false
                }

                // Intercept and ask before background script redirects/popups
                showRedirectDialog(url)
                return true
            }

            override fun shouldInterceptRequest(view: WebView?, request: android.webkit.WebResourceRequest?): android.webkit.WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (isAdUrl(url)) {
                    // Block ad resources (images, scripts, etc.)
                    return AdBlocker.emptyResponse()
                }
                // Non-browser: if the page fetches an HLS playlist, prefer native PlaybackFragment
                // (ExoPlayer stall recovery) over a stuck HTML5/hls.js player.
                // After Back, skip ALL auto-handoff (including a different CDN line)
                // until the user clicks, refreshes, or opens a new address.
                if (!isBrowserCard && isHlsPlaylistUrl(url) && shouldAutoHandoff(url)) {
                    val headers = request.requestHeaders?.let { HashMap(it) }
                    activity?.runOnUiThread {
                        if (isAdded && shouldAutoHandoff(url)) {
                            handOffToNativePlayer(url, headers)
                        }
                    }
                }
                return null
            }

            override fun onReceivedError(
                view: WebView?,
                request: android.webkit.WebResourceRequest?,
                error: android.webkit.WebResourceError?
            ) {
                val description = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                    error?.description?.toString()
                } else {
                    null
                }
                handleMainFrameLoadError(
                    isMainFrame = request?.isForMainFrame == true,
                    description = description
                )
            }

            @Suppress("DEPRECATION")
            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) return
                handleMainFrameLoadError(isMainFrame = true, description = description)
            }

            override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
                super.onScaleChanged(view, oldScale, newScale)
                if (isInFullscreen && isStageActive()) {
                    enforceFullscreenNativeScale(newScale)
                }
            }

            @SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView?, handler: android.webkit.SslErrorHandler?, error: android.net.http.SslError?) {
                activity?.runOnUiThread {
                    handleSslError(view, handler, error)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress == 100) {
                    webProgress.visibility = View.GONE
                } else {
                    webProgress.visibility = View.VISIBLE
                    webProgress.progress = newProgress
                }
                if (newProgress in 30..99) {
                    refreshChallengeState(view?.url)
                }
                if (newProgress >= 40 && !isOnChallengePage) {
                    injectLayoutViewport()
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (!isStageActive()) {
                    android.util.Log.i(
                        "WebViewFragment",
                        "Ignoring fullscreen request while WebView is hidden or in corner"
                    )
                    try {
                        callback?.onCustomViewHidden()
                    } catch (_: Exception) {
                    }
                    return
                }
                if (customView != null) {
                    onHideCustomView()
                    return
                }
                if (!fullscreenGate.shouldAcceptSiteFullscreenRequest()) {
                    android.util.Log.i(
                        "WebViewFragment",
                        "Ignoring site auto-fullscreen after user left fullscreen"
                    )
                    try {
                        callback?.onCustomViewHidden()
                    } catch (_: Exception) {
                    }
                    return
                }

                cancelPendingClick()
                releaseWebInputFocus()
                isInFullscreen = true
                setCursorVisibility(false)
                customView = view
                customViewCallback = callback

                if (usesTvPointer()) {
                    @Suppress("DEPRECATION")
                    requireActivity().window.decorView.systemUiVisibility = (
                            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            )
                } else {
                    AppChrome.setPlaybackFullscreen(requireActivity(), true)
                }

                view?.isFocusable = false
                view?.isFocusableInTouchMode = false
                view?.scaleX = 1f
                view?.scaleY = 1f
                view?.translationX = 0f
                view?.translationY = 0f
                view?.setPadding(0, 0, 0, 0)

                // Keep useWideViewPort = true so Blink honors our fullscreen meta viewport
                // (`width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0`),
                // while disabling overview shrink-to-fit.
                if (::webView.isInitialized && !isWebViewDestroyed) {
                    try {
                        webView.settings.useWideViewPort = true
                        webView.settings.loadWithOverviewMode = false
                        webView.setInitialScale(0)
                    } catch (_: Exception) {
                    }
                }

                fullscreenContainer.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                fullscreenContainer.setPadding(0, 0, 0, 0)
                fullscreenContainer.removeAllViews()
                fullscreenContainer.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.Gravity.CENTER
                    )
                )

                fullscreenContainer.visibility = View.VISIBLE
                fullscreenContainer.bringToFront()
                if (usesTvPointer() && ::pointerContainer.isInitialized) {
                    pointerContainer.bringToFront()
                }
                container.visibility = View.INVISIBLE

                fullscreenContainer.isFocusable = true
                fullscreenContainer.isFocusableInTouchMode = true
                fullscreenContainer.requestFocus()
                fullscreenContainer.setOnKeyListener { _, keyCode, event ->
                    handleKeyEvent(keyCode, event)
                }
                fullscreenContainer.removeOnLayoutChangeListener(fullscreenLayoutListener)
                fullscreenContainer.addOnLayoutChangeListener(fullscreenLayoutListener)
                fullscreenContainer.requestLayout()
                view?.requestLayout()

                // Apply immediately and re-sync after FullScreenView layout and late player
                // source/metadata sizing so reloads, fallbacks, and source switches always fill 1:1.
                applyFullscreenViewportAndScale()
                scheduleFullscreenViewportSync()
            }

            override fun onHideCustomView() {
                hideCustomViewInternal()
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                // Returning false tells Chromium the window was not created.
                // Returning true without sending resultMsg leaves the request hanging.
                return false
            }
        }

        webView.loadUrl(url)
        if (usesTvPointer()) {
            webView.isFocusable = false
            webView.isFocusableInTouchMode = false
            webView.setOnKeyListener { _, keyCode, event ->
                handleKeyEvent(keyCode, event)
            }
        } else {
            webView.isFocusable = true
            webView.isFocusableInTouchMode = true
            applyPhoneWebChrome()
        }
    }

    private fun isStageActive(): Boolean {
        return isAdded && !isWebViewDestroyed && !isHidden && !inCorner && !handedOffToNativePlayer
    }

    private fun releaseWebInputFocus(restoreContainerFocus: Boolean = false) {
        webInputKeyboardShown = false
        if (usesTvPointer() && ::webView.isInitialized && !isWebViewDestroyed) {
            webView.isFocusable = false
            webView.isFocusableInTouchMode = false
            webView.clearFocus()
        }
        if (restoreContainerFocus) {
            restoreStageFocus()
        }
    }

    private fun restoreStageFocus() {
        if (!isStageActive() || !usesTvPointer() || webInputKeyboardShown) return
        if (isInFullscreen && ::fullscreenContainer.isInitialized) {
            fullscreenContainer.requestFocus()
        } else if (::container.isInitialized) {
            container.requestFocus()
        }
    }

    private fun cancelFullscreenViewportSync() {
        for (r in fullscreenSyncRunnables) {
            jsHandler.removeCallbacks(r)
        }
    }

    private fun scheduleFullscreenViewportSync() {
        cancelFullscreenViewportSync()
        if (!isInFullscreen || isWebViewDestroyed) return
        if (::fullscreenContainer.isInitialized) {
            fullscreenContainer.post { applyFullscreenViewportAndScale() }
        }
        jsHandler.postDelayed(fullscreenSyncRunnables[0], 150L)
        jsHandler.postDelayed(fullscreenSyncRunnables[1], 450L)
        jsHandler.postDelayed(fullscreenSyncRunnables[2], 900L)
    }

    private fun applyFullscreenViewportAndScale() {
        if (!isInFullscreen || isWebViewDestroyed || !::webView.isInitialized || !isAdded) return
        try {
            webView.settings.useWideViewPort = true
            webView.settings.loadWithOverviewMode = false
            webView.evaluateJavascript(WebViewDisplayPolicy.fullscreenViewportJs()) { raw ->
                if (!isInFullscreen || isWebViewDestroyed || !::webView.isInitialized || !isAdded) {
                    return@evaluateJavascript
                }
                val jsScale = raw?.trim()?.toFloatOrNull()
                if (jsScale != null && jsScale > 0.05f && kotlin.math.abs(jsScale - 1f) > 0.04f) {
                    try {
                        webView.zoomBy((1f / jsScale).coerceIn(0.25f, 4f))
                    } catch (_: Exception) {
                    }
                } else {
                    @Suppress("DEPRECATION")
                    enforceFullscreenNativeScale(webView.scale)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun enforceFullscreenNativeScale(currentScale: Float) {
        if (!isInFullscreen || isWebViewDestroyed || !::webView.isInitialized || !isAdded) return
        val targetScale = resources.displayMetrics.density
        if (currentScale <= 0.05f || targetScale <= 0.05f) return
        val ratio = targetScale / currentScale
        if (kotlin.math.abs(ratio - 1f) > 0.04f) {
            try {
                webView.zoomBy(ratio.coerceIn(0.25f, 4f))
            } catch (_: Exception) {
            }
        }
    }

    private fun hideCustomViewInternal() {
        if (customView == null) return

        cancelFullscreenViewportSync()
        if (!hidingFullscreenOurselves) {
            // Site X / player chrome: same trap as Back if they re-request immediately.
            fullscreenGate.onUserExitedFullscreen()
            blockSiteFullscreenApi()
        } else {
            fullscreenGate.onFullscreenHidden()
        }

        isInFullscreen = false

        if (usesTvPointer()) {
            @Suppress("DEPRECATION")
            activity?.window?.decorView?.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        } else {
            (activity as? MainActivity)?.pip?.syncPlaybackFullscreen()
        }

        if (::fullscreenContainer.isInitialized) {
            fullscreenContainer.removeOnLayoutChangeListener(fullscreenLayoutListener)
            fullscreenContainer.visibility = View.GONE
            fullscreenContainer.setOnKeyListener(null)
            fullscreenContainer.removeView(customView)
        }
        if (::container.isInitialized) {
            container.visibility = if (isHidden) View.GONE else View.VISIBLE
        }

        try {
            customViewCallback?.onCustomViewHidden()
        } catch (_: Exception) {
        }
        customView = null
        customViewCallback = null

        if (::webView.isInitialized && !isWebViewDestroyed) {
            try {
                webView.settings.useWideViewPort = true
                resetOverviewScale()
                webView.evaluateJavascript(WebViewDisplayPolicy.exitFullscreenViewportJs(), null)
                webView.post {
                    if (!isInFullscreen && !isWebViewDestroyed && ::webView.isInitialized) {
                        injectLayoutViewport()
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (isStageActive()) {
            restoreStageFocus()
            setCursorVisibility(true)
        } else {
            setCursorVisibility(false)
        }
    }

    /** Phone: D-pad pointer stays off so taps reach the page and the IME can show. */
    private fun usesTvPointer(): Boolean {
        val ctx = context ?: return false
        return DeviceProfile.isTelevision(ctx)
    }

    private fun applyPhoneWebChrome() {
        setToolbarVisibility(true)
        applyPhoneWebViewInset(true)
    }

    private fun applyPhoneWebViewInset(toolbarVisible: Boolean) {
        if (usesTvPointer() || !::webView.isInitialized) return
        val lp = webView.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return
        lp.topMargin = if (toolbarVisible) toolbarHeightPx().toInt() else 0
        webView.layoutParams = lp
    }

    private fun toolbarHeightPx(): Float {
        return WebViewInputPolicy.TOOLBAR_HEIGHT_DP * resources.displayMetrics.density
    }

    private fun isPointerOverToolbar(): Boolean {
        return WebViewInputPolicy.isPointerOverToolbar(
            pointerY,
            toolbarHeightPx(),
            isToolbarShowing,
            isInFullscreen
        )
    }

    /**
     * Pointer and HTML5 fullscreen hosts sit on the activity content root, so they
     * stay on screen when this fragment is hidden under the native player.
     */
    private fun setActivityOverlaysVisible(visible: Boolean) {
        if (!visible) {
            setCursorVisibility(false)
            if (isInFullscreen) {
                exitFullscreenIfNeeded(userInitiated = false)
            }
            if (::fullscreenContainer.isInitialized) {
                fullscreenContainer.visibility = View.GONE
            }
        }
        if (::pointerContainer.isInitialized) {
            pointerContainer.visibility = if (visible) View.VISIBLE else View.GONE
        }
        if (visible) {
            if (isInFullscreen && ::fullscreenContainer.isInitialized) {
                fullscreenContainer.visibility = View.VISIBLE
            }
            if (!isInFullscreen) {
                setCursorVisibility(true)
            }
        }
    }

    private fun handleMainFrameLoadError(isMainFrame: Boolean, description: String?) {
        if (isWebViewDestroyed || !isAdded) return
        if (WebViewLoadErrorPolicy.shouldAnnounce(isMainFrame)) {
            showToast("Failed to load page: $description")
        }
        if (WebViewLoadErrorPolicy.shouldExitToBrowse(isMainFrame, initialLoadCompleted)) {
            exitToMain()
        }
    }

    private fun setToolbarVisibility(show: Boolean) {
        if (show == isToolbarShowing) return
        isToolbarShowing = show
        applyPhoneWebViewInset(show)

        webToolbar.animate().cancel()
        val toolbarHeight = toolbarHeightPx()
        if (show) {
            webToolbar.visibility = View.VISIBLE
            webToolbar.animate()
                .translationY(0f)
                .setDuration(250)
                .withEndAction(null)
                .start()
        } else {
            webToolbar.animate()
                .translationY(-toolbarHeight)
                .setDuration(250)
                .withEndAction {
                    webToolbar.visibility = View.GONE
                }
                .start()
        }
    }

    private fun handleSslError(
        view: WebView?,
        handler: android.webkit.SslErrorHandler?,
        error: android.net.http.SslError?
    ) {
        if (handler == null) return
        if (!isAdded || context == null || isWebViewDestroyed) {
            try {
                handler.cancel()
            } catch (_: Exception) {
            }
            return
        }

        val failingUrl = error?.url
        val pageUrl = view?.url?.takeUnless {
            it.isBlank() || it.startsWith("about:") || it.startsWith("data:")
        } ?: lastWebPageUrl
        val failHost = WebSslPolicy.hostOf(failingUrl)
        val isBlockedAd = failingUrl != null && isAdUrl(failingUrl)

        if (failHost != null && sslProceedHosts.contains(failHost)) {
            handler.proceed()
            return
        }
        if (failHost != null && sslDeniedHosts.contains(failHost)) {
            handler.cancel()
            return
        }

        when (WebSslPolicy.decide(pageUrl, failingUrl, isBlockedAd)) {
            WebSslAction.CANCEL_SILENT -> {
                android.util.Log.i(
                    "WebViewFragment",
                    "Ignoring junk SSL (blocked): $failingUrl"
                )
                handler.cancel()
            }
            WebSslAction.PROCEED_SILENT -> {
                android.util.Log.i(
                    "WebViewFragment",
                    "Third-party SSL without prompt: $failingUrl"
                )
                if (failHost != null) sslProceedHosts.add(failHost)
                handler.proceed()
            }
            WebSslAction.PROMPT -> {
                if (failHost != null && sslPromptHost == failHost) {
                    sslPromptHandlers.add(handler)
                    return
                }
                if (sslPromptHost != null) {
                    // Another host while a prompt is up — don't stack dialogs.
                    android.util.Log.i(
                        "WebViewFragment",
                        "SSL prompt already showing; skipping $failingUrl"
                    )
                    handler.proceed()
                    return
                }
                showMainPageSslDialog(failHost, failingUrl, error, handler)
            }
        }
    }

    private fun showMainPageSslDialog(
        failHost: String?,
        failingUrl: String?,
        error: android.net.http.SslError?,
        handler: android.webkit.SslErrorHandler
    ) {
        val reason = when (error?.primaryError) {
            android.net.http.SslError.SSL_UNTRUSTED -> "certificate is not trusted"
            android.net.http.SslError.SSL_EXPIRED -> "certificate has expired"
            android.net.http.SslError.SSL_IDMISMATCH -> "certificate does not match this site"
            android.net.http.SslError.SSL_NOTYETVALID -> "certificate is not yet valid"
            android.net.http.SslError.SSL_DATE_INVALID -> "certificate date is invalid"
            else -> "certificate is not valid"
        }
        val site = failHost ?: failingUrl ?: "this site"
        sslPromptHost = failHost
        sslPromptHandlers.clear()
        sslPromptHandlers.add(handler)

        val finish = { proceed: Boolean ->
            val pending = sslPromptHandlers.toList()
            sslPromptHandlers.clear()
            sslPromptHost = null
            if (failHost != null) {
                if (proceed) sslProceedHosts.add(failHost) else sslDeniedHosts.add(failHost)
            }
            for (h in pending) {
                try {
                    if (proceed) h.proceed() else h.cancel()
                } catch (_: Exception) {
                }
            }
        }

        AlertDialog.Builder(requireContext())
            .setTitle("SSL Certificate Error")
            .setMessage(
                "$site has an untrusted HTTPS certificate ($reason).\n\n" +
                    "This is the page you opened. Ads and other sites are ignored automatically.\n\n" +
                    "Proceed anyway (insecure)?"
            )
            .setPositiveButton("Proceed") { _, _ -> finish(true) }
            .setNegativeButton("Cancel") { _, _ -> finish(false) }
            .setOnCancelListener { finish(false) }
            .show()
    }

    private fun showRedirectDialog(url: String) {
        activity?.runOnUiThread {
            if (isWebViewDestroyed || !isAdded || context == null) return@runOnUiThread

            android.app.AlertDialog.Builder(requireContext())
                .setTitle("Redirect Blocked")
                .setMessage("The page is trying to navigate automatically to:\n\n$url\n\nDo you want to allow this?")
                .setPositiveButton("Allow") { _, _ ->
                    allowAutoOpenAfterUserNavigation()
                    webView.loadUrl(url)
                }
                .setNegativeButton("Block", null)
                .show()
        }
    }

    private fun goHome() {
        if (isBrowserCard) {
            val home = Utils.getDefaultBrowserPage(requireContext())
            allowAutoOpenAfterUserNavigation()
            webView.loadUrl(home)
            urlEditText?.setText(home)
            updateNavigationButtons()
        }
    }

    // Suggested missing Browser functions (some implemented, others for future):
    // - Ad blocking: AdBlocker (assets/adblock + remote lists; Settings → Adblock Lists)
    // - Strict popup/new window blocking: onCreateWindow returns false (no hanging resultMsg)
    // - goHome(): implemented (toolbar Home). Root BACK exits to main (aligned with Close).
    // - Bookmarks: TODO (store in prefs like "browser_bookmarks", add "Add to Bookmarks", dialog to load)
    // - Visited history: TODO (collect in onPageFinished, dialog like CSV recent sources)
    // - Download listener: TODO (add webView.setDownloadListener to handle file downloads)
    // - SSL errors: only the opened page prompts; junk/ad certs are silent
    // - Find in page: TODO (webView.findAllAsync etc with UI)
    // - Progress bar: TODO (add ProgressBar to toolbar layout, update in onProgressChanged)
    // - Clear cache/cookies for this session
    // - Share current URL (via intent)
    // (End of suggestions)

    private fun detectAndFullscreenMedia() {
        if (isWebViewDestroyed || !isAdded || view == null) return
        val js = """
            (function() {
                var video = document.querySelector('video');
                if (video) {
                    if (video.paused) {
                        video.play();
                    }
                    if (video.requestFullscreen) {
                        video.requestFullscreen();
                    } else if (video.webkitRequestFullscreen) {
                        video.webkitRequestFullscreen();
                    }
                    return "video";
                }
                var iframes = document.querySelectorAll('iframe');
                for (var i = 0; i < iframes.length; i++) {
                    var iframe = iframes[i];
                    if (iframe.requestFullscreen) {
                        iframe.requestFullscreen();
                        return "iframe";
                    } else if (iframe.webkitRequestFullscreen) {
                        iframe.webkitRequestFullscreen();
                        return "iframe";
                    }
                }
                return "not_found";
            })();
        """.trimIndent()

        webView.evaluateJavascript(js) { value ->
            if (value == "\"not_found\"") {
                showToast("No active media player found on page.")
            } else {
                showToast("Requesting media fullscreen...")
            }
        }
    }

    private fun isHlsPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        // Segment files (.ts) are not playlists — only hand off real playlists
        if (lower.contains(".ts?") || lower.endsWith(".ts")) return false
        return lower.contains(".m3u8") ||
            lower.contains("application/vnd.apple.mpegurl") ||
            lower.contains("application/x-mpegurl")
    }

    /**
     * Open native PlaybackFragment on top of this WebView for direct stream URLs so
     * ExoPlayer stall / live-edge recovery can run.
     *
     * WebView is [FragmentTransaction.hide]den (not replaced) so page history, clicks,
     * and redirects survive. Back / reconnect-fail pop the player and return here —
     * user does not re-do multi-step navigation from main browse.
     */
    private fun shouldAutoHandoff(streamUrl: String): Boolean {
        if (!isStageActive() || isBrowserCard) return false
        val pip = (activity as? MainActivity)?.pip
        if (pip != null && !pip.isOnStage(this)) return false
        if (!handoffGate.shouldAcceptSiteFullscreenRequest()) return false
        if (streamUrlsMatch(streamUrl, suppressHandoffUrl)) return false
        val pageHost = WebSslPolicy.hostOf(lastWebPageUrl)
        val streamHost = WebSslPolicy.hostOf(streamUrl)
        if ((pageHost != null && handoffSuppressedHosts.contains(pageHost)) ||
            (streamHost != null && handoffSuppressedHosts.contains(streamHost))
        ) {
            return false
        }
        return true
    }

    private fun handOffToNativePlayer(
        streamUrl: String,
        requestHeaders: Map<String, String>? = null
    ) {
        if (!shouldAutoHandoff(streamUrl) || !isAdded) return

        cancelPendingClick()
        releaseWebInputFocus()
        handedOffToNativePlayer = true
        handoffPlayedSuccessfully = false
        suppressHandoffUrl = streamUrl
        stopHtmlVideoStallMonitor()
        pauseHtmlMedia()
        setActivityOverlaysVisible(false)
        if (::container.isInitialized) {
            container.clearFocus()
        }
        val pageUrl = if (::webView.isInitialized && !isWebViewDestroyed) {
            webView.url?.takeIf { it.isNotBlank() && !it.startsWith("about:") } ?: lastWebPageUrl
        } else {
            lastWebPageUrl
        }
        val userAgent = requestHeaders?.entries
            ?.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: if (::webView.isInitialized && !isWebViewDestroyed) {
                webView.settings.userAgentString?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        val referer = requestHeaders?.entries
            ?.firstOrNull { it.key.equals("Referer", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: pageUrl
        val origin = requestHeaders?.entries
            ?.firstOrNull { it.key.equals("Origin", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
            ?: WebViewDisplayPolicy.extractOrigin(pageUrl)
        val cookie = try {
            CookieManager.getInstance().getCookie(streamUrl)?.takeIf { it.isNotBlank() }
                ?: pageUrl?.let { CookieManager.getInstance().getCookie(it)?.takeIf { c -> c.isNotBlank() } }
        } catch (_: Exception) {
            null
        }
        if (::webView.isInitialized && !isWebViewDestroyed) {
            try {
                webView.onPause()
                webView.keepScreenOn = false
            } catch (_: Exception) {
            }
        }
        android.util.Log.i("WebViewFragment", "Handing off stream to native player: $streamUrl")
        showToast("Opening stream in player…")

        val fragment = PlaybackFragment().apply {
            arguments = Bundle().apply {
                putString("video_url", streamUrl)
                putBoolean(ARG_FROM_WEBVIEW_HANDOFF, true)
                if (!userAgent.isNullOrBlank()) putString(ARG_USER_AGENT, userAgent)
                if (!referer.isNullOrBlank()) putString(ARG_REFERER, referer)
                if (!origin.isNullOrBlank()) putString(ARG_ORIGIN, origin)
                if (!cookie.isNullOrBlank()) putString(ARG_COOKIE, cookie)
            }
        }
        val pip = (activity as? MainActivity)?.pip
        if (pip != null) {
            try {
                if (!pip.handoff(this, fragment)) {
                    android.util.Log.w("WebViewFragment", "Hand-off skipped: state already saved")
                    handedOffToNativePlayer = false
                    setActivityOverlaysVisible(true)
                }
            } catch (e: Exception) {
                android.util.Log.e("WebViewFragment", "Hand-off failed", e)
                handedOffToNativePlayer = false
                setActivityOverlaysVisible(true)
            }
            return
        }
        val fm = parentFragmentManager
        try {
            if (fm.isStateSaved) {
                android.util.Log.w("WebViewFragment", "Hand-off skipped: state already saved")
                handedOffToNativePlayer = false
                setActivityOverlaysVisible(true)
                return
            }
            // Keep this fragment's view + history under the player (hide, don't replace).
            fm.beginTransaction()
                .hide(this)
                .add(R.id.fragment_container, fragment)
                .addToBackStack(null)
                .commitAllowingStateLoss()
        } catch (e: Exception) {
            android.util.Log.e("WebViewFragment", "Hand-off failed", e)
            handedOffToNativePlayer = false
            setActivityOverlaysVisible(true)
        }
    }

    /** Called by [PlaybackFragment] once the handed-off stream renders its first frame. */
    fun onNativeHandoffFrameRendered() {
        handoffPlayedSuccessfully = true
    }

    /** Called by [PlaybackFragment] when a handed-off stream fails or stalls on initial load. */
    fun onNativeHandoffFailed() {
        handoffPlayedSuccessfully = false
        handoffGate.onHandoffFailedForSite()
        WebSslPolicy.hostOf(lastWebPageUrl)?.let { handoffSuppressedHosts.add(it) }
        WebSslPolicy.hostOf(suppressHandoffUrl)?.let { handoffSuppressedHosts.add(it) }
    }

    /** Loose match so query-order / trailing junk differences still suppress re-handoff. */
    private fun streamUrlsMatch(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        if (a == b) return true
        fun normalize(u: String): String {
            val noHash = u.substringBefore('#')
            return noHash.trimEnd('/')
        }
        return normalize(a) == normalize(b)
    }

    /**
     * Player was popped. Keep the failed URL suppressed, and also block every
     * other auto-handoff until a user click / refresh / new address — pages
     * often fetch a different CDN playlist immediately, which would reopen
     * the native player (the "fullscreen" trap on Back).
     *
     * When the native player left without rendering a single frame (stalled on
     * loading or failed), keep auto-handoff locked for this site across clicks
     * and resume the webpage's own HTML5 player so it can play smoothly.
     */
    private fun onReturnedFromNativePlayer() {
        if (isWebViewDestroyed || !isAdded) return
        val playedInNative = handoffPlayedSuccessfully
        handedOffToNativePlayer = false
        handoffPlayedSuccessfully = false
        if (playedInNative) {
            handoffGate.onUserExitedFullscreen()
        } else {
            handoffGate.onHandoffFailedForSite()
            val currentUrl = if (::webView.isInitialized) webView.url ?: lastWebPageUrl else lastWebPageUrl
            WebSslPolicy.hostOf(currentUrl)?.let { handoffSuppressedHosts.add(it) }
            WebSslPolicy.hostOf(suppressHandoffUrl)?.let { handoffSuppressedHosts.add(it) }
        }
        if (::webView.isInitialized) {
            try {
                webView.onResume()
                webView.keepScreenOn = true
            } catch (_: Exception) {
            }
        }
        injectLayoutViewport()
        applyHtmlAudible(audible)
        if (!isBrowserCard) {
            if (!playedInNative) {
                tryPlayHtmlVideo()
            }
            startHtmlVideoStallMonitor()
        }
        restoreStageFocus()
        android.util.Log.i(
            "WebViewFragment",
            "Returned from native player (played=$playedInNative); auto-handoff locked"
        )
    }

    private fun tryPlayHtmlVideo() {
        if (isWebViewDestroyed || !isAdded) return
        webView.evaluateJavascript(
            """
            (function() {
                var v = document.querySelector('video');
                if (!v) return 'none';
                try { v.muted = false; v.play(); } catch(e) {}
                return 'play';
            })();
            """.trimIndent(),
            null
        )
    }

    private fun startHtmlVideoStallMonitor() {
        videoStallHandler.removeCallbacks(videoStallCheckRunnable)
        lastHtmlVideoTime = -1.0
        htmlVideoStallTicks = 0
        videoStallHandler.postDelayed(videoStallCheckRunnable, htmlVideoStallIntervalMs)
    }

    private fun stopHtmlVideoStallMonitor() {
        videoStallHandler.removeCallbacks(videoStallCheckRunnable)
    }

    private fun checkHtmlVideoStall() {
        if (isWebViewDestroyed || !isAdded || handedOffToNativePlayer) return
        webView.evaluateJavascript(
            """
            (function() {
                var v = document.querySelector('video');
                if (!v) return JSON.stringify({found:false});
                return JSON.stringify({
                    found:true,
                    t: v.currentTime || 0,
                    paused: !!v.paused,
                    ended: !!v.ended,
                    rs: v.readyState || 0,
                    net: v.networkState || 0,
                    err: (v.error && v.error.code) ? v.error.code : 0,
                    seeking: !!v.seeking
                });
            })();
            """.trimIndent()
        ) { raw ->
            if (isWebViewDestroyed || !isAdded || handedOffToNativePlayer) return@evaluateJavascript
            try {
                if (raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
                // evaluateJavascript returns a JSON-encoded string; unwrap to object text
                val jsonStr = when {
                    raw.startsWith("\"") -> org.json.JSONTokener(raw).nextValue() as? String ?: return@evaluateJavascript
                    else -> raw
                }
                val json = JSONObject(jsonStr)
                if (!json.optBoolean("found", false)) {
                    htmlVideoStallTicks = 0
                    return@evaluateJavascript
                }

                val t = json.optDouble("t", 0.0)
                val paused = json.optBoolean("paused", false)
                val ended = json.optBoolean("ended", false)
                val err = json.optInt("err", 0)
                val readyState = json.optInt("rs", 0)
                val seeking = json.optBoolean("seeking", false)

                // User paused intentionally — don't thrash
                if (paused && err == 0 && !ended) {
                    lastHtmlVideoTime = t
                    htmlVideoStallTicks = 0
                    return@evaluateJavascript
                }

                val timeStuck = lastHtmlVideoTime >= 0 && kotlin.math.abs(t - lastHtmlVideoTime) < 0.15
                val waiting = readyState < 2 || seeking
                val bad = err != 0 || ended || (timeStuck && !seeking)

                if (bad || (timeStuck && waiting)) {
                    htmlVideoStallTicks++
                    android.util.Log.d(
                        "WebViewFragment",
                        "HTML video stall tick $htmlVideoStallTicks/$htmlVideoStallThreshold " +
                            "(t=$t err=$err ended=$ended rs=$readyState)"
                    )
                    if (htmlVideoStallTicks >= htmlVideoStallThreshold) {
                        recoverHtmlVideo()
                        htmlVideoStallTicks = 0
                    }
                } else {
                    htmlVideoStallTicks = 0
                }
                lastHtmlVideoTime = t
            } catch (e: Exception) {
                android.util.Log.w("WebViewFragment", "Stall check parse failed: $raw", e)
            }
        }
    }

    private fun recoverHtmlVideo() {
        if (htmlVideoRecoverCount >= maxHtmlVideoRecovers) {
            android.util.Log.w("WebViewFragment", "HTML video recover budget exhausted")
            showToast("Stream stalled. Use Back or Close to leave.")
            stopHtmlVideoStallMonitor()
            return
        }
        htmlVideoRecoverCount++
        showToast("Stream stalled — reconnecting… ($htmlVideoRecoverCount/$maxHtmlVideoRecovers)")
        android.util.Log.i("WebViewFragment", "Recovering HTML video ($htmlVideoRecoverCount/$maxHtmlVideoRecovers)")

        // Soft recover: reload media element first; every other attempt full page reload
        if (htmlVideoRecoverCount % 2 == 1) {
            webView.evaluateJavascript(
                """
                (function() {
                    var v = document.querySelector('video');
                    if (!v) return 'none';
                    try {
                        var src = v.currentSrc || v.src;
                        v.pause();
                        if (src) { v.src = src; }
                        v.load();
                        var p = v.play();
                        if (p && p.catch) p.catch(function(){});
                        return 'reloaded';
                    } catch(e) { return 'err:' + e; }
                })();
                """.trimIndent(),
                null
            )
        } else {
            exitFullscreenIfNeeded(userInitiated = false)
            webView.reload()
        }
    }

    private fun toggleDesktopMode() {
        applyDesktopMode(!isDesktopMode, reload = true, announce = true)
    }

    private fun applyDesktopMode(enabled: Boolean, reload: Boolean, announce: Boolean) {
        isDesktopMode = enabled
        if (::webView.isInitialized) {
            webView.settings.userAgentString =
                if (enabled) desktopUserAgent(webView.context) else null
            webView.settings.useWideViewPort = true
            webView.settings.setSupportZoom(true)
            webView.settings.builtInZoomControls = true
            webView.settings.displayZoomControls = false
            resetOverviewScale()
            injectLayoutViewport()
        }
        updateDesktopToggleUi()
        if (announce) {
            showToast(if (enabled) "Requesting Desktop Site" else "Requesting Mobile Site")
        }
        if (reload && ::webView.isInitialized && !isWebViewDestroyed) {
            resetOverviewScale()
            webView.reload()
        }
    }

    /** Overview-mode only fits at the start of a load. Bounce it and clear a stuck 100% zoom. */
    private fun resetOverviewScale() {
        if (!::webView.isInitialized || isWebViewDestroyed) return
        try {
            webView.settings.loadWithOverviewMode = false
            webView.setInitialScale(0)
            webView.settings.loadWithOverviewMode = true
            webView.setInitialScale(0)
        } catch (_: Exception) {
        }
    }

    private fun updateDesktopToggleUi() {
        if (!::btnWebDesktopToggle.isInitialized) return
        if (isDesktopMode) {
            btnWebDesktopToggle.setImageResource(R.drawable.ic_phone)
            btnWebDesktopToggle.contentDescription = "Switch to mobile site"
            btnWebDesktopToggle.tooltipText = "Desktop site · tap for mobile"
        } else {
            btnWebDesktopToggle.setImageResource(R.drawable.ic_desktop)
            btnWebDesktopToggle.contentDescription = "Switch to desktop site"
            btnWebDesktopToggle.tooltipText = "Mobile site · tap for desktop"
        }
    }

    private fun injectLayoutViewport() {
        if (isWebViewDestroyed || !::webView.isInitialized || isInFullscreen) return
        if (isOnChallengePage || WebChallengePolicy.isChallengeUrl(webView.url)) return
        val js = if (isDesktopMode) {
            WebViewDisplayPolicy.desktopViewportJs()
        } else {
            WebViewDisplayPolicy.mobileViewportJs()
        }
        try {
            webView.evaluateJavascript(js, null)
            webView.evaluateJavascript(WebViewDisplayPolicy.fullscreenHookJs(), null)
        } catch (_: Exception) {
        }
    }

    private fun injectBrowserClipboardGuard() {
        if (!isBrowserCard || isOnChallengePage || isWebViewDestroyed || !::webView.isInitialized) return
        try {
            webView.evaluateJavascript(
                """
                (function() {
                    try {
                        if (navigator.clipboard) {
                            const blocked = () => Promise.reject(new Error('Clipboard disabled in this browser'));
                            navigator.clipboard.readText = blocked;
                            navigator.clipboard.writeText = blocked;
                            navigator.clipboard.read = blocked;
                            navigator.clipboard.write = blocked;
                        }
                        const origExec = document.execCommand;
                        document.execCommand = function(cmd, ...args) {
                            if (['copy', 'cut', 'paste'].includes(cmd)) {
                                return false;
                            }
                            return origExec.apply(this, arguments);
                        };
                    } catch(e) {}
                })();
                """.trimIndent(),
                null
            )
        } catch (_: Exception) {
        }
    }

    private fun refreshChallengeState(url: String?, then: ((Boolean) -> Unit)? = null) {
        if (isWebViewDestroyed || !::webView.isInitialized) {
            then?.invoke(false)
            return
        }
        if (WebChallengePolicy.isChallengeUrl(url ?: webView.url)) {
            isOnChallengePage = true
            then?.invoke(true)
            return
        }
        val now = System.currentTimeMillis()
        if (then == null && now - lastChallengeProbeAt < 400L) {
            return
        }
        lastChallengeProbeAt = now
        try {
            webView.evaluateJavascript(WebChallengePolicy.challengePageProbeJs()) { raw ->
                val on = raw?.contains("true") == true
                isOnChallengePage = on
                then?.invoke(on)
            }
        } catch (_: Exception) {
            then?.invoke(isOnChallengePage)
        }
    }

    private fun suppressAppIdentityHeader(settings: WebSettings) {
        try {
            if (WebViewFeature.isFeatureSupported("REQUESTED_WITH_HEADER_ALLOW_LIST")) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
            }
        } catch (_: Exception) {
        }
    }

    private fun updateContentDimensions() {
        if (isWebViewDestroyed || !isAdded || view == null) return
        webView.evaluateJavascript(WebViewDisplayPolicy.contentSizeJs()) { value ->
            if (isWebViewDestroyed || !isAdded || view == null) return@evaluateJavascript
            try {
                val json = JSONObject(value)
                contentWidth = json.getInt("width")
                contentHeight = json.getInt("height")
            } catch (e: Exception) {
                if (!isWebViewDestroyed && isAdded && view != null) {
                    contentWidth = webView.width
                    contentHeight = webView.contentHeight
                }
            }
        }
    }

    private fun handleKeyEvent(keyCode: Int, event: KeyEvent): Boolean {
        if (!isStageActive()) return false

        // For the URL bar (treated as nav item, not direct editor), do not swallow
        // dpad directions here so the toolbar navigation logic can move between items.
        val isDirectional = keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT

        if (urlEditText != null && urlEditText!!.isFocused &&
            event.action == KeyEvent.ACTION_DOWN && !isDirectional &&
            keyCode != KeyEvent.KEYCODE_ENTER && keyCode != KeyEvent.KEYCODE_DPAD_CENTER) {
            return false
        }

        if (event.action == KeyEvent.ACTION_UP) {
            if (keyCode == lastMoveKeyCode) lastMoveKeyCode = -1
            return true
        }

        if (event.action != KeyEvent.ACTION_DOWN) return false

        if (!isInFullscreen) {
            when (WebViewInputPolicy.zoomAction(keyCode, pageZoomMode)) {
                WebViewInputPolicy.ZoomAction.IN -> {
                    applyPageZoom(zoomIn = true)
                    return true
                }
                WebViewInputPolicy.ZoomAction.OUT -> {
                    applyPageZoom(zoomIn = false)
                    return true
                }
                WebViewInputPolicy.ZoomAction.TOGGLE_MODE -> {
                    togglePageZoomMode()
                    return true
                }
                WebViewInputPolicy.ZoomAction.NONE -> Unit
            }
        }

        if (isInFullscreen) {
            if (isCursorShowing) {
                // --- CURSOR MODE ---
                val directionals = listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
                if (keyCode in directionals) {
                    resetPointerHideTimer()
                    val dir = dpadDir(keyCode)
                    if (dir != null) {
                        val (deltaX, deltaY) = WebViewInputPolicy.dpadDelta(
                            dir,
                            WebViewInputPolicy.POINTER_SPEED_PX
                        )
                        movePointer(deltaX, deltaY)
                    }
                    return true
                }
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        performClick()
                        return true
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        // Align with stream player: Back exits the current layer (fullscreen).
                        exitFullscreenIfNeeded(userInitiated = true)
                        return true
                    }
                }
            } else {
                // --- GESTURE MODE (CURSOR IS HIDDEN) ---
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        setCursorVisibility(true)
                        centerPointerOnHost()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        injectJavaScriptForVideo("video.currentTime -= 10;")
                        showToast("Rewind 10s")
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        injectJavaScriptForVideo("video.currentTime += 10;")
                        showToast("Forward 10s")
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        handleCenterClick()
                        return true
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        exitFullscreenIfNeeded(userInitiated = true)
                        return true
                    }
                }
            }
            return true
        }

        // --- Non-Fullscreen Logic ---
        if (!container.hasFocus() && (urlEditText == null || !urlEditText!!.isFocused) && !webInputKeyboardShown) {
            container.requestFocus()
        }

        keyResetHandler.removeCallbacks(keyResetRunnable)
        keyResetHandler.postDelayed(keyResetRunnable, 200)

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                cancelPendingClick()
                val density = resources.displayMetrics.density
                val isPointerInToolbar = isPointerOverToolbar()

                if (isPointerInToolbar) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        navigateToolbarButtons(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                        return true
                    } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        pointerY = WebViewInputPolicy.TOOLBAR_LEAVE_Y_DP * density
                        clampPointerToHost()
                        updatePointerPosition()
                        updateToolbarButtonsFocus()
                        setCursorVisibility(true)
                        return true
                    }
                }

                val speed = calculatePointerSpeed(keyCode)
                val dir = dpadDir(keyCode)
                val (deltaX, deltaY) = if (dir != null) {
                    WebViewInputPolicy.dpadDelta(dir, speed)
                } else {
                    0f to 0f
                }
                if (webInputKeyboardShown) {
                    releaseWebInputFocus()
                }
                setCursorVisibility(true)
                movePointer(deltaX, deltaY)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                handleCenterClick()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                handleBackNavigation()
                return true
            }
        }
        return false
    }

    private fun togglePageZoomMode() {
        pageZoomMode = !pageZoomMode
        pointerHideHandler.removeCallbacks(zoomModeExpire)
        if (pageZoomMode) {
            pointerHideHandler.postDelayed(zoomModeExpire, WebViewInputPolicy.ZOOM_MODE_MS)
            showToast("Zoom · Up / Down")
        }
    }

    private fun applyPageZoom(zoomIn: Boolean) {
        if (isWebViewDestroyed || !::webView.isInitialized) return
        val applied = try {
            if (zoomIn) webView.zoomIn() else webView.zoomOut()
        } catch (_: Exception) {
            false
        }
        if (!applied) return
        if (pageZoomMode) {
            pointerHideHandler.removeCallbacks(zoomModeExpire)
            pointerHideHandler.postDelayed(zoomModeExpire, WebViewInputPolicy.ZOOM_MODE_MS)
        }
        setCursorVisibility(true)
        webView.post { updateContentDimensions() }
    }

    /**
     * Unified back ladder (aligned with native stream "leave current surface"):
     * 1) Exit HTML5/site fullscreen if active
     * 2) Web history if available
     * 3) Return to main browse (same as Close)
     */
    private fun handleBackNavigation() {
        if (!isStageActive()) return
        if (webInputKeyboardShown) {
            releaseWebInputFocus(restoreContainerFocus = true)
        }
        if (isInFullscreen) {
            exitFullscreenIfNeeded(userInitiated = true)
            return
        }
        if (::webView.isInitialized && webView.canGoBack()) {
            allowAutoOpenAfterUserNavigation()
            webView.goBack()
            updateNavigationButtons()
            return
        }
        exitToMain()
    }

    private fun exitFullscreenIfNeeded(userInitiated: Boolean = false) {
        if (!isInFullscreen && customView == null) return
        if (userInitiated) {
            fullscreenGate.onUserExitedFullscreen()
            blockSiteFullscreenApi()
        }
        hidingFullscreenOurselves = true
        try {
            if (::webView.isInitialized && !isWebViewDestroyed) {
                try {
                    webView.evaluateJavascript(WebViewDisplayPolicy.exitDocumentFullscreenJs(), null)
                } catch (_: Exception) {
                }
            }
            if (customView != null) {
                hideCustomViewInternal()
            } else {
                isInFullscreen = false
                if (::fullscreenContainer.isInitialized) {
                    fullscreenContainer.visibility = View.GONE
                    fullscreenContainer.removeAllViews()
                }
                if (::container.isInitialized) {
                    container.visibility = if (isHidden) View.GONE else View.VISIBLE
                }
                if (isStageActive()) {
                    restoreStageFocus()
                    setCursorVisibility(true)
                }
            }
        } catch (_: Exception) {
            // Best-effort during power/stop races
            isInFullscreen = false
        } finally {
            hidingFullscreenOurselves = false
        }
    }

    /** Toolbar / double-click: user asked for fullscreen, so allow the site API again. */
    private fun allowSiteFullscreenForUserRequest() {
        fullscreenGate.onUserRequestedFullscreen()
        restoreSiteFullscreenApi()
    }

    private fun allowSiteFullscreenAfterPageClick() {
        fullscreenGate.onUserPageClick()
        restoreSiteFullscreenApi()
        // Same click is how the user picks another episode — allow native handoff again
        // unless native handoff is locked for this site after a stall/failure.
        handoffGate.onUserPageClick()
        if (!handoffGate.lockedUntilNewPage) {
            handedOffToNativePlayer = false
        }
    }

    /** URL bar, Home, refresh, history: user left this page on purpose. */
    private fun allowAutoOpenAfterUserNavigation() {
        fullscreenGate.onNavigatedToNewPage()
        restoreSiteFullscreenApi()
        handoffGate.onNavigatedToNewPage()
        handedOffToNativePlayer = false
        handoffPlayedSuccessfully = false
        suppressHandoffUrl = null
        handoffSuppressedHosts.clear()
    }

    private fun blockSiteFullscreenApi() {
        evaluateFullscreenApiScript(BLOCK_SITE_FULLSCREEN_JS)
    }

    private fun restoreSiteFullscreenApi() {
        evaluateFullscreenApiScript(RESTORE_SITE_FULLSCREEN_JS)
    }

    private fun evaluateFullscreenApiScript(js: String) {
        if (isWebViewDestroyed || !::webView.isInitialized || !isAdded) return
        try {
            webView.evaluateJavascript(js, null)
        } catch (_: Exception) {
        }
    }

    /** Leave WebView and return to the host (Receive idle, or main browse). */
    private fun exitToMain() {
        if (!isAdded) return
        exitFullscreenIfNeeded()
        stopHtmlVideoStallMonitor()
        pauseHtmlMedia()
        val closer = (parentFragment as? Closer) ?: (activity as? Closer)
        if (closer != null) {
            closer.onWebViewClosed()
            return
        }
        leaveStage()
    }

    private val htmlMuteGuard: Runnable = object : Runnable {
        override fun run() {
            if (!inCorner || audible || isWebViewDestroyed) return
            applyHtmlAudible(false)
            jsHandler.postDelayed(this, 2_000L)
        }
    }

    private fun applyHtmlAudible(on: Boolean) {
        if (isWebViewDestroyed || !::webView.isInitialized) return
        val muted = if (on) "false" else "true"
        val volume = if (on) "1" else "0"
        try {
            webView.evaluateJavascript(
                """
                (function() {
                    var nodes = document.querySelectorAll('video, audio');
                    for (var i = 0; i < nodes.length; i++) {
                        try {
                            nodes[i].muted = $muted;
                            nodes[i].volume = $volume;
                        } catch (e) {}
                    }
                })();
                """.trimIndent(),
                null
            )
        } catch (_: Exception) {
        }
    }

    private fun pauseHtmlMedia() {
        if (isWebViewDestroyed || !::webView.isInitialized) return
        try {
            webView.evaluateJavascript(
                """
                (function() {
                    var nodes = document.querySelectorAll('video, audio');
                    for (var i = 0; i < nodes.length; i++) {
                        try { nodes[i].pause(); } catch (e) {}
                    }
                })();
                """.trimIndent(),
                null
            )
        } catch (_: Exception) {
        }
    }

    private fun handleCenterClick() {
        when (
            WebViewInputPolicy.centerAction(
                urlBarFocused = isBrowserCard && urlEditText?.isFocused == true,
                toolbarShowing = isToolbarShowing,
                toolbarItemFocused = getToolbarNavItems().any { it.isFocused },
                inFullscreen = isInFullscreen
            )
        ) {
            WebViewInputPolicy.CenterAction.OPEN_URL_BAR -> {
                cancelPendingClick()
                showUrlInputDialog(urlEditText?.text?.toString() ?: "")
                return
            }
            WebViewInputPolicy.CenterAction.ACTIVATE_TOOLBAR -> {
                cancelPendingClick()
                activateFocusedToolbarItem()
                return
            }
            WebViewInputPolicy.CenterAction.DEFER_PAGE_OR_FULLSCREEN -> { }
        }

        clickCount++
        if (clickCount == 1) {
            clickRunnable = Runnable {
                if (isInFullscreen) {
                    injectJavaScriptForVideo("if (video.paused) { video.play(); } else { video.pause(); }")
                    setCursorVisibility(true)
                    centerPointerOnHost()
                } else {
                    performClick()
                }
                clickCount = 0
                clickRunnable = null
            }
            clickHandler.postDelayed(clickRunnable!!, WebViewInputPolicy.DOUBLE_CLICK_MS)
        } else if (clickCount >= 2) {
            cancelPendingClick()
            if (isInFullscreen) {
                exitFullscreenIfNeeded(userInitiated = true)
            } else {
                allowSiteFullscreenForUserRequest()
                toggleFullscreen()
            }
        }
    }

    /** True if a toolbar control had focus and was activated (Close, Back, …). */
    private fun activateFocusedToolbarItem(): Boolean {
        val item = getToolbarNavItems().firstOrNull { it.isFocused } ?: return false
        if (!WebViewInputPolicy.canActivateToolbarItem(isInFullscreen, isToolbarShowing, true)) {
            return false
        }
        item.performClick()
        return true
    }

    private fun dpadDir(keyCode: Int): WebViewInputPolicy.DpadDir? {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> WebViewInputPolicy.DpadDir.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> WebViewInputPolicy.DpadDir.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> WebViewInputPolicy.DpadDir.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> WebViewInputPolicy.DpadDir.RIGHT
            else -> null
        }
    }

    private fun cancelPendingClick() {
        if (clickRunnable != null) {
            clickHandler.removeCallbacks(clickRunnable!!)
            clickRunnable = null
        }
        clickCount = 0
    }

    private fun calculatePointerSpeed(keyCode: Int): Float {
        val now = System.currentTimeMillis()
        val sameKey = keyCode == lastMoveKeyCode
        if (!sameKey) {
            lastMoveKeyCode = keyCode
            moveStartTime = now
        }
        return WebViewInputPolicy.pointerSpeed(
            WebViewInputPolicy.POINTER_SPEED_PX,
            sameKey,
            now - moveStartTime
        )
    }

    private fun pointerHost(): View {
        return if (isInFullscreen && ::fullscreenContainer.isInitialized) {
            fullscreenContainer
        } else if (::webView.isInitialized) {
            webView
        } else {
            container
        }
    }

    private fun clampPointerToHost() {
        val host = pointerHost()
        val clamped = WebViewInputPolicy.clampToHost(pointerX, pointerY, host.width, host.height)
        pointerX = clamped.first
        pointerY = clamped.second
    }

    private fun centerPointerOnHost() {
        val host = pointerHost()
        if (host.width <= 0 || host.height <= 0) return
        pointerX = host.width / 2f
        pointerY = host.height / 2f
        updatePointerPosition()
    }

    private fun movePointer(deltaX: Float, deltaY: Float) {
        if (webInputKeyboardShown) {
            releaseWebInputFocus()
        }
        pointerX += deltaX
        pointerY += deltaY
        clampPointerToHost()

        val host = pointerHost()

        if (!isInFullscreen) {
            val density = resources.displayMetrics.density
            WebViewInputPolicy.toolbarVisibilityForPointerY(pointerY, density)?.let { show ->
                setToolbarVisibility(show)
            }

            updateToolbarButtonsFocus()

            val (dx, dy) = WebViewInputPolicy.edgePan(
                deltaX,
                deltaY,
                pointerX,
                pointerY,
                host.width,
                host.height,
                WebViewInputPolicy.EDGE_PAN_DP * density,
                WebViewInputPolicy.POINTER_SPEED_PX.toInt()
            )

            if ((dx != 0 || dy != 0) && host.width > 0 && host.height > 0) {
                try {
                    webView.evaluateJavascript(
                        WebViewDisplayPolicy.pageScrollJs(
                            pointerX,
                            pointerY,
                            host.width,
                            host.height,
                            dx,
                            dy
                        ),
                        null
                    )
                } catch (_: Exception) {
                }
                val nativeDx = if (dx != 0 && webView.canScrollHorizontally(dx)) dx else 0
                val nativeDy = if (dy != 0 && webView.canScrollVertically(dy)) dy else 0
                if (nativeDx != 0 || nativeDy != 0) {
                    webView.scrollBy(nativeDx, nativeDy)
                }
            }
        }
        updatePointerPosition()
    }

    private fun updatePointerPosition() {
        if (!::pointer.isInitialized || !::pointerContainer.isInitialized) return
        val host = pointerHost()
        val hostLoc = IntArray(2)
        val overlayLoc = IntArray(2)
        host.getLocationOnScreen(hostLoc)
        pointerContainer.getLocationOnScreen(overlayLoc)
        val pos = WebViewInputPolicy.overlayTranslation(
            pointerX,
            pointerY,
            pointer.width,
            pointer.height,
            hostLoc[0],
            hostLoc[1],
            overlayLoc[0],
            overlayLoc[1]
        )
        pointer.x = pos.first
        pointer.y = pos.second
    }

    private fun toggleFullscreen() {
        val js = """
            (function() {
                var target = document.querySelector('video');
                if (!target) {
                    var iframes = document.querySelectorAll('iframe');
                    var maxArea = 0;
                    for (var i = 0; i < iframes.length; i++) {
                        var rect = iframes[i].getBoundingClientRect();
                        var area = rect.width * rect.height;
                        if (area > maxArea) {
                            maxArea = area;
                            target = iframes[i];
                        }
                    }
                }
                if (target) {
                    if (document.fullscreenElement || document.webkitFullscreenElement) {
                        document.exitFullscreen ? document.exitFullscreen() : document.webkitExitFullscreen();
                    } else {
                        target.requestFullscreen ? target.requestFullscreen() : target.webkitRequestFullscreen();
                    }
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun injectJavaScriptForVideo(jsAction: String) {
        val fullJs = """
            (function() {
                var video = document.querySelector('video');
                if (video) { $jsAction }
            })();
        """.trimIndent()
        webView.evaluateJavascript(fullJs, null)
    }
    private fun getToolbarNavItems(): List<View> {
        val base = listOf(
            btnWebBack, btnWebForward, btnWebRefresh, btnWebHome,
            btnWebAutoFullscreen, btnWebDesktopToggle, btnWebAdblockToggle, btnWebClose
        )
        return if (isBrowserCard && urlEditText != null) {
            // Insert URL bar after Adblock (visual order: ... home, auto, desktop, adblock, url, close)
            base.take(7) + listOf(urlEditText!!) + base.takeLast(1)
        } else {
            base
        }.filter { it.visibility == View.VISIBLE }
    }

    private fun navigateToolbarButtons(isRight: Boolean) {
        if (isWebViewDestroyed || !isAdded || view == null) return

        val items = getToolbarNavItems()
        if (items.isEmpty()) return

        var currentFocusedIndex = items.indexOfFirst { it.isFocused }
        if (currentFocusedIndex == -1) {
            val itemLocation = IntArray(2)
            val hostLocation = IntArray(2)
            pointerHost().getLocationInWindow(hostLocation)
            var minDistance = Float.MAX_VALUE
            val pointerCenterX = pointerX + hostLocation[0]
            for (i in items.indices) {
                val item = items[i]
                item.getLocationInWindow(itemLocation)
                val itemLeft = itemLocation[0]
                val itemWidth = item.width
                val itemCenterX = itemLeft + itemWidth / 2f
                val dist = Math.abs(pointerCenterX - itemCenterX)
                if (dist < minDistance) {
                    minDistance = dist
                    currentFocusedIndex = i
                }
            }
        }

        val targetIndex = if (isRight) {
            (currentFocusedIndex + 1).coerceAtMost(items.size - 1)
        } else {
            (currentFocusedIndex - 1).coerceAtLeast(0)
        }

        val targetItem = items[targetIndex]
        val itemLocation = IntArray(2)
        targetItem.getLocationInWindow(itemLocation)
        val itemLeft = itemLocation[0]
        val itemWidth = targetItem.width
        val itemTop = itemLocation[1]
        val itemHeight = targetItem.height

        val host = pointerHost()

        // Target center coordinates relative to window
        val targetCenterX = itemLeft + itemWidth / 2f
        val targetCenterY = itemTop + itemHeight / 2f

        val hostLocation = IntArray(2)
        host.getLocationInWindow(hostLocation)
        pointerX = targetCenterX - hostLocation[0]
        pointerY = targetCenterY - hostLocation[1]
        clampPointerToHost()

        updatePointerPosition()
        updateToolbarButtonsFocus()
    }

    private fun updateToolbarButtonsFocus() {
        if (isWebViewDestroyed || !isAdded || view == null) return
        val isPointerInToolbar = isPointerOverToolbar()

        if (isPointerInToolbar) {
            pointer.visibility = View.INVISIBLE
            val items = getToolbarNavItems()
            if (items.isEmpty()) return

            var nearestItem: View? = null
            var minDistance = Float.MAX_VALUE
            val hostLocation = IntArray(2)
            pointerHost().getLocationInWindow(hostLocation)
            val pointerCenterX = pointerX + hostLocation[0]
            val itemLocation = IntArray(2)

            for (item in items) {
                if (item.visibility != View.VISIBLE) continue
                item.getLocationInWindow(itemLocation)
                val itemLeft = itemLocation[0]
                val itemWidth = item.width
                val itemCenterX = itemLeft + itemWidth / 2f

                val distance = Math.abs(pointerCenterX - itemCenterX)
                if (distance < minDistance) {
                    minDistance = distance
                    nearestItem = item
                }
            }

            for (item in items) {
                if (item == nearestItem) {
                    if (!item.isFocused) {
                        item.requestFocus()
                    }
                } else {
                    if (item.isFocused) {
                        item.clearFocus()
                    }
                }
            }
        } else {
            pointer.visibility = View.VISIBLE
            isCursorShowing = true
            if (!container.hasFocus() && !webInputKeyboardShown) {
                container.requestFocus()
            }
            // Clear focus from all toolbar items (general, includes adblock and url for browser)
            for (item in getToolbarNavItems()) {
                if (item.isFocused) {
                    item.clearFocus()
                }
            }
        }
    }

    private fun setCursorVisibility(show: Boolean) {
        if (!::pointer.isInitialized || !::pointerContainer.isInitialized) {
            // Too early (e.g. during onViewCreated before setupPointer). Skip safely.
            return
        }
        if (!usesTvPointer()) {
            isCursorShowing = false
            pointer.visibility = View.INVISIBLE
            pointerHideHandler.removeCallbacksAndMessages(null)
            return
        }
        if (show) {
            isCursorShowing = true
            val isPointerInToolbar = isPointerOverToolbar()
            if (!isPointerInToolbar) {
                pointer.visibility = View.VISIBLE
            }
            pointer.bringToFront()
            pointerContainer.requestLayout()
            resetPointerHideTimer()
        } else {
            isCursorShowing = false
            pointer.visibility = View.INVISIBLE
            pointerHideHandler.removeCallbacksAndMessages(null)
        }
    }

    private fun resetPointerHideTimer() {
        pointerHideHandler.removeCallbacksAndMessages(null)
        pointerHideHandler.postDelayed({ setCursorVisibility(false) }, WebViewInputPolicy.POINTER_HIDE_MS)
    }

    private fun performClick() {
        if (!isStageActive()) return
        // In normal mode, a click should always show the pointer
        if (!isInFullscreen) {
            setCursorVisibility(true)
        } else {
            // In fullscreen cursor mode, a click should reset the hide timer
            resetPointerHideTimer()
        }

        if (activateFocusedToolbarItem()) return

        val host = pointerHost()
        val x = pointerX
        val y = pointerY
        val downTime = System.currentTimeMillis()
        val eventTime = downTime + 10
        val downEvent = MotionEvent.obtain(downTime, eventTime, MotionEvent.ACTION_DOWN, x, y, 0)
        downEvent.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        val upEvent = MotionEvent.obtain(downTime, eventTime, MotionEvent.ACTION_UP, x, y, 0)
        upEvent.source = android.view.InputDevice.SOURCE_TOUCHSCREEN

        if (WebViewInputPolicy.clickDispatch(
                isPointerOverToolbar(),
                ::container.isInitialized
            ) == WebViewInputPolicy.ClickDispatch.CONTAINER
        ) {
            container.dispatchTouchEvent(downEvent)
            container.dispatchTouchEvent(upEvent)
            downEvent.recycle()
            upEvent.recycle()
            return
        }

        if (isInFullscreen) {
            host.dispatchTouchEvent(downEvent)
            host.dispatchTouchEvent(upEvent)
        } else {
            // Episode / player chrome click: allow the new video to auto-fullscreen.
            allowSiteFullscreenAfterPageClick()
            host.dispatchTouchEvent(downEvent)
            host.dispatchTouchEvent(upEvent)

            // Verification widgets ignore JS element.click() and IME focus.
            // Keep the overlay pointer and native touch only.
            if (WebViewInputPolicy.shouldInjectJsClick(isInFullscreen, isOnChallengePage)) {
                if (host.width > 0 && host.height > 0) {
                    webView.evaluateJavascript(
                        WebViewDisplayPolicy.clickAtViewPointJs(x, y, host.width, host.height),
                        null
                    )
                }

                webView.evaluateJavascript(
                    "document.activeElement && document.activeElement.focus && document.activeElement.focus()",
                    null
                )
                if (WebViewInputPolicy.shouldOfferIme(isOnChallengePage)) {
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (isStageActive()) {
                            webView.evaluateJavascript(
                                WebViewDisplayPolicy.isActiveElementTextEditableJs(),
                                { value ->
                                    if (!isStageActive()) return@evaluateJavascript
                                    if (value != null && "true".equals(value.trim())) {
                                        webView.isFocusable = true
                                        webView.isFocusableInTouchMode = true
                                        webView.requestFocus()
                                        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                                        imm.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT)
                                        webInputKeyboardShown = true
                                    } else if (webInputKeyboardShown) {
                                        releaseWebInputFocus(restoreContainerFocus = true)
                                    }
                                }
                            )
                        }
                    }, 150)
                }
            }
        }

        downEvent.recycle()
        upEvent.recycle()
    }

    private fun showToast(message: String) {
        activity?.runOnUiThread {
            if (isAdded) {
                Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        // Soft pause (same path as Power/Home intermediate step).
        if (::webView.isInitialized && !isWebViewDestroyed) {
            pauseHtmlMedia()
            webView.onPause()
            webView.keepScreenOn = false
            try {
                CookieManager.getInstance().flush()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Align with PlaybackFragment power/Home handling: leave fullscreen, stop stall
     * recovery, and pause media so nothing keeps running in the background.
     */
    override fun onStop() {
        super.onStop()
        exitFullscreenIfNeeded()
        stopHtmlVideoStallMonitor()
        pauseHtmlMedia()
        if (::webView.isInitialized && !isWebViewDestroyed) {
            try {
                webView.onPause()
                webView.keepScreenOn = false
            } catch (_: Exception) {
            }
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        backCallback?.isEnabled = !hidden && !inCorner
        if (hidden) {
            // Real hide (native handoff). A corner page is resized, not hidden.
            cancelPendingClick()
            releaseWebInputFocus()
            if (::container.isInitialized) {
                container.clearFocus()
            }
            setActivityOverlaysVisible(false)
            stopHtmlVideoStallMonitor()
            pauseHtmlMedia()
            return
        }
        if (inCorner) {
            setActivityOverlaysVisible(false)
            applyHtmlAudible(audible)
            return
        }
        // Shown again after the native player left this page.
        setActivityOverlaysVisible(true)
        onReturnedFromNativePlayer()
    }

    override fun onStart() {
        super.onStart()
        // Hidden under native player — do not resume WebView media/stall recovery.
        if (isWebViewDestroyed || !::webView.isInitialized || !isAdded || isHidden) return
        try {
            webView.onResume()
        } catch (_: Exception) {
        }
        if (inCorner) {
            applyHtmlAudible(audible)
            return
        }
        // Non-browser stream pages: resume HTML5 playback + stall recovery after power/Home.
        if (!isBrowserCard) {
            tryPlayHtmlVideo()
            startHtmlVideoStallMonitor()
        }
    }

    override fun onResume() {
        super.onResume()
        if (isHidden || inCorner) return
        if (::webView.isInitialized && !isWebViewDestroyed) {
            webView.onResume()
        }
        if (usesTvPointer() && !webInputKeyboardShown && ::container.isInitialized) {
            container.requestFocus()
        }
        updateContentDimensions()
    }

    override fun onDestroyView() {
        // Tear down FS + monitors before marking destroyed so hide callbacks can run.
        stopHtmlVideoStallMonitor()
        exitFullscreenIfNeeded()
        isWebViewDestroyed = true
        for (h in sslPromptHandlers) {
            try {
                h.cancel()
            } catch (_: Exception) {
            }
        }
        sslPromptHandlers.clear()
        sslPromptHost = null
        super.onDestroyView()
        pageZoomMode = false
        pointerHideHandler.removeCallbacksAndMessages(null)
        keyResetHandler.removeCallbacksAndMessages(null)
        jsHandler.removeCallbacksAndMessages(null)
        clickHandler.removeCallbacksAndMessages(null)
        videoStallHandler.removeCallbacksAndMessages(null)

        try {
            val activityContent = requireActivity().findViewById<ViewGroup>(android.R.id.content)
            activityContent?.removeView(pointerContainer)
            activityContent?.removeView(fullscreenContainer)

            val viewGroup = webView.parent as? ViewGroup
            viewGroup?.removeView(webView)
            webView.stopLoading()
            webView.onPause()
            webView.removeAllViews()
            // Keep HTTP cache, cookies, and WebStorage so a completed check
            // is reused on the next visit. Wiping cache forces a new check.
            try {
                CookieManager.getInstance().flush()
            } catch (_: Exception) {
            }
            webView.destroy()
        } catch (e: Exception) {
            // Ignore errors during shutdown to avoid DeadObject or other during window exit
        }
    }

    override val pipKind: PipPolicy.Kind get() = PipPolicy.Kind.WEB

    override fun setCorner(corner: Boolean) {
        backCallback?.isEnabled = !corner && !isHidden
        if (inCorner == corner) return
        inCorner = corner
        val root = view
        if (root is ViewGroup) {
            root.descendantFocusability = if (corner) {
                ViewGroup.FOCUS_BLOCK_DESCENDANTS
            } else {
                ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
        }
        if (corner) {
            stopHtmlVideoStallMonitor()
            jsHandler.removeCallbacks(htmlMuteGuard)
            if (::webToolbar.isInitialized) webToolbar.visibility = View.GONE
            setActivityOverlaysVisible(false)
            if (::webView.isInitialized && !isWebViewDestroyed) {
                webView.isFocusable = false
                webView.isFocusableInTouchMode = false
                webView.clearFocus()
            }
            root?.clearFocus()
            root?.addOnLayoutChangeListener(cornerScaler)
            if (root != null) scaleWebViewInto(root)
            applyHtmlAudible(audible)
            if (!audible) jsHandler.postDelayed(htmlMuteGuard, 2_000L)
        } else {
            root?.removeOnLayoutChangeListener(cornerScaler)
            clearWebViewScale()
            jsHandler.removeCallbacks(htmlMuteGuard)
            if (!isHidden) setActivityOverlaysVisible(true)
            if (::webToolbar.isInitialized) {
                webToolbar.visibility = if (isToolbarShowing) View.VISIBLE else View.GONE
            }
            applyHtmlAudible(audible)
            if (!isHidden && !isBrowserCard) startHtmlVideoStallMonitor()
            if (usesTvPointer() && !isHidden && ::container.isInitialized) {
                container.requestFocus()
            }
        }
        syncPipButton()
    }

    /** Touch devices get a Minimize icon. A television uses the Menu bar. */
    private fun syncPipButton() {
        if (!::btnWebPip.isInitialized) return
        btnWebPip.visibility = if (!usesTvPointer() && !inCorner) View.VISIBLE else View.GONE
    }

    /** Draw the full page inside the corner instead of reflowing it into a narrow column. */
    private fun scaleWebViewInto(root: View) {
        if (!inCorner || !::webView.isInitialized || isWebViewDestroyed) return
        val width = root.width
        val height = root.height
        if (width <= 0 || height <= 0) return
        val fullW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val fullH = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val scale = minOf(width / fullW.toFloat(), height / fullH.toFloat())
        val lp = webView.layoutParams
        if (lp == null || lp.width != fullW || lp.height != fullH) {
            webView.layoutParams = FrameLayout.LayoutParams(fullW, fullH)
        }
        webView.pivotX = 0f
        webView.pivotY = 0f
        webView.scaleX = scale
        webView.scaleY = scale
        (root as? ViewGroup)?.clipChildren = true
    }

    private fun clearWebViewScale() {
        if (!::webView.isInitialized || isWebViewDestroyed) return
        webView.scaleX = 1f
        webView.scaleY = 1f
        webView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    override fun setAudible(audible: Boolean) {
        this.audible = audible
        applyHtmlAudible(audible)
        jsHandler.removeCallbacks(htmlMuteGuard)
        if (inCorner && !audible) jsHandler.postDelayed(htmlMuteGuard, 2_000L)
    }

    override fun capDecoder() = Unit

    override fun pipLabel(): String {
        val pageTitle = if (::webView.isInitialized && !isWebViewDestroyed) webView.title else null
        if (!pageTitle.isNullOrBlank() && !pageTitle.equals("about:blank", ignoreCase = true)) {
            return pageTitle.take(48)
        }
        val url = arguments?.getString(ARG_URL).orEmpty().substringAfter("://")
        return url.ifBlank { "Page" }.take(48)
    }

    companion object {
        const val ARG_URL = "url"
        const val ARG_BROWSER_CARD = "is_browser_card"
        const val ARG_SKIP_NATIVE_HANDOFF = "skip_native_handoff"
        const val ARG_FROM_WEBVIEW_HANDOFF = "from_webview_handoff"
        const val ARG_USER_AGENT = "user_agent"
        const val ARG_REFERER = "referer"
        const val ARG_ORIGIN = "origin"
        const val ARG_COOKIE = "cookie"

        fun create(
            url: String,
            isBrowserCard: Boolean = false,
            skipNativeHandoff: Boolean = false,
            catalogUrl: String? = null
        ): WebViewFragment {
            return WebViewFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_URL, url)
                    putBoolean(ARG_BROWSER_CARD, isBrowserCard)
                    putBoolean(ARG_SKIP_NATIVE_HANDOFF, skipNativeHandoff)
                    if (!catalogUrl.isNullOrBlank()) putString("catalog_url", catalogUrl)
                }
            }
        }

        /** Full in-app browser (pointer, toolbar, adblock) for a received or opened page. */
        fun page(url: String): WebViewFragment {
            return create(url, isBrowserCard = true, skipNativeHandoff = true)
        }

        /**
         * Desktop layout without claiming to be a different OS or browser.
         * A mismatched UA makes bot-check scripts reject the session and retry.
         */
        fun desktopUserAgent(context: Context): String {
            val def = try {
                WebSettings.getDefaultUserAgent(context)
            } catch (_: Exception) {
                ""
            }
            return WebChallengePolicy.desktopLayoutUserAgent(def)
        }

        /**
         * Same-origin players re-call requestFullscreen() on play / fullscreenchange.
         * Cross-origin iframes still go through [WebChromeClient.onShowCustomView].
         */
        private const val BLOCK_SITE_FULLSCREEN_JS = """
            (function() {
                try {
                    if (window.__csvtvFsBlocked) return;
                    window.__csvtvFsBlocked = true;
                    var proto = Element.prototype;
                    window.__csvtvOrigRF = proto.requestFullscreen;
                    window.__csvtvOrigWRF = proto.webkitRequestFullscreen;
                    var vproto = window.HTMLVideoElement && HTMLVideoElement.prototype;
                    if (vproto) {
                        window.__csvtvOrigWEF = vproto.webkitEnterFullscreen;
                        window.__csvtvOrigWEFS = vproto.webkitEnterFullScreen;
                    }
                    var block = function() {
                        try { return Promise.reject(new DOMException('Fullscreen blocked', 'NotAllowedError')); }
                        catch (e) { return Promise.reject(e); }
                    };
                    proto.requestFullscreen = block;
                    if (proto.webkitRequestFullscreen) proto.webkitRequestFullscreen = block;
                    if (vproto && vproto.webkitEnterFullscreen) vproto.webkitEnterFullscreen = function() {};
                    if (vproto && vproto.webkitEnterFullScreen) vproto.webkitEnterFullScreen = function() {};
                } catch (e) {}
            })();
        """

        private const val RESTORE_SITE_FULLSCREEN_JS = """
            (function() {
                try {
                    if (!window.__csvtvFsBlocked) return;
                    var proto = Element.prototype;
                    if (window.__csvtvOrigRF) proto.requestFullscreen = window.__csvtvOrigRF;
                    if (window.__csvtvOrigWRF) proto.webkitRequestFullscreen = window.__csvtvOrigWRF;
                    var vproto = window.HTMLVideoElement && HTMLVideoElement.prototype;
                    if (vproto) {
                        if (window.__csvtvOrigWEF) vproto.webkitEnterFullscreen = window.__csvtvOrigWEF;
                        if (window.__csvtvOrigWEFS) vproto.webkitEnterFullScreen = window.__csvtvOrigWEFS;
                    }
                    window.__csvtvFsBlocked = false;
                } catch (e) {}
            })();
        """
    }
}