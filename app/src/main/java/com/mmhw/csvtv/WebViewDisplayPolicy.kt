package com.mmhw.csvtv

/**
 * Viewport and pan helpers for the TV WebView.
 *
 * Desktop sites often declare `width=device-width, initial-scale=1`, which
 * locks layout to the TV's CSS pixel width. Forcing a desktop width with
 * `initial-scale=1` and zoom disabled then clips anything wider/taller than
 * the view — the page looks like a fixed-width snapshot you cannot pan.
 */
object WebViewDisplayPolicy {

    const val DESKTOP_MIN_LAYOUT_WIDTH = 1280

    /**
     * Desktop layout width without pinning scale at 1.0, so
     * [android.webkit.WebSettings.loadWithOverviewMode] can shrink the page
     * to fit. Width follows the screen, not `innerWidth`, which overview-mode
     * and a previous viewport freeze.
     */
    fun desktopViewportJs(): String = """
        (function() {
            try {
                window.__csvtvViewportMode = 'desktop';
                function layoutWidth() {
                    var screenW = 0;
                    if (window.screen) {
                        screenW = Math.max(window.screen.width || 0, window.screen.height || 0);
                    }
                    var outer = window.outerWidth || 0;
                    return Math.max($DESKTOP_MIN_LAYOUT_WIDTH, screenW, outer);
                }
                function apply() {
                    if (window.__csvtvViewportMode !== 'desktop') return;
                    if (window.__csvtvInFullscreen || document.fullscreenElement || document.webkitFullscreenElement) return;
                    var meta = document.querySelector('meta[name="viewport"]');
                    if (!meta) {
                        meta = document.createElement('meta');
                        meta.setAttribute('name', 'viewport');
                        (document.head || document.documentElement).appendChild(meta);
                    }
                    var content = 'width=' + layoutWidth() +
                        ', user-scalable=yes, minimum-scale=0.25, maximum-scale=5.0';
                    if (meta.getAttribute('content') === content) return;
                    meta.setAttribute('content', content);
                    var de = document.documentElement;
                    var b = document.body;
                    if (de && b) {
                        var needX = Math.max(de.scrollWidth, b.scrollWidth) > (window.innerWidth || de.clientWidth) + 4;
                        var needY = Math.max(de.scrollHeight, b.scrollHeight) > (window.innerHeight || de.clientHeight) + 4;
                        if (needX) {
                            de.style.setProperty('overflow-x', 'auto', 'important');
                            b.style.setProperty('overflow-x', 'auto', 'important');
                        }
                        if (needY) {
                            de.style.setProperty('overflow-y', 'auto', 'important');
                            b.style.setProperty('overflow-y', 'auto', 'important');
                        }
                    }
                }
                apply();
                if (!window.__csvtvDesktopVpBound) {
                    window.__csvtvDesktopVpBound = true;
                    window.addEventListener('resize', apply);
                    window.addEventListener('orientationchange', apply);
                }
            } catch (e) {}
        })();
    """.trimIndent()

    /** Restore a mobile layout after desktop mode so width is not left at 1280+. */
    fun mobileViewportJs(): String = """
        (function() {
            try {
                window.__csvtvViewportMode = 'mobile';
                var meta = document.querySelector('meta[name="viewport"]');
                if (!meta) {
                    meta = document.createElement('meta');
                    meta.setAttribute('name', 'viewport');
                    (document.head || document.documentElement).appendChild(meta);
                }
                meta.setAttribute(
                    'content',
                    'width=device-width, initial-scale=1, user-scalable=yes, minimum-scale=0.25, maximum-scale=5.0'
                );
                var de = document.documentElement;
                var b = document.body;
                if (de) {
                    de.style.removeProperty('overflow-x');
                    de.style.removeProperty('overflow-y');
                }
                if (b) {
                    b.style.removeProperty('overflow-x');
                    b.style.removeProperty('overflow-y');
                }
            } catch (e) {}
        })();
    """.trimIndent()

