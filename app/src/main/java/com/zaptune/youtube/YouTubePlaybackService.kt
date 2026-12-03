package com.zaptune.youtube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import com.zaptune.engine.DownloadProgressBus
import com.zaptune.engine.FastYouTubeDownloader
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Snapshot of live YouTube playback state shared between the full player
 * screen and the in-app mini-player bar.
 */
data class YouTubePlaybackState(
    val currentItem: YtItem? = null,
    val streamInfo: VideoStreamInfo? = null,
    val queue: List<YtItem> = emptyList(),
    val queueIndex: Int = -1,
    val isLoading: Boolean = false,
    val loadingStatus: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isReadyForSeek: Boolean = false,
    val isAudioOnly: Boolean = false,
    val isVideoDisabled: Boolean = false,
    val captionsEnabled: Boolean = false,
    val hasCaptions: Boolean = false,
    val selectedCaptionIndex: Int = 0,
    val selectedHeight: Int? = null,
    val activeVideoHeight: Int? = null,
    val playbackSpeed: Float = 1.0f,
    val error: String? = null,
    val lastSponsorSkip: String? = null
)

/**
 * Lightweight Media3 MediaSessionService powering ad-free YouTube video,
 * PiP, and true screen-off background audio playback.
 *
 * Battery & RAM optimizations:
 * - Modest ExoPlayer buffer (15s min / 30s max) for low RAM on old 32-bit phones.
 * - WAKE_MODE_NETWORK keeps audio streaming cleanly with the screen locked and
 *   releases automatically when paused.
 * - Audio-only mode disables C.TRACK_TYPE_VIDEO on adaptive streams so ExoPlayer
 *   completely stops downloading and decoding video frames while the screen is
 *   off or user is in Background Audio mode.
 * - SponsorBlock auto-skip timer runs ONLY while playing and segments exist.
 */
@OptIn(UnstableApi::class)
class YouTubePlaybackService : MediaSessionService() {

    private enum class StreamMode { AUDIO_ONLY, ADAPTIVE_MERGE, HLS_VARIANT, HLS_MASTER, MUXED }

    private var player: ExoPlayer? = null
    private var uiPlayer: Player? = null
    private var mediaSession: MediaSession? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    // Cached pool so tapping a new video never blocks behind a slow fallback
    // or SponsorBlock fetch for a previous video.
    private val ioExecutor = Executors.newCachedThreadPool()
    // Single serialized worker for background next-track URL + Audio-Only byte pre-buffering
    // so we never issue parallel YouTube bursts on VPN or starve the active playback stream.
    private val prebufferExecutor = Executors.newSingleThreadExecutor()

    private val queue = mutableListOf<YtItem>()
    private val playedVideoIds = mutableSetOf<String>()
    private var queueIndex = -1
    private var fetchingAutoNext = false
    private var currentStreamInfo: VideoStreamInfo? = null
    private var currentStreamMode: StreamMode? = null
    private val attemptedModes = mutableSetOf<StreamMode>()
    private val failedModes = mutableSetOf<StreamMode>()
    private var sponsorSegments: List<SponsorSegment> = emptyList()
    private val skippedSegmentKeys = mutableSetOf<String>()
    private var isLoading = false
    private var loadingStatus: String? = null
    private var isAudioOnly = false
    private var isVideoSurfaceVisible = false
    private var captionsEnabled = false
    private var selectedCaptionIndex = 0
    private var preferredCaptionLang: String? = null
    @Volatile
    private var loadedSubtitleCues: List<SubtitleCue> = emptyList()
    private var loadedSubtitleKey: String? = null
    private var subtitleLoadGen = 0
    private var selectedAudioTrackId: String? = null
    private var selectedHeight: Int? = null
    private var activeVideoHeight: Int? = null
    private var preparedVideoHeight: Int? = null
    private var playbackSpeed = 1.0f
    private var lastError: String? = null
    private var lastSponsorSkip: String? = null
    private var currentArtwork: Bitmap? = null
    private var currentArtworkUrl: String? = null
    private var isForegroundActive = false
    private var loadGeneration = 0
    private var stallRetries = 0

    /** itags that answered 403/416 for the current video; skipped on the next fresh resolve. */
    private val failedItags = mutableSetOf<Int>()
    private var failedItagsVideoId: String? = null

    private fun withoutFailedFormats(info: VideoStreamInfo): VideoStreamInfo {
        if (failedItags.isEmpty() || failedItagsVideoId != info.videoId) return info
        fun List<StreamFormat>.drop(): List<StreamFormat> =
            filter { it.itag !in failedItags }.ifEmpty { this }
        return info.copy(
            hlsVariants = info.hlsVariants.drop(),
            videoStreams = info.videoStreams.drop(),
            audioStreams = info.audioStreams.drop(),
            muxedStreams = info.muxedStreams.drop()
        )
    }

