package com.mmhw.csvtv

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.graphics.PorterDuff
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.rtmp.RtmpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

@UnstableApi
class PlaybackFragment : Fragment(), PipSurface {
    private var player: ExoPlayer? = null
    private var loadingIndicator: ProgressBar? = null
    private var playerView: PlayerView? = null
    private var errorText: TextView? = null
    private var errorTitle: TextView? = null
    private var errorContainer: View? = null
    private var errorIcon: ImageView? = null
    private var audioOnlyOverlay: View? = null
    private var statusOverlay: View? = null
    private var statusText: TextView? = null
    private var playbackPosition: Long = 0
    private var currentMediaItem: MediaItem? = null
    private var currentSurface: Any? = null
    private var resolvedUrl: String? = null
    private var httpDataSourceFactory: OkHttpDataSource.Factory? = null
    private var trackSelector: DefaultTrackSelector? = null

    /**
     * Decoder strategy:
     * 0 = prefer real hardware (default on devices)
     * 1 = prefer stable software (c2.android.* / omx.google.*) — used after goldfish/HW glitches
     */
    private var decoderMode = DECODER_MODE_HARDWARE
    private var decoderRetryCount = 0
    private val maxDecoderRetries = 2
    /** After a mid-stream goldfish/queue-timeout crash, permanently prefer non-emulator decoders. */
    private var excludeEmulatorDecoders = false

    private var retryCount = 0
    private val maxRetries = 3
    private val retryDelayMs = 3000L
    /** Live ENDED / playlist-stuck recoveries use a separate budget so brief stalls don't burn error retries. */
    private var liveRecoverCount = 0
    private val maxLiveRecovers = 8
    private val liveRecoverDelayMs = 2500L
    private val handler = Handler(Looper.getMainLooper())

    /**
     * Media3 default is 3.5× targetDuration (~14s for 4s segments). IPTV gateways often pause
     * playlist updates longer without being truly dead — raise tolerance before PlaylistStuckException.
     */
    private val hlsPlaylistStuckCoefficient = 7.0

    // Device ceiling. The active cushion lives in [bufferLevel] and can grow without
    // reconnecting. Byte caps stay well under a 4K×2min buffer, which OOM-kills Fire TV sticks.
    private var bufferLimits: PlaybackBufferPolicy.Limits =
        PlaybackBufferPolicy.limitsFor(totalMb = 4096, lowRam = false)
    private var bufferLevel = PlaybackBufferPolicy.startLevel
    private var dynamicLoadControl: DynamicLoadControl? = null
    private var isLowRamDevice = false
    private var isEmulator = false
    private var inCorner = false
    private var pipButton: ImageButton? = null
    private var audible = true
    private var decoderCapped = false
    private var backCallback: OnBackPressedCallback? = null
    private var fromWebViewHandoff = false
    private val handoffInitialTimeoutRunnable = Runnable { onHandoffInitialLoadTimeout() }

    private var isFirstFrameRendered = false
    private var isStallRestarting = false
    private var isShowingFatalError = false
    /** Soft chip visible during reconnect/retry; must not be cleared on BUFFERING. */
    private var isShowingStatus = false
    private var consecutiveStallRestarts = 0
    private val maxStallRestartsBeforeFullReinit = 2

    // Stall detector: a frozen decoder still reconnects. Buffering does not, while the
    // buffer is growing or already holds a playable stretch — that reconnect was the
    // 10s-play / 10s-buffer / reload loop. See [PlaybackBufferPolicy].
    private var lastVideoPosition: Long = 0
    private var frozenStallChecks = 0
    private var didShowBufferingHint = false
    private val STALL_CHECK_INTERVAL_MS = 2000L
    /** ~14s true freeze (not live-edge jitter) before full reinit. */
    private val FROZEN_STALL_THRESHOLD = 7
    /** Show soft "Buffering…" after ~4s so the UI does not look dead. */
    private val BUFFERING_STATUS_HINT_AFTER_MS = 4_000L
    private var bufferingEpisodeStartMs = 0L
    private var lastBufferedEndMs = 0L
    private var lastBufferGrowthMs = 0L
    private var steppedThisBuffering = false
    private var readySinceMs = 0L
    private var playedBeforeBufferingMs = 0L
    private val stallCheckRunnable = Runnable { checkForVideoStall() }
    private val bufferStepDownRunnable = Runnable { stepBufferDownIfStable() }