    private const val FULLSCREEN_VIEWPORT_CONTENT =
        "width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover"

    private const val FULLSCREEN_CSS =
        "html, body { margin: 0 !important; padding: 0 !important; overflow: hidden !important; }" +
        ":fullscreen, :-webkit-full-screen {" +
        "  position: fixed !important; top: 0 !important; left: 0 !important;" +
        "  right: 0 !important; bottom: 0 !important;" +
        "  width: 100vw !important; height: 100vh !important;" +
        "  max-width: 100vw !important; max-height: 100vh !important;" +
        "  min-width: 100vw !important; min-height: 100vh !important;" +
        "  margin: 0 !important; padding: 0 !important; border: 0 !important;" +
        "  transform: none !important; zoom: 1 !important;" +
        "  background: #000 !important; box-sizing: border-box !important;" +
        "}" +
        "[data-csvtv-fs-wrap=\"1\"] {" +
        "  width: 100% !important; height: 100% !important;" +
        "  max-width: 100% !important; max-height: 100% !important;" +
        "  min-width: 0 !important; min-height: 0 !important;" +
        "  margin: 0 !important; padding: 0 !important;" +
        "  top: 0 !important; left: 0 !important; transform: none !important;" +
        "}" +
        ":fullscreen video, :-webkit-full-screen video," +
        "video:fullscreen, video:-webkit-full-screen {" +
        "  width: 100% !important; height: 100% !important;" +
        "  max-width: 100% !important; max-height: 100% !important;" +
        "  object-fit: contain !important; margin: 0 !important;" +
        "  padding: 0 !important; transform: none !important;" +
        "}" +
        ":fullscreen iframe, :-webkit-full-screen iframe," +
        "iframe:fullscreen, iframe:-webkit-full-screen {" +
        "  width: 100% !important; height: 100% !important;" +
        "  max-width: 100% !important; max-height: 100% !important;" +
        "  border: 0 !important; margin: 0 !important;" +
        "  padding: 0 !important; transform: none !important;" +
        "}"

    private fun fullscreenApplyHelpersJs(): String = """
        function __csvtvApplyFsStyle(doc) {
            if (!doc) return;
            var style = doc.getElementById('__csvtv_fs_style');
            if (!style) {
                style = doc.createElement('style');
                style.id = '__csvtv_fs_style';
                (doc.head || doc.documentElement).appendChild(style);
            }
            style.textContent = '$FULLSCREEN_CSS';
            var fs = doc.fullscreenElement || doc.webkitFullscreenElement;
            if (fs && fs.querySelector) {
                var media = fs.querySelector('video') || fs.querySelector('iframe');
                var node = media ? media.parentElement : null;
                while (node && node !== fs && node !== doc.body && node !== doc.documentElement) {
                    try { node.setAttribute('data-csvtv-fs-wrap', '1'); } catch (e) {}
                    node = node.parentElement;
                }
            }
            try {
                var iframes = doc.querySelectorAll('iframe');
                for (var i = 0; i < iframes.length; i++) {
                    try { __csvtvApplyFsStyle(iframes[i].contentDocument); } catch (e2) {}
                }
            } catch (e3) {}
        }
        function __csvtvRemoveFsStyle(doc) {
            if (!doc) return;
            var style = doc.getElementById('__csvtv_fs_style');
            if (style && style.parentNode) {
                style.parentNode.removeChild(style);
            }
            try {
                var wrapped = doc.querySelectorAll('[data-csvtv-fs-wrap]');
                for (var j = 0; j < wrapped.length; j++) {
                    wrapped[j].removeAttribute('data-csvtv-fs-wrap');
                }
            } catch (e1) {}
            try {
                var iframes = doc.querySelectorAll('iframe');
                for (var i = 0; i < iframes.length; i++) {
                    try { __csvtvRemoveFsStyle(iframes[i].contentDocument); } catch (e2) {}
                }
            } catch (e3) {}
        }
        function __csvtvEnterFsViewport() {
            window.__csvtvInFullscreen = true;
            var meta = document.querySelector('meta[name="viewport"]');
            if (!meta) {
                meta = document.createElement('meta');
                meta.setAttribute('name', 'viewport');
                (document.head || document.documentElement).appendChild(meta);
            }
            if (window.__csvtvSavedViewport === undefined) {
                window.__csvtvSavedViewport = meta.getAttribute('content') || '';
            }
            if (meta.getAttribute('content') !== '$FULLSCREEN_VIEWPORT_CONTENT') {
                meta.setAttribute('content', '$FULLSCREEN_VIEWPORT_CONTENT');
            }
            __csvtvApplyFsStyle(document);
            try { window.scrollTo(0, 0); } catch (e4) {}
            try { window.dispatchEvent(new Event('resize')); } catch (e5) {}
        }
        function __csvtvExitFsViewport() {
            window.__csvtvInFullscreen = false;
            __csvtvRemoveFsStyle(document);
            if (window.__csvtvSavedViewport !== undefined) {
                var meta = document.querySelector('meta[name="viewport"]');
                if (meta && window.__csvtvSavedViewport) {
                    meta.setAttribute('content', window.__csvtvSavedViewport);
                }
                delete window.__csvtvSavedViewport;
            }
            try { window.dispatchEvent(new Event('resize')); } catch (e4) {}
        }
    """.trimIndent()