    /**
     * Expired / IP-bound GoogleVideo URLs (common when a VPN exit changes) answer
     * with 4xx. ExoPlayer's default policy retries those ~3x with backoff, which
     * is why failures took so long. Fail 4xx immediately so our fallback modes and
     * fresh re-resolve kick in within a second.
     */
    private val failFastPolicy: LoadErrorHandlingPolicy = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val ex = loadErrorInfo.exception
            if (ex is HttpDataSource.InvalidResponseCodeException && ex.responseCode in 400..499) {
                return C.TIME_UNSET
            }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }
    private var currentTrackStartedPlaying = false
    private var streamReachedReady = false
    private var pendingSeekPositionMs: Long? = null
    private var autoRecoveryAttempts = 0
    private var playingSinceMs = 0L
    private var lastPlaybackDiagnostic: String? = null

    // Background pre-resolved streams (up to 2 upcoming queue tracks, 15m TTL)
    // plus Audio-Only ~20s byte pre-buffering (~384 KB) & cover art pre-warming
    // so Next (⏭) and Autoplay start nearly instantaneously like Spotify.
    private val preloadLock = Any()
    private val preloadedStreams = LinkedHashMap<String, Pair<VideoStreamInfo, Long>>()
    private val preloadingVideoIds = mutableSetOf<String>()
    private val prebufferedAudioIds = mutableSetOf<String>()
    @Volatile
    private var prebufferGen: Int = 0

    private val sponsorTicker = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!p.isPlaying) return
            if (autoRecoveryAttempts > 0 &&
                playingSinceMs > 0L &&
                (System.currentTimeMillis() - playingSinceMs) >= 30_000L
            ) {
                autoRecoveryAttempts = 0
            }
            if (YouTubeStore.isSponsorBlockEnabled(this@YouTubePlaybackService) &&
                sponsorSegments.isNotEmpty()
            ) {
                val pos = p.currentPosition
                val hit = sponsorSegments.firstOrNull { seg ->
                    pos in seg.startMs until (seg.endMs - 400L)
                }
                if (hit != null) {
                    val key = "${currentStreamInfo?.videoId}:${hit.startMs}"
                    if (skippedSegmentKeys.add(key)) {
                        p.seekTo(hit.endMs)
                        lastSponsorSkip = "Skipped ${hit.category}"
                        broadcastState()
                    }
                }
            }
            maybePreloadNextTrack(p)
            mainHandler.postDelayed(this, 750L)
        }
    }

    /**
     * Silently pre-resolves upcoming queue tracks once the current track has
     * played past 8s (or has <= 20s remaining) and is not buffering:
     * - Video mode: pre-resolves next 1 track URL so switching skips InnerTube wait.
     * - Audio-Only mode (when enabled in Settings & no downloads active):
     *   pre-resolves + pre-caches the first ~20s (~384 KB) of audio bytes into
     *   ExoPlayer's bounded 40 MB SimpleCache AND pre-warms the cover thumbnail
     *   (~20 KB) for the next 2 queued songs for instant Spotify-style switching.
     */
    private fun maybePreloadNextTrack(p: ExoPlayer) {
        if (p.playbackState != Player.STATE_READY) return
        val pos = p.currentPosition
        val dur = p.duration
        val shouldPreload = pos >= 8_000L || (dur > 0L && dur != C.TIME_UNSET && (dur - pos) <= 20_000L)
        if (!shouldPreload) return

        val audioPrebufferActive = isEffectivelyAudioOnly() &&
            YouTubeStore.isAudioPrebufferEnabled(applicationContext) &&
            DownloadProgressBus.activeCount() == 0
        val lookAheadCount = if (audioPrebufferActive) 2 else 1
        val now = System.currentTimeMillis()
        val genSnapshot = prebufferGen

        for (offset in 1..lookAheadCount) {
            val nextItem = queue.getOrNull(queueIndex + offset) ?: break
            if (nextItem.isPlaylist || nextItem.id.isBlank()) continue

            var needsResolve = false
            var needsAudioBytes = false
            val shouldStart = synchronized(preloadLock) {
                val cached = preloadedStreams[nextItem.id]
                val isFresh = cached != null && (now - cached.second) < PRELOAD_TTL_MS
                val alreadyInFlight = nextItem.id in preloadingVideoIds
                val alreadyBuffered = nextItem.id in prebufferedAudioIds
                needsResolve = !isFresh && !alreadyInFlight
                needsAudioBytes = audioPrebufferActive && !alreadyBuffered && !alreadyInFlight
                if (needsResolve || needsAudioBytes) {
                    preloadingVideoIds.add(nextItem.id)
                    true
                } else {
                    false
                }
            }
            if (!shouldStart) continue

            val audioTrackPref = selectedAudioTrackId
            prebufferExecutor.execute {
                try {
                    if (genSnapshot != prebufferGen) return@execute
                    var info: VideoStreamInfo? = synchronized(preloadLock) {
                        val existing = preloadedStreams[nextItem.id]
                        if (existing != null && (System.currentTimeMillis() - existing.second) < PRELOAD_TTL_MS) {
                            existing.first
                        } else {
                            null
                        }
                    }
                    if (info == null) {
                        val resolved = YouTubeInnerTube.resolveStreams(applicationContext, nextItem.id).info
                        if (resolved != null && genSnapshot == prebufferGen) {
                            info = resolved
                            synchronized(preloadLock) {
                                preloadedStreams[nextItem.id] = resolved to System.currentTimeMillis()
                                while (preloadedStreams.size > 3) {
                                    val oldestKey = preloadedStreams.keys.firstOrNull() ?: break
                                    preloadedStreams.remove(oldestKey)
                                    prebufferedAudioIds.remove(oldestKey)
                                }
                            }
                        }
                    }
                    val targetInfo = info ?: return@execute
                    if (!needsAudioBytes || genSnapshot != prebufferGen) return@execute
                    if (!isEffectivelyAudioOnly() || DownloadProgressBus.activeCount() > 0) return@execute

                    // 1) Pre-warm cover art (~15-25 KB) into ThumbnailLoader RAM+disk cache
                    val thumbUrl = targetInfo.thumbnailUrl.ifBlank { nextItem.thumbnailUrl }
                    if (thumbUrl.startsWith("http")) {
                        ThumbnailLoader.loadSync(thumbUrl, targetWidthPx = 360)
                    }

                    // 2) Pre-cache first ~20s (~384 KB) of adaptive audio bytes into SimpleCache
                    val audioStream = targetInfo.bestAudio(audioTrackPref)
                    if (audioStream != null && audioStream.url.startsWith("http")) {
                        val ok = prebufferAudioBytes(audioStream.url, targetInfo.userAgent, genSnapshot)
                        if (ok && genSnapshot == prebufferGen) {
                            synchronized(preloadLock) {
                                prebufferedAudioIds.add(nextItem.id)
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    synchronized(preloadLock) {
                        preloadingVideoIds.remove(nextItem.id)
                    }
                }
            }
        }
    }

    /**
     * Writes the first [AUDIO_PREBUFFER_BYTES] (~384 KB ≈ 20s of 128 kbps M4A)
     * of [audioUrl] into ExoPlayer's bounded 40 MB [SimpleCache] using the exact
     * same CacheDataSource + YouTubeChunkedDataSource key so playback gets a
     * 100% cache hit on startup.
     */
    private fun prebufferAudioBytes(audioUrl: String, userAgent: String, genSnapshot: Int): Boolean {
        val cache = getOrCreateMediaCache(applicationContext) ?: return false
        return try {
            val httpFactory = YouTubeOkHttpDataSource.Factory(
                callFactory = YouTubeSessionConfig.mediaStreamingOkHttpClient,
                userAgent = userAgent,
                defaultRequestProperties = mapOf("Accept-Language" to "en-US,en;q=0.9")
            )
            val chunkedFactory = YouTubeChunkedDataSource.Factory(httpFactory)
            val cacheDataSource = CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(chunkedFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSourceForDownloading()
            val spec = DataSpec.Builder()
                .setUri(Uri.parse(audioUrl))
                .setPosition(0L)
                .setLength(AUDIO_PREBUFFER_BYTES)
                .build()
            val writer = CacheWriter(cacheDataSource, spec, ByteArray(16 * 1024)) { _, _, _ ->
                if (genSnapshot != prebufferGen || !isEffectivelyAudioOnly() || DownloadProgressBus.activeCount() > 0) {
                    throw InterruptedException("Prebuffer cancelled")
                }
            }
            writer.cache()
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun consumePreloadedStreamInfo(videoId: String): VideoStreamInfo? {
        synchronized(preloadLock) {
            val entry = preloadedStreams.remove(videoId) ?: return null
            prebufferedAudioIds.remove(videoId)
            val fresh = (System.currentTimeMillis() - entry.second) < PRELOAD_TTL_MS
            return if (fresh) entry.first else null
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        ThumbnailLoader.init(this)
        createNotificationChannel()
        selectedHeight = YouTubeStore.getDefaultHeight(this).takeIf { it > 0 }
        playbackSpeed = YouTubeStore.getPlaybackSpeed(this)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                25_000, // minBufferMs (25s smooth cushion on VPN)
                60_000, // maxBufferMs (buffer up to 60s ahead via fast 2MB chunks)
                500,    // bufferForPlaybackMs (fast 0.5s first frame)
                1_500   // bufferForPlaybackAfterRebufferMs
            )
            .build()

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .build().apply {
                setAudioAttributes(audioAttrs, true)
                setHandleAudioBecomingNoisy(true)
                setWakeMode(C.WAKE_MODE_NETWORK)
                setPlaybackSpeed(playbackSpeed)
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) {
                            com.zaptune.PlayerService.stopAndClear(applicationContext)
                            currentTrackStartedPlaying = true
                            if (playingSinceMs == 0L) {
                                playingSinceMs = System.currentTimeMillis()
                            }
                            startSponsorTicker()
                        } else {
                            playingSinceMs = 0L
                            stopSponsorTicker()
                            saveCurrentProgress()
                        }
                        broadcastState()
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        if (currentStreamMode == StreamMode.HLS_MASTER) {
                            applyTrackSelection()
                        }
                        refreshActiveVideoHeight(tracks)
                        broadcastState()
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        val shortSide = if (videoSize.width > 0 && videoSize.height > 0) {
                            minOf(videoSize.width, videoSize.height)
                        } else {
                            videoSize.height
                        }
                        if (shortSide > 0) {
                            val normalized = normalizeQualityHeight(shortSide)
                            if (activeVideoHeight != normalized) {
                                activeVideoHeight = normalized
                                broadcastState()
                            }
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            streamReachedReady = true
                            lastError = null
                            val deferredSeek = pendingSeekPositionMs
                            if (deferredSeek != null) {
                                pendingSeekPositionMs = null
                                val dur = player?.duration?.takeIf { it > 0L && it != C.TIME_UNSET }
                                val target = if (dur != null) {
                                    deferredSeek.coerceIn(0L, (dur - 500L).coerceAtLeast(0L))
                                } else {
                                    deferredSeek.coerceAtLeast(0L)
                                }
                                player?.seekTo(target)
                            }
                        } else if (playbackState == Player.STATE_ENDED) {
                            saveCurrentProgress(resetToZero = true)
                            if (com.zaptune.SleepTimerManager.consumeEndOfTrackIfArmed(applicationContext)) {
                                player?.pause()
                                broadcastState()
                            } else {
                                playNext()
                            }
                        }
                        broadcastState()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.e(TAG, "ExoPlayer error ($currentStreamMode): ${error.message}", error)
                        playingSinceMs = 0L
                        // Official ExoPlayer live-stream catch-up: if network stall pushed us
                        // behind the live window, jump right back to the live edge without
                        // tearing down or re-resolving InnerTube.
                        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                            val p = player
                            if (p != null) {
                                Log.w(TAG, "Behind live window — seeking to live edge")
                                p.seekToDefaultPosition()
                                p.prepare()
                                broadcastState()
                                return
                            }
                        }
                        // Automatically cascade through alternative stream modes
                        // (HLS -> Adaptive Merge -> Muxed) before surfacing an error.
                        // Preserve any deferred seek or active playback position safely.
                        val info = currentStreamInfo
                        val isLive = info?.isLive == true ||
                            (info != null && info.durationSec <= 0L) ||
                            player?.isCurrentMediaItemLive == true
                        val pos = if (isLive) {
                            0L
                        } else {
                            pendingSeekPositionMs
                                ?: if (currentTrackStartedPlaying || streamReachedReady) {
                                    player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                                } else {
                                    0L
                                }
                        }
                        val recoverable = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                            error.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK ||
                            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                            error.errorCode == PlaybackException.ERROR_CODE_UNSPECIFIED
                        if (info != null && recoverable) {
                            // Corrupt/poisoned cache entries or dead URLs: wipe and retry.
                            if (error.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                                evictStreamFromCache(info)
                            }
                        }
                        val httpErr = error.cause as? HttpDataSource.InvalidResponseCodeException
                        val diagClient = info?.sourceClient?.ifBlank { null } ?: "yt"
                        val diagMode = currentStreamMode?.name ?: "?"
                        val diagCode = httpErr?.let { "HTTP ${it.responseCode}" }
                            ?: "${error.errorCodeName}${error.cause?.javaClass?.simpleName?.let { "/$it" } ?: ""}"
                        lastPlaybackDiagnostic = "$diagClient/$diagMode: $diagCode"
                        if (info != null && error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                            evictStreamFromCache(info)
                            // Remember the format that was rejected (query ?itag= OR HLS /itag/95/)
                            // so the fresh re-resolve doesn't pick the same dead itag again.
                            if (httpErr != null && (httpErr.responseCode == 403 || httpErr.responseCode == 416)) {
                                val uri = httpErr.dataSpec.uri
                                val badItag = uri.getQueryParameter("itag")?.toIntOrNull()
                                    ?: PATH_ITAG_REGEX.find(uri.toString())?.groupValues?.getOrNull(1)?.toIntOrNull()
                                badItag?.let {
                                    failedItagsVideoId = info.videoId
                                    failedItags.add(it)
                                }
                            }
                        }
                        if (info != null) {
                            currentStreamMode?.let { failedModes.add(it) }
                        }
                        if (info != null && tryNextStreamMode(info, pos, playImmediately = true)) {
                            broadcastState()
                            return
                        }
                        // Escalating recovery when all modes fail on HTTP 403 or VPN drop:
                        // Attempt 1 -> evict sockets & force-refresh V8 base.js + ytcfg.
                        // Attempt 2 -> bypass V8 completely and escalate directly to yt-dlp + QuickJS.
                        if (recoverable &&
                            autoRecoveryAttempts < 2 &&
                            queueIndex in queue.indices
                        ) {
                            autoRecoveryAttempts++
                            val level = autoRecoveryAttempts
                            Log.w(TAG, "Auto-recovering (level=$level) from ${error.errorCodeName} at ${pos}ms")
                            loadAtIndex(
                                queueIndex,
                                startFromBeginning = (pos == 0L),
                                overrideStartPositionMs = pos.takeIf { it > 0L },
                                resetRecoveryCounter = false,
                                recoveryLevel = level
                            )
                            return
                        }
                        val diagSuffix = lastPlaybackDiagnostic?.let { " [$it]" } ?: ""
                        lastError = "Playback failed$diagSuffix. Tap Retry or Download."
                        broadcastState()
                    }
                })
            }
        player = exo

        val openIntent = Intent(this, YouTubePlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val sessionActivity = PendingIntent.getActivity(this, 100, openIntent, flags)
        // Wrap ExoPlayer so lock-screen, notification, and Bluetooth headset
        // Next / Previous buttons navigate our service-managed play queue.
        val sessionPlayer = object : ForwardingPlayer(exo) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> true
                    else -> super.isCommandAvailable(command)
                }
            }

            override fun hasNextMediaItem(): Boolean = queueIndex + 1 in queue.indices
            override fun hasPreviousMediaItem(): Boolean = queueIndex > 0

            override fun seekToNext() {
                playNext()
            }

            override fun seekToNextMediaItem() {
                playNext()
            }

            override fun seekToPrevious() {
                playPrevious()
            }

            override fun seekToPreviousMediaItem() {
                playPrevious()
            }

            override fun seekTo(positionMs: Long) {
                safeSeekTo(positionMs)
            }

            override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                safeSeekTo(positionMs)
            }

            override fun seekForward() {
                seekBy(10_000L)
            }

            override fun seekBack() {
                seekBy(-10_000L)
            }
        }
        uiPlayer = sessionPlayer
        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionActivity)
            .build()

        pendingAction?.let { action ->
            pendingAction = null
            action(this)
        }
        broadcastState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY_PAUSE -> {
                togglePlayPause()
                return START_STICKY
            }
            ACTION_NEXT -> {
                playNext()
                return START_STICKY
            }
            ACTION_PREV -> {
                playPrevious()
                return START_STICKY
            }
            ACTION_STOP -> {
                stopPlayback()
                return START_NOT_STICKY
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = player
        if (p == null || !p.playWhenReady || p.playbackState == Player.STATE_IDLE) {
            stopSelf()
        }
    }

    fun clearPreloadedStreamInfo() {
        prebufferGen++
        synchronized(preloadLock) {
            preloadedStreams.clear()
            preloadingVideoIds.clear()
            prebufferedAudioIds.clear()
        }
    }

    override fun onDestroy() {
        stopSponsorTicker()
        saveCurrentProgress()
        stopForegroundCompat(removeNotification = true)
        mediaSession?.release()
        mediaSession = null
        uiPlayer = null
        player?.release()
        player = null
        clearPreloadedStreamInfo()
        ioExecutor.shutdownNow()
        prebufferExecutor.shutdownNow()
        if (instance === this) {
            instance = null
        }
        currentState = YouTubePlaybackState()
        notifyListeners()
        super.onDestroy()
    }

    // ---- Public Player Controls ----

    /** Returns the seek-safe Player wrapper for binding to `PlayerView`. */
    fun getPlayer(): Player? = uiPlayer ?: player

    fun isReadyForSeek(): Boolean {
        val p = player ?: return false
        if (isLoading || currentStreamInfo == null) return false
        return streamReachedReady || p.playbackState == Player.STATE_READY
    }

    /**
     * Guards ExoPlayer from premature seeks while a stream is still resolving
     * or completing initial prepare/buffering:
     * - If the stream is already ready, seeks immediately (clamped safely inside duration).
     * - If the stream is preparing/buffering with a known duration, defers the
     *   seek in [pendingSeekPositionMs] and executes it the instant `STATE_READY` fires.
     * - If still resolving (`isLoading`) or duration isn't known yet, ignores safely.
     */
    private fun safeSeekTo(positionMs: Long) {
        val p = player ?: return
        if (isLoading || currentStreamInfo == null) return
        val rawDur = p.duration
        val validDur = rawDur.takeIf { it > 0L && it != C.TIME_UNSET }
        val clamped = if (validDur != null) {
            positionMs.coerceIn(0L, (validDur - 500L).coerceAtLeast(0L))
        } else {
            positionMs.coerceAtLeast(0L)
        }
        if (isReadyForSeek()) {
            pendingSeekPositionMs = null
            p.seekTo(clamped)
        } else if (validDur != null) {
            // Stream is still doing initial prepare/buffering; wait until STATE_READY
            // so we don't abort header/manifest loads and trigger BAD_HTTP_STATUS.
            pendingSeekPositionMs = clamped
        }
    }

    fun playItem(item: YtItem, audioOnly: Boolean = false) {
        if (item.isPlaylist) return
        saveCurrentProgress()
        val existingIdx = queue.indexOfFirst { it.id == item.id }
        if (existingIdx >= 0) {
            queueIndex = existingIdx
        } else if (queueIndex < 0 && queue.isNotEmpty()) {
            queue.add(0, item)
            queueIndex = 0
        } else {
            // Fresh video tapped: keep history before it, replace stale auto-next tail
            // so Next (⏭) immediately queues related songs for this new track!
            if (queueIndex in queue.indices && queueIndex < queue.lastIndex) {
                queue.subList(queueIndex + 1, queue.size).clear()
            }
            queue.add(item)
            queueIndex = queue.lastIndex
        }
        isAudioOnly = audioOnly
        loadAtIndex(queueIndex)
    }

    fun playQueue(items: List<YtItem>, startIndex: Int = 0, audioOnly: Boolean = false) {
        val videos = items.filter { !it.isPlaylist }
        if (videos.isEmpty()) return
        saveCurrentProgress()
        queue.clear()
        queue.addAll(videos)
        queueIndex = startIndex.coerceIn(0, queue.lastIndex)
        isAudioOnly = audioOnly
        loadAtIndex(queueIndex)
    }

    fun addToQueue(item: YtItem) {
        if (item.isPlaylist) return
        if (queue.none { it.id == item.id }) {
            queue.add(item)
        }
        if (queueIndex < 0 && queue.isNotEmpty()) {
            queueIndex = 0
            loadAtIndex(0)
        } else {
            broadcastState()
        }
    }

    fun removeFromQueue(index: Int) {
        if (index !in queue.indices) return
        if (index == queueIndex) {
            queue.removeAt(index)
            if (queue.isEmpty()) {
                stopPlayback()
            } else {
                queueIndex = index.coerceAtMost(queue.lastIndex)
                loadAtIndex(queueIndex)
            }
        } else {
            queue.removeAt(index)
            if (index < queueIndex) queueIndex--
            broadcastState()
        }
    }

    fun playNext(): Boolean {
        if (queueIndex + 1 in queue.indices) {
            saveCurrentProgress()
            queueIndex++
            loadAtIndex(queueIndex, startFromBeginning = true)
            return true
        }
        // If user hit Next before background related-videos queue finished loading,
        // fetch related tracks on the fly and immediately advance to the next one!
        val cur = queue.getOrNull(queueIndex) ?: return false
        if (!fetchingAutoNext) {
            fetchingAutoNext = true
            val gen = loadGeneration
            ioExecutor.execute {
                val related = YouTubeInnerTube.fetchRelated(cur.id, applicationContext)
                mainHandler.post {
                    fetchingAutoNext = false
                    if (gen != loadGeneration) return@post
                    val added = appendRelatedToQueue(related)
                    if (added > 0 && queueIndex + 1 in queue.indices) {
                        saveCurrentProgress()
                        queueIndex++
                        loadAtIndex(queueIndex, startFromBeginning = true)
                    }
                }
            }
            return true
        }
        return false
    }

    fun playPrevious(): Boolean {
        val p = player
        if (p != null && p.currentPosition > 4_000L) {
            p.seekTo(0L)
            return true
        }
        if (queueIndex - 1 in queue.indices) {
            saveCurrentProgress()
            queueIndex--
            loadAtIndex(queueIndex, startFromBeginning = true)
            return true
        }
        return false
    }

    fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying || p.playWhenReady) {
            p.pause()
        } else {
            com.zaptune.PlayerService.stopAndClear(applicationContext)
            p.play()
        }
    }

    fun pauseIfPlaying() {
        val p = player ?: return
        if (p.isPlaying) p.pause()
    }

    fun seekTo(positionMs: Long) {
        safeSeekTo(positionMs)
    }

    fun positionMs(): Long =
        if (isLoading) 0L else (player?.currentPosition?.coerceAtLeast(0L) ?: 0L)

    fun durationMs(): Long =
        if (isLoading) 0L else (player?.duration?.takeIf { it > 0L } ?: 0L)
    fun audioSessionId(): Int = player?.audioSessionId ?: 0

    fun progressFraction(): Float {
        val dur = durationMs()
        if (dur <= 0L) return 0f
        return (positionMs().toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    }

    fun seekBy(deltaMs: Long) {
        val p = player ?: return
        if (!isReadyForSeek()) return
        val dur = p.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: return
        val target = (p.currentPosition + deltaMs).coerceIn(0L, (dur - 500L).coerceAtLeast(0L))
        p.seekTo(target)
    }

    private fun isEffectivelyAudioOnly(): Boolean = isAudioOnly || !isVideoSurfaceVisible

    fun setAudioOnlyMode(enabled: Boolean) {
        if (isAudioOnly == enabled) return
        val wasAudioOnly = isEffectivelyAudioOnly()
        isAudioOnly = enabled
        val nowAudioOnly = isEffectivelyAudioOnly()
        if (wasAudioOnly && !nowAudioOnly && currentStreamMode == StreamMode.AUDIO_ONLY) {
            upgradeFromAudioOnlyToVideo()
        } else {
            applyTrackSelection()
        }
        broadcastState()
    }

    /**
     * Tracks whether a live video surface (main player screen or active PiP
     * window) is currently visible to the user. Anytime video is NOT visible
     * (display off, minimized to mini-player, app backgrounded, or PiP closed),
     * ExoPlayer immediately disables C.TRACK_TYPE_VIDEO so zero video bytes
     * download and playback runs in battery-saving audio-only mode.
     */
    fun setVideoSurfaceVisible(visible: Boolean) {
        if (isVideoSurfaceVisible == visible) return
        val wasAudioOnly = isEffectivelyAudioOnly()
        isVideoSurfaceVisible = visible
        val nowAudioOnly = isEffectivelyAudioOnly()
        if (wasAudioOnly && !nowAudioOnly && currentStreamMode == StreamMode.AUDIO_ONLY) {
            upgradeFromAudioOnlyToVideo()
        } else {
            applyTrackSelection()
        }
        broadcastState()
    }

    /** Seamlessly upgrades a pure Audio-Only source back to Video+Audio at the current timestamp. */
    private fun upgradeFromAudioOnlyToVideo() {
        val info = currentStreamInfo ?: return
        val p = player ?: return
        val pos = p.currentPosition.coerceAtLeast(0L)
        val shouldPlay = p.playWhenReady
        attemptedModes.remove(StreamMode.ADAPTIVE_MERGE)
        attemptedModes.add(StreamMode.AUDIO_ONLY)
        tryNextStreamMode(info, resumePosMs = pos, playImmediately = shouldPlay)
    }

    fun setCaptionsEnabled(enabled: Boolean) {
        if (enabled) {
            selectCaption(selectedCaptionIndex.coerceAtLeast(0))
        } else {
            selectCaption(null)
        }
    }

    /** Returns playable subtitle/caption tracks for the current video (empty if unsupported). */
    fun availableCaptions(): List<CaptionTrack> {
        return currentStreamInfo?.captionTracks.orEmpty()
    }

    /** Select a caption track by index (fetches lazily off-UI thread), or null to disable. */
    fun selectCaption(index: Int?, onResult: ((loaded: Boolean) -> Unit)? = null) {
        val tracks = availableCaptions()
        if (index == null || tracks.isEmpty()) {
            captionsEnabled = false
            subtitleLoadGen++
            loadedSubtitleCues = emptyList()
            loadedSubtitleKey = null
            broadcastState()
            onResult?.invoke(true)
            return
        }
        val clamped = index.coerceIn(0, tracks.lastIndex)
        val track = tracks[clamped]
        selectedCaptionIndex = clamped
        preferredCaptionLang = track.langCode
        captionsEnabled = true
        broadcastState()
        fetchCaptionTrackAsync(track, onResult)
    }

    private fun fetchCaptionTrackAsync(
        track: CaptionTrack,
        onResult: ((loaded: Boolean) -> Unit)? = null
    ) {
        val info = currentStreamInfo ?: return
        val key = "${info.videoId}|${track.langCode}|${track.isAuto}"
        if (loadedSubtitleKey == key && loadedSubtitleCues.isNotEmpty()) {
            onResult?.invoke(true)
            return
        }
        val gen = ++subtitleLoadGen
        loadedSubtitleCues = emptyList()
        loadedSubtitleKey = null
        val ua = info.userAgent
        ioExecutor.execute {
            val cues = YouTubeSubtitleParser.fetchAndParse(track, ua)
            mainHandler.post {
                if (gen != subtitleLoadGen) return@post
                loadedSubtitleCues = cues
                loadedSubtitleKey = if (cues.isNotEmpty()) key else null
                broadcastState()
                onResult?.invoke(cues.isNotEmpty())
            }
        }
    }

    /** Active subtitle line at current playback position (O(log N), null when off or silent). */
    fun currentSubtitleText(): String? {
        if (!captionsEnabled) return null
        val cues = loadedSubtitleCues
        if (cues.isEmpty()) return null
        return YouTubeSubtitleParser.findActiveText(cues, positionMs())
    }

    fun hasLoadedSubtitles(): Boolean = captionsEnabled && loadedSubtitleCues.isNotEmpty()

    /** True if the active video has any subtitle/caption tracks available. */
    fun hasAnyCaptions(): Boolean = availableCaptions().isNotEmpty()

    /** Distinct audio tracks for multi-language / dubbed YouTube videos (Adaptive, HLS Variant & HLS Master). */
    fun availableAudioTracks(): List<AudioTrackOption> {
        val info = currentStreamInfo ?: return emptyList()
        if (currentStreamMode == StreamMode.HLS_MASTER) {
            val hlsOptions = buildHlsAudioOptions(player?.currentTracks, info.hlsAudioTracks)
            if (hlsOptions.isNotEmpty()) return hlsOptions
        }
        if (currentStreamMode == StreamMode.HLS_VARIANT) {
            val variantOptions = info.availableHlsVariantAudioTracks()
            if (variantOptions.isNotEmpty()) return variantOptions
        }
        val dash = info.availableAudioTracks()
        if (dash.isNotEmpty()) return dash
        return buildHlsAudioOptions(player?.currentTracks, info.hlsAudioTracks)
    }

    /** Currently active audio language label (for multi-audio picker). */
    fun currentAudioTrackLabel(): String {
        val info = currentStreamInfo ?: return "Original"
        if (currentStreamMode == StreamMode.HLS_MASTER) {
            val tracks = player?.currentTracks
            if (tracks != null) {
                for (group in tracks.groups) {
                    if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
                    for (i in 0 until group.length) {
                        if (group.isTrackSelected(i)) {
                            val fmt = group.getTrackFormat(i)
                            val matched = matchHlsAudioMeta(fmt, info.hlsAudioTracks)
                            return formatHlsAudioLabel(fmt, matched)
                        }
                    }
                }
            }
            val options = availableAudioTracks()
            if (!selectedAudioTrackId.isNullOrBlank()) {
                options.firstOrNull { it.id == selectedAudioTrackId }?.let { return it.label }
            }
            options.firstOrNull { it.isOriginal }?.let { return it.label }
            options.firstOrNull()?.let { return it.label }
            return "Original"
        }
        if (currentStreamMode == StreamMode.HLS_VARIANT) {
            val activeVariant = info.pickHlsVariant(selectedHeight, selectedAudioTrackId)
            return activeVariant?.audioDisplayName?.takeIf { it.isNotBlank() }
                ?: activeVariant?.audioTrackId?.substringBefore('.')?.uppercase()?.takeIf { it.isNotBlank() }
                ?: "Original"
        }
        val active = info.bestAudio(selectedAudioTrackId)
        return active?.audioDisplayName?.takeIf { it.isNotBlank() }
            ?: active?.audioTrackId?.substringBefore('.')?.uppercase()?.takeIf { it.isNotBlank() }
            ?: "Original"
    }

    /** Switch audio language track seamlessly at the current playback position. */
    fun selectAudioTrack(trackId: String?) {
        val info = currentStreamInfo ?: return
        val p = player ?: return
        if (selectedAudioTrackId == trackId) return
        selectedAudioTrackId = trackId
        if (currentStreamMode == StreamMode.HLS_MASTER) {
            // Instant zero-reload audio switch directly inside ExoPlayer HLS!
            applyTrackSelection()
            broadcastState()
            return
        }
        val pos = p.currentPosition.coerceAtLeast(0L)
        val wasPlaying = p.playWhenReady
        attemptedModes.clear()
        attemptedModes.addAll(failedModes)
        if (!tryNextStreamMode(info, resumePosMs = pos, playImmediately = wasPlaying)) {
            attemptedModes.clear()
            prepareStream(info, resumePosMs = pos, playImmediately = wasPlaying)
        }
        broadcastState()
    }

    /** Real playable video heights genuinely available in the active working stream mode. */
    fun availableVideoHeights(): List<Int> {
        val heights = mutableSetOf<Int>()
        val info = currentStreamInfo
        when (currentStreamMode) {
            StreamMode.AUDIO_ONLY, StreamMode.ADAPTIVE_MERGE -> {
                info?.videoStreams?.forEach {
                    if (it.height > 0) heights.add(normalizeQualityHeight(it.height))
                }
            }
            StreamMode.HLS_VARIANT -> {
                info?.hlsVariants?.forEach {
                    if (it.height > 0) heights.add(normalizeQualityHeight(it.height))
                }
            }
            StreamMode.MUXED -> {
                info?.muxedStreams?.forEach {
                    if (it.height > 0) heights.add(normalizeQualityHeight(it.height))
                }
            }
            StreamMode.HLS_MASTER -> {
                val p = player
                if (p != null) {
                    for (group in p.currentTracks.groups) {
                        if (group.type != C.TRACK_TYPE_VIDEO) continue
                        for (i in 0 until group.length) {
                            val fmt = group.getTrackFormat(i)
                            val side = if (fmt.width > 0 && fmt.height > 0) minOf(fmt.width, fmt.height) else fmt.height
                            if (side in 144..2160) heights.add(normalizeQualityHeight(side))
                        }
                    }
                }
            }
            null -> Unit
        }
        if (heights.isEmpty()) {
            info?.availableHeights()?.let { heights.addAll(it) }
        }
        return heights.sortedDescending()
    }

    /** Human-readable live readout of what ExoPlayer is actually decoding right now. */
    fun currentStreamStatsLabel(): String {
        val modeLabel = when (currentStreamMode) {
            StreamMode.AUDIO_ONLY -> "Audio-Only"
            StreamMode.ADAPTIVE_MERGE -> "Adaptive"
            StreamMode.HLS_VARIANT -> "HLS"
            StreamMode.HLS_MASTER -> "HLS Live"
            StreamMode.MUXED -> "Muxed"
            null -> ""
        }
        val fmt = player?.videoFormat
        val res = if (fmt != null && fmt.width > 0 && fmt.height > 0) {
            "${fmt.width}×${fmt.height}"
        } else {
            activeVideoHeight?.let { "${it}p" }.orEmpty()
        }
        val codecSrc = listOfNotNull(fmt?.codecs, fmt?.sampleMimeType).joinToString(" ").lowercase()
        val codec = when {
            codecSrc.contains("av01") -> "AV1"
            codecSrc.contains("vp9") || codecSrc.contains("vp09") -> "VP9"
            codecSrc.contains("hevc") || codecSrc.contains("hvc1") || codecSrc.contains("hev1") -> "HEVC"
            codecSrc.contains("avc") || codecSrc.contains("h264") -> "H.264"
            else -> ""
        }
        val audioTag = currentAudioTrackLabel()
            .takeIf { it.isNotBlank() && it != "Original" }
            ?.substringBefore('(')
            ?.trim()
            .orEmpty()
        val clientTag = currentStreamInfo?.sourceClient?.takeIf { it.isNotBlank() }.orEmpty()
        val muxDiag = if (currentStreamMode == StreamMode.MUXED) {
            listOfNotNull(
                lastPlaybackDiagnostic?.substringAfter(": ")?.takeIf { it.isNotBlank() },
                YouTubePoTokenProvider.lastError.takeIf { it.isNotBlank() }?.let { "pot:$it" }
            ).joinToString(" / ")
        } else {
            ""
        }
        return listOf(res, codec, modeLabel, clientTag, audioTag, muxDiag)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }

    fun setQuality(height: Int?) {
        selectedHeight = height
        YouTubeStore.setDefaultHeight(this, height ?: 0)
        val info = currentStreamInfo ?: return
        val p = player ?: return
        val pos = p.currentPosition.coerceAtLeast(0L)
        if (currentStreamMode == StreamMode.HLS_MASTER) {
            // Apply an explicit TrackSelectionOverride AND flush buffered low-res
            // segments immediately (jumping safely to live edge on livestreams).
            applyTrackSelection()
            if (p.isCurrentMediaItemLive) {
                p.seekToDefaultPosition()
            } else if (isReadyForSeek()) {
                p.seekTo(pos)
            }
            broadcastState()
            return
        }
        val wasPlaying = p.playWhenReady
        // Skip modes that already failed for this video (e.g. broken adaptive on VPN)
        // so switching quality jumps directly to the chosen working resolution.
        attemptedModes.clear()
        attemptedModes.addAll(failedModes)
        if (!tryNextStreamMode(info, resumePosMs = pos, playImmediately = wasPlaying)) {
            attemptedModes.clear()
            prepareStream(info, resumePosMs = pos, playImmediately = wasPlaying)
        }
        broadcastState()
    }

    fun retryCurrent() {
        if (queueIndex in queue.indices) {
            loadAtIndex(queueIndex)
        }
    }

    fun setSpeed(speed: Float) {
        playbackSpeed = speed.coerceIn(0.5f, 2.5f)
        YouTubeStore.setPlaybackSpeed(this, playbackSpeed)
        player?.setPlaybackSpeed(playbackSpeed)
        broadcastState()
    }

    /**
     * Temporarily override playback speed (e.g. Hold-to-2x gesture) without
     * mutating or persisting the user's saved playback speed. Pass null to restore.
     */
    fun setTemporarySpeed(tempSpeed: Float?) {
        val target = tempSpeed?.coerceIn(0.5f, 2.5f) ?: playbackSpeed
        player?.setPlaybackSpeed(target)
    }

    fun stopPlayback() {
        stopSponsorTicker()
        saveCurrentProgress()
        player?.stop()
        player?.clearMediaItems()
        queue.clear()
        playedVideoIds.clear()
        queueIndex = -1
        fetchingAutoNext = false
        currentStreamInfo = null
        clearPreloadedStreamInfo()
        activeVideoHeight = null
        preparedVideoHeight = null
        currentArtwork = null
        currentArtworkUrl = null
        sponsorSegments = emptyList()
        subtitleLoadGen++
        loadedSubtitleCues = emptyList()
        loadedSubtitleKey = null
        selectedAudioTrackId = null
        isLoading = false
        lastError = null
        stopForegroundCompat(removeNotification = true)
        broadcastState()
        stopSelf()
    }

    // ---- Stream Loading Internals ----

    private fun loadAtIndex(
        index: Int,
        startFromBeginning: Boolean = false,
        overrideStartPositionMs: Long? = null,
        resetRecoveryCounter: Boolean = true,
        recoveryLevel: Int = 0
    ) {
        val item = queue.getOrNull(index) ?: return
        playedVideoIds.add(item.id)
        com.zaptune.PlayerService.stopAndClear(applicationContext)
        val gen = ++loadGeneration
        currentTrackStartedPlaying = false
        streamReachedReady = false
        playingSinceMs = 0L
        pendingSeekPositionMs = null
        if (resetRecoveryCounter) {
            autoRecoveryAttempts = 0
            stallRetries = 0
            lastPlaybackDiagnostic = null
            failedItags.clear()
            failedItagsVideoId = null
            selectedAudioTrackId = null
            subtitleLoadGen++
            loadedSubtitleCues = emptyList()
            loadedSubtitleKey = null
        }
        // Watchdog: if resolving hangs (slow/blocked network tier), silently retry
        // once instead of leaving the user on an endless spinner. Give escalated
        // yt-dlp + QuickJS fallback (recoveryLevel >= 2) enough room to finish.
        val watchdogMs = if (recoveryLevel >= 2) 60_000L else 25_000L
        mainHandler.postDelayed({
            if (gen != loadGeneration || !isLoading) return@postDelayed
            if (stallRetries < 1 && recoveryLevel < 2 && index in queue.indices) {
                stallRetries++
                val nextLevel = (recoveryLevel + 1).coerceAtMost(2)
                Log.w(TAG, "Resolve stalled >${watchdogMs}ms for ${item.id}, auto-retrying (level=$nextLevel)")
                loadAtIndex(
                    index,
                    startFromBeginning,
                    overrideStartPositionMs,
                    resetRecoveryCounter = false,
                    recoveryLevel = nextLevel
                )
            } else {
                loadGeneration++
                isLoading = false
                loadingStatus = null
                val diagSuffix = lastPlaybackDiagnostic?.let { " [$it]" } ?: ""
                lastError = "Taking too long to load$diagSuffix. Tap Retry."
                broadcastState()
            }
        }, watchdogMs)
        // Set loading state BEFORE player?.stop() so ExoPlayer's synchronous
        // onIsPlayingChanged(false) callback keeps the foreground notification pinned.
        isLoading = true
        loadingStatus = "Connecting to YouTube…"
        lastError = null
        lastSponsorSkip = null
        currentStreamInfo = null
        currentStreamMode = null
        activeVideoHeight = null
        preparedVideoHeight = null
        attemptedModes.clear()
        failedModes.clear()
        sponsorSegments = emptyList()
        skippedSegmentKeys.clear()
        player?.stop()
        player?.clearMediaItems()
        player?.seekTo(0L)
        broadcastState()

        // Fast-path: if the next video was already pre-resolved in the background,
        // start preparing ExoPlayer immediately with zero network resolution wait!
        val cachedInfo = if (resetRecoveryCounter) consumePreloadedStreamInfo(item.id) else null
        if (cachedInfo != null) {
            applyResolvedStreamOnMain(
                gen = gen,
                index = index,
                item = item,
                info = cachedInfo,
                startFromBeginning = startFromBeginning,
                overrideStartPositionMs = overrideStartPositionMs
            )
            return
        }

        ioExecutor.execute {
            try {
                val result = YouTubeInnerTube.resolveStreams(
                    context = applicationContext,
                    videoId = item.id,
                    recoveryLevel = recoveryLevel
                ) { status ->
                    mainHandler.post {
                        if (gen == loadGeneration && isLoading) {
                            val diag = if (recoveryLevel >= 1) lastPlaybackDiagnostic else null
                            loadingStatus = if (diag != null) "$status\n[$diag]" else status
                            broadcastState()
                        }
                    }
                }
                var resolvedInfo = result.info
                if (resolvedInfo != null &&
                    DownloadProgressBus.isPlaceholderTitle(resolvedInfo.title) &&
                    DownloadProgressBus.isPlaceholderTitle(item.title)
                ) {
                    val oembedTitle = FastYouTubeDownloader.fetchYouTubeOEmbedTitle(item.id)
                    if (!oembedTitle.isNullOrBlank()) {
                        resolvedInfo = resolvedInfo.copy(title = oembedTitle)
                    }
                }
                mainHandler.post {
                    if (gen != loadGeneration) return@post
                    val info = resolvedInfo
                    if (info == null) {
                        isLoading = false
                        loadingStatus = null
                        lastError = result.error
                            ?: "Couldn't load stream for this video. Try Retry or Download."
                        broadcastState()
                        return@post
                    }
                    applyResolvedStreamOnMain(
                        gen = gen,
                        index = index,
                        item = item,
                        info = info,
                        startFromBeginning = startFromBeginning,
                        overrideStartPositionMs = overrideStartPositionMs
                    )
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Unexpected error loading video ${item.id}", t)
                mainHandler.post {
                    if (gen != loadGeneration) return@post
                    isLoading = false
                    loadingStatus = null
                    lastError = "Load error: ${t.message ?: t.javaClass.simpleName}"
                    broadcastState()
                }
            }
        }
    }

    private fun applyResolvedStreamOnMain(
        gen: Int,
        index: Int,
        item: YtItem,
        info: VideoStreamInfo,
        startFromBeginning: Boolean,
        overrideStartPositionMs: Long?
    ) {
        if (gen != loadGeneration) return
        val rawInfo = withoutFailedFormats(info)
        val bestTitle = rawInfo.title.takeIf { !DownloadProgressBus.isPlaceholderTitle(it) }
            ?: item.title.takeIf { !DownloadProgressBus.isPlaceholderTitle(it) }
            ?: rawInfo.title.ifBlank { item.title }
        val bestChannel = rawInfo.channel.ifBlank { item.channel }
        @Suppress("NAME_SHADOWING")
        val info = if (bestTitle != rawInfo.title || bestChannel != rawInfo.channel) {
            rawInfo.copy(title = bestTitle, channel = bestChannel)
        } else {
            rawInfo
        }
        currentStreamInfo = info
        val enriched = item.copy(
            title = bestTitle,
            channel = bestChannel,
            thumbnailUrl = info.thumbnailUrl.ifBlank { item.thumbnailUrl }
        )
        if (index in queue.indices) {
            queue[index] = enriched
        }
        val savedPos = if (startFromBeginning) {
            0L
        } else {
            YouTubeStore.getSavedPosition(applicationContext, item.id)
        }
        val isLiveStream = info.isLive || info.durationSec <= 0L
        val resumePos = when {
            isLiveStream -> 0L
            overrideStartPositionMs != null -> {
                val maxMs = (info.durationSec * 1000L - 2_000L).coerceAtLeast(0L)
                if (maxMs > 0L) overrideStartPositionMs.coerceIn(0L, maxMs) else overrideStartPositionMs.coerceAtLeast(0L)
            }
            !startFromBeginning && info.durationSec > 30 &&
                savedPos in 5_000L until (info.durationSec * 1000L - 10_000L) -> savedPos
            else -> 0L
        }
        YouTubeStore.recordHistory(applicationContext, enriched, resumePos)
        prepareStream(info, resumePosMs = resumePos, playImmediately = true)
        isLoading = false
        loadingStatus = null
        broadcastState()

        // Buffering watchdog: if the stream never reaches READY (dead/throttled
        // URL), try the next stream mode, then one fresh re-resolve.
        mainHandler.postDelayed({
            if (gen != loadGeneration || streamReachedReady || lastError != null || isLoading) return@postDelayed
            val cur = currentStreamInfo ?: return@postDelayed
            Log.w(TAG, "Stream not ready after 15s for ${item.id} ($currentStreamMode), recovering")
            evictStreamFromCache(cur)
            if (tryNextStreamMode(cur, resumePos, playImmediately = true)) return@postDelayed
            if (stallRetries < 1 && index in queue.indices) {
                stallRetries++
                loadAtIndex(index, startFromBeginning, resumePos.takeIf { it > 0L }, resetRecoveryCounter = false)
            } else {
                val diagClient = cur.sourceClient.ifBlank { "yt" }
                val diagMode = currentStreamMode?.name ?: "?"
                val diag = lastPlaybackDiagnostic ?: "$diagClient/$diagMode: BUFFER_TIMEOUT"
                lastError = "Stream stalled [$diag]. Tap Retry."
                broadcastState()
            }
        }, 15_000L)

        // Fetch SponsorBlock asynchronously AFTER playback starts so it
        // never delays video startup even if sponsor.ajay.app is slow.
        if (YouTubeStore.isSponsorBlockEnabled(applicationContext)) {
            ioExecutor.execute {
                val segs = SponsorBlockClient.fetchSegments(item.id)
                mainHandler.post {
                    if (gen == loadGeneration) {
                        sponsorSegments = segs
                    }
                }
            }
        }

        // Auto-populate Up Next queue with YouTube's related videos whenever
        // we reach the end of the queue, so Next (⏭) and Autoplay always work
        // from Music Player, Notification, PiP, and Bluetooth controls.
        if (queueIndex >= queue.lastIndex && !fetchingAutoNext) {
            fetchingAutoNext = true
            ioExecutor.execute {
                val related = YouTubeInnerTube.fetchRelated(item.id, applicationContext)
                mainHandler.post {
                    fetchingAutoNext = false
                    if (gen == loadGeneration && appendRelatedToQueue(related) > 0) {
                        broadcastState()
                    }
                }
            }
        }
    }

    private fun appendRelatedToQueue(related: List<YtItem>): Int {
        val existingIds = queue.map { it.id }.toMutableSet()
        var added = 0
        for (rel in related) {
            if (rel.isPlaylist) continue
            if (rel.id in existingIds || rel.id in playedVideoIds) continue
            queue.add(rel)
            existingIds.add(rel.id)
            added++
            if (added >= 15) break
        }
        return added
    }

    private fun evictStreamFromCache(info: VideoStreamInfo) {
        val cache = mediaCache ?: return
        val urls = buildList {
            info.hlsUrl?.let { add(it) }
            info.hlsVariants.forEach { add(it.url) }
            info.videoStreams.forEach { add(it.url) }
            info.audioStreams.forEach { add(it.url) }
            info.muxedStreams.forEach { add(it.url) }
        }
        ioExecutor.execute {
            for (u in urls) {
                try {
                    cache.removeResource(u)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun prepareStream(info: VideoStreamInfo, resumePosMs: Long, playImmediately: Boolean) {
        // Pick the preferred caption language index if available on this video.
        val caps = info.captionTracks
        val pref = preferredCaptionLang
        selectedCaptionIndex = if (!pref.isNullOrBlank() && caps.isNotEmpty()) {
            caps.indexOfFirst { it.langCode.equals(pref, ignoreCase = true) }
                .takeIf { it >= 0 }
                ?: caps.indexOfFirst { it.langCode.startsWith(pref.substringBefore('-'), ignoreCase = true) }
                    .takeIf { it >= 0 }
                ?: 0
        } else {
            0
        }
        if (caps.isEmpty()) {
            captionsEnabled = false
            loadedSubtitleCues = emptyList()
            loadedSubtitleKey = null
        } else if (captionsEnabled) {
            fetchCaptionTrackAsync(caps[selectedCaptionIndex])
        }
        attemptedModes.clear()
        if (!tryNextStreamMode(info, resumePosMs, playImmediately)) {
            lastError = "No playable format available for this video"
            broadcastState()
        }
    }

    /**
     * Try the next unattempted stream mode in priority order:
     * 1) HLS (chunked, unthrottled, instant startup, supports quality cap & audio-only!)
     * 2) Adaptive Merge (separate H.264 video + AAC audio for battery-saver audio-only)
     * 3) Muxed MP4 (universal single-file fallback)
     */
    private fun tryNextStreamMode(
        info: VideoStreamInfo,
        resumePosMs: Long,
        playImmediately: Boolean
    ): Boolean {
        val p = player ?: return false
        val streamHeaders = LinkedHashMap<String, String>().apply {
            put("Accept-Language", "en-US,en;q=0.9")
            val sc = info.sourceClient
            if (sc.startsWith("WEB_") || sc == "MWEB") {
                val originHost = if (sc == "MWEB") "https://m.youtube.com" else "https://www.youtube.com"
                put("Origin", originHost)
                put("Referer", "$originHost/")
            }
        }
        val httpFactory = YouTubeOkHttpDataSource.Factory(
            callFactory = YouTubeSessionConfig.mediaStreamingOkHttpClient,
            userAgent = info.userAgent,
            defaultRequestProperties = streamHeaders
        )

        // Wrap GoogleVideo requests in 2 MB bounded `&range=start-end` chunks to
        // completely bypass YouTube's single-connection throttle on VPN/tv_samsung.
        val chunkedFactory = YouTubeChunkedDataSource.Factory(httpFactory)

        // Wrap upstream HTTP with a bounded 40 MB LRU disk cache so replays,
        // loops, and backward seeks use zero extra network data.
        val dsFactory: DataSource.Factory = getOrCreateMediaCache(applicationContext)?.let { cache ->
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(chunkedFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } ?: chunkedFactory

        val meta = MediaMetadata.Builder()
            .setTitle(info.title)
            .setArtist(info.channel)
            .setArtworkUri(info.thumbnailUrl.takeIf { it.startsWith("http") }?.let { Uri.parse(it) })
            .build()

        val isLiveStream = info.isLive || info.durationSec <= 0L

        // 0) Pure Audio-Only Single Source (instant ~50ms startup from pre-buffered SimpleCache
        //    with ZERO video header probes when in Audio-Only / screen-off mode):
        //    Skipped for live streams — live streams must play via HLS (where audio-only disables C.TRACK_TYPE_VIDEO).
        val videoStream = if (isLiveStream) null else info.pickVideoStream(selectedHeight)
        val audioStream = if (isLiveStream) null else info.bestAudio(selectedAudioTrackId)
        if (!isLiveStream && isEffectivelyAudioOnly() && StreamMode.AUDIO_ONLY !in attemptedModes && audioStream != null) {
            attemptedModes.add(StreamMode.AUDIO_ONLY)
            currentStreamMode = StreamMode.AUDIO_ONLY
            preparedVideoHeight = null
            activeVideoHeight = null
            val aItem = MediaItem.Builder()
                .setUri(audioStream.url)
                .setMediaMetadata(meta)
                .build()
            val aSrc = ProgressiveMediaSource.Factory(dsFactory).setLoadErrorHandlingPolicy(failFastPolicy).createMediaSource(aItem)
            applyTrackSelection()
            p.setMediaSource(aSrc, resumePosMs)
            p.setPlaybackSpeed(playbackSpeed)
            p.playWhenReady = playImmediately
            p.prepare()
            return true
        }

        // 1) Direct Adaptive Merge FIRST (exact chosen 144p-2160p video + original-language M4A audio):
        // Deterministic quality switching (~0.3s), zero ABR downgrade, true 1440p/4K VP9,
        // and zero video bytes downloaded in Audio-Only mode.
        if (!isLiveStream && StreamMode.ADAPTIVE_MERGE !in attemptedModes && videoStream != null && audioStream != null) {
            attemptedModes.add(StreamMode.ADAPTIVE_MERGE)
            currentStreamMode = StreamMode.ADAPTIVE_MERGE
            preparedVideoHeight = videoStream.height.takeIf { it > 0 }?.let { normalizeQualityHeight(it) }
            activeVideoHeight = preparedVideoHeight
            val vItem = MediaItem.Builder()
                .setUri(videoStream.url)
                .setMediaMetadata(meta)
                .build()
            val aItem = MediaItem.Builder()
                .setUri(audioStream.url)
                .setMediaMetadata(meta)
                .build()
            val vSrc = ProgressiveMediaSource.Factory(dsFactory).setLoadErrorHandlingPolicy(failFastPolicy).createMediaSource(vItem)
            val aSrc = ProgressiveMediaSource.Factory(dsFactory).setLoadErrorHandlingPolicy(failFastPolicy).createMediaSource(aItem)
            val merged = MergingMediaSource(vSrc, aSrc)
            applyTrackSelection()
            p.setMediaSource(merged, resumePosMs)
            p.setPlaybackSpeed(playbackSpeed)
            p.playWhenReady = playImmediately
            p.prepare()
            return true
        }

        // 2) Exact Per-Resolution HLS Variant SECOND (e.g. web_safari 144p-1080p muxed HLS on VPN):
        // Hands ExoPlayer ONLY the chosen resolution's .m3u8 playlist (in the original/chosen audio
        // language) so it starts in HD (720p Auto) and switches immediately on tap without ABR!
        // IMPORTANT: Never wrap HlsMediaSource in CacheDataSource/SimpleCache — SimpleCache keys
        // purely by URI and ignores HTTP no-cache headers, which freezes live .m3u8 playlists on
        // disk after the first poll and triggers PlaylistStuckException every ~15-20s!
        val hlsVariant = info.pickHlsVariant(selectedHeight, selectedAudioTrackId)
        if (StreamMode.HLS_VARIANT !in attemptedModes && hlsVariant != null) {
            attemptedModes.add(StreamMode.HLS_VARIANT)
            currentStreamMode = StreamMode.HLS_VARIANT
            preparedVideoHeight = hlsVariant.height.takeIf { it > 0 }?.let { normalizeQualityHeight(it) }
            activeVideoHeight = preparedVideoHeight
            val item = MediaItem.Builder()
                .setUri(hlsVariant.url)
                .setMediaMetadata(meta)
                .build()
            val src = HlsMediaSource.Factory(chunkedFactory).setLoadErrorHandlingPolicy(failFastPolicy).createMediaSource(item)
            applyTrackSelection()
            if (isLiveStream) {
                p.setMediaSource(src)
                p.setPlaybackSpeed(1.0f)
            } else {
                p.setMediaSource(src, resumePosMs)
                p.setPlaybackSpeed(playbackSpeed)
            }
            p.playWhenReady = playImmediately
            p.prepare()
            return true
        }

        // 3) HLS Master Manifest THIRD (live streams or separate-audio HLS manifests)
        // Uses chunkedFactory directly (no SimpleCache) so live .m3u8 refreshes always hit the network.
        if (StreamMode.HLS_MASTER !in attemptedModes && !info.hlsUrl.isNullOrBlank()) {
            attemptedModes.add(StreamMode.HLS_MASTER)
            currentStreamMode = StreamMode.HLS_MASTER
            preparedVideoHeight = null
            activeVideoHeight = null
            val item = MediaItem.Builder()
                .setUri(info.hlsUrl)
                .setMediaMetadata(meta)
                .build()
            val src = HlsMediaSource.Factory(chunkedFactory).setLoadErrorHandlingPolicy(failFastPolicy).createMediaSource(item)
            applyTrackSelection()
            if (isLiveStream) {
                p.setMediaSource(src)
                p.setPlaybackSpeed(1.0f)
            } else {
                p.setMediaSource(src, resumePosMs)
                p.setPlaybackSpeed(playbackSpeed)
            }
            p.playWhenReady = playImmediately
            p.prepare()
            return true
        }

        // 4) Muxed single-file MP4 last-resort fallback (not for live HLS streams)
        val muxed = if (isLiveStream) null else info.pickMuxedStream(selectedHeight)
        if (!isLiveStream && StreamMode.MUXED !in attemptedModes && muxed != null) {
            attemptedModes.add(StreamMode.MUXED)
            currentStreamMode = StreamMode.MUXED
            preparedVideoHeight = muxed.height.takeIf { it > 0 }?.let { normalizeQualityHeight(it) }
            activeVideoHeight = preparedVideoHeight
            val item = MediaItem.Builder()
                .setUri(muxed.url)
                .setMediaMetadata(meta)
                .build()
            val src = ProgressiveMediaSource.Factory(dsFactory).setLoadErrorHandlingPolicy(failFastPolicy).createMediaSource(item)
            applyTrackSelection()
            p.setMediaSource(src, resumePosMs)
            p.setPlaybackSpeed(playbackSpeed)
            p.playWhenReady = playImmediately
            p.prepare()
            return true
        }

        return false
    }

    private fun refreshActiveVideoHeight(tracks: Tracks) {
        val fromFormat = player?.videoFormat?.height?.takeIf { it > 0 }
        if (fromFormat != null) {
            activeVideoHeight = normalizeQualityHeight(fromFormat)
            return
        }
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO || !group.isSelected) continue
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) {
                    val h = group.getTrackFormat(i).height
                    if (h > 0) {
                        activeVideoHeight = normalizeQualityHeight(h)
                        return
                    }
                }
            }
        }
    }

    private fun normalizeQualityHeight(rawHeight: Int): Int {
        val standards = intArrayOf(144, 240, 360, 480, 720, 1080, 1440, 2160)
        for (std in standards) {
            if (kotlin.math.abs(rawHeight - std) <= 12) return std
        }
        return rawHeight
    }

    private fun applyTrackSelection() {
        val p = player ?: return
        val chosen = selectedHeight
        val currentParams = p.trackSelectionParameters
        val builder = currentParams.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setPreferredAudioLanguage(null)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isEffectivelyAudioOnly())
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setPreferredVideoMimeType(null)

        if (currentStreamMode == StreamMode.HLS_MASTER) {
            if (chosen != null) {
                var bestGroup: Tracks.Group? = null
                var bestTrackIdx = -1
                var bestScore = Long.MIN_VALUE
                for (group in p.currentTracks.groups) {
                    if (group.type != C.TRACK_TYPE_VIDEO) continue
                    for (i in 0 until group.length) {
                        val fmt = group.getTrackFormat(i)
                        val h = normalizeQualityHeight(fmt.height)
                        if (h <= 0) continue
                        val score = when {
                            h == chosen -> 1_000_000_000L + fmt.bitrate.coerceAtLeast(0)
                            h < chosen -> (h * 100_000L) + fmt.bitrate.coerceAtLeast(0)
                            else -> -kotlin.math.abs(h - chosen) * 100_000L
                        }
                        if (score > bestScore) {
                            bestScore = score
                            bestGroup = group
                            bestTrackIdx = i
                        }
                    }
                }
                if (bestGroup != null && bestTrackIdx >= 0) {
                    builder
                        .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                        .setMinVideoSize(0, 0)
                        .setForceHighestSupportedBitrate(false)
                        .setOverrideForType(
                            TrackSelectionOverride(bestGroup.mediaTrackGroup, listOf(bestTrackIdx))
                        )
                } else {
                    builder
                        .setMaxVideoSize(Int.MAX_VALUE, chosen + 16)
                        .setMinVideoSize(0, 0)
                        .setForceHighestSupportedBitrate(true)
                }
            } else {
                builder
                    .setMaxVideoSize(Int.MAX_VALUE, 1080)
                    .setMinVideoSize(0, 0)
                    .setForceHighestSupportedBitrate(false)
            }

            // CRITICAL for multi-audio / AI-auto-dubbed HLS manifests (VISIONOS / WEB_SAFARI):
            // 1) Pre-hint the original (or chosen) language BEFORE prepare() so ExoPlayer fetches
            //    the right audio segments from the very first request.
            val targetHlsLang = resolvePreferredHlsAudioLanguage(currentStreamInfo, selectedAudioTrackId)
            if (!targetHlsLang.isNullOrBlank()) {
                builder.setPreferredAudioLanguage(targetHlsLang)
            } else {
                builder.setPreferredAudioLanguage(null)
            }
            // 2) Once tracks load (onTracksChanged), lock the exact original/selected TrackGroup
            //    override so VPN-localized DEFAULT=YES dubs or alphabetical tracks can never win.
            pickBestHlsAudioOverride(p.currentTracks, currentStreamInfo, selectedAudioTrackId)?.let { (audioGroup, audioIdx) ->
                builder.setOverrideForType(
                    TrackSelectionOverride(audioGroup.mediaTrackGroup, listOf(audioIdx))
                )
            }
        } else {
            // Single-resolution modes (ADAPTIVE_MERGE, HLS_VARIANT, MUXED):
            // remove size caps so 1440p / 2160p streams are never rejected by ExoPlayer.
            builder
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .setMinVideoSize(0, 0)
                .setForceHighestSupportedBitrate(false)
        }
        val nextParams = builder.build()
        if (nextParams != currentParams) {
            p.trackSelectionParameters = nextParams
        }
    }

    private fun resolvePreferredHlsAudioLanguage(
        info: VideoStreamInfo?,
        preferredTrackId: String?
    ): String? {
        val hlsTracks = info?.hlsAudioTracks.orEmpty()
        if (!preferredTrackId.isNullOrBlank()) {
            if (preferredTrackId.startsWith("hls:")) {
                val parts = preferredTrackId.split(':')
                val lang = parts.getOrNull(1)?.takeIf { it.length in 2..8 }
                if (!lang.isNullOrBlank()) return lang
            }
            val base = preferredTrackId.substringBefore('.')
            if (base.isNotBlank()) return base
        }
        hlsTracks.firstOrNull { it.isOriginal && it.language.isNotBlank() }?.let { return it.language }
        hlsTracks.firstOrNull { it.isDefault && !it.isDubbedOrDescriptive && it.language.isNotBlank() }?.let { return it.language }
        val nonDubbed = hlsTracks.filter { !it.isDubbedOrDescriptive && it.language.isNotBlank() }
        if (nonDubbed.isNotEmpty()) {
            nonDubbed.firstOrNull { it.language.startsWith("en", ignoreCase = true) }?.let { return it.language }
            return nonDubbed.first().language
        }
        return null
    }

    private fun matchHlsAudioMeta(
        fmt: androidx.media3.common.Format,
        hlsTracks: List<HlsAudioTrack>
    ): HlsAudioTrack? {
        if (hlsTracks.isEmpty()) return null
        val fmtId = fmt.id.orEmpty()
        val fmtLabel = fmt.label.orEmpty()
        val fmtLang = fmt.language.orEmpty()
        // 1) Exact GROUP-ID:NAME match
        if (fmtId.isNotBlank()) {
            hlsTracks.firstOrNull {
                fmtId.equals("${it.groupId}:${it.name}", ignoreCase = true) ||
                    (it.name.isNotBlank() && fmtId.endsWith(":${it.name}", ignoreCase = true))
            }?.let { return it }
        }
        // 2) Exact NAME match
        if (fmtLabel.isNotBlank()) {
            hlsTracks.firstOrNull { it.name.equals(fmtLabel, ignoreCase = true) }?.let { return it }
        }
        // 3) Language match (prefer original if multiple entries share the same language)
        if (fmtLang.isNotBlank()) {
            val langMatches = hlsTracks.filter { it.language.equals(fmtLang, ignoreCase = true) }
            if (langMatches.isNotEmpty()) {
                return langMatches.firstOrNull { it.isOriginal } ?: langMatches.first()
            }
        }
        return null
    }

    private fun hlsAudioOptionId(
        fmt: androidx.media3.common.Format,
        matched: HlsAudioTrack?
    ): String {
        val lang = (matched?.language?.ifBlank { null } ?: fmt.language.orEmpty()).lowercase()
        val name = (matched?.name?.ifBlank { null } ?: fmt.label.orEmpty()).trim().lowercase()
        return when {
            lang.isNotBlank() && name.isNotBlank() -> "hls:$lang:$name"
            name.isNotBlank() -> "hls:$name"
            lang.isNotBlank() -> "hls:$lang"
            else -> "hls:${fmt.id.orEmpty()}"
        }
    }

    private fun formatHlsAudioLabel(
        fmt: androidx.media3.common.Format,
        matched: HlsAudioTrack?
    ): String {
        val rawName = matched?.name?.ifBlank { null } ?: fmt.label.orEmpty().trim()
        val rawLang = matched?.language?.ifBlank { null } ?: fmt.language.orEmpty().trim()
        if (rawName.isNotBlank()) return rawName
        if (rawLang.isNotBlank()) {
            val display = try {
                java.util.Locale.forLanguageTag(rawLang).getDisplayName(java.util.Locale.ENGLISH)
            } catch (_: Exception) {
                rawLang.uppercase()
            }
            return display.ifBlank { rawLang.uppercase() }
        }
        return "Original"
    }

    private fun isHlsTrackOriginal(
        fmt: androidx.media3.common.Format,
        matched: HlsAudioTrack?
    ): Boolean {
        if (matched?.isOriginal == true) return true
        val label = fmt.label.orEmpty().lowercase()
        val id = fmt.id.orEmpty().lowercase()
        return label.contains("original") || id.contains(".4")
    }

    private fun isHlsTrackDubOrDesc(
        fmt: androidx.media3.common.Format,
        matched: HlsAudioTrack?
    ): Boolean {
        if (isHlsTrackOriginal(fmt, matched)) return false
        if (matched?.isDubbedOrDescriptive == true) return true
        val label = fmt.label.orEmpty().lowercase()
        if (label.contains("dubbed") || label.contains("descriptive")) return true
        return (fmt.roleFlags and (C.ROLE_FLAG_DUB or C.ROLE_FLAG_DESCRIBES_VIDEO)) != 0
    }

    private fun buildHlsAudioOptions(
        tracks: Tracks?,
        hlsTracks: List<HlsAudioTrack>
    ): List<AudioTrackOption> {
        val grouped = LinkedHashMap<String, AudioTrackOption>()
        if (tracks != null) {
            for (group in tracks.groups) {
                if (group.type != C.TRACK_TYPE_AUDIO) continue
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    val matched = matchHlsAudioMeta(fmt, hlsTracks)
                    val id = hlsAudioOptionId(fmt, matched)
                    val label = formatHlsAudioLabel(fmt, matched)
                    val isOrig = isHlsTrackOriginal(fmt, matched)
                    val isDef = matched?.isDefault == true ||
                        (fmt.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0
                    val existing = grouped[id]
                    if (existing == null) {
                        grouped[id] = AudioTrackOption(
                            id = id,
                            label = label,
                            isOriginal = isOrig,
                            isDefault = isDef
                        )
                    } else if (isOrig && !existing.isOriginal) {
                        grouped[id] = existing.copy(isOriginal = true)
                    }
                }
            }
        }
        if (grouped.isEmpty() && hlsTracks.isNotEmpty()) {
            for (t in hlsTracks) {
                val lang = t.language.lowercase()
                val name = t.name.trim().lowercase()
                val id = when {
                    lang.isNotBlank() && name.isNotBlank() -> "hls:$lang:$name"
                    name.isNotBlank() -> "hls:$name"
                    else -> "hls:$lang"
                }
                val label = t.name.ifBlank { t.language.uppercase().ifBlank { "Original" } }
                val existing = grouped[id]
                if (existing == null) {
                    grouped[id] = AudioTrackOption(
                        id = id,
                        label = label,
                        isOriginal = t.isOriginal,
                        isDefault = t.isDefault
                    )
                } else if (t.isOriginal && !existing.isOriginal) {
                    grouped[id] = existing.copy(isOriginal = true)
                }
            }
        }
        return grouped.values.sortedWith(
            compareByDescending<AudioTrackOption> { it.isOriginal }
                .thenByDescending { it.isDefault }
                .thenBy { it.label.lowercase() }
        )
    }

    private fun pickBestHlsAudioOverride(
        tracks: Tracks,
        info: VideoStreamInfo?,
        preferredTrackId: String?
    ): Pair<Tracks.Group, Int>? {
        val hlsTracks = info?.hlsAudioTracks.orEmpty()
        val candidates = mutableListOf<Triple<Tracks.Group, Int, androidx.media3.common.Format>>()
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (group.isTrackSupported(i)) {
                    candidates.add(Triple(group, i, group.getTrackFormat(i)))
                }
            }
        }
        if (candidates.size <= 1) return null

        val anyOriginal = candidates.any { (_, _, fmt) ->
            isHlsTrackOriginal(fmt, matchHlsAudioMeta(fmt, hlsTracks))
        }

        var bestGroup: Tracks.Group? = null
        var bestIdx = -1
        var bestScore = Long.MIN_VALUE

        for ((group, idx, fmt) in candidates) {
            val matched = matchHlsAudioMeta(fmt, hlsTracks)
            val optionId = hlsAudioOptionId(fmt, matched)
            val isOrig = isHlsTrackOriginal(fmt, matched)
            val isDub = isHlsTrackDubOrDesc(fmt, matched)
            val isDef = matched?.isDefault == true ||
                (fmt.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0
            val lang = (matched?.language?.ifBlank { null } ?: fmt.language.orEmpty()).lowercase()
            val labelLower = (matched?.name?.ifBlank { null } ?: fmt.label.orEmpty()).lowercase()

            var score = 0L
            if (!preferredTrackId.isNullOrBlank()) {
                if (optionId == preferredTrackId ||
                    lang == preferredTrackId.lowercase() ||
                    preferredTrackId.startsWith("$lang.", ignoreCase = true)
                ) {
                    score += 100_000_000L
                }
            } else {
                if (isOrig) {
                    score += 50_000_000L
                } else if (isDub) {
                    score -= 50_000_000L
                } else {
                    if (isDef) score += 500_000L
                    if (!anyOriginal && (lang.startsWith("en") || labelLower.contains("english"))) {
                        score += 100_000L
                    }
                }
            }
            // Prefer higher audio bitrate (e.g. 128k AAC over 48k AAC) within the same track
            score += (fmt.bitrate.coerceAtLeast(0) / 100L)

            if (score > bestScore) {
                bestScore = score
                bestGroup = group
                bestIdx = idx
            }
        }
        return if (bestGroup != null && bestIdx >= 0) bestGroup to bestIdx else null
    }

    private fun applyVideoTrackEnabled(enabled: Boolean) {
        isAudioOnly = !enabled
        applyTrackSelection()
    }

    private fun startSponsorTicker() {
        mainHandler.removeCallbacks(sponsorTicker)
        mainHandler.postDelayed(sponsorTicker, 750L)
    }

    private fun stopSponsorTicker() {
        mainHandler.removeCallbacks(sponsorTicker)
    }

    private fun saveCurrentProgress(resetToZero: Boolean = false) {
        val item = queue.getOrNull(queueIndex) ?: return
        val pos = if (resetToZero || !currentTrackStartedPlaying) {
            0L
        } else {
            player?.currentPosition ?: 0L
        }
        YouTubeStore.recordHistory(applicationContext, item, pos)
    }

    private fun broadcastState() {
        val p = player
        val bufferingToPlay = p != null && p.playWhenReady && p.playbackState == Player.STATE_BUFFERING
        currentState = YouTubePlaybackState(
            currentItem = queue.getOrNull(queueIndex),
            streamInfo = currentStreamInfo,
            queue = queue.toList(),
            queueIndex = queueIndex,
            isLoading = isLoading,
            loadingStatus = loadingStatus,
            isPlaying = p?.isPlaying == true,
            isBuffering = bufferingToPlay,
            isReadyForSeek = isReadyForSeek(),
            isAudioOnly = isAudioOnly,
            isVideoDisabled = isEffectivelyAudioOnly(),
            captionsEnabled = captionsEnabled,
            hasCaptions = hasAnyCaptions(),
            selectedCaptionIndex = selectedCaptionIndex,
            selectedHeight = selectedHeight,
            activeVideoHeight = activeVideoHeight ?: preparedVideoHeight,
            playbackSpeed = playbackSpeed,
            error = lastError,
            lastSponsorSkip = lastSponsorSkip
        )
        syncPlaybackNotification()
        notifyListeners()
    }

    // ---- Foreground Media Notification (always visible in BG / Audio-Only / Lock Screen) ----

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "YouTube Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Controls for YouTube video & background audio playback"
                setShowBadge(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.createNotificationChannel(channel)
        }
    }

    private fun syncPlaybackNotification() {
        val item = currentState.currentItem
        if (item == null) {
            stopForegroundCompat(removeNotification = true)
            return
        }
        // Load thumbnail bitmap asynchronously for the notification artwork
        val thumbUrl = currentStreamInfo?.thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: item.thumbnailUrl
        if (thumbUrl.isNotBlank() && thumbUrl != currentArtworkUrl) {
            currentArtworkUrl = thumbUrl
            currentArtwork = null
            ioExecutor.execute {
                val bmp = ThumbnailLoader.loadSync(thumbUrl, targetWidthPx = 256)
                if (bmp != null) {
                    mainHandler.post {
                        if (currentArtworkUrl == thumbUrl) {
                            currentArtwork = bmp
                            syncPlaybackNotification()
                        }
                    }
                }
            }
        }

        val notif = buildPlaybackNotification(item)
        val shouldForeground = currentState.isPlaying || currentState.isLoading || currentState.isBuffering
        if (shouldForeground) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        YT_NOTIFICATION_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(YT_NOTIFICATION_ID, notif)
                }
                isForegroundActive = true
            } catch (e: Exception) {
                Log.w(TAG, "startForeground failed: ${e.message}")
            }
        } else {
            if (isForegroundActive) {
                stopForegroundCompat(removeNotification = false)
            }
            try {
                (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                    ?.notify(YT_NOTIFICATION_ID, notif)
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat(removeNotification: Boolean) {
        if (!isForegroundActive && !removeNotification) return
        isForegroundActive = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(
                    if (removeNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH
                )
            } else {
                stopForeground(removeNotification)
            }
            if (removeNotification) {
                (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                    ?.cancel(YT_NOTIFICATION_ID)
            }
        } catch (_: Exception) {
        }
    }

    private fun contentTapPendingIntent(): PendingIntent {
        // In Audio-Only mode, tapping the notification / media bar opens ZapTune's
        // full-screen Music Player directly (with lyrics, download & Watch Video button).
        // In normal Video mode, it opens YouTubePlayerActivity.
        val openIntent = if (currentState.isAudioOnly) {
            Intent(this, com.zaptune.PlayerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra("open_now_playing", true)
            }
        } else {
            Intent(this, YouTubePlayerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val reqCode = if (currentState.isAudioOnly) 205 else 200
        return PendingIntent.getActivity(this, reqCode, openIntent, piFlags)
    }

    private fun buildPlaybackNotification(item: YtItem): Notification {
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val contentPi = contentTapPendingIntent()
        mediaSession?.setSessionActivity(contentPi)

        fun svcAction(action: String, reqCode: Int): PendingIntent {
            val i = Intent(this, YouTubePlaybackService::class.java).setAction(action)
            return PendingIntent.getService(this, reqCode, i, piFlags)
        }

        val playing = currentState.isPlaying
        val activeOrPreparing = playing || currentState.isLoading || currentState.isBuffering
        val sub = buildString {
            if (currentState.isVideoDisabled) append("🎧 Background Audio")
            else if (currentState.isLoading) append(currentState.loadingStatus ?: "Loading…")
            else if (currentState.isBuffering) append("Buffering…")
            else if (playing) append("Playing")
            else append("Paused")
            if (item.channel.isNotBlank()) {
                append(" · ").append(item.channel)
            }
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(item.title)
            .setContentText(sub)
            .setContentIntent(contentPi)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(activeOrPreparing)
            .setOnlyAlertOnce(true)
            .addAction(
                android.R.drawable.ic_media_previous,
                "Prev",
                svcAction(ACTION_PREV, 201)
            )
            .addAction(
                if (activeOrPreparing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (activeOrPreparing) "Pause" else "Play",
                svcAction(ACTION_PLAY_PAUSE, 202)
            )
            .addAction(
                android.R.drawable.ic_media_next,
                "Next",
                svcAction(ACTION_NEXT, 203)
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                svcAction(ACTION_STOP, 204)
            )

        currentArtwork?.let { builder.setLargeIcon(it) }
        mediaSession?.let { session ->
            builder.setStyle(
                MediaStyleNotificationHelper.MediaStyle(session)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "YouTubePlaybackService"
        private const val CHANNEL_ID = "zaptune_yt_player"
        private const val YT_NOTIFICATION_ID = 3
        private const val MAX_MEDIA_CACHE_BYTES = 40L * 1024L * 1024L
        private const val PRELOAD_TTL_MS = 15L * 60L * 1000L
        private const val AUDIO_PREBUFFER_BYTES = 384L * 1024L // ~20s of 128 kbps M4A + header
        private const val EXPIRED_MEDIA_CACHE_AGE_MS = 6L * 60L * 60L * 1000L // YouTube stream URLs expire ~6h

        const val ACTION_PLAY_PAUSE = "com.zaptune.youtube.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.zaptune.youtube.ACTION_NEXT"
        const val ACTION_PREV = "com.zaptune.youtube.ACTION_PREV"
        const val ACTION_STOP = "com.zaptune.youtube.ACTION_STOP"

        @Volatile
        private var mediaCache: SimpleCache? = null

        @Synchronized
        fun getOrCreateMediaCache(context: Context): SimpleCache? {
            if (mediaCache != null) return mediaCache
            return try {
                val dir = File(context.applicationContext.cacheDir, "yt_media_cache")
                if (!dir.exists()) dir.mkdirs()
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_MEDIA_CACHE_BYTES)
                val db = StandaloneDatabaseProvider(context.applicationContext)
                SimpleCache(dir, evictor, db).also { mediaCache = it }
            } catch (e: Exception) {
                Log.w(TAG, "Media cache init failed: ${e.message}")
                null
            }
        }

        @Synchronized
        fun clearMediaCache(context: Context) {
            try {
                mediaCache?.release()
            } catch (_: Exception) {
            }
            mediaCache = null
            try {
                File(context.applicationContext.cacheDir, "yt_media_cache").deleteRecursively()
            } catch (_: Exception) {
            }
        }

        /**
         * Prunes expired (>6h old) YouTube stream entries from [SimpleCache] so
         * stale IP/time-expired chunks don't sit around as dead weight.
         */
        fun pruneExpiredMediaCache(context: Context) {
            try {
                val dir = File(context.applicationContext.cacheDir, "yt_media_cache")
                if (!dir.exists()) return
                val cache = getOrCreateMediaCache(context) ?: return
                val cutoff = System.currentTimeMillis() - EXPIRED_MEDIA_CACHE_AGE_MS
                val keys = cache.keys.toList()
                for (key in keys) {
                    val spans = cache.getCachedSpans(key)
                    val newestTouch = spans.maxOfOrNull { it.lastTouchTimestamp } ?: 0L
                    if (newestTouch in 1L until cutoff) {
                        cache.removeResource(key)
                    }
                }
            } catch (_: Throwable) {
            }
        }

        private val PATH_ITAG_REGEX = Regex("""/itag/(\d+)/""")

        /** Called by [com.zaptune.ZapTuneApp] on VPN/network transitions to drop IP-bound preloads. */
        fun onNetworkChanged() {
            instance?.clearPreloadedStreamInfo()
        }

        @Volatile
        var instance: YouTubePlaybackService? = null
            private set

        /**
         * Stop YouTube playback, save current video timestamp to history,
         * cancel notification ID 3 (even if detached/paused), and stop the service.
         */
        fun stopAndClear(context: Context) {
            val svc = instance
            if (svc != null) {
                svc.stopPlayback()
            } else {
                try {
                    (context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                        ?.cancel(YT_NOTIFICATION_ID)
                } catch (_: Exception) {
                }
            }
        }

        @Volatile
        var currentState: YouTubePlaybackState = YouTubePlaybackState()
            private set

        private val listeners = CopyOnWriteArrayList<(YouTubePlaybackState) -> Unit>()
        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile
        private var pendingAction: ((YouTubePlaybackService) -> Unit)? = null

        fun addListener(listener: (YouTubePlaybackState) -> Unit) {
            listeners.add(listener)
            listener(currentState)
        }

        fun removeListener(listener: (YouTubePlaybackState) -> Unit) {
            listeners.remove(listener)
        }

        private fun notifyListeners() {
            val snap = currentState
            mainHandler.post {
                listeners.forEach { it(snap) }
            }
        }

        /** Ensure the service is started and run [action] on it immediately once ready. */
        fun withService(context: android.content.Context, action: (YouTubePlaybackService) -> Unit) {
            val svc = instance
            if (svc != null) {
                action(svc)
            } else {
                pendingAction = action
                val intent = Intent(context, YouTubePlaybackService::class.java)
                try {
                    context.startService(intent)
                } catch (_: Exception) {
                }
            }
        }
    }
}