    companion object {
        private const val TAG = "PlaybackFragment"
        private const val DECODER_MODE_HARDWARE = 0
        private const val DECODER_MODE_SOFTWARE = 1
        private const val FATAL_ERROR_AUTO_CLOSE_DELAY_MS = 3000L
        private const val WEBVIEW_HANDOFF_INITIAL_TIMEOUT_MS = 10_000L
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_playback, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val urlFromArgs = arguments?.getString("video_url") ?: return
        playerView = view.findViewById(R.id.player_view)
        errorText = view.findViewById(R.id.error_text)
        errorTitle = view.findViewById(R.id.error_title)
        errorContainer = view.findViewById(R.id.error_container)
        errorIcon = view.findViewById(R.id.error_icon)
        loadingIndicator = view.findViewById(R.id.loading_indicator)
        audioOnlyOverlay = view.findViewById(R.id.audio_only_overlay)
        statusOverlay = view.findViewById(R.id.status_overlay)
        statusText = view.findViewById(R.id.status_text)

        // Soft rose accent — matches error chip, not harsh solid red
        errorIcon?.setColorFilter(0xFFFF8A80.toInt(), PorterDuff.Mode.SRC_IN)
        hideStatus()

        (loadingIndicator?.layoutParams as? RelativeLayout.LayoutParams)?.apply {
            addRule(RelativeLayout.CENTER_IN_PARENT, RelativeLayout.TRUE)
        }

        // Keep PlayerView visible so the video surface is created once and stays alive.
        // Hiding it (GONE) tears down SurfaceView and causes decoder reconnect + detachBuffer noise.
        loadingIndicator?.visibility = View.VISIBLE
        playerView?.visibility = View.VISIBLE
        playerView?.alpha = 1f
        hideError()
        isShowingFatalError = false

        fromWebViewHandoff = arguments?.getBoolean(WebViewFragment.ARG_FROM_WEBVIEW_HANDOFF, false) ?: false
        playerView?.useController = false
        playerView?.keepScreenOn = true
        if (!inCorner) {
            playerView?.isFocusable = true
            playerView?.requestFocus()
        }

        pipButton = view.findViewById(R.id.btn_pip)
        pipButton?.setOnClickListener {
            (activity as? MainActivity)?.pip?.minimizeIfStage(this)
        }
        syncPipButton()
        // Space is play/pause from a keyboard. Arrows and Enter reach Media3
        // once this view has focus, and that is what shows the control bar.
        playerView?.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN || inCorner) return@setOnKeyListener false
            if (keyCode != KeyEvent.KEYCODE_SPACE && keyCode != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                return@setOnKeyListener false
            }
            val playing = player ?: return@setOnKeyListener false
            playing.playWhenReady = !playing.playWhenReady
            playerView?.showController()
            true
        }

        // Back leaves this surface. The activity owns corner Back, so this stays
        // disabled while the window is small.
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!isAdded || inCorner) return
                try {
                    leaveStage()
                } catch (e: Exception) {
                    Log.w(TAG, "Back navigation failed", e)
                }
            }
        }
        backCallback = callback
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, callback)

        configureBuffersForDevice()
        isEmulator = isRunningOnEmulator()
        // Emulator "hardware" (goldfish) is flaky for live streams — start on stable SW decoders.
        if (isEmulator) {
            decoderMode = DECODER_MODE_SOFTWARE
            excludeEmulatorDecoders = true
            Log.i(TAG, "Emulator detected — preferring c2.android.* decoders over goldfish")
        }

        playbackPosition = savedInstanceState?.getLong("playback_position", 0) ?: 0
        resolvedUrl = urlFromArgs
        initializePlayer(urlFromArgs)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("playback_position", player?.currentPosition ?: playbackPosition)
        Log.d(TAG, "Saving playback position: ${player?.currentPosition ?: playbackPosition}")
    }

    /**
     * 4K@15Mbps * 120s ≈ 225MB of buffered media — enough to LMK-kill Fire TV sticks.
     * [PlaybackBufferPolicy] caps time and bytes from total RAM, then grows inside that cap.
     */
    private fun configureBuffersForDevice() {
        val am = requireContext().getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalMb = memInfo.totalMem / (1024 * 1024)
        isLowRamDevice = am.isLowRamDevice || totalMb < 2800
        bufferLimits = PlaybackBufferPolicy.limitsFor(totalMb, isLowRamDevice)
        val profile = currentBufferProfile()

        Log.i(
            TAG,
            "Buffer config: totalRam=${totalMb}MB lowRam=$isLowRamDevice level=$bufferLevel " +
                "min=${profile.minBufferMs}ms max=${profile.maxBufferMs}ms " +
                "rebuffer=${profile.rebufferMs}ms targetBytes=${profile.targetBytes / (1024 * 1024)}MB"
        )
    }

    private fun initializePlayer(urlToPlay: String) {
        val newSurface = playerView?.videoSurfaceView
        if (player != null && currentSurface == newSurface && player?.playbackState != Player.STATE_ENDED) {
            player?.seekTo(playbackPosition)
            player?.playWhenReady = true
            Log.d(TAG, "Reusing existing player, seeking to $playbackPosition")
            return
        }
        currentSurface = newSurface

        hideError()
        isFirstFrameRendered = false
        // Preserve soft reconnect UI across full re-init (status chip must stay up).
        if (isShowingStatus) {
            isStallRestarting = true
        } else {
            isShowingFatalError = false
            isStallRestarting = false
        }

        if (httpDataSourceFactory == null) {
            val userAgent = arguments?.getString(WebViewFragment.ARG_USER_AGENT)
                ?.takeIf { it.isNotBlank() }
                ?: "ExoPlayer-CSVTV"
            val referer = arguments?.getString(WebViewFragment.ARG_REFERER)
                ?.takeIf { it.isNotBlank() }
            val origin = arguments?.getString(WebViewFragment.ARG_ORIGIN)
                ?.takeIf { it.isNotBlank() }
            val fallbackCookie = arguments?.getString(WebViewFragment.ARG_COOKIE)
                ?.takeIf { it.isNotBlank() }

            val okHttpClient = OkHttpClient.Builder()
                .connectionPool(okhttp3.ConnectionPool(5, 5, TimeUnit.MINUTES))
                .sslSocketFactory(createUnsafeSslContext().socketFactory, createUnsafeTrustManager())
                .hostnameVerifier { _, _ -> true }
                // IPTV/CDN segments often stall mid-read; 15s was too aggressive and
                // produced Source error (SocketTimeout) after long BUFFERING with no recovery.
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .addInterceptor { chain ->
                    val req = chain.request()
                    val reqUrl = req.url.toString()
                    val builder = req.newBuilder()
                    if (referer != null && req.header("Referer") == null) {
                        builder.header("Referer", referer)
                    }
                    if (origin != null && req.header("Origin") == null) {
                        builder.header("Origin", origin)
                    }
                    if (req.header("Cookie") == null) {
                        val cookie = try {
                            android.webkit.CookieManager.getInstance().getCookie(reqUrl)
                                ?.takeIf { it.isNotBlank() }
                        } catch (_: Exception) {
                            null
                        } ?: fallbackCookie
                        if (!cookie.isNullOrBlank()) {
                            builder.header("Cookie", cookie)
                        }
                    }
                    chain.proceed(builder.build())
                }
                .build()

            val defaultHeaders = mutableMapOf<String, String>()
            if (referer != null) defaultHeaders["Referer"] = referer
            if (origin != null) defaultHeaders["Origin"] = origin

            httpDataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
                .setUserAgent(userAgent)
                .apply {
                    if (defaultHeaders.isNotEmpty()) {
                        setDefaultRequestProperties(defaultHeaders)
                    }
                }
        }

        releasePlayerSafely()

        val profile = currentBufferProfile()
        val control = dynamicLoadControl ?: DynamicLoadControl(profile).also { dynamicLoadControl = it }
        control.apply(profile)
        val session = AppPlayer.create(
            context = requireContext(),
            buffers = AppPlayer.Buffers(
                minMs = profile.minBufferMs,
                maxMs = profile.maxBufferMs,
                playbackMs = profile.playbackMs,
                rebufferMs = profile.rebufferMs,
                targetBytes = profile.targetBytes,
                prioritizeTimeOverSize = false
            ),
            preferSoftware = decoderMode == DECODER_MODE_SOFTWARE,
            dropEmulatorCodecs = excludeEmulatorDecoders,
            loadControl = control,
            liveSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
                // Each rebuffer pushes the live target back so the next stretch has room.
                .setTargetLiveOffsetIncrementOnRebufferMs(4_000L)
                .setFallbackMinPlaybackSpeed(0.98f)
                .setFallbackMaxPlaybackSpeed(1.02f)
                .build()
        )
        trackSelector = session.trackSelector
        if (decoderCapped) capDecoder()
        player = session.player.apply {

                val mimeType = arguments?.getString("mime_type")
                val format = Utils.determineVideoFormat(urlToPlay, mimeType)
                val isLikelyLive = isLikelyLiveStream(urlToPlay, format, mimeType)
                val mediaItem = MediaItem.Builder()
                    .setUri(urlToPlay)
                    .apply {
                        if (format == "M3U8") {
                            setMimeType("application/x-mpegURL")
                        } else if (!mimeType.isNullOrEmpty()) {
                            setMimeType(mimeType)
                        }
                    }
                    .setLiveConfiguration(liveConfiguration())
                    .setMediaMetadata(MediaMetadata.Builder().setTitle("Video Stream").build())
                    .build()
                this@PlaybackFragment.currentMediaItem = mediaItem

                val mediaSource = createMediaSource(urlToPlay, format, mediaItem)

                setMediaSource(mediaSource)
                prepare()
                // Live/HLS: always join the default/live edge. Seeking a sliding window to a
                // stale offset (or near the end of a short residual window) can yield immediate ENDED.
                if (playbackPosition > 0 && !isLikelyLive) {
                    seekTo(playbackPosition)
                }
                playWhenReady = true
                if (fromWebViewHandoff && !isFirstFrameRendered) {
                    handler.removeCallbacks(handoffInitialTimeoutRunnable)
                    handler.postDelayed(handoffInitialTimeoutRunnable, WEBVIEW_HANDOFF_INITIAL_TIMEOUT_MS)
                }

                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                // Never GONE the PlayerView here — surface must stay connected.
                                // During reconnect, keep the soft status chip and skip the big spinner
                                // so the last frame stays visible instead of flashing.
                                if (isStallRestarting || isShowingStatus) {
                                    loadingIndicator?.visibility = View.GONE
                                } else {
                                    loadingIndicator?.alpha = 1f
                                    loadingIndicator?.visibility = View.VISIBLE
                                }
                                if (!isShowingFatalError) {
                                    // Don't hideStatus() here — retry/reconnect messages must stay.
                                    hideError()
                                    playerView?.visibility = View.VISIBLE
                                    playerView?.alpha = 1f
                                }
                                audioOnlyOverlay?.visibility = View.GONE
                                playerView?.useController = false
                                playerView?.hideController()
                                Log.d(TAG, "Playback state changed: BUFFERING")
                                // Critical: do NOT cancel stall detection on BUFFERING.
                                // Previously removeCallbacks(stallCheckRunnable) on every state
                                // change left long rebuffers (60s+) without auto-reconnect until
                                // OkHttp finally threw SocketTimeoutException.
                                if (!isShowingFatalError) {
                                    noteBufferingEpisode(player?.bufferedPosition ?: 0L)
                                    ensureStallDetectionRunning()
                                }
                            }
                            Player.STATE_READY -> {
                                if (!isShowingFatalError) hideError()
                                hideStatus()
                                decoderRetryCount = 0
                                consecutiveStallRestarts = 0
                                val wasStallRestarting = isStallRestarting
                                isStallRestarting = false
                                // Only clear retry budgets after stable play — READY+one-frame+ENDED
                                // must not reset counters (that loop never exhausts maxLiveRecovers).
                                scheduleStablePlaybackCredit()

                                endBufferingEpisode()
                                readySinceMs = SystemClock.elapsedRealtime()
                                scheduleBufferStepDown()

                                if (!wasStallRestarting) {
                                    loadingIndicator?.animate()?.alpha(0f)?.setDuration(200)?.withEndAction {
                                        loadingIndicator?.visibility = View.GONE
                                        loadingIndicator?.alpha = 1f
                                    }?.start()
                                } else {
                                    loadingIndicator?.visibility = View.GONE
                                }

                                val isAudioOnly = player?.videoFormat == null
                                audioOnlyOverlay?.visibility = if (isAudioOnly) View.VISIBLE else View.GONE

                                logPlaybackFormats()

                                // Keep surface alive for video; only cover it for true audio-only.
                                if (!isShowingFatalError) {
                                    playerView?.visibility = View.VISIBLE
                                    playerView?.alpha = 1f
                                }

                                // Re-assert the stage/corner mix. A corner stays at volume 0.
                                applyAudibleToPlayer()
                                playerView?.useController = !inCorner
                                if (inCorner) {
                                    playerView?.hideController()
                                } else {
                                    playerView?.requestFocus()
                                }
                                playWhenReady = true
                                Log.d(TAG, "Playback state changed: READY volume=${player?.volume} corner=$inCorner")

                                if (isFirstFrameRendered && player?.videoFormat != null) {
                                    startStallDetection()
                                }

                                val channelCount = player?.audioFormat?.channelCount
                                val audioChannels = when (channelCount) {
                                    1 -> "Mono"
                                    2 -> "Stereo"
                                    6 -> "5.1"
                                    else -> if (channelCount != null && channelCount > 0) "${channelCount}ch" else null
                                }

                                if (player?.audioFormat == null && player?.videoFormat != null) {
                                    val unsupportedAudio = findUnsupportedAudioDescription(player)
                                    if (unsupportedAudio != null) {
                                        Log.w(
                                            TAG,
                                            "Audio present but not playable: $unsupportedAudio " +
                                                "(needs FFmpeg extension or device decoder)"
                                        )
                                    } else {
                                        Log.w(
                                            TAG,
                                            "No audio track selected (video-only stream, missing audio, " +
                                                "or decoder not ready)."
                                        )
                                    }
                                }

                                resolvedUrl?.let { url ->
                                    context?.let { ctx ->
                                        Utils.saveAudioMetadata(ctx, url, isAudioOnly, audioChannels)
                                    }
                                }
                            }
                            Player.STATE_ENDED -> {
                                handler.removeCallbacks(stallCheckRunnable)
                                loadingIndicator?.visibility = View.GONE
                                if (!isShowingFatalError) hideError()
                                audioOnlyOverlay?.visibility = View.GONE
                                if (!isShowingFatalError) {
                                    playerView?.visibility = View.VISIBLE
                                    playerView?.alpha = 1f
                                }
                                playerView?.useController = !inCorner
                                Log.d(TAG, "Playback state changed: ENDED")

                                // IPTV/live HLS often hits ENDED after a stuck playlist or a short
                                // residual window (one frame then stop). Rejoin the live edge.
                                if (!isShowingFatalError && shouldRecoverLiveEnded()) {
                                    scheduleLiveRecover("Stream ended — rejoining…")
                                } else {
                                    hideStatus()
                                }
                            }
                            Player.STATE_IDLE -> {
                                // Stay visible during brief IDLE between stop/prepare recovery.
                                // Prefer status chip over big spinner when reconnecting.
                                if (!isShowingStatus && !isStallRestarting) {
                                    loadingIndicator?.visibility = View.VISIBLE
                                } else {
                                    loadingIndicator?.visibility = View.GONE
                                }
                                if (!isShowingFatalError) hideError()
                                audioOnlyOverlay?.visibility = View.GONE
                                if (!isShowingFatalError) {
                                    playerView?.visibility = View.VISIBLE
                                    playerView?.alpha = 1f
                                }
                                playerView?.useController = !inCorner
                                Log.d(TAG, "Playback state changed: IDLE")
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        // Keep surface + last frame; use soft status for recovery, not red fatal panel.
                        loadingIndicator?.visibility = View.GONE
                        if (!isShowingFatalError) {
                            playerView?.visibility = View.VISIBLE
                            playerView?.alpha = 1f
                        }
                        handler.removeCallbacks(stallCheckRunnable)
                        handler.removeCallbacks(stablePlaybackCreditRunnable)
                        handler.removeCallbacks(handoffInitialTimeoutRunnable)
                        isStallRestarting = false

                        val isVideoError = isVideoDecoderError(error)
                        val isHighRes = isLikely4kOrHdrStream(error)
                        val isTransient = isTransientDecoderFailure(error)
                        val usedEmulatorCodec = errorMentionsEmulatorCodec(error)

                        Log.e(
                            TAG,
                            "Player error code=${error.errorCode} highRes=$isHighRes " +
                                "transient=$isTransient emulatorCodec=$usedEmulatorCodec " +
                                "decoderMode=$decoderMode msg=${error.message}",
                            error
                        )

                        if (isVideoError && inCorner) {
                            Log.w(TAG, "Corner decoder failed; closing the small window")
                            context?.let {
                                Toast.makeText(
                                    it,
                                    "Couldn't play the small window on this device.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            releasePlayerSafely()
                            player = null
                            if (isAdded) leaveStage()
                            return
                        }

                        if (isVideoError) {
                            if (usedEmulatorCodec) {
                                excludeEmulatorDecoders = true
                            }

                            // Goldfish/queue-timeout on an otherwise supported format (e.g. 1080p AVC):
                            // skip more HW retries that would re-select goldfish; jump to stable SW.
                            if (isTransient && !isHighRes && decoderMode != DECODER_MODE_SOFTWARE) {
                                decoderMode = DECODER_MODE_SOFTWARE
                                excludeEmulatorDecoders = true
                                Log.w(TAG, "Transient decoder crash on supported format. Switching to software decoders.", error)
                                showStatus("Switching decoder…")
                                schedulePlayerReinit(900L)
                                return
                            }

                            // Clean re-init (same mode, but goldfish already deprioritized/excluded).
                            if (isTransient && decoderRetryCount < maxDecoderRetries) {
                                decoderRetryCount++
                                showStatus("Recovering video… ($decoderRetryCount/$maxDecoderRetries)")
                                schedulePlayerReinit(1000L)
                                return
                            }

                            // HW path exhausted for non-4K: try software once.
                            if (decoderMode == DECODER_MODE_HARDWARE && !isHighRes) {
                                decoderMode = DECODER_MODE_SOFTWARE
                                excludeEmulatorDecoders = true
                                Log.w(TAG, "HW decoder failed on non-4K stream. Trying software decoder.", error)
                                showStatus("Trying alternate decoder…")
                                schedulePlayerReinit(1000L)
                                return
                            }

                            // Unsupported / unrecoverable
                            if (fromWebViewHandoff && !isFirstFrameRendered) {
                                fallbackToWebViewFromHandoff()
                                return
                            }
                            isShowingFatalError = true
                            val detail = when {
                                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
                                    error.message?.contains("NO_EXCEEDS_CAPABILITIES", ignoreCase = true) == true ->
                                    "This device can’t decode 4K / HDR / HEVC Main10."
                                isHighRes ->
                                    "4K/HDR stream failed. Try a lower-bitrate source if available."
                                isEmulator ->
                                    "Emulator decoder failed. Try a Fire TV / Android TV device."
                                else ->
                                    "Stream playback failed on this device."
                            }
                            showFatalError(
                                title = "Unable to play",
                                message = detail
                            )
                            playerView?.useController = false
                            Log.e(TAG, "Fatal video error: ${error.message}")

                            releasePlayerSafely()
                            player = null

                            handler.postDelayed({
                                if (isAdded && !isDetached) leaveStage()
                            }, FATAL_ERROR_AUTO_CLOSE_DELAY_MS)
                            return
                        }

                        // HTML/JSON/unknown bytes — not a media container. Don't retry as video.
                        if (isUnrecognizedContainer(error)) {
                            if (fromWebViewHandoff) {
                                fallbackToWebViewFromHandoff()
                            } else {
                                openPageInWebView()
                            }
                            return
                        }

                        // WebView auto-handoff that fails before rendering any frame: return immediately
                        // to the webpage's own video player instead of forcing 3 slow retries + 3s error screen.
                        if (fromWebViewHandoff && !isFirstFrameRendered) {
                            Log.w(TAG, "WebView handoff failed before first frame; returning to web player: ${error.message}")
                            fallbackToWebViewFromHandoff()
                            return
                        }

                        // Playlist stuck / source IO: clear any live seek offset before rejoin.
                        if (isPlaylistStuckOrSourceError(error)) {
                            playbackPosition = 0L
                        }

                        if (retryCount < maxRetries) {
                            retryCount++
                            val delay = if (isPlaylistStuckOrSourceError(error)) {
                                retryDelayMs + 1500L
                            } else {
                                retryDelayMs
                            }
                            showStatus("Reconnecting… ($retryCount/$maxRetries)")
                            Log.d(TAG, "Player error, retrying ($retryCount/$maxRetries): ${error.message}")
                            handler.postDelayed({
                                if (isAdded) restartPlayer(fullReinit = true)
                            }, delay)
                        } else {
                            isShowingFatalError = true
                            showFatalError(
                                title = "Playback failed",
                                message = error.message?.take(160) ?: "Unknown error"
                            )
                            playerView?.useController = false
                            Log.e(TAG, "Failed to play stream after $maxRetries attempts: ${error.message}")

                            releasePlayerSafely()
                            player = null

                            handler.postDelayed({
                                if (isAdded && !isDetached) leaveStage()
                            }, FATAL_ERROR_AUTO_CLOSE_DELAY_MS)
                        }
                    }

                    override fun onRenderedFirstFrame() {
                        isFirstFrameRendered = true
                        handler.removeCallbacks(handoffInitialTimeoutRunnable)
                        if (fromWebViewHandoff) {
                            notifyWebViewHandoffRendered()
                        }
                        // Never persist live edge offsets for later seeks — they go stale quickly.
                        playbackPosition = if (player?.isCurrentMediaItemLive == true) {
                            0L
                        } else {
                            player?.currentPosition ?: 0
                        }
                        Log.d(TAG, "First frame rendered at position: ${player?.currentPosition}")
                        startStallDetection()
                    }
                })
            }

        playerView?.player = player
        Log.d(TAG, "Player initialized with URL: $urlToPlay decoderMode=$decoderMode")
    }

    /**
     * Build media source. HLS uses a dedicated factory with a more tolerant playlist-stuck
     * coefficient for flaky IPTV gateways (default 3.5× is too aggressive).
     */
    private fun createMediaSource(
        urlToPlay: String,
        format: String?,
        mediaItem: MediaItem
    ): androidx.media3.exoplayer.source.MediaSource {
        if (urlToPlay.startsWith("rtmp://")) {
            val rtmpDataSourceFactory = RtmpDataSource.Factory()
            return DefaultMediaSourceFactory(rtmpDataSourceFactory).createMediaSource(mediaItem)
        }

        val dataSourceFactory = httpDataSourceFactory!!
        val isHls = format == "M3U8" ||
            urlToPlay.contains(".m3u8", ignoreCase = true) ||
            mediaItem.localConfiguration?.mimeType.equals("application/x-mpegURL", ignoreCase = true) ||
            mediaItem.localConfiguration?.mimeType.equals(MimeTypes.APPLICATION_M3U8, ignoreCase = true)

        return if (isHls) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .setPlaylistTrackerFactory { hlsDataSourceFactory, loadErrorHandlingPolicy, playlistParserFactory ->
                    DefaultHlsPlaylistTracker(
                        hlsDataSourceFactory,
                        loadErrorHandlingPolicy,
                        playlistParserFactory,
                        hlsPlaylistStuckCoefficient
                    )
                }
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
        }
    }

    /** True for channel-style streams where ENDED usually means "window died", not VOD complete. */
    private fun isLikelyLiveStream(url: String, format: String?, mimeType: String?): Boolean {
        if (url.startsWith("rtmp://")) return true
        if (format == "M3U8") return true
        if (mimeType?.contains("mpegURL", ignoreCase = true) == true) return true
        if (mimeType?.equals(MimeTypes.APPLICATION_M3U8, ignoreCase = true) == true) return true
        val lower = url.lowercase()
        return lower.contains(".m3u8") ||
            lower.contains("/live") ||
            lower.contains("playlist") ||
            // Common IPTV gateway shapes (php?id=…, streaming.m3u8 proxies)
            (lower.contains(".php") && lower.contains("id="))
    }

    private fun shouldRecoverLiveEnded(): Boolean {
        val p = player
        if (p?.isCurrentMediaItemLive == true) return true
        val url = resolvedUrl ?: return false
        val mimeType = arguments?.getString("mime_type")
        val format = Utils.determineVideoFormat(url, mimeType)
        return isLikelyLiveStream(url, format, mimeType)
    }

    /**
     * After ~8s still READY with frames, treat the stream as healthy and reset recover budgets.
     * Avoids infinite reconnect when the player flashes READY then ENDED every cycle.
     */
    private fun scheduleStablePlaybackCredit() {
        handler.removeCallbacks(stablePlaybackCreditRunnable)
        handler.postDelayed(stablePlaybackCreditRunnable, 8000L)
    }

    private val stablePlaybackCreditRunnable = Runnable {
        val p = player ?: return@Runnable
        if (!isAdded || isShowingFatalError) return@Runnable
        if (p.playbackState == Player.STATE_READY && p.playWhenReady) {
            if (retryCount != 0 || liveRecoverCount != 0) {
                Log.d(TAG, "Stable playback — clearing retry budgets (was retry=$retryCount live=$liveRecoverCount)")
            }
            retryCount = 0
            liveRecoverCount = 0
        }
    }

    private fun scheduleLiveRecover(statusMessage: String) {
        handler.removeCallbacks(stablePlaybackCreditRunnable)
        if (liveRecoverCount >= maxLiveRecovers) {
            isShowingFatalError = true
            showFatalError(
                title = "Stream unavailable",
                message = "Live stream stopped updating. Try again later."
            )
            playerView?.useController = false
            Log.e(TAG, "Live recover exhausted after $maxLiveRecovers attempts")
            releasePlayerSafely()
            player = null
            handler.postDelayed({
                if (isAdded && !isDetached) leaveStage()
            }, FATAL_ERROR_AUTO_CLOSE_DELAY_MS)
            return
        }

        liveRecoverCount++
        playbackPosition = 0L
        showStatus("$statusMessage ($liveRecoverCount/$maxLiveRecovers)")
        Log.w(TAG, "Live recover $liveRecoverCount/$maxLiveRecovers: $statusMessage")
        handler.postDelayed({
            if (isAdded) restartPlayer(fullReinit = true)
        }, liveRecoverDelayMs)
    }

    private fun isUnrecognizedContainer(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        ) {
            return true
        }
        val blob = errorTextBlob(error)
        return blob.contains("UnrecognizedInputFormat", ignoreCase = true) ||
            blob.contains("None of the available extractors", ignoreCase = true)
    }

    private fun notifyWebViewHandoffRendered() {
        if (!isAdded) return
        parentFragmentManager.fragments
            .filterIsInstance<WebViewFragment>()
            .lastOrNull()
            ?.onNativeHandoffFrameRendered()
    }

    private fun onHandoffInitialLoadTimeout() {
        if (!isAdded || isDetached || !fromWebViewHandoff || isFirstFrameRendered) return
        val p = player
        if (p != null && p.playbackState == Player.STATE_READY && p.isPlaying) return
        Log.w(TAG, "WebView handoff timed out on initial load; falling back to web player")
        fallbackToWebViewFromHandoff()
    }

    private fun fallbackToWebViewFromHandoff() {
        if (!isAdded) return
        handler.removeCallbacks(stallCheckRunnable)
        handler.removeCallbacks(stablePlaybackCreditRunnable)
        handler.removeCallbacks(handoffInitialTimeoutRunnable)
        parentFragmentManager.fragments
            .filterIsInstance<WebViewFragment>()
            .lastOrNull()
            ?.onNativeHandoffFailed()
        releasePlayerSafely()
        player = null
        context?.let {
            Toast.makeText(it, "Playing in web player…", Toast.LENGTH_SHORT).show()
        }
        leaveStage()
    }

    private fun openPageInWebView() {
        val url = arguments?.getString("video_url") ?: resolvedUrl ?: return
        if (!isAdded) return
        Log.w(TAG, "Source is not a playable media container. Opening WebView: $url")
        handler.removeCallbacks(stallCheckRunnable)
        handler.removeCallbacks(stablePlaybackCreditRunnable)
        releasePlayerSafely()
        player = null
        if (inCorner) {
            if (isAdded) leaveStage()
            return
        }
        val page = WebViewFragment.create(url, skipNativeHandoff = true)
        val pip = (activity as? MainActivity)?.pip
        if (pip != null) {
            pip.swapStage(this, page)
            return
        }
        parentFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, page)
            .commitAllowingStateLoss()
    }

    private fun isPlaylistStuckOrSourceError(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT
        ) {
            return true
        }
        var cause: Throwable? = error
        while (cause != null) {
            val name = cause.javaClass.simpleName
            if (name.contains("PlaylistStuck", ignoreCase = true) ||
                name.contains("PlaylistReset", ignoreCase = true)
            ) {
                return true
            }
            val msg = cause.message.orEmpty()
            if (msg.contains("PlaylistStuck", ignoreCase = true) ||
                msg.contains("Source error", ignoreCase = true)
            ) {
                return true
            }
            cause = cause.cause
        }
        return error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
    }

    private fun schedulePlayerReinit(delayMs: Long) {
        handler.postDelayed({
            if (!isAdded) return@postDelayed
            releasePlayerSafely()
            player = null
            currentSurface = null
            resolvedUrl?.let { initializePlayer(it) }
        }, delayMs)
    }

    private fun isRunningOnEmulator(): Boolean {
        val fingerprint = Build.FINGERPRINT
        val model = Build.MODEL
        val product = Build.PRODUCT
        val hardware = Build.HARDWARE
        val manufacturer = Build.MANUFACTURER
        return fingerprint.startsWith("generic") ||
            fingerprint.startsWith("unknown") ||
            model.contains("google_sdk") ||
            model.contains("Emulator") ||
            model.contains("Android SDK built for") ||
            manufacturer.contains("Genymotion") ||
            product.contains("sdk") ||
            product.contains("google_sdk") ||
            product.contains("sdk_google") ||
            product.contains("vbox86p") ||
            product.contains("emulator") ||
            product.contains("simulator") ||
            hardware.contains("goldfish") ||
            hardware.contains("ranchu") ||
            Build.BRAND.startsWith("generic") && Build.DEVICE.startsWith("generic")
    }

    private fun errorTextBlob(error: PlaybackException): String {
        return buildString {
            append(error.message.orEmpty())
            append(' ')
            var c = error.cause
            var depth = 0
            while (c != null && depth < 4) {
                append(c.message.orEmpty())
                append(' ')
                append(c.javaClass.simpleName)
                append(' ')
                c = c.cause
                depth++
            }
        }
    }

    private fun isVideoDecoderError(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
        ) {
            return true
        }
        val msg = errorTextBlob(error)
        return msg.contains("exceeds", ignoreCase = true) ||
            msg.contains("unsupported", ignoreCase = true) ||
            msg.contains("NO_EXCEEDS_CAPABILITIES", ignoreCase = true) ||
            msg.contains("MediaCodecVideoRenderer", ignoreCase = true) ||
            msg.contains("Decoder failed", ignoreCase = true) ||
            msg.contains("CodecException", ignoreCase = true)
    }

    /**
     * Mid-stream codec crash on a format the device already accepted
     * (queue timeout / 0x80000000 / goldfish) — recoverable by re-init.
     */
    private fun isTransientDecoderFailure(error: PlaybackException): Boolean {
        if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        ) {
            return false
        }
        val msg = errorTextBlob(error)
        if (msg.contains("NO_EXCEEDS_CAPABILITIES", ignoreCase = true) ||
            msg.contains("format_supported=NO", ignoreCase = true)
        ) {
            return false
        }
        // Explicitly supported but decoder died mid-stream
        if (msg.contains("format_supported=YES", ignoreCase = true)) return true
        if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
        ) {
            return true
        }
        return msg.contains("0x80000000") ||
            msg.contains("exceeded timeout", ignoreCase = true) ||
            msg.contains("queue exceeded", ignoreCase = true) ||
            errorMentionsEmulatorCodec(error)
    }

    private fun errorMentionsEmulatorCodec(error: PlaybackException): Boolean {
        val msg = errorTextBlob(error).lowercase()
        return msg.contains("goldfish") || msg.contains("ranchu") || msg.contains("emulator")
    }

    /**
     * True only for real 4K / HDR-class streams where software decode will OOM Fire TV.
     * 1080p H.264 is NOT treated as high-res — SW fallback is fine there (and needed on emulator).
     */
    private fun isLikely4kOrHdrStream(error: PlaybackException): Boolean {
        val vf = player?.videoFormat
        if (vf != null) {
            if (vf.height >= 2160 || vf.width >= 3840) return true
            val color = vf.colorInfo
            if (color != null) {
                // ST2084 / HLG transfer or BT2020 usually means HDR10/HLG
                val transfer = color.colorTransfer
                val space = color.colorSpace
                if (transfer == androidx.media3.common.C.COLOR_TRANSFER_ST2084 ||
                    transfer == androidx.media3.common.C.COLOR_TRANSFER_HLG ||
                    space == androidx.media3.common.C.COLOR_SPACE_BT2020
                ) {
                    return true
                }
            }
            if (vf.sampleMimeType?.contains("hevc", ignoreCase = true) == true &&
                vf.bitrate >= 12_000_000 &&
                (vf.height >= 1080 || vf.width >= 1920)
            ) {
                return true
            }
        }
        val blob = errorTextBlob(error)
        return blob.contains("3840") ||
            blob.contains("2160") ||
            blob.contains("ST2084", ignoreCase = true) ||
            blob.contains("BT2020", ignoreCase = true) ||
            blob.contains("L153", ignoreCase = true) ||
            blob.contains("10bit", ignoreCase = true) ||
            (blob.contains("hvc1", ignoreCase = true) && blob.contains("L15", ignoreCase = true))
    }

    /** Human-readable note for audio tracks that exist but no renderer can play. */
    private fun findUnsupportedAudioDescription(player: Player?): String? {
        val p = player ?: return null
        try {
            for (i in 0 until p.currentTracks.groups.size) {
                val g = p.currentTracks.groups[i]
                if (g.type != C.TRACK_TYPE_AUDIO) continue
                if (g.isSupported) continue
                val f = if (g.length > 0) g.getTrackFormat(0) else null
                return "${f?.sampleMimeType ?: "audio"} codecs=${f?.codecs} ch=${f?.channelCount}"
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun logPlaybackFormats() {
        val p = player ?: return
        val v = p.videoFormat
        if (v != null) {
            Log.i(
                TAG,
                "Playing video: ${v.width}x${v.height}@${v.frameRate} " +
                    "mime=${v.sampleMimeType} codecs=${v.codecs} bitrate=${v.bitrate} " +
                    "color=${v.colorInfo}"
            )
        } else {
            Log.i(TAG, "Playing video: (none)")
        }

        val a = p.audioFormat
        if (a != null) {
            Log.i(
                TAG,
                "Playing audio: mime=${a.sampleMimeType} codecs=${a.codecs} " +
                    "channels=${a.channelCount} sampleRate=${a.sampleRate} " +
                    "bitrate=${a.bitrate} language=${a.language}"
            )
        } else {
            Log.w(TAG, "Playing audio: (none selected)")
        }

        // Dump available track groups so we can tell "no audio in stream" vs "not selected".
        try {
            val groups = p.currentTracks.groups
            if (groups.isEmpty()) {
                Log.w(TAG, "Track list empty")
            } else {
                for (i in 0 until groups.size) {
                    val g = groups[i]
                    val type = when (g.type) {
                        C.TRACK_TYPE_AUDIO -> "audio"
                        C.TRACK_TYPE_VIDEO -> "video"
                        C.TRACK_TYPE_TEXT -> "text"
                        else -> "other(${g.type})"
                    }
                    val formats = buildString {
                        for (j in 0 until g.length) {
                            val f = g.getTrackFormat(j)
                            if (j > 0) append(", ")
                            append(f.sampleMimeType ?: "?")
                            append('/')
                            append(f.codecs ?: "-")
                            if (f.channelCount != Format.NO_VALUE && f.channelCount > 0) {
                                append(" ch=${f.channelCount}")
                            }
                            if (f.width != Format.NO_VALUE) {
                                append(" ${f.width}x${f.height}")
                            }
                        }
                    }
                    Log.i(
                        TAG,
                        "TrackGroup[$i] type=$type selected=${g.isSelected} " +
                            "supported=${g.isSupported} formats=[$formats]"
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to log tracks: ${e.message}")
        }
    }

    private fun releasePlayerSafely() {
        val p = player ?: return
        try {
            playerView?.player = null
        } catch (_: Exception) {
        }
        try {
            p.playWhenReady = false
            p.stop()
        } catch (e: Exception) {
            Log.w(TAG, "stop() after codec failure (expected): ${e.message}")
        }
        try {
            p.release()
        } catch (e: Exception) {
            Log.w(TAG, "release() after codec failure (expected): ${e.message}")
        }
        player = null
    }

    private fun restartPlayer(fullReinit: Boolean = false) {
        handler.removeCallbacks(stallCheckRunnable)
        val p = player
        val urlToPlay = resolvedUrl
        val mimeType = arguments?.getString("mime_type")
        val format = urlToPlay?.let { Utils.determineVideoFormat(it, mimeType) }
        val isLikelyLive = urlToPlay != null && isLikelyLiveStream(urlToPlay, format, mimeType)

        // Live/IPTV: always rejoin edge after a stall (stale offsets cause long BUFFERING).
        if (isLikelyLive || p?.isCurrentMediaItemLive == true) {
            playbackPosition = 0L
        }

        if (!isShowingStatus) {
            showStatus("Reconnecting stream…")
        }

        resetStallCounters()

        if (fullReinit || p == null || consecutiveStallRestarts >= maxStallRestartsBeforeFullReinit) {
            consecutiveStallRestarts = 0
            isStallRestarting = true
            releasePlayerSafely()
            currentSurface = null
            urlToPlay?.let { initializePlayer(it) }
            return
        }

        if (!isLikelyLive && p.isCurrentMediaItemLive != true) {
            playbackPosition = p.currentPosition
        }
        lastVideoPosition = 0
        isStallRestarting = true
        consecutiveStallRestarts++

        try {
            p.stop()
            p.clearMediaItems()

            if (urlToPlay == null) return
            val mediaItem = MediaItem.Builder()
                .setUri(urlToPlay)
                .apply {
                    if (format == "M3U8") {
                        setMimeType("application/x-mpegURL")
                    } else if (!mimeType.isNullOrEmpty()) {
                        setMimeType(mimeType)
                    }
                }
                .setLiveConfiguration(liveConfiguration())
                .setMediaMetadata(MediaMetadata.Builder().setTitle("Video Stream").build())
                .build()
            currentMediaItem = mediaItem

            val mediaSource = createMediaSource(urlToPlay, format, mediaItem)

            p.setMediaSource(mediaSource)
            p.prepare()
            // For live, prefer joining the live edge rather than a stale position after a stall.
            if (isLikelyLive || p.isCurrentMediaItemLive) {
                playbackPosition = 0L
                p.seekToDefaultPosition()
            } else {
                p.seekTo(playbackPosition)
            }
            p.playWhenReady = true
        } catch (e: Exception) {
            Log.e(TAG, "Lightweight restart failed, doing full reinit", e)
            releasePlayerSafely()
            currentSurface = null
            urlToPlay?.let { initializePlayer(it) }
        }
    }

    /**
     * Soft translucent chip over the video for recoverable reconnect/retry.
     * Survives BUFFERING so it doesn't flash away.
     */
    private fun showStatus(message: String) {
        isShowingStatus = true
        // Fatal and status share the same bottom slot — only one chip at a time.
        hideErrorImmediate()
        statusText?.text = message
        fadeInChip(statusOverlay)
        loadingIndicator?.visibility = View.GONE
        Log.d(TAG, "Status: $message")
    }

    private fun hideStatus() {
        if (!isShowingStatus && statusOverlay?.visibility != View.VISIBLE) return
        isShowingStatus = false
        fadeOutChip(statusOverlay)
    }

    /**
     * Soft fatal chip (same placement/animation as status) — rose accent, not a harsh red panel.
     */
    private fun showFatalError(title: String, message: String) {
        isShowingFatalError = true
        isShowingStatus = false
        fadeOutChip(statusOverlay, immediate = true)
        errorTitle?.text = title
        errorText?.text = message
        loadingIndicator?.visibility = View.GONE
        // Keep surface area black/calm; chip floats bottom-center like status.
        playerView?.visibility = View.VISIBLE
        playerView?.alpha = 1f
        fadeInChip(errorContainer)
        Log.d(TAG, "Fatal: $title — $message")
    }

    private fun hideError() {
        fadeOutChip(errorContainer)
    }

    private fun hideErrorImmediate() {
        errorContainer?.animate()?.cancel()
        errorContainer?.visibility = View.GONE
        errorContainer?.alpha = 1f
    }

    private fun fadeInChip(chip: View?) {
        val view = chip ?: return
        view.animate().cancel()
        if (view.visibility != View.VISIBLE) {
            view.alpha = 0f
            view.visibility = View.VISIBLE
            view.animate().alpha(1f).setDuration(180).start()
        } else {
            view.alpha = 1f
        }
    }

    private fun fadeOutChip(chip: View?, immediate: Boolean = false) {
        val view = chip ?: return
        view.animate().cancel()
        if (view.visibility != View.VISIBLE) {
            view.visibility = View.GONE
            return
        }
        if (immediate) {
            view.visibility = View.GONE
            view.alpha = 1f
            return
        }
        view.animate().alpha(0f).setDuration(200).withEndAction {
            view.visibility = View.GONE
            view.alpha = 1f
        }.start()
    }

    private fun createUnsafeSslContext(): SSLContext {
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(createUnsafeTrustManager()), SecureRandom())
        return sslContext
    }

    private fun createUnsafeTrustManager(): X509TrustManager {
        return object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

    override fun onStart() {
        super.onStart()
        // After power/Home we fully release on onStop — rebuild the player when visible again.
        val url = resolvedUrl
        if (player == null && !url.isNullOrBlank() && view != null && !isShowingFatalError) {
            Log.d(TAG, "onStart: Re-initializing stream after hard stop")
            showStatus("Resuming stream…")
            initializePlayer(url)
            return
        }
        player?.playWhenReady = true
        Log.d(TAG, "onStart: playWhenReady=true (player already active)")
        if (isFirstFrameRendered && player?.playbackState == Player.STATE_READY && player?.videoFormat != null) {
            startStallDetection()
        }
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(stallCheckRunnable)
        handler.removeCallbacks(bufferStepDownRunnable)
        handler.removeCallbacks(handoffInitialTimeoutRunnable)
        player?.let {
            // No paused keep-alive: drop live streams cleanly; only keep VOD offset for resume.
            playbackPosition = if (it.isCurrentMediaItemLive) 0L else it.currentPosition
        }
        // Hard stop — free decoder, buffers, and network. Do not leave a paused stream running.
        releasePlayerSafely()
        currentSurface = null
        isFirstFrameRendered = false
        Log.d(TAG, "onStop: Stream stopped and player released (no pause)")
    }

    override fun onDestroyView() {
        super.onDestroyView()
        handler.removeCallbacksAndMessages(null)
        playerView?.keepScreenOn = false
        releasePlayerSafely()
        playerView = null
        loadingIndicator = null
        errorText = null
        errorTitle = null
        errorContainer = null
        errorIcon = null
        statusOverlay = null
        statusText = null
        currentSurface = null
        resolvedUrl = null
        currentMediaItem = null
        lastVideoPosition = 0
        resetStallCounters()
        isStallRestarting = false
        isShowingFatalError = false
        isShowingStatus = false
        consecutiveStallRestarts = 0
        retryCount = 0
        liveRecoverCount = 0
        decoderMode = DECODER_MODE_HARDWARE
        decoderRetryCount = 0
        excludeEmulatorDecoders = false
        httpDataSourceFactory = null
        trackSelector = null
        Log.d(TAG, "onDestroyView: Player released and views nullified")
    }

    override val pipKind: PipPolicy.Kind get() = PipPolicy.Kind.PLAYER

    fun isLowRam(): Boolean = isLowRamDevice

    override fun setCorner(corner: Boolean) {
        backCallback?.isEnabled = !corner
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
        root?.isFocusable = false
        if (corner) {
            root?.clearFocus()
        } else {
            playerView?.isFocusable = true
            playerView?.requestFocus()
        }
        playerView?.useController = !corner
        if (corner) playerView?.hideController()
        syncPipButton()
        applyAudibleToPlayer()
    }

    /** Touch devices get a Minimize icon. A television uses the Menu bar. */
    private fun syncPipButton() {
        val handheld = context?.let { DeviceProfile.isHandheld(it) } == true
        pipButton?.visibility = if (handheld && !inCorner) View.VISIBLE else View.GONE
    }

    override fun setAudible(audible: Boolean) {
        this.audible = audible
        applyAudibleToPlayer()
    }

    override fun capDecoder() {
        if (decoderCapped) return
        // A picture that is already on screen must keep its track. Forcing 720p
        // with no smaller variant reloads the player as audio-only or black.
        if (isFirstFrameRendered || player?.videoFormat != null) return
        decoderCapped = true
        val selector = trackSelector ?: return
        selector.parameters = selector.parameters.buildUpon()
            .setMaxVideoSize(1280, 720)
            .setExceedVideoConstraintsIfNecessary(true)
            .build()
    }

    override fun pipLabel(): String {
        val title = arguments?.getString("video_title")?.takeIf { it.isNotBlank() }
        if (title != null) return title
        val url = arguments?.getString("video_url").orEmpty()
        val leaf = url.substringAfterLast('/').substringBefore('?')
        return leaf.ifBlank { "Video" }.take(48)
    }

    private fun applyAudibleToPlayer() {
        val p = player ?: return
        val audio = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        p.setAudioAttributes(audio, audible)
        p.volume = if (audible) 1f else 0f
    }

    private fun resetStallCounters() {
        frozenStallChecks = 0
        didShowBufferingHint = false
        endBufferingEpisode()
    }

    private fun currentBufferProfile(): PlaybackBufferPolicy.Profile =
        PlaybackBufferPolicy.profile(bufferLevel, bufferLimits)

    /**
     * Live target can move back on each rebuffer up to the device ceiling without a reload.
     * The speed control adds 4s per underrun inside this range.
     */
    private fun liveConfiguration(): MediaItem.LiveConfiguration {
        val profile = currentBufferProfile()
        val maxOffset = bufferLimits.ceilingMaxMs.coerceAtLeast(profile.liveOffsetMs)
        val minOffset = (profile.liveOffsetMs / 2).coerceIn(2_000, profile.liveOffsetMs)
        return MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(profile.liveOffsetMs.toLong())
            .setMinOffsetMs(minOffset.toLong())
            .setMaxOffsetMs(maxOffset.toLong())
            .setMaxPlaybackSpeed(1.02f)
            .setMinPlaybackSpeed(0.98f)
            .build()
    }

    private fun noteBufferingEpisode(bufferedEndMs: Long) {
        if (bufferingEpisodeStartMs != 0L) return
        val now = SystemClock.elapsedRealtime()
        bufferingEpisodeStartMs = now
        lastBufferGrowthMs = now
        lastBufferedEndMs = bufferedEndMs
        playedBeforeBufferingMs = if (readySinceMs > 0L) now - readySinceMs else 0L
        steppedThisBuffering = false
        handler.removeCallbacks(bufferStepDownRunnable)
    }

    private fun endBufferingEpisode() {
        bufferingEpisodeStartMs = 0L
        steppedThisBuffering = false
    }

    private fun scheduleBufferStepDown() {
        handler.removeCallbacks(bufferStepDownRunnable)
        if (bufferLevel > PlaybackBufferPolicy.startLevel) {
            handler.postDelayed(bufferStepDownRunnable, PlaybackBufferPolicy.stableAfterMs)
        }
    }

    private fun stepBufferDownIfStable() {
        val p = player ?: return
        if (!isAdded || isShowingFatalError) return
        if (p.playbackState != Player.STATE_READY || !p.playWhenReady) return
        if (bufferLevel <= PlaybackBufferPolicy.startLevel) return
        bufferLevel = PlaybackBufferPolicy.afterStable(bufferLevel)
        val profile = currentBufferProfile()
        dynamicLoadControl?.apply(profile)
        Log.i(
            TAG,
            "Dynamic buffer step down to $bufferLevel rebuffer=${profile.rebufferMs}ms " +
                "max=${profile.maxBufferMs}ms"
        )
        scheduleBufferStepDown()
    }

    private fun stepBufferUp() {
        val newLevel = PlaybackBufferPolicy.afterUnderrun(bufferLevel, playedBeforeBufferingMs)
        if (newLevel == bufferLevel) {
            steppedThisBuffering = true
            return
        }
        bufferLevel = newLevel
        steppedThisBuffering = true
        val profile = currentBufferProfile()
        dynamicLoadControl?.apply(profile)
        showStatus("Building a larger buffer…")
        Log.i(
            TAG,
            "Dynamic buffer step up to $bufferLevel after ${playedBeforeBufferingMs}ms of playback " +
                "rebuffer=${profile.rebufferMs}ms max=${profile.maxBufferMs}ms " +
                "bytes=${profile.targetBytes / (1024 * 1024)}MB"
        )
    }

    private fun startStallDetection() {
        handler.removeCallbacks(stallCheckRunnable)
        lastVideoPosition = player?.currentPosition ?: 0
        resetStallCounters()
        handler.postDelayed(stallCheckRunnable, STALL_CHECK_INTERVAL_MS)
    }

    /** Resume stall polling if it was cancelled; does not reset counters (for BUFFERING). */
    private fun ensureStallDetectionRunning() {
        handler.removeCallbacks(stallCheckRunnable)
        handler.postDelayed(stallCheckRunnable, STALL_CHECK_INTERVAL_MS)
    }

    private fun checkForVideoStall() {
        val p = player
        if (p == null || !p.playWhenReady) {
            resetStallCounters()
            handler.postDelayed(stallCheckRunnable, STALL_CHECK_INTERVAL_MS)
            return
        }

        // Skip while we are already mid-recovery restart
        if (isStallRestarting || isShowingFatalError) {
            handler.postDelayed(stallCheckRunnable, STALL_CHECK_INTERVAL_MS)
            return
        }

        val currentPos = p.currentPosition
        val state = p.playbackState

        if (state == Player.STATE_BUFFERING) {
            // Do not carry frozen ticks into buffering — separate failure modes.
            frozenStallChecks = 0
            val now = SystemClock.elapsedRealtime()
            noteBufferingEpisode(p.bufferedPosition)
            val bufferedEnd = p.bufferedPosition
            if (bufferedEnd > lastBufferedEndMs + 250L) {
                lastBufferedEndMs = bufferedEnd
                lastBufferGrowthMs = now
            }
            val ahead = (bufferedEnd - currentPos).coerceAtLeast(0L)
            val profile = currentBufferProfile()
            val action = PlaybackBufferPolicy.onBufferingTick(
                PlaybackBufferPolicy.BufferingTick(
                    level = bufferLevel,
                    profile = profile,
                    bufferingForMs = now - bufferingEpisodeStartMs,
                    stuckForMs = now - lastBufferGrowthMs,
                    bufferedAheadMs = ahead,
                    steppedThisEpisode = steppedThisBuffering
                )
            )
            Log.d(
                TAG,
                "Buffer tick: $action level=$bufferLevel ahead=${ahead}ms " +
                    "stuck=${now - lastBufferGrowthMs}ms target=${profile.rebufferMs}ms"
            )
            when (action) {
                PlaybackBufferPolicy.BufferingAction.STEP_UP -> stepBufferUp()
                PlaybackBufferPolicy.BufferingAction.RESUME -> {
                    dynamicLoadControl?.relaxResumeTo(ahead)
                    Log.i(TAG, "Resuming with ${ahead}ms buffered — source stopped extending the buffer")
                }
                PlaybackBufferPolicy.BufferingAction.RECONNECT -> {
                    if (fromWebViewHandoff && !isFirstFrameRendered) {
                        Log.w(TAG, "WebView handoff stalled before first frame; falling back to web player")
                        fallbackToWebViewFromHandoff()
                        return
                    }
                    Log.w(TAG, "Video stalled (buffer not growing). Restarting player.")
                    showStatus("Stream stalled — reconnecting…")
                    restartPlayer(fullReinit = consecutiveStallRestarts >= 1)
                    return
                }
                PlaybackBufferPolicy.BufferingAction.WAIT -> {
                    if (!didShowBufferingHint &&
                        now - bufferingEpisodeStartMs >= BUFFERING_STATUS_HINT_AFTER_MS &&
                        !isShowingStatus
                    ) {
                        didShowBufferingHint = true
                        showStatus("Buffering…")
                    }
                }
            }
        } else if (state == Player.STATE_READY) {
            endBufferingEpisode()
            didShowBufferingHint = false
            val advanced = currentPos - lastVideoPosition
            // Live edge often reports a fixed position while frames still advance.
            // Only treat as frozen when playhead is stuck AND we look starved / not playing.
            val notAdvancing = advanced < 100 && currentPos > 0
            val bufferedAhead = (p.bufferedPosition - currentPos).coerceAtLeast(0L)
            val starving = bufferedAhead < 750L
            val trulyFrozen = notAdvancing && (!p.isPlaying || starving)
            if (trulyFrozen) {
                frozenStallChecks++
                Log.d(
                    TAG,
                    "Stall check: frozen position ($frozenStallChecks/$FROZEN_STALL_THRESHOLD) " +
                        "isPlaying=${p.isPlaying} bufferedAhead=${bufferedAhead}ms"
                )
                if (frozenStallChecks >= FROZEN_STALL_THRESHOLD) {
                    Log.w(TAG, "Video stalled (decoder frozen). Restarting player.")
                    showStatus("Video frozen — recovering…")
                    restartPlayer(fullReinit = true)
                    return
                }
            } else if (advanced >= 100 || p.isPlaying) {
                frozenStallChecks = 0
            }
        } else if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) {
            // Recovery path owns these states; don't thrash stall counters
            resetStallCounters()
        }

        lastVideoPosition = currentPos
        handler.postDelayed(stallCheckRunnable, STALL_CHECK_INTERVAL_MS)
    }
}