    /**
     * Install capture-phase `fullscreenchange` listeners so the viewport locks to 1:1
     * `device-width` synchronously on the renderer thread before the player measures
     * dimensions or paints its first fullscreen frame.
     */
    fun fullscreenHookJs(): String = """
        (function() {
            try {
                if (window.__csvtvFsHookBound) return;
                window.__csvtvFsHookBound = true;
                ${fullscreenApplyHelpersJs()}
                function onFsChange() {
                    if (document.fullscreenElement || document.webkitFullscreenElement) {
                        __csvtvEnterFsViewport();
                    } else if (window.__csvtvInFullscreen) {
                        __csvtvExitFsViewport();
                    }
                }
                document.addEventListener('fullscreenchange', onFsChange, true);
                document.addEventListener('webkitfullscreenchange', onFsChange, true);
            } catch (e) {}
        })();
    """.trimIndent()

    /**
     * Lock the page to a 1:1 device-width viewport while HTML5 fullscreen is active.
     * Desktop mode (`width=1280+` with overview zoom) shrinks fullscreen players into
     * the top-left corner of Android TV WebView's FullScreenView with black space around them.
     * Returns the current `visualViewport.scale` so native code can snap zoom to 1.0 if needed.
     */
    fun fullscreenViewportJs(): String = """
        (function() {
            try {
                ${fullscreenApplyHelpersJs()}
                __csvtvEnterFsViewport();
                return (window.visualViewport && window.visualViewport.scale) ? window.visualViewport.scale : 1;
            } catch (e) {
                return 1;
            }
        })();
    """.trimIndent()

    /** Remove fullscreen CSS overrides and release the fullscreen viewport lock on exit. */
    fun exitFullscreenViewportJs(): String = """
        (function() {
            try {
                ${fullscreenApplyHelpersJs()}
                __csvtvExitFsViewport();
            } catch (e) {}
        })();
    """.trimIndent()

    fun contentSizeJs(): String = """
        (function() {
            var de = document.documentElement;
            var b = document.body;
            var w = Math.max(
                de ? de.scrollWidth : 0,
                b ? b.scrollWidth : 0,
                de ? de.clientWidth : 0
            );
            var h = Math.max(
                de ? de.scrollHeight : 0,
                b ? b.scrollHeight : 0,
                de ? de.clientHeight : 0
            );
            return {width: w, height: h};
        })();
    """.trimIndent()

