package com.mmhw.csvtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewDisplayPolicyTest {

    @Test
    fun desktopViewport_usesMinWidthWithoutLockingScale() {
        val js = WebViewDisplayPolicy.desktopViewportJs()
        assertTrue(js.contains("width=' + layoutWidth()"))
        assertTrue(js.contains("Math.max(${WebViewDisplayPolicy.DESKTOP_MIN_LAYOUT_WIDTH}"))
        assertTrue(js.contains("window.screen"))
        assertTrue(js.contains("outerWidth"))
        assertTrue(js.contains("addEventListener('resize'"))
        assertTrue(js.contains("orientationchange"))
        assertTrue(js.contains("user-scalable=yes"))
        assertTrue(js.contains("minimum-scale=0.25"))
        assertFalse(js.contains("initial-scale=1"))
        assertTrue(js.contains("overflow-x"))
        assertTrue(js.contains("overflow-y"))
        assertFalse(js.contains("window.innerWidth || 0,\n                    document.documentElement"))
    }

    @Test
    fun mobileViewport_restoresDeviceWidth() {
        val js = WebViewDisplayPolicy.mobileViewportJs()
        assertTrue(js.contains("width=device-width"))
        assertTrue(js.contains("initial-scale=1"))
        assertTrue(js.contains("__csvtvViewportMode = 'mobile'"))
        assertTrue(js.contains("removeProperty('overflow-x')"))
    }

    @Test
    fun pageScroll_coversHorizontalAndDocumentFallback() {
        val js = WebViewDisplayPolicy.pageScrollJs(10f, 20f, 1280, 720, 30, 40)
        assertTrue(js.contains("var vx = 10"))
        assertTrue(js.contains("var vy = 20"))
        assertTrue(js.contains("var vw = 1280"))
        assertTrue(js.contains("var vh = 720"))
        assertTrue(js.contains("var dx = 30"))
        assertTrue(js.contains("var dy = 40"))
        assertTrue(js.contains("visualViewport"))
        assertTrue(js.contains("overflowX"))
        assertTrue(js.contains("overflowY"))
        assertTrue(js.contains("window.scrollBy(dx, dy)"))
        assertTrue(js.contains("scrollingElement"))
        assertTrue(js.contains("elementFromPoint"))
        assertTrue(js.contains("cssW - 1"))
    }

    @Test
    fun clickAtViewPoint_mapsThroughVisualViewport() {
        val js = WebViewDisplayPolicy.clickAtViewPointJs(1279f, 719f, 1280, 720)
        assertTrue(js.contains("visualViewport"))
        assertTrue(js.contains("elementFromPoint(ptX, ptY)"))
        assertTrue(js.contains("el.click()"))
        assertFalse(js.contains("devicePixelRatio"))
    }

    @Test
    fun viewToClient_originStaysAtOrigin() {
        assertEquals(0f, WebViewDisplayPolicy.viewToClient(0f, 1280, 1280f), 0.01f)
    }

    @Test
    fun viewToClient_farEdgeStaysInsideCssViewport() {
        // Overview-fitted desktop layout: view px == css px. Density is irrelevant.
        assertEquals(1279f, WebViewDisplayPolicy.viewToClient(1280f, 1280, 1280f), 0.01f)
        // Same view, visual CSS width 961 (density ~1.33). Far edge is 960, not 1280/1.33.
        assertEquals(960f, WebViewDisplayPolicy.viewToClient(1280f, 1280, 961f), 0.01f)
    }

    @Test
    fun viewToClient_midpointScalesWithCssWidth() {
        assertEquals(640f, WebViewDisplayPolicy.viewToClient(640f, 1280, 1280f), 0.01f)
        assertEquals(480.5f, WebViewDisplayPolicy.viewToClient(640f, 1280, 961f), 0.01f)
    }

    @Test
    fun contentSize_usesDocumentAndBody() {
        val js = WebViewDisplayPolicy.contentSizeJs()
        assertTrue(js.contains("scrollWidth"))
        assertTrue(js.contains("scrollHeight"))
        assertTrue(js.contains("document.documentElement"))
        assertTrue(js.contains("document.body"))
    }

    @Test
    fun isActiveElementTextEditableJs_excludesPlayerRangeAndButtonInputs() {
        val js = WebViewDisplayPolicy.isActiveElementTextEditableJs()
        assertTrue(js.contains("TEXTAREA"))
        assertTrue(js.contains("isContentEditable"))
        assertTrue(js.contains("'range'"))
        assertTrue(js.contains("'checkbox'"))
        assertTrue(js.contains("'button'"))
        assertTrue(js.contains("readOnly"))
        assertTrue(js.contains("disabled"))
    }

    @Test
    fun extractOrigin_returnsSchemeHostAndOptionalPort() {
        assertEquals(
            "https://embed.example.com",
            WebViewDisplayPolicy.extractOrigin("https://embed.example.com/player/index.html?id=1")
        )
        assertEquals(
            "http://192.168.1.10:8080",
            WebViewDisplayPolicy.extractOrigin("http://192.168.1.10:8080/live/stream.m3u8")
        )
        assertEquals(null, WebViewDisplayPolicy.extractOrigin("about:blank"))
        assertEquals(null, WebViewDisplayPolicy.extractOrigin(""))
    }

    @Test
    fun desktopViewport_skipsWhileFullscreenIsActive() {
        val js = WebViewDisplayPolicy.desktopViewportJs()
        assertTrue(js.contains("__csvtvInFullscreen"))
        assertTrue(js.contains("document.fullscreenElement"))
    }

    @Test
    fun fullscreenViewport_locksDeviceWidthAndRestoresOnExit() {
        val enterJs = WebViewDisplayPolicy.fullscreenViewportJs()
        assertTrue(enterJs.contains("__csvtvInFullscreen = true"))
        assertTrue(enterJs.contains("width=device-width, initial-scale=1.0, minimum-scale=1.0, maximum-scale=1.0"))
        assertTrue(enterJs.contains("100vw !important"))
        assertTrue(enterJs.contains("100vh !important"))
        assertTrue(enterJs.contains("object-fit: contain !important"))
        assertTrue(enterJs.contains("data-csvtv-fs-wrap"))
        assertTrue(enterJs.contains("__csvtv_fs_style"))
        assertTrue(enterJs.contains("visualViewport.scale"))

        val hookJs = WebViewDisplayPolicy.fullscreenHookJs()
        assertTrue(hookJs.contains("__csvtvFsHookBound"))
        assertTrue(hookJs.contains("fullscreenchange"))
        assertTrue(hookJs.contains("webkitfullscreenchange"))

        val exitJs = WebViewDisplayPolicy.exitFullscreenViewportJs()
        assertTrue(exitJs.contains("__csvtvInFullscreen = false"))
        assertTrue(exitJs.contains("__csvtv_fs_style"))
        assertTrue(exitJs.contains("data-csvtv-fs-wrap"))
        assertTrue(exitJs.contains("__csvtvSavedViewport"))
    }
}