    /**
     * Map a point in WebView view pixels onto CSS client coordinates.
     *
     * `viewPx / displayMetrics.density` is only right when page scale is 1.
     * Desktop overview-mode zoom makes that error 0 at the origin and largest
     * at the opposite edge, which is where `elementFromPoint` then misses.
     * The last CSS pixel is exclusive for hit-testing, so the far edge clamps
     * to `cssSize - 1`.
     */
    fun viewToClient(
        viewCoord: Float,
        viewSize: Int,
        cssSize: Float,
        offset: Float = 0f
    ): Float {
        if (viewSize <= 0 || cssSize <= 0f) return 0f
        val mapped = viewCoord / viewSize.toFloat() * cssSize + offset
        val max = (cssSize - 1f).coerceAtLeast(0f)
        return mapped.coerceIn(0f, max)
    }

    fun viewToClientJs(viewX: Float, viewY: Float, viewWidth: Int, viewHeight: Int): String = """
        var vw = $viewWidth;
        var vh = $viewHeight;
        var vx = $viewX;
        var vy = $viewY;
        var cssW = window.innerWidth || 0;
        var cssH = window.innerHeight || 0;
        if (window.visualViewport) {
            if (window.visualViewport.width) cssW = window.visualViewport.width;
            if (window.visualViewport.height) cssH = window.visualViewport.height;
        }
        var ptX = (vw > 0 && cssW > 0) ? (vx / vw) * cssW : 0;
        var ptY = (vh > 0 && cssH > 0) ? (vy / vh) * cssH : 0;
        if (window.visualViewport) {
            ptX += window.visualViewport.offsetLeft || 0;
            ptY += window.visualViewport.offsetTop || 0;
        }
        if (cssW > 1) ptX = Math.min(Math.max(ptX, 0), cssW - 1);
        else ptX = 0;
        if (cssH > 1) ptY = Math.min(Math.max(ptY, 0), cssH - 1);
        else ptY = 0;
    """.trimIndent()

    fun clickAtViewPointJs(viewX: Float, viewY: Float, viewWidth: Int, viewHeight: Int): String = """
        (function() {
            ${viewToClientJs(viewX, viewY, viewWidth, viewHeight)}
            var el = document.elementFromPoint(ptX, ptY);
            if (el) {
                el.click();
                el.focus();
            }
        })();
    """.trimIndent()

    /**
     * True only when the focused DOM element accepts keyboard text entry.
     * Video player scrub bars (`<input type="range">`), toggles (`checkbox`, `radio`),
     * and button inputs must not make the WebView focusable or steal D-pad focus.
     */
    fun isActiveElementTextEditableJs(): String = """
        (function() {
            var el = document.activeElement;
            if (!el) return false;
            if (el.disabled || el.readOnly) return false;
            if (el.isContentEditable) return true;
            var tag = (el.tagName || '').toUpperCase();
            if (tag === 'TEXTAREA') return true;
            if (tag === 'INPUT') {
                var type = (el.getAttribute('type') || el.type || 'text').toLowerCase().trim();
                var nonText = [
                    'button', 'checkbox', 'color', 'file', 'hidden',
                    'image', 'radio', 'range', 'reset', 'submit'
                ];
                return nonText.indexOf(type) === -1;
            }
            return false;
        })()
    """.trimIndent()

    /** Exit document fullscreen (and same-origin iframes) so player chrome stays in sync. */
    fun exitDocumentFullscreenJs(): String = """
        (function() {
            function exitDoc(doc) {
                try {
                    if (!doc) return;
                    if (doc.fullscreenElement || doc.webkitFullscreenElement) {
                        if (doc.exitFullscreen) doc.exitFullscreen();
                        else if (doc.webkitExitFullscreen) doc.webkitExitFullscreen();
                    }
                } catch (e) {}
            }
            exitDoc(document);
            try {
                var iframes = document.querySelectorAll('iframe');
                for (var i = 0; i < iframes.length; i++) {
                    try { exitDoc(iframes[i].contentDocument); } catch (e2) {}
                }
            } catch (e) {}
        })();
    """.trimIndent()

    /** Extract `scheme://host[:port]` origin for stream handoff headers. */
    fun extractOrigin(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val uri = java.net.URI(url.trim())
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host ?: return null
            val port = if (uri.port > 0) ":${uri.port}" else ""
            "$scheme://$host$port"
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Scroll the element under the pointer, then the document, then the
     * largest remaining scroller. Returns true if anything moved.
     */
    fun pageScrollJs(
        viewX: Float,
        viewY: Float,
        viewWidth: Int,
        viewHeight: Int,
        dx: Int,
        dy: Int
    ): String = """
        (function() {
            ${viewToClientJs(viewX, viewY, viewWidth, viewHeight)}
            var dx = $dx;
            var dy = $dy;
            function canScroll(el, x, y) {
                if (!el) return false;
                var style;
                try { style = window.getComputedStyle(el); } catch (e) { return false; }
                if (!style) return false;
                var ox = style.overflowX, oy = style.overflowY;
                var allowX = ox === 'auto' || ox === 'scroll' || ox === 'overlay' ||
                    (el.scrollWidth > el.clientWidth + 1);
                var allowY = oy === 'auto' || oy === 'scroll' || oy === 'overlay' ||
                    (el.scrollHeight > el.clientHeight + 1);
                if (x !== 0 && allowX && el.scrollWidth > el.clientWidth) {
                    var left = el.scrollLeft;
                    var max = el.scrollWidth - el.clientWidth;
                    if ((x < 0 && left > 0) || (x > 0 && left < max - 0.5)) return true;
                }
                if (y !== 0 && allowY && el.scrollHeight > el.clientHeight) {
                    var top = el.scrollTop;
                    var maxY = el.scrollHeight - el.clientHeight;
                    if ((y < 0 && top > 0) || (y > 0 && top < maxY - 0.5)) return true;
                }
                return false;
            }
            function tryScroll(el, x, y) {
                if (!el) return false;
                var oldL = el.scrollLeft || 0;
                var oldT = el.scrollTop || 0;
                try {
                    if (el.scrollBy) el.scrollBy(x, y);
                    else {
                        el.scrollLeft = oldL + x;
                        el.scrollTop = oldT + y;
                    }
                } catch (e) {
                    try {
                        el.scrollLeft = oldL + x;
                        el.scrollTop = oldT + y;
                    } catch (e2) {}
                }
                return Math.abs((el.scrollLeft || 0) - oldL) > 0.5 ||
                       Math.abs((el.scrollTop || 0) - oldT) > 0.5;
            }
            var el = document.elementFromPoint(ptX, ptY);
            while (el && el !== document.documentElement) {
                if (canScroll(el, dx, dy) && tryScroll(el, dx, dy)) return true;
                el = el.parentElement;
            }
            var root = document.scrollingElement || document.documentElement || document.body;
            if (tryScroll(root, dx, dy)) return true;
            if (document.body && root !== document.body && tryScroll(document.body, dx, dy)) return true;
            var beforeX = window.pageXOffset || 0;
            var beforeY = window.pageYOffset || 0;
            window.scrollBy(dx, dy);
            if (Math.abs((window.pageXOffset || 0) - beforeX) > 0.5 ||
                Math.abs((window.pageYOffset || 0) - beforeY) > 0.5) return true;
            try {
                var nodes = document.querySelectorAll('body *');
                var best = null, bestArea = 0;
                var n = Math.min(nodes.length, 2000);
                for (var i = 0; i < n; i++) {
                    var node = nodes[i];
                    if (!canScroll(node, dx, dy)) continue;
                    var area = (node.clientWidth || 0) * (node.clientHeight || 0);
                    if (area > bestArea) { bestArea = area; best = node; }
                }
                if (best && tryScroll(best, dx, dy)) return true;
            } catch (e) {}
            return false;
        })();
    """.trimIndent()
}
