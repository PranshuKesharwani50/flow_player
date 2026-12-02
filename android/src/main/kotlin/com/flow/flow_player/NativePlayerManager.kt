// package com.flowplayer.flowplayer

// import android.app.Activity
// import android.content.Context
// import android.media.AudioManager
// import android.net.Uri
// import android.os.Handler
// import android.os.Looper
// import android.util.Log
// import android.view.WindowManager
// import androidx.media3.common.C
// import androidx.media3.common.MediaItem
// import androidx.media3.common.MimeTypes
// import androidx.media3.common.PlaybackException
// import androidx.media3.common.Player
// import androidx.media3.common.PlaybackParameters
// import androidx.media3.common.VideoSize
// import androidx.media3.common.Tracks
// import androidx.media3.common.TrackSelectionOverride
// import androidx.media3.datasource.DataSource
// import androidx.media3.datasource.DefaultDataSource
// import androidx.media3.datasource.DefaultHttpDataSource
// import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
// import androidx.media3.datasource.cache.SimpleCache
// import androidx.media3.exoplayer.DefaultLoadControl
// import androidx.media3.exoplayer.ExoPlayer
// import androidx.media3.exoplayer.hls.HlsMediaSource
// import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
// import androidx.media3.exoplayer.source.MediaSource
// import androidx.media3.exoplayer.source.ProgressiveMediaSource
// import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
// import androidx.media3.ui.PlayerView
// import io.flutter.plugin.common.BinaryMessenger
// import io.flutter.plugin.common.MethodCall
// import io.flutter.plugin.common.MethodChannel
// import java.io.File
// import kotlin.math.max
// import kotlin.math.min

// object NativePlayerManager : MethodChannel.MethodCallHandler {

//     private const val TAG = "NativePlayerManager"

//     @Volatile
//     private var isInitialized = false

//     lateinit var player: ExoPlayer
//         private set

//     var playerView: PlayerView? = null
//         private set

//     private lateinit var channel: MethodChannel
//     private lateinit var context: Context
//     private lateinit var activity: Activity
//     private lateinit var audioManager: AudioManager

//     private val handler = Handler(Looper.getMainLooper())
//     private val progressHandler = Handler(Looper.getMainLooper())

//     private var isMuted = false
//     private var preMuteVolume = -1

//     @Volatile
//     private var isAppInBackground = false

//     @Volatile
//     private var isAdOverlayShowing = false

//     private var currentSource: String? = null
//     private var simpleCache: SimpleCache? = null

//     private var retryCount = 0
//     private var lastFailedSource: String? = null
//     private var isRetrying = false
//     private var headerStrategyLevel = 0

//     private var seekSuppressBuffering = false

//     private lateinit var trackSelector: DefaultTrackSelector

//     // ====================================================================
//     // INIT
//     // ====================================================================

//     @Synchronized
//     fun init(ctx: Context, act: Activity, messenger: BinaryMessenger) {
//         if (isInitialized) {
//             activity = act
//             context = ctx.applicationContext
//             return
//         }
//         context = ctx.applicationContext
//         activity = act
//         audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
//         channel = MethodChannel(messenger, "native_video_controls")
//         channel.setMethodCallHandler(this)
//         initCache()

//         trackSelector = DefaultTrackSelector(context)
//         trackSelector.setParameters(
//             trackSelector.parameters.buildUpon()
//                 .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
//                 .build()
//         )

//         val loadControl = DefaultLoadControl.Builder()
//             .setBufferDurationsMs(1_500, 80_000, 250, 500)
//             .setPrioritizeTimeOverSizeThresholds(true)
//             .build()

//         player = ExoPlayer.Builder(context)
//             .setTrackSelector(trackSelector)
//             .setLoadControl(loadControl)
//             .setSeekForwardIncrementMs(10_000)
//             .setSeekBackIncrementMs(10_000)
//             .setHandleAudioBecomingNoisy(true)
//             .build()

//         player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
//         player.playWhenReady = true
//         player.repeatMode = Player.REPEAT_MODE_OFF
//         player.addListener(proPlayerListener)
//         startProgressUpdater()
//         isInitialized = true
//     }

//     private fun initCache() {
//         try {
//             val cacheDir = File(context.cacheDir, "media_cache")
//             if (!cacheDir.exists()) cacheDir.mkdirs()
//             try {
//                 simpleCache = SimpleCache(cacheDir, LeastRecentlyUsedCacheEvictor(100 * 1024 * 1024))
//                 Log.d(TAG, "Cache initialized at: ${cacheDir.absolutePath}")
//             } catch (e: Exception) {
//                 Log.e(TAG, "Cache init failed, clearing and retrying: ${e.message}")
//                 cacheDir.deleteRecursively()
//                 cacheDir.mkdirs()
//                 simpleCache = SimpleCache(cacheDir, LeastRecentlyUsedCacheEvictor(100 * 1024 * 1024))
//             }
//         } catch (e: Exception) {
//             Log.e(TAG, "Cache init completely failed, disabling cache: ${e.message}")
//             simpleCache = null
//         }
//     }

//     // ====================================================================
//     // WAKELOCK
//     // ====================================================================

//     private fun acquireWakelock() {
//         try {
//             if (!isAppInBackground && !isAdOverlayShowing) {
//                 activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
//             }
//         } catch (_: Exception) {}
//     }

//     private fun releaseWakelock() {
//         try {
//             activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
//         } catch (_: Exception) {}
//     }

//     private fun updateWakelock() {
//         if (player.isPlaying && !isAppInBackground && !isAdOverlayShowing) acquireWakelock()
//         else releaseWakelock()
//     }

//     // ====================================================================
//     // LISTENER
//     // ====================================================================

//     private val proPlayerListener = object : Player.Listener {
//         override fun onPlaybackStateChanged(state: Int) {
//             when (state) {
//                 Player.STATE_BUFFERING -> {
//                     if (!seekSuppressBuffering) sendEvent("onBuffering", true)
//                     updateWakelock()
//                 }
//                 Player.STATE_READY -> {
//                     sendEvent("onBuffering", false)
//                     val dur = if (player.duration > 0) player.duration.toInt() else 0
//                     val w = player.videoSize.width
//                     val h = player.videoSize.height
//                     val aspect = if (w > 0 && h > 0) w.toDouble() / h.toDouble() else 16.0 / 9.0
//                     sendEvent("onVideoInfo", mapOf("duration" to dur, "aspectRatio" to aspect))
//                 }
//                 Player.STATE_ENDED -> {
//                     sendEvent("onVideoEnd", true)
//                     updateWakelock()
//                 }
//                 Player.STATE_IDLE -> {
//                     sendEvent("onBuffering", false)
//                     updateWakelock()
//                 }
//             }
//         }

//         override fun onIsPlayingChanged(isPlaying: Boolean) {
//             if (isAppInBackground && isPlaying) {
//                 player.pause()
//                 sendEvent("onPlayingState", false)
//                 updateWakelock()
//                 return
//             }
//             sendEvent("onPlayingState", isPlaying)
//             updateWakelock()
//         }

//         override fun onVideoSizeChanged(videoSize: VideoSize) {
//             val w = videoSize.width
//             val h = videoSize.height
//             val aspect = if (w > 0 && h > 0) w.toDouble() / h.toDouble() else 16.0 / 9.0
//             sendEvent("onVideoInfo", mapOf(
//                 "duration" to (if (player.duration > 0) player.duration.toInt() else 0),
//                 "aspectRatio" to aspect
//             ))
//         }

//         override fun onPlayerError(error: PlaybackException) {
//             sendEvent("onBuffering", false)
//             Log.e(TAG, "Player error: ${error.errorCodeName} | ${error.message}")

//             val src = currentSource
//             if (src != null && !isRetrying && retryCount < 2 && src != lastFailedSource) {
//                 if (isRetryableError(error)) {
//                     Log.d(TAG, "Auto-retrying with header strategy level=$headerStrategyLevel...")
//                     retryWithFallback(src)
//                     return
//                 }
//             }

//             sendEvent("onError", mapOf(
//                 "code" to error.errorCode,
//                 "message" to (error.message ?: "Unknown error")
//             ))
//             updateWakelock()
//         }

//         override fun onPositionDiscontinuity(oldPos: Player.PositionInfo, newPos: Player.PositionInfo, reason: Int) {
//             if (reason == Player.DISCONTINUITY_REASON_SEEK) {
//                 seekSuppressBuffering = false
//                 sendEvent("onSeekComplete", player.currentPosition.toInt())
//             }
//         }

//         // COMMENTED OUT: Native subtitle rendering disabled — handled from Flutter side only
//         // override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
//         //     val text = cueGroup.cues.joinToString("\n") { it.text?.toString() ?: "" }
//         //     if (text.isNotEmpty()) sendEvent("onSubtitle", text)
//         // }

//         override fun onTracksChanged(tracks: Tracks) {
//             Log.d(TAG, "onTracksChanged fired. Groups: ${tracks.groups.size}")
//             if (tracks.groups.isNotEmpty()) {
//                 pushTracksToFlutter()
//                 sendEvent("onTracksChanged", true)
//             }
//         }
//     }

//     private fun pushTracksToFlutter() {
//         try {
//             val audioTracks = mutableListOf<Map<String, Any>>()
//             val textTracks = mutableListOf<Map<String, Any>>()
//             var audioId = 0
//             var textId = 0

//             player.currentTracks?.groups?.forEach { group ->
//                 when (group.type) {
//                     C.TRACK_TYPE_AUDIO -> {
//                         for (i in 0 until group.length) {
//                             val format = group.getTrackFormat(i)
//                             val label = format.language?.let { lang ->
//                                 when (lang) {
//                                     "en", "eng" -> "English"
//                                     "hi", "hin" -> "Hindi"
//                                     "es", "spa" -> "Spanish"
//                                     "fr", "fra" -> "French"
//                                     "de", "deu" -> "German"
//                                     "ja", "jpn" -> "Japanese"
//                                     "ko", "kor" -> "Korean"
//                                     "zh", "zho", "cmn" -> "Chinese"
//                                     "ar", "ara" -> "Arabic"
//                                     "ru", "rus" -> "Russian"
//                                     "pt", "por" -> "Portuguese"
//                                     "it", "ita" -> "Italian"
//                                     else -> lang.uppercase()
//                                 }
//                             } ?: "Track ${audioId + 1}"

//                             audioTracks.add(mapOf(
//                                 "id" to audioId,
//                                 "label" to "$label (${format.codecs ?: "AAC"})",
//                                 "language" to (format.language ?: "unknown"),
//                                 "groupIndex" to i,
//                                 "isSelected" to group.isTrackSelected(i)
//                             ))
//                             audioId++
//                         }
//                     }
//                     C.TRACK_TYPE_TEXT -> {
//                         for (i in 0 until group.length) {
//                             val format = group.getTrackFormat(i)
//                             val label = format.language?.let { lang ->
//                                 when (lang) {
//                                     "en", "eng" -> "English"
//                                     "hi", "hin" -> "Hindi"
//                                     "es", "spa" -> "Spanish"
//                                     "fr", "fra" -> "French"
//                                     "de", "deu" -> "German"
//                                     "ja", "jpn" -> "Japanese"
//                                     "ko", "kor" -> "Korean"
//                                     "zh", "zho", "cmn" -> "Chinese"
//                                     "ar", "ara" -> "Arabic"
//                                     "ru", "rus" -> "Russian"
//                                     "pt", "por" -> "Portuguese"
//                                     "it", "ita" -> "Italian"
//                                     else -> lang.uppercase()
//                                 }
//                             } ?: "Subtitle ${textId + 1}"

//                             textTracks.add(mapOf(
//                                 "id" to textId,
//                                 "label" to "$label (${format.sampleMimeType?.substringAfter("/") ?: "SRT"})",
//                                 "language" to (format.language ?: "unknown"),
//                                 "groupIndex" to i,
//                                 "isSelected" to group.isTrackSelected(i)
//                             ))
//                             textId++
//                         }
//                     }
//                 }
//             }

//             Log.d(TAG, "pushTracksToFlutter: ${audioTracks.size} audio, ${textTracks.size} text")
//             sendEvent("onTracksData", mapOf(
//                 "audioTracks" to audioTracks,
//                 "textTracks" to textTracks
//             ))
//         } catch (e: Exception) {
//             Log.e(TAG, "pushTracksToFlutter error: ${e.message}")
//         }
//     }

//     private fun isRetryableError(error: PlaybackException): Boolean {
//         return when (error.errorCode) {
//             PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
//             PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
//             PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
//             PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
//             PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
//             PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
//             PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
//             PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> true
//             else -> error.message?.let {
//                 it.contains("EXTM3U", ignoreCase = true) ||
//                 it.contains("UnrecognizedInputFormat", ignoreCase = true) ||
//                 it.contains("None of the available extractors", ignoreCase = true) ||
//                 it.contains("403", ignoreCase = true) ||
//                 it.contains("Bad HTTP status", ignoreCase = true)
//             } ?: false
//         }
//     }

//     // ====================================================================
//     // PROGRESS
//     // ====================================================================

//     private fun startProgressUpdater() {
//         progressHandler.post(object : Runnable {
//             override fun run() {
//                 try {
//                     if (player.isPlaying || player.playbackState == Player.STATE_READY) {
//                         sendEvent("onProgress", mapOf(
//                             "position" to player.currentPosition.toInt(),
//                             "duration" to (if (player.duration > 0) player.duration.toInt() else 0),
//                             "buffered" to player.bufferedPosition.toInt(),
//                             "bufferedPercent" to player.bufferedPercentage,
//                             "isPlaying" to player.isPlaying
//                         ))
//                     }
//                 } catch (_: Exception) {}
//                 progressHandler.postDelayed(this, 250)
//             }
//         })
//     }

//     // ====================================================================
//     // HTTP FACTORY
//     // ====================================================================

//     private fun createHttpDataSourceFactory(url: String? = null, strategyLevel: Int = 0): DefaultHttpDataSource.Factory {
//         val headers = mutableMapOf<String, String>()

//         when (strategyLevel) {
//             1 -> {
//                 headers["Accept"] = "*/*"
//                 headers["Accept-Language"] = "en-US,en;q=0.9"
//                 headers["Connection"] = "keep-alive"
//                 Log.d(TAG, "Header strategy: BASIC")
//             }
//             2 -> {
//                 headers["Accept"] = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8"
//                 headers["Accept-Language"] = "en-US,en;q=0.9"
//                 headers["Accept-Encoding"] = "gzip, deflate, br"
//                 headers["Connection"] = "keep-alive"
//                 headers["Sec-Ch-Ua"] = """"Not.A/Brand";v="8", "Chromium";v="125""""
//                 headers["Sec-Ch-Ua-Mobile"] = "?1"
//                 headers["Sec-Ch-Ua-Platform"] = """"Android""""
//                 headers["Sec-Fetch-Dest"] = "document"
//                 headers["Sec-Fetch-Mode"] = "navigate"
//                 headers["Sec-Fetch-Site"] = "none"
//                 headers["Sec-Fetch-User"] = "?1"
//                 headers["Cache-Control"] = "max-age=0"
//                 headers["DNT"] = "1"
//                 headers["Upgrade-Insecure-Requests"] = "1"
//                 Log.d(TAG, "Header strategy: FULL BROWSER")
//             }
//             else -> Log.d(TAG, "Header strategy: MINIMAL")
//         }

//         url?.let {
//             try {
//                 val uri = Uri.parse(it)
//                 val host = uri.host
//                 if (!host.isNullOrEmpty() && strategyLevel >= 1) {
//                     val scheme = uri.scheme ?: "https"
//                     headers["Referer"] = "$scheme://$host/"
//                     headers["Origin"] = "$scheme://$host"
//                 }
//             } catch (_: Exception) {}
//         }

//         val factory = DefaultHttpDataSource.Factory()
//             .setAllowCrossProtocolRedirects(true)
//             .setConnectTimeoutMs(8_000)
//             .setReadTimeoutMs(8_000)
//             .setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/125.0.0.0 Mobile Safari/537.36")

//         if (headers.isNotEmpty()) factory.setDefaultRequestProperties(headers)
//         return factory
//     }

//     private fun createDataSourceFactory(url: String? = null, strategyLevel: Int = 0): DataSource.Factory {
//         return DefaultDataSource.Factory(context, createHttpDataSourceFactory(url, strategyLevel))
//     }

//     // ====================================================================
//     // MEDIA SOURCE
//     // ====================================================================

//     private fun buildMediaSource(url: String, strategyLevel: Int = 0): MediaSource {
//         val uri = buildUri(url)
//         val dataSourceFactory = createDataSourceFactory(url, strategyLevel)
//         val pathOnly = url.substringBefore("?")

//         Log.d(TAG, "Build source: $pathOnly (strategy=$strategyLevel)")

//         return when {
//             pathOnly.endsWith(".m3u8", ignoreCase = true) ||
//             pathOnly.endsWith(".m3u", ignoreCase = true) ||
//             pathOnly.contains("/master.m3u8", ignoreCase = true) ||
//             pathOnly.contains("/playlist.m3u8", ignoreCase = true) ||
//             pathOnly.contains("/index.m3u8", ignoreCase = true) ||
//             url.contains("m3u8", ignoreCase = true) ||
//             url.contains("playlist", ignoreCase = true) ||
//             url.contains("hls", ignoreCase = true) -> {
//                 HlsMediaSource.Factory(dataSourceFactory)
//                     .setAllowChunklessPreparation(true)
//                     .createMediaSource(
//                         MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_M3U8).build()
//                     )
//             }

//             pathOnly.endsWith(".mpd", ignoreCase = true) -> {
//                 DefaultMediaSourceFactory(dataSourceFactory)
//                     .createMediaSource(
//                         MediaItem.Builder().setUri(uri).setMimeType(MimeTypes.APPLICATION_MPD).build()
//                     )
//             }

//             url.startsWith("http://") || url.startsWith("https://") -> {
//                 DefaultMediaSourceFactory(dataSourceFactory)
//                     .createMediaSource(MediaItem.fromUri(uri))
//             }

//             else -> {
//                 ProgressiveMediaSource.Factory(dataSourceFactory)
//                     .createMediaSource(MediaItem.fromUri(uri))
//             }
//         }
//     }

//     // ====================================================================
//     // RETRY FALLBACK
//     // ====================================================================

//     private fun retryWithFallback(source: String) {
//         if (isRetrying) return
//         isRetrying = true
//         retryCount++
//         lastFailedSource = source
//         headerStrategyLevel = min(retryCount, 2)

//         val delayMs = when (retryCount) {
//             1 -> 500L
//             2 -> 1500L
//             else -> 3000L
//         }

//         Log.d(TAG, "Retry #$retryCount, strategy=$headerStrategyLevel, delay=${delayMs}ms")

//         handler.postDelayed({
//             try {
//                 val mediaSource = buildMediaSource(source, headerStrategyLevel)
//                 player.stop()
//                 player.clearMediaItems()
//                 player.seekTo(0)
//                 player.setMediaSource(mediaSource, true)
//                 player.prepare()
//                 player.playWhenReady = !isAppInBackground
//             } catch (e: Exception) {
//                 Log.e(TAG, "Retry failed", e)
//                 sendEvent("onError", mapOf("code" to -1, "message" to "Retry failed: ${e.message}"))
//             } finally {
//                 isRetrying = false
//             }
//         }, delayMs)
//     }

//     // ====================================================================
//     // URI BUILDER
//     // ====================================================================

//     private fun buildUri(src: String): Uri {
//         Log.d(TAG, "buildUri input: '$src'")

//         // FIX: Detect and restore content:// URIs that lost their scheme
//         val fixedSrc = when {
//             src.startsWith("content://") -> src
//             src.startsWith("http://") || src.startsWith("https://") -> src
//             src.startsWith("file://") -> src
//             src.startsWith("asset://") -> src
//             // Pattern: /media/external/video/media/12345 -> content:/media/external/video/media/12345
//             // Pattern: /media/external/video/media/12345 -> content:/media/external/video/media/12345
//             src.matches(Regex("^/media/external/[a-zA-Z0-9_]+/media/[0-9]+$")) -> "content:/$src"
//             // Pattern: media/external/video/media/12345 -> content://media/external/video/media/12345
//             src.matches(Regex("^media/external/[a-zA-Z0-9_]+/media/[0-9]+$")) -> "content://$src"
//             // Pattern: /external/video/media/12345 -> content:/external/video/media/12345
//             src.matches(Regex("^/external/[a-zA-Z0-9_]+/media/[0-9]+$")) -> "content:/$src"
//             else -> src
//         }

//         Log.d(TAG, "buildUri fixed: '$fixedSrc'")

//         return when {
//             fixedSrc.startsWith("content://") -> Uri.parse(fixedSrc)
//             fixedSrc.startsWith("http://") || fixedSrc.startsWith("https://") -> Uri.parse(fixedSrc)
//             fixedSrc.startsWith("file://") -> {
//                 val path = fixedSrc.removePrefix("file://")
//                 val decodedPath = try { java.net.URLDecoder.decode(path, "UTF-8") } catch (_: Exception) { path }
//                 Uri.fromFile(File(decodedPath))
//             }
//             fixedSrc.startsWith("asset://") -> Uri.parse(fixedSrc)
//             else -> {
//                 val file = File(fixedSrc)
//                 if (file.exists()) Uri.fromFile(file) else {
//                     Log.w(TAG, "File does not exist: $fixedSrc")
//                     Uri.parse(fixedSrc)
//                 }
//             }
//         }
//     }

//     // ====================================================================
//     // VIEW MANAGEMENT
//     // ====================================================================

//     fun attachPlayerView(view: PlayerView) {
//         playerView?.player = null
//         playerView = view

//         // Show black shutter when no video frame is available
//         view.setShutterBackgroundColor(android.graphics.Color.BLACK)
//         view.setKeepContentOnPlayerReset(false)

//         view.player = player
//         view.useController = false
//         view.keepScreenOn = false
//     }

//     fun detachPlayerView() {
//         playerView?.player = null
//         playerView = null
//     }

//     // ====================================================================
//     // SYSTEM VOLUME
//     // ====================================================================

//     private fun getMaxSystemVolume(): Int =
//         try { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) } catch (_: Exception) { 15 }

//     private fun getCurrentSystemVolume(): Int =
//         try { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) } catch (_: Exception) { 0 }

//     private fun setSystemVolume(level: Int) {
//         try {
//             val maxVol = getMaxSystemVolume()
//             val targetVol = (level * maxVol / 100f).toInt().coerceIn(0, maxVol)
//             audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE)
//         } catch (_: Exception) {}
//     }

//     // ====================================================================
//     // METHOD CHANNEL
//     // ====================================================================

//     override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
//         when (call.method) {

//             "loadSource" -> {
//                 try {
//                     val source = call.argument<String>("source") ?: ""
//                     val autoPlay = call.argument<Boolean>("autoPlay") ?: true
//                     Log.d(TAG, "loadSource received raw: '$source'")
//                     Log.d(TAG, "loadSource length: ${source.length}")
//                     Log.d(TAG, "loadSource startsWith content: ${source.startsWith("content://")}")
//                     Log.d(TAG, "loadSource startsWith http: ${source.startsWith("http://")}")
//                     Log.d(TAG, "loadSource startsWith file: ${source.startsWith("file://")}")
//                     if (source.isEmpty()) {
//                         result.error("EMPTY_SOURCE", "Source URL is empty", null)
//                         return
//                     }
//                     retryCount = 0
//                     lastFailedSource = null
//                     isRetrying = false
//                     headerStrategyLevel = 0
//                     currentSource = source

//                     // Send buffering immediately so Flutter shows loading state
//                     sendEvent("onBuffering", true)

//                     // FIX: Clear video surface to remove old frame from SurfaceView
//                     // This is the only reliable way to clear SurfaceView's last frame
//                     player.clearVideoSurface()

//                     player.stop()
//                     player.clearMediaItems()
//                     player.seekTo(0)

//                     // Re-attach surface and load new video
//                     playerView?.let { view ->
//                         view.player = null
//                         view.player = player
//                     }

//                     val mediaSource = buildMediaSource(source, 0)
//                     player.setMediaSource(mediaSource, true)
//                     player.prepare()
//                     player.playWhenReady = autoPlay && !isAppInBackground

//                     result.success(true)
//                 } catch (e: Exception) {
//                     result.error("LOAD_ERROR", e.message, null)
//                 }
//             }

//             "preloadSource" -> {
//                 result.success(false)
//             }

//             "play" -> {
//                 if (!isAppInBackground) player.play()
//                 result.success(true)
//             }

//             "pause" -> {
//                 player.pause()
//                 result.success(true)
//             }

//             "togglePlay" -> {
//                 if (player.isPlaying) player.pause() else if (!isAppInBackground) player.play()
//                 result.success(player.isPlaying)
//             }

//             "stop" -> {
//                 player.stop()
//                 player.clearMediaItems()
//                 currentSource = null
//                 retryCount = 0
//                 lastFailedSource = null
//                 isRetrying = false
//                 headerStrategyLevel = 0
//                 result.success(true)
//             }

//             "seekTo" -> {
//                 val pos = call.argument<Int>("position") ?: 0
//                 val clamped = max(0, min(pos, player.duration.toInt()))
//                 seekSuppressBuffering = true
//                 player.seekTo(clamped.toLong())
//                 handler.postDelayed({ seekSuppressBuffering = false }, 600)
//                 result.success(true)
//             }

//             "forward" -> {
//                 val sec = call.argument<Int>("seconds") ?: 10
//                 val target = min(player.duration, player.currentPosition + sec * 1000L)
//                 seekSuppressBuffering = true
//                 player.seekTo(target)
//                 handler.postDelayed({ seekSuppressBuffering = false }, 600)
//                 result.success(true)
//             }

//             "backward" -> {
//                 val sec = call.argument<Int>("seconds") ?: 10
//                 val target = max(0, player.currentPosition - sec * 1000L)
//                 seekSuppressBuffering = true
//                 player.seekTo(target)
//                 handler.postDelayed({ seekSuppressBuffering = false }, 600)
//                 result.success(true)
//             }

//             "setSpeed" -> {
//                 val speed = call.argument<Double>("speed") ?: 1.0
//                 player.playbackParameters = PlaybackParameters(speed.toFloat().coerceIn(0.25f, 3.0f))
//                 result.success(true)
//             }

//             "setVolume" -> {
//                 val level = call.argument<Int>("level") ?: 100
//                 setSystemVolume(level)
//                 result.success(true)
//             }

//             // FIXED: Mute stores actual volume before muting, unmute restores it exactly
//             "toggleMute" -> {
//                 try {
//                     val maxVol = getMaxSystemVolume()
//                     val currentVol = getCurrentSystemVolume()
//                     val currentPercent = if (maxVol > 0) (currentVol * 100 / maxVol) else 50

//                     if (currentVol > 0) {
//                         // MUTE: Save current volume before muting
//                         preMuteVolume = currentPercent
//                         audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE)
//                         isMuted = true
//                     } else {
//                         // UNMUTE: Restore to saved volume (or 50% if never saved)
//                         val restorePercent = if (preMuteVolume >= 0) preMuteVolume else 50
//                         val restoreVol = (restorePercent * maxVol / 100f).toInt().coerceIn(0, maxVol)
//                         audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, restoreVol, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE)
//                         isMuted = false
//                     }
//                     result.success(isMuted)
//                 } catch (e: Exception) {
//                     result.error("VOLUME_ERROR", e.message, null)
//                 }
//             }

//             "getVolume" -> {
//                 try {
//                     val maxVol = getMaxSystemVolume()
//                     val currentVol = getCurrentSystemVolume()
//                     result.success(if (maxVol > 0) (currentVol * 100 / maxVol) else 50)
//                 } catch (e: Exception) {
//                     result.success(50)
//                 }
//             }

//             "setBrightness" -> {
//                 try {
//                     val level = call.argument<Int>("level") ?: 50
//                     val brightness = (level / 100f).coerceIn(0.01f, 1f)
//                     val params = activity.window.attributes
//                     params.screenBrightness = brightness
//                     activity.window.attributes = params
//                     result.success(true)
//                 } catch (e: Exception) {
//                     result.error("BRIGHTNESS_ERROR", e.message, null)
//                 }
//             }

//             "getBrightness" -> {
//                 try {
//                     val brightness = activity.window.attributes.screenBrightness
//                     result.success(if (brightness < 0) 50 else (brightness * 100).toInt())
//                 } catch (e: Exception) {
//                     result.success(50)
//                 }
//             }

//             "getPosition" -> result.success(player.currentPosition.toInt())
//             "getDuration" -> result.success(if (player.duration > 0) player.duration.toInt() else 0)

//             "getBuffered" -> {
//                 result.success(mapOf(
//                     "bufferedPosition" to player.bufferedPosition.toInt(),
//                     "bufferedPercent" to player.bufferedPercentage
//                 ))
//             }

//             "isPlaying" -> result.success(player.isPlaying)

//             "getAvailableQualities" -> {
//                 val qualities = mutableListOf("Auto")
//                 try {
//                     player.currentTracks?.groups?.forEach { group ->
//                         if (group.type == C.TRACK_TYPE_VIDEO) {
//                             for (i in 0 until group.length) {
//                                 val height = group.getTrackFormat(i).height
//                                 if (height > 0) qualities.add("${height}p")
//                             }
//                         }
//                     }
//                 } catch (_: Exception) {}
//                 result.success(qualities.distinct().sortedBy {
//                     if (it == "Auto") 0 else it.replace("p", "").toIntOrNull() ?: 0
//                 })
//             }

//             "getAvailableAudioTracks" -> {
//                 try {
//                     val tracks = mutableListOf<Map<String, Any>>()
//                     var id = 0
//                     player.currentTracks?.groups?.forEach { group ->
//                         if (group.type == C.TRACK_TYPE_AUDIO) {
//                             for (i in 0 until group.length) {
//                                 val format = group.getTrackFormat(i)
//                                 val label = format.language?.let { lang ->
//                                     when (lang) {
//                                         "en", "eng" -> "English"
//                                         "hi", "hin" -> "Hindi"
//                                         "es", "spa" -> "Spanish"
//                                         "fr", "fra" -> "French"
//                                         "de", "deu" -> "German"
//                                         "ja", "jpn" -> "Japanese"
//                                         "ko", "kor" -> "Korean"
//                                         "zh", "zho", "cmn" -> "Chinese"
//                                         "ar", "ara" -> "Arabic"
//                                         "ru", "rus" -> "Russian"
//                                         "pt", "por" -> "Portuguese"
//                                         "it", "ita" -> "Italian"
//                                         else -> lang.uppercase()
//                                     }
//                                 } ?: "Track ${id + 1}"

//                                 tracks.add(mapOf(
//                                     "id" to id,
//                                     "label" to "$label (${format.codecs ?: "AAC"})",
//                                     "language" to (format.language ?: "unknown"),
//                                     "groupIndex" to i,
//                                     "isSelected" to group.isTrackSelected(i)
//                                 ))
//                                 id++
//                             }
//                         }
//                     }
//                     result.success(tracks)
//                 } catch (e: Exception) {
//                     result.success(emptyList<Map<String, Any>>())
//                 }
//             }

//             "getAvailableTextTracks" -> {
//                 try {
//                     val tracks = mutableListOf<Map<String, Any>>()
//                     var id = 0
//                     player.currentTracks?.groups?.forEach { group ->
//                         if (group.type == C.TRACK_TYPE_TEXT) {
//                             for (i in 0 until group.length) {
//                                 val format = group.getTrackFormat(i)
//                                 val label = format.language?.let { lang ->
//                                     when (lang) {
//                                         "en", "eng" -> "English"
//                                         "hi", "hin" -> "Hindi"
//                                         "es", "spa" -> "Spanish"
//                                         "fr", "fra" -> "French"
//                                         "de", "deu" -> "German"
//                                         "ja", "jpn" -> "Japanese"
//                                         "ko", "kor" -> "Korean"
//                                         "zh", "zho", "cmn" -> "Chinese"
//                                         "ar", "ara" -> "Arabic"
//                                         "ru", "rus" -> "Russian"
//                                         "pt", "por" -> "Portuguese"
//                                         "it", "ita" -> "Italian"
//                                         else -> lang.uppercase()
//                                     }
//                                 } ?: "Subtitle ${id + 1}"

//                                 tracks.add(mapOf(
//                                     "id" to id,
//                                     "label" to "$label (${format.sampleMimeType?.substringAfter("/") ?: "SRT"})",
//                                     "language" to (format.language ?: "unknown"),
//                                     "groupIndex" to i,
//                                     "isSelected" to group.isTrackSelected(i)
//                                 ))
//                                 id++
//                             }
//                         }
//                     }
//                     result.success(tracks)
//                 } catch (e: Exception) {
//                     result.success(emptyList<Map<String, Any>>())
//                 }
//             }

//             "selectAudioTrack" -> {
//                 try {
//                     val id = call.argument<Int>("id") ?: 0
//                     Log.d(TAG, "Selecting audio track id=$id")

//                     val groups = player.currentTracks?.groups ?: emptyList()
//                     var currentId = 0
//                     var selectedGroup: Tracks.Group? = null
//                     var selectedIndex = 0

//                     for (group in groups) {
//                         if (group.type == C.TRACK_TYPE_AUDIO) {
//                             for (i in 0 until group.length) {
//                                 if (currentId == id) {
//                                     selectedGroup = group
//                                     selectedIndex = i
//                                     break
//                                 }
//                                 currentId++
//                             }
//                             if (selectedGroup != null) break
//                         }
//                     }

//                     if (selectedGroup != null) {
//                         val override = TrackSelectionOverride(
//                             selectedGroup.mediaTrackGroup,
//                             listOf(selectedIndex)
//                         )
//                         val builder = trackSelector.parameters.buildUpon()
//                             .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
//                             .setOverrideForType(override)
//                             .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
//                         trackSelector.setParameters(builder.build())
//                         Log.d(TAG, "Audio track selected: id=$id, index=$selectedIndex, lang=${selectedGroup.getTrackFormat(selectedIndex).language}")
//                         result.success(true)
//                     } else {
//                         Log.w(TAG, "Audio track not found: id=$id")
//                         result.success(false)
//                     }
//                 } catch (e: Exception) {
//                     Log.e(TAG, "Select audio error: ${e.message}")
//                     result.error("AUDIO_ERROR", e.message, null)
//                 }
//             }

//             "selectTextTrack" -> {
//                 try {
//                     val id = call.argument<Int>("id") ?: 0
//                     Log.d(TAG, "Selecting text track id=$id")

//                     val groups = player.currentTracks?.groups ?: emptyList()
//                     var currentId = 0
//                     var selectedGroup: Tracks.Group? = null
//                     var selectedIndex = 0

//                     for (group in groups) {
//                         if (group.type == C.TRACK_TYPE_TEXT) {
//                             for (i in 0 until group.length) {
//                                 if (currentId == id) {
//                                     selectedGroup = group
//                                     selectedIndex = i
//                                     break
//                                 }
//                                 currentId++
//                             }
//                             if (selectedGroup != null) break
//                         }
//                     }

//                     val builder = trackSelector.parameters.buildUpon()
//                         .clearOverridesOfType(C.TRACK_TYPE_TEXT)
//                         .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)

//                     if (selectedGroup != null) {
//                         val override = TrackSelectionOverride(
//                             selectedGroup.mediaTrackGroup,
//                             listOf(selectedIndex)
//                         )
//                         builder.setOverrideForType(override)
//                         Log.d(TAG, "Text track selected: id=$id, index=$selectedIndex, lang=${selectedGroup.getTrackFormat(selectedIndex).language}")
//                     } else {
//                         Log.w(TAG, "Text track not found: id=$id, disabling subtitles")
//                         builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
//                     }

//                     trackSelector.setParameters(builder.build())
//                     result.success(true)
//                 } catch (e: Exception) {
//                     Log.e(TAG, "Select text error: ${e.message}")
//                     result.error("SUBTITLE_ERROR", e.message, null)
//                 }
//             }

//             "disableSubtitles" -> {
//                 try {
//                     Log.d(TAG, "Disabling subtitles")
//                     val builder = trackSelector.parameters.buildUpon()
//                         .clearOverridesOfType(C.TRACK_TYPE_TEXT)
//                         .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
//                     trackSelector.setParameters(builder.build())
//                     result.success(true)
//                 } catch (e: Exception) {
//                     Log.e(TAG, "Disable subtitles error: ${e.message}")
//                     result.error("SUBTITLE_ERROR", e.message, null)
//                 }
//             }

//             "setQuality" -> {
//                 try {
//                     val quality = call.argument<String>("quality") ?: "Auto"
//                     val paramsBuilder = trackSelector.parameters.buildUpon()

//                     if (quality == "Auto") {
//                         paramsBuilder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
//                         paramsBuilder.setMaxVideoSizeSd()
//                     } else {
//                         val height = quality.replace("p", "").toIntOrNull() ?: 1080
//                         paramsBuilder.setMaxVideoSize(Int.MAX_VALUE, height)
//                         paramsBuilder.setMinVideoSize(0, 0)
//                     }

//                     trackSelector.setParameters(paramsBuilder.build())
//                     result.success(true)
//                 } catch (e: Exception) {
//                     result.error("QUALITY_ERROR", e.message, null)
//                 }
//             }

//             "setRotation" -> result.success(true)

//             "adOverlayStarted" -> {
//                 isAdOverlayShowing = true
//                 player.pause()
//                 updateWakelock()
//                 result.success(true)
//             }

//             "adOverlayClosed" -> {
//                 isAdOverlayShowing = false
//                 updateWakelock()
//                 result.success(true)
//             }

//             "appBackgrounded" -> {
//                 isAppInBackground = true
//                 player.pause()
//                 updateWakelock()
//                 result.success(true)
//             }

//             "appForegrounded" -> {
//                 isAppInBackground = false
//                 updateWakelock()
//                 result.success(true)
//             }

//             "dispose" -> {
//                 releaseAll()
//                 result.success(true)
//             }

//             else -> result.notImplemented()
//         }
//     }

//     // ====================================================================
//     // RELEASE
//     // ====================================================================

//     fun releaseAll() {
//         try {
//             releaseWakelock()
//             progressHandler.removeCallbacksAndMessages(null)
//             player.removeListener(proPlayerListener)
//             player.release()
//             detachPlayerView()
//             simpleCache?.release()
//             simpleCache = null
//             currentSource = null
//             retryCount = 0
//             lastFailedSource = null
//             isRetrying = false
//             headerStrategyLevel = 0
//             isInitialized = false
//             isAdOverlayShowing = false
//             isAppInBackground = false
//             seekSuppressBuffering = false
//             preMuteVolume = -1
//         } catch (_: Exception) {}
//     }

//     // ====================================================================
//     // EVENT SENDER
//     // ====================================================================

//     private fun sendEvent(method: String, arguments: Any) {
//         try {
//             handler.post {
//                 try {
//                     channel.invokeMethod(method, arguments)
//                 } catch (_: Exception) {}
//             }
//         } catch (_: Exception) {}
//     }
// }












package com.flow.flow_player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.net.URLDecoder
import kotlin.math.max
import kotlin.math.min

object NativePlayerManager : MethodChannel.MethodCallHandler {

    private const val TAG = "NativePlayerManager"
    private const val CHANNEL_NAME = "native_video_controls"

    private const val CACHE_SIZE = 100L * 1024L * 1024L

    private const val PROGRESS_INTERVAL_PLAYING = 250L
    private const val PROGRESS_INTERVAL_PAUSED = 1000L

    @Volatile
    private var isInitialized = false

    lateinit var player: ExoPlayer
        private set

    var playerView: PlayerView? = null
        private set

    private lateinit var channel: MethodChannel
    private lateinit var context: Context
    private lateinit var audioManager: AudioManager
    private lateinit var trackSelector: DefaultTrackSelector

    private var activity: Activity? = null

    private var simpleCache: SimpleCache? = null

    private val handler = Handler(Looper.getMainLooper())
    private val progressHandler = Handler(Looper.getMainLooper())

    private var isMuted = false
    private var preMuteVolume = -1

    @Volatile
    private var isAppInBackground = false

    @Volatile
    private var isAdOverlayShowing = false

    private var currentSource: String? = null

    private var retryCount = 0
    private var lastFailedSource: String? = null
    private var isRetrying = false
    private var headerStrategyLevel = 0

    private var seekSuppressBuffering = false

    private var retryRunnable: Runnable? = null

    private var seekRunnable: Runnable? = null

    // ============================================================
    // INITIALIZATION
    // ============================================================

    @Synchronized
    fun init(
        ctx: Context,
        act: Activity,
        messenger: BinaryMessenger
    ) {
        if (isInitialized) {
            context = ctx.applicationContext
            activity = act
            updateWakelock()
            return
        }

        context = ctx.applicationContext
        activity = act

        audioManager = context.getSystemService(
            Context.AUDIO_SERVICE
        ) as AudioManager

        channel = MethodChannel(
            messenger,
            CHANNEL_NAME
        )

        channel.setMethodCallHandler(this)

        initCache()

        trackSelector = DefaultTrackSelector(context).apply {
            setParameters(
                parameters.buildUpon()
                    .setTrackTypeDisabled(
                        C.TRACK_TYPE_TEXT,
                        false
                    )
                    .build()
            )
        }

        // Balanced buffering configuration.
        // Optimized for mobile streaming.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                2500,
                60000,
                1000,
                2500
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player = ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setSeekForwardIncrementMs(10000)
            .setSeekBackIncrementMs(10000)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                setAudioAttributes(
                    audioAttributes,
                    true
                )

                videoScalingMode =
                    C.VIDEO_SCALING_MODE_SCALE_TO_FIT

                repeatMode = Player.REPEAT_MODE_OFF

                addListener(proPlayerListener)
            }

        isInitialized = true

        startProgressUpdater()

        Log.d(TAG, "Native player initialized")
    }

    // ============================================================
    // CACHE
    // ============================================================

    private fun initCache() {
        try {
            val cacheDir = File(
                context.cacheDir,
                "media_cache"
            )

            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }

            simpleCache = SimpleCache(
                cacheDir,
                LeastRecentlyUsedCacheEvictor(CACHE_SIZE)
            )

            Log.d(
                TAG,
                "Cache initialized: ${cacheDir.absolutePath}"
            )

        } catch (e: Exception) {
            Log.e(
                TAG,
                "Cache initialization failed",
                e
            )

            simpleCache = null
        }
    }

    // ============================================================
    // ACTIVITY LIFECYCLE
    // ============================================================

    @Synchronized
    fun detachActivity() {
        releaseWakelock()
        activity = null
    }

    @Synchronized
    fun detachFromEngine() {
        if (::channel.isInitialized) {
            channel.setMethodCallHandler(null)
        }

        releaseAll()

        activity = null
    }

    // ============================================================
    // WAKELOCK
    // ============================================================

    private fun acquireWakelock() {
        try {
            if (
                !isAppInBackground &&
                !isAdOverlayShowing
            ) {
                activity?.window?.addFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wakelock acquire failed: ${e.message}")
        }
    }

    private fun releaseWakelock() {
        try {
            activity?.window?.clearFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        } catch (_: Exception) {}
    }

    private fun updateWakelock() {
        if (!isInitialized) {
            releaseWakelock()
            return
        }

        if (
            player.isPlaying &&
            !isAppInBackground &&
            !isAdOverlayShowing
        ) {
            acquireWakelock()
        } else {
            releaseWakelock()
        }
    }

    // ============================================================
    // PLAYER LISTENER
    // ============================================================

    private val proPlayerListener = object : Player.Listener {

        override fun onPlaybackStateChanged(state: Int) {

            when (state) {

                Player.STATE_BUFFERING -> {
                    if (!seekSuppressBuffering) {
                        sendEvent("onBuffering", true)
                    }

                    updateWakelock()
                }

                Player.STATE_READY -> {
                    sendEvent("onBuffering", false)

                    sendVideoInfo()
                }

                Player.STATE_ENDED -> {
                    sendEvent("onVideoEnd", true)

                    updateWakelock()
                }

                Player.STATE_IDLE -> {
                    sendEvent("onBuffering", false)

                    updateWakelock()
                }
            }
        }

        override fun onIsPlayingChanged(
            isPlaying: Boolean
        ) {

            if (isAppInBackground && isPlaying) {
                player.pause()

                sendEvent(
                    "onPlayingState",
                    false
                )

                updateWakelock()
                return
            }

            sendEvent(
                "onPlayingState",
                isPlaying
            )

            updateWakelock()
        }

        override fun onVideoSizeChanged(
            videoSize: VideoSize
        ) {
            sendVideoInfo()
        }

        override fun onPlayerError(
            error: PlaybackException
        ) {

            sendEvent("onBuffering", false)

            Log.e(
                TAG,
                "Player error: ${error.errorCodeName} | ${error.message}"
            )

            val source = currentSource

            if (
                source != null &&
                !isRetrying &&
                retryCount < 2 &&
                isRetryableError(error)
            ) {

                Log.d(
                    TAG,
                    "Retrying playback. Attempt: ${retryCount + 1}"
                )

                retryWithFallback(source)
                return
            }

            sendEvent(
                "onError",
                mapOf(
                    "code" to error.errorCode,
                    "message" to (
                        error.message ?: "Unknown error"
                    )
                )
            )

            updateWakelock()
        }

        override fun onPositionDiscontinuity(
            oldPos: Player.PositionInfo,
            newPos: Player.PositionInfo,
            reason: Int
        ) {

            if (
                reason == Player.DISCONTINUITY_REASON_SEEK
            ) {

                seekSuppressBuffering = false

                sendEvent(
                    "onSeekComplete",
                    player.currentPosition.toInt()
                )
            }
        }

        override fun onTracksChanged(
            tracks: Tracks
        ) {

            if (tracks.groups.isNotEmpty()) {
                pushTracksToFlutter()

                sendEvent(
                    "onTracksChanged",
                    true
                )
            }
        }
    }

    private fun sendVideoInfo() {
        if (!isInitialized) return

        val duration = player.duration
            .takeIf { it > 0L }
            ?.toInt() ?: 0

        val width = player.videoSize.width
        val height = player.videoSize.height

        val aspectRatio =
            if (width > 0 && height > 0) {
                width.toDouble() / height.toDouble()
            } else {
                16.0 / 9.0
            }

        sendEvent(
            "onVideoInfo",
            mapOf(
                "duration" to duration,
                "aspectRatio" to aspectRatio
            )
        )
    }

    // ============================================================
    // TRACK LANGUAGE
    // ============================================================

    private fun getLanguageName(
        language: String?
    ): String {

        return when (language?.lowercase()) {

            "en", "eng" -> "English"
            "hi", "hin" -> "Hindi"
            "es", "spa" -> "Spanish"
            "fr", "fra" -> "French"
            "de", "deu" -> "German"
            "ja", "jpn" -> "Japanese"
            "ko", "kor" -> "Korean"
            "zh", "zho", "cmn" -> "Chinese"
            "ar", "ara" -> "Arabic"
            "ru", "rus" -> "Russian"
            "pt", "por" -> "Portuguese"
            "it", "ita" -> "Italian"

            null, "" -> "Unknown"

            else -> language.uppercase()
        }
    }

    // ============================================================
    // TRACK INFORMATION
    // ============================================================

    private fun pushTracksToFlutter() {

        try {

            val audioTracks =
                mutableListOf<Map<String, Any>>()

            val textTracks =
                mutableListOf<Map<String, Any>>()

            var audioId = 0
            var textId = 0

            player.currentTracks.groups.forEach { group ->

                when (group.type) {

                    C.TRACK_TYPE_AUDIO -> {

                        for (i in 0 until group.length) {

                            val format =
                                group.getTrackFormat(i)

                            val language =
                                getLanguageName(format.language)

                            audioTracks.add(
                                mapOf(
                                    "id" to audioId,
                                    "label" to "$language (${format.codecs ?: "AAC"})",
                                    "language" to (
                                        format.language ?: "unknown"
                                    ),
                                    "groupIndex" to i,
                                    "isSelected" to group.isTrackSelected(i)
                                )
                            )

                            audioId++
                        }
                    }

                    C.TRACK_TYPE_TEXT -> {

                        for (i in 0 until group.length) {

                            val format =
                                group.getTrackFormat(i)

                            val language =
                                getLanguageName(format.language)

                            textTracks.add(
                                mapOf(
                                    "id" to textId,
                                    "label" to "$language (${format.sampleMimeType?.substringAfter("/") ?: "SRT"})",
                                    "language" to (
                                        format.language ?: "unknown"
                                    ),
                                    "groupIndex" to i,
                                    "isSelected" to group.isTrackSelected(i)
                                )
                            )

                            textId++
                        }
                    }
                }
            }

            sendEvent(
                "onTracksData",
                mapOf(
                    "audioTracks" to audioTracks,
                    "textTracks" to textTracks
                )
            )

        } catch (e: Exception) {

            Log.e(
                TAG,
                "Track information error",
                e
            )
        }
    }

    // ============================================================
    // ERROR RETRY
    // ============================================================

    private fun isRetryableError(
        error: PlaybackException
    ): Boolean {

        return when (error.errorCode) {

            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> true

            else -> error.message?.let {

                it.contains("EXTM3U", true) ||
                it.contains("UnrecognizedInputFormat", true) ||
                it.contains("None of the available extractors", true) ||
                it.contains("403", true) ||
                it.contains("Bad HTTP status", true)

            } ?: false
        }
    }

    private fun retryWithFallback(
        source: String
    ) {

        if (isRetrying || !isInitialized) return

        isRetrying = true
        retryCount++

        lastFailedSource = source

        headerStrategyLevel = min(
            retryCount,
            2
        )

        val delayMs = when (retryCount) {
            1 -> 500L
            2 -> 1500L
            else -> 3000L
        }

        retryRunnable?.let {
            handler.removeCallbacks(it)
        }

        val runnable = Runnable {

            try {

                if (
                    !isInitialized ||
                    currentSource != source
                ) {
                    return@Runnable
                }

                val mediaSource = buildMediaSource(
                    source,
                    headerStrategyLevel
                )

                player.setMediaSource(
                    mediaSource,
                    true
                )

                player.prepare()

                player.playWhenReady =
                    !isAppInBackground

            } catch (e: Exception) {

                Log.e(
                    TAG,
                    "Retry failed",
                    e
                )

                sendEvent(
                    "onError",
                    mapOf(
                        "code" to -1,
                        "message" to "Retry failed: ${e.message}"
                    )
                )

            } finally {
                isRetrying = false
                retryRunnable = null
            }
        }

        retryRunnable = runnable

        handler.postDelayed(
            runnable,
            delayMs
        )
    }

    // ============================================================
    // PROGRESS UPDATER
    // ============================================================

    private val progressRunnable =
        object : Runnable {

            override fun run() {

                if (!isInitialized) return

                try {

                    if (
                        player.isPlaying ||
                        player.playbackState == Player.STATE_READY
                    ) {

                        sendEvent(
                            "onProgress",
                            mapOf(
                                "position" to player.currentPosition.toInt(),
                                "duration" to (
                                    player.duration
                                        .takeIf { it > 0L }
                                        ?.toInt() ?: 0
                                ),
                                "buffered" to player.bufferedPosition.toInt(),
                                "bufferedPercent" to player.bufferedPercentage,
                                "isPlaying" to player.isPlaying
                            )
                        )
                    }

                    val interval =
                        if (player.isPlaying) {
                            PROGRESS_INTERVAL_PLAYING
                        } else {
                            PROGRESS_INTERVAL_PAUSED
                        }

                    progressHandler.postDelayed(
                        this,
                        interval
                    )

                } catch (e: Exception) {

                    Log.w(
                        TAG,
                        "Progress update failed: ${e.message}"
                    )
                }
            }
        }

    private fun startProgressUpdater() {

        progressHandler.removeCallbacks(
            progressRunnable
        )

        progressHandler.post(
            progressRunnable
        )
    }

    // ============================================================
    // HTTP DATA SOURCE
    // ============================================================

    private fun createHttpDataSourceFactory(
        url: String? = null,
        strategyLevel: Int = 0
    ): DefaultHttpDataSource.Factory {

        val headers = mutableMapOf<String, String>()

        when (strategyLevel) {

            1 -> {

                headers["Accept"] = "*/*"
                headers["Accept-Language"] = "en-US,en;q=0.9"
                headers["Connection"] = "keep-alive"

                Log.d(TAG, "Header strategy: BASIC")
            }

            2 -> {

                headers["Accept"] =
                    "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8"

                headers["Accept-Language"] = "en-US,en;q=0.9"
                headers["Accept-Encoding"] = "gzip, deflate, br"
                headers["Connection"] = "keep-alive"

                headers["Sec-Ch-Ua"] =
                    "\"Not.A/Brand\";v=\"8\", \"Chromium\";v=\"125\""

                headers["Sec-Ch-Ua-Mobile"] = "?1"
                headers["Sec-Ch-Ua-Platform"] = "\"Android\""

                headers["Sec-Fetch-Dest"] = "document"
                headers["Sec-Fetch-Mode"] = "navigate"
                headers["Sec-Fetch-Site"] = "none"
                headers["Sec-Fetch-User"] = "?1"

                headers["Cache-Control"] = "max-age=0"
                headers["DNT"] = "1"
                headers["Upgrade-Insecure-Requests"] = "1"

                Log.d(TAG, "Header strategy: FULL BROWSER")
            }

            else -> {
                Log.d(TAG, "Header strategy: MINIMAL")
            }
        }

        url?.let {

            try {

                val uri = Uri.parse(it)
                val host = uri.host

                if (
                    !host.isNullOrEmpty() &&
                    strategyLevel >= 1
                ) {

                    val scheme = uri.scheme ?: "https"

                    headers["Referer"] =
                        "$scheme://$host/"

                    headers["Origin"] =
                        "$scheme://$host"
                }

            } catch (_: Exception) {}
        }

        val factory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10000)
            .setReadTimeoutMs(15000)
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/125.0.0.0 Mobile Safari/537.36"
            )

        if (headers.isNotEmpty()) {
            factory.setDefaultRequestProperties(headers)
        }

        return factory
    }

    // ============================================================
    // DATA SOURCE FACTORY WITH CACHE
    // ============================================================

    private fun createDataSourceFactory(
        url: String? = null,
        strategyLevel: Int = 0
    ): DataSource.Factory {

        val httpFactory =
            createHttpDataSourceFactory(
                url,
                strategyLevel
            )

        val upstreamFactory =
            DefaultDataSource.Factory(
                context,
                httpFactory
            )

        val cache = simpleCache ?: return upstreamFactory

        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(
                CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
            )
    }

    // ============================================================
    // MEDIA SOURCE
    // ============================================================

    private fun buildMediaSource(
        url: String,
        strategyLevel: Int = 0
    ): MediaSource {

        val uri = buildUri(url)

        val dataSourceFactory =
            createDataSourceFactory(
                url,
                strategyLevel
            )

        val pathOnly = url.substringBefore("?")

        Log.d(
            TAG,
            "Build source: $pathOnly | strategy=$strategyLevel"
        )

        return when {

            pathOnly.endsWith(".m3u8", true) ||
            pathOnly.endsWith(".m3u", true) ||
            pathOnly.contains("/master.m3u8", true) ||
            pathOnly.contains("/playlist.m3u8", true) ||
            pathOnly.contains("/index.m3u8", true) ||
            url.contains("m3u8", true) ||
            url.contains("playlist", true) ||
            url.contains("hls", true) -> {

                HlsMediaSource.Factory(
                    dataSourceFactory
                )
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(
                        MediaItem.Builder()
                            .setUri(uri)
                            .setMimeType(
                                MimeTypes.APPLICATION_M3U8
                            )
                            .build()
                    )
            }

            pathOnly.endsWith(".mpd", true) -> {

                DefaultMediaSourceFactory(
                    dataSourceFactory
                ).createMediaSource(
                    MediaItem.Builder()
                        .setUri(uri)
                        .setMimeType(
                            MimeTypes.APPLICATION_MPD
                        )
                        .build()
                )
            }

            url.startsWith("http://", true) ||
            url.startsWith("https://", true) -> {

                DefaultMediaSourceFactory(
                    dataSourceFactory
                ).createMediaSource(
                    MediaItem.fromUri(uri)
                )
            }

            else -> {

                ProgressiveMediaSource.Factory(
                    dataSourceFactory
                ).createMediaSource(
                    MediaItem.fromUri(uri)
                )
            }
        }
    }

    // ============================================================
    // URI BUILDER
    // ============================================================

    private fun buildUri(
        src: String
    ): Uri {

        val fixedSrc = when {

            src.startsWith("content://") -> src

            src.startsWith("http://") ||
            src.startsWith("https://") -> src

            src.startsWith("file://") -> src

            src.startsWith("asset://") -> src

            src.matches(
                Regex("^/media/external/[a-zA-Z0-9_]+/media/[0-9]+$")
            ) -> "content:/$src"

            src.matches(
                Regex("^media/external/[a-zA-Z0-9_]+/media/[0-9]+$")
            ) -> "content://$src"

            src.matches(
                Regex("^/external/[a-zA-Z0-9_]+/media/[0-9]+$")
            ) -> "content:/$src"

            else -> src
        }

        return when {

            fixedSrc.startsWith("content://") ||
            fixedSrc.startsWith("http://") ||
            fixedSrc.startsWith("https://") ||
            fixedSrc.startsWith("asset://") -> {
                Uri.parse(fixedSrc)
            }

            fixedSrc.startsWith("file://") -> {

                val path = fixedSrc.removePrefix("file://")

                val decodedPath = try {
                    URLDecoder.decode(
                        path,
                        "UTF-8"
                    )
                } catch (_: Exception) {
                    path
                }

                Uri.fromFile(
                    File(decodedPath)
                )
            }

            else -> {

                val file = File(fixedSrc)

                if (file.exists()) {
                    Uri.fromFile(file)
                } else {
                    Log.w(TAG, "File does not exist: $fixedSrc")
                    Uri.parse(fixedSrc)
                }
            }
        }
    }

    // ============================================================
    // PLAYER VIEW MANAGEMENT
    // ============================================================

    fun attachPlayerView(
        view: PlayerView
    ) {

        if (!isInitialized) {
            Log.w(TAG, "Cannot attach view: Player not initialized")
            return
        }

        if (playerView === view) return

        playerView?.player = null

        playerView = view

        view.setShutterBackgroundColor(
            android.graphics.Color.BLACK
        )

        view.setKeepContentOnPlayerReset(false)

        view.useController = false

        view.keepScreenOn = false

        view.player = player
    }

    fun detachPlayerView(
        view: PlayerView? = null
    ) {

        val currentView = playerView ?: return

        // Prevent an old PlatformView from detaching a newer view.
        if (
            view != null &&
            currentView !== view
        ) {
            return
        }

        currentView.player = null

        playerView = null
    }

    // ============================================================
    // SYSTEM VOLUME
    // ============================================================

    private fun getMaxSystemVolume(): Int {
        return try {
            audioManager.getStreamMaxVolume(
                AudioManager.STREAM_MUSIC
            )
        } catch (_: Exception) {
            15
        }
    }

    private fun getCurrentSystemVolume(): Int {
        return try {
            audioManager.getStreamVolume(
                AudioManager.STREAM_MUSIC
            )
        } catch (_: Exception) {
            0
        }
    }

    private fun setSystemVolume(
        level: Int
    ) {

        try {

            val maxVolume = getMaxSystemVolume()

            val targetVolume = (
                level.coerceIn(0, 100) *
                maxVolume / 100f
            ).toInt().coerceIn(0, maxVolume)

            audioManager.setStreamVolume(
                AudioManager.STREAM_MUSIC,
                targetVolume,
                AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
            )

        } catch (e: Exception) {
            Log.w(TAG, "Volume update failed: ${e.message}")
        }
    }

    // ============================================================
    // SEEK HELPERS
    // ============================================================

    private fun seekToPosition(
        position: Long
    ) {

        val duration = player.duration

        val target = if (duration > 0L) {
            position.coerceIn(0L, duration)
        } else {
            position.coerceAtLeast(0L)
        }

        seekSuppressBuffering = true

        seekRunnable?.let {
            handler.removeCallbacks(it)
        }

        player.seekTo(target)

        val runnable = Runnable {
            seekSuppressBuffering = false
            seekRunnable = null
        }

        seekRunnable = runnable

        handler.postDelayed(
            runnable,
            600
        )
    }

    // ============================================================
    // METHOD CHANNEL
    // ============================================================

    override fun onMethodCall(
        call: MethodCall,
        result: MethodChannel.Result
    ) {

        if (
            !isInitialized &&
            call.method != "dispose"
        ) {

            result.error(
                "PLAYER_NOT_INITIALIZED",
                "Native player is not initialized",
                null
            )

            return
        }

        when (call.method) {

            // ----------------------------------------------------
            // LOAD SOURCE
            // ----------------------------------------------------

            "loadSource" -> {

                try {

                    val source =
                        call.argument<String>("source") ?: ""

                    val autoPlay =
                        call.argument<Boolean>("autoPlay") ?: true

                    if (source.isBlank()) {

                        result.error(
                            "EMPTY_SOURCE",
                            "Source URL is empty",
                            null
                        )

                        return
                    }

                    // Cancel previous retry.
                    retryRunnable?.let {
                        handler.removeCallbacks(it)
                    }

                    retryRunnable = null

                    retryCount = 0
                    lastFailedSource = null
                    isRetrying = false
                    headerStrategyLevel = 0

                    currentSource = source

                    sendEvent(
                        "onBuffering",
                        true
                    )

                    // Replacing the media source resets the old
                    // timeline without recreating the player/surface.
                    val mediaSource = buildMediaSource(
                        source,
                        0
                    )

                    player.setMediaSource(
                        mediaSource,
                        true
                    )

                    player.prepare()

                    player.playWhenReady =
                        autoPlay && !isAppInBackground

                    result.success(true)

                } catch (e: Exception) {

                    Log.e(
                        TAG,
                        "Load source failed",
                        e
                    )

                    result.error(
                        "LOAD_ERROR",
                        e.message,
                        null
                    )
                }
            }

            // ----------------------------------------------------
            // PRELOAD
            // ----------------------------------------------------

            "preloadSource" -> {
                result.success(false)
            }

            // ----------------------------------------------------
            // PLAY
            // ----------------------------------------------------

            "play" -> {

                if (!isAppInBackground) {
                    player.play()
                }

                result.success(true)
            }

            // ----------------------------------------------------
            // PAUSE
            // ----------------------------------------------------

            "pause" -> {

                player.pause()

                result.success(true)
            }

            // ----------------------------------------------------
            // TOGGLE PLAY
            // ----------------------------------------------------

            "togglePlay" -> {

                if (player.isPlaying) {
                    player.pause()
                } else if (!isAppInBackground) {
                    player.play()
                }

                result.success(
                    player.isPlaying
                )
            }

            // ----------------------------------------------------
            // STOP
            // ----------------------------------------------------

            "stop" -> {

                player.stop()
                player.clearMediaItems()

                currentSource = null

                retryRunnable?.let {
                    handler.removeCallbacks(it)
                }

                retryRunnable = null

                retryCount = 0
                lastFailedSource = null
                isRetrying = false
                headerStrategyLevel = 0

                result.success(true)
            }

            // ----------------------------------------------------
            // SEEK
            // ----------------------------------------------------

            "seekTo" -> {

                val position =
                    call.argument<Int>("position") ?: 0

                seekToPosition(
                    position.toLong()
                )

                result.success(true)
            }

            // ----------------------------------------------------
            // FORWARD
            // ----------------------------------------------------

            "forward" -> {

                val seconds =
                    call.argument<Int>("seconds") ?: 10

                val target =
                    player.currentPosition +
                    seconds.coerceAtLeast(0) * 1000L

                seekToPosition(target)

                result.success(true)
            }

            // ----------------------------------------------------
            // BACKWARD
            // ----------------------------------------------------

            "backward" -> {

                val seconds =
                    call.argument<Int>("seconds") ?: 10

                val target =
                    player.currentPosition -
                    seconds.coerceAtLeast(0) * 1000L

                seekToPosition(target)

                result.success(true)
            }

            // ----------------------------------------------------
            // PLAYBACK SPEED
            // ----------------------------------------------------

            "setSpeed" -> {

                val speed =
                    call.argument<Double>("speed") ?: 1.0

                player.playbackParameters =
                    PlaybackParameters(
                        speed.toFloat().coerceIn(0.25f, 3.0f)
                    )

                result.success(true)
            }

            // ----------------------------------------------------
            // VOLUME
            // ----------------------------------------------------

            "setVolume" -> {

                val level =
                    call.argument<Int>("level") ?: 100

                setSystemVolume(level)

                result.success(true)
            }

            // ----------------------------------------------------
            // MUTE
            // ----------------------------------------------------

            "toggleMute" -> {

                try {

                    val maxVolume = getMaxSystemVolume()

                    val currentVolume =
                        getCurrentSystemVolume()

                    val currentPercent =
                        if (maxVolume > 0) {
                            currentVolume * 100 / maxVolume
                        } else {
                            50
                        }

                    if (currentVolume > 0) {

                        preMuteVolume = currentPercent

                        audioManager.setStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            0,
                            AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
                        )

                        isMuted = true

                    } else {

                        val restorePercent =
                            if (preMuteVolume >= 0) {
                                preMuteVolume
                            } else {
                                50
                            }

                        val restoreVolume = (
                            restorePercent *
                            maxVolume / 100f
                        ).toInt().coerceIn(0, maxVolume)

                        audioManager.setStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            restoreVolume,
                            AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
                        )

                        isMuted = false
                    }

                    result.success(isMuted)

                } catch (e: Exception) {

                    result.error(
                        "VOLUME_ERROR",
                        e.message,
                        null
                    )
                }
            }

            // ----------------------------------------------------
            // GET VOLUME
            // ----------------------------------------------------

            "getVolume" -> {

                try {

                    val maxVolume = getMaxSystemVolume()
                    val currentVolume = getCurrentSystemVolume()

                    result.success(
                        if (maxVolume > 0) {
                            currentVolume * 100 / maxVolume
                        } else {
                            50
                        }
                    )

                } catch (_: Exception) {
                    result.success(50)
                }
            }

            // ----------------------------------------------------
            // BRIGHTNESS
            // ----------------------------------------------------

            "setBrightness" -> {

                try {

                    val level =
                        call.argument<Int>("level") ?: 50

                    val brightness =
                        (level.coerceIn(0, 100) / 100f)
                            .coerceIn(0.01f, 1f)

                    val window = activity?.window
                        ?: throw IllegalStateException(
                            "Activity is not attached"
                        )

                    val params = window.attributes

                    params.screenBrightness = brightness

                    window.attributes = params

                    result.success(true)

                } catch (e: Exception) {

                    result.error(
                        "BRIGHTNESS_ERROR",
                        e.message,
                        null
                    )
                }
            }

            // ----------------------------------------------------
            // GET BRIGHTNESS
            // ----------------------------------------------------

            "getBrightness" -> {

                try {

                    val window = activity?.window
                        ?: throw IllegalStateException(
                            "Activity is not attached"
                        )

                    val brightness =
                        window.attributes.screenBrightness

                    result.success(
                        if (brightness < 0) {
                            50
                        } else {
                            (brightness * 100).toInt()
                        }
                    )

                } catch (_: Exception) {
                    result.success(50)
                }
            }

            // ----------------------------------------------------
            // POSITION
            // ----------------------------------------------------

            "getPosition" -> {
                result.success(
                    player.currentPosition.toInt()
                )
            }

            // ----------------------------------------------------
            // DURATION
            // ----------------------------------------------------

            "getDuration" -> {

                result.success(
                    player.duration
                        .takeIf { it > 0L }
                        ?.toInt() ?: 0
                )
            }

            // ----------------------------------------------------
            // BUFFERED
            // ----------------------------------------------------

            "getBuffered" -> {

                result.success(
                    mapOf(
                        "bufferedPosition" to player.bufferedPosition.toInt(),
                        "bufferedPercent" to player.bufferedPercentage
                    )
                )
            }

            // ----------------------------------------------------
            // IS PLAYING
            // ----------------------------------------------------

            "isPlaying" -> {
                result.success(player.isPlaying)
            }

            // ----------------------------------------------------
            // AVAILABLE QUALITIES
            // ----------------------------------------------------

            "getAvailableQualities" -> {

                val qualities = mutableSetOf("Auto")

                try {

                    player.currentTracks.groups.forEach { group ->

                        if (group.type == C.TRACK_TYPE_VIDEO) {

                            for (i in 0 until group.length) {

                                val height =
                                    group.getTrackFormat(i).height

                                if (height > 0) {
                                    qualities.add("${height}p")
                                }
                            }
                        }
                    }

                } catch (e: Exception) {
                    Log.w(TAG, "Quality detection failed: ${e.message}")
                }

                result.success(
                    qualities.sortedBy {
                        if (it == "Auto") {
                            0
                        } else {
                            it.removeSuffix("p").toIntOrNull() ?: 0
                        }
                    }
                )
            }

            // ----------------------------------------------------
            // AVAILABLE AUDIO TRACKS
            // ----------------------------------------------------

            "getAvailableAudioTracks" -> {

                try {

                    val tracks =
                        mutableListOf<Map<String, Any>>()

                    var id = 0

                    player.currentTracks.groups.forEach { group ->

                        if (group.type == C.TRACK_TYPE_AUDIO) {

                            for (i in 0 until group.length) {

                                val format =
                                    group.getTrackFormat(i)

                                val label =
                                    getLanguageName(format.language)

                                tracks.add(
                                    mapOf(
                                        "id" to id,
                                        "label" to "$label (${format.codecs ?: "AAC"})",
                                        "language" to (
                                            format.language ?: "unknown"
                                        ),
                                        "groupIndex" to i,
                                        "isSelected" to group.isTrackSelected(i)
                                    )
                                )

                                id++
                            }
                        }
                    }

                    result.success(tracks)

                } catch (e: Exception) {

                    Log.e(TAG, "Audio tracks error", e)

                    result.success(
                        emptyList<Map<String, Any>>()
                    )
                }
            }

            // ----------------------------------------------------
            // AVAILABLE TEXT TRACKS
            // ----------------------------------------------------

            "getAvailableTextTracks" -> {

                try {

                    val tracks =
                        mutableListOf<Map<String, Any>>()

                    var id = 0

                    player.currentTracks.groups.forEach { group ->

                        if (group.type == C.TRACK_TYPE_TEXT) {

                            for (i in 0 until group.length) {

                                val format =
                                    group.getTrackFormat(i)

                                val label =
                                    getLanguageName(format.language)

                                tracks.add(
                                    mapOf(
                                        "id" to id,
                                        "label" to "$label (${format.sampleMimeType?.substringAfter("/") ?: "SRT"})",
                                        "language" to (
                                            format.language ?: "unknown"
                                        ),
                                        "groupIndex" to i,
                                        "isSelected" to group.isTrackSelected(i)
                                    )
                                )

                                id++
                            }
                        }
                    }

                    result.success(tracks)

                } catch (e: Exception) {

                    Log.e(TAG, "Text tracks error", e)

                    result.success(
                        emptyList<Map<String, Any>>()
                    )
                }
            }

            // ----------------------------------------------------
            // SELECT AUDIO TRACK
            // ----------------------------------------------------

            "selectAudioTrack" -> {

                try {

                    val id =
                        call.argument<Int>("id") ?: 0

                    val groups =
                        player.currentTracks.groups

                    var currentId = 0

                    var selectedGroup: Tracks.Group? = null

                    var selectedIndex = 0

                    for (group in groups) {

                        if (group.type != C.TRACK_TYPE_AUDIO) {
                            continue
                        }

                        for (i in 0 until group.length) {

                            if (currentId == id) {

                                selectedGroup = group
                                selectedIndex = i

                                break
                            }

                            currentId++
                        }

                        if (selectedGroup != null) break
                    }

                    if (selectedGroup != null) {

                        val override = TrackSelectionOverride(
                            selectedGroup.mediaTrackGroup,
                            listOf(selectedIndex)
                        )

                        val builder =
                            trackSelector.parameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                                .setOverrideForType(override)
                                .setTrackTypeDisabled(
                                    C.TRACK_TYPE_AUDIO,
                                    false
                                )

                        trackSelector.setParameters(
                            builder.build()
                        )

                        result.success(true)

                    } else {

                        result.success(false)
                    }

                } catch (e: Exception) {

                    Log.e(TAG, "Select audio error", e)

                    result.error(
                        "AUDIO_ERROR",
                        e.message,
                        null
                    )
                }
            }

            // ----------------------------------------------------
            // SELECT TEXT TRACK
            // ----------------------------------------------------

            "selectTextTrack" -> {

                try {

                    val id =
                        call.argument<Int>("id") ?: 0

                    val groups =
                        player.currentTracks.groups

                    var currentId = 0

                    var selectedGroup: Tracks.Group? = null

                    var selectedIndex = 0

                    for (group in groups) {

                        if (group.type != C.TRACK_TYPE_TEXT) {
                            continue
                        }

                        for (i in 0 until group.length) {

                            if (currentId == id) {

                                selectedGroup = group
                                selectedIndex = i

                                break
                            }

                            currentId++
                        }

                        if (selectedGroup != null) break
                    }

                    val builder =
                        trackSelector.parameters.buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(
                                C.TRACK_TYPE_TEXT,
                                false
                            )

                    if (selectedGroup != null) {

                        val override = TrackSelectionOverride(
                            selectedGroup.mediaTrackGroup,
                            listOf(selectedIndex)
                        )

                        builder.setOverrideForType(override)

                    } else {

                        builder.setTrackTypeDisabled(
                            C.TRACK_TYPE_TEXT,
                            true
                        )
                    }

                    trackSelector.setParameters(
                        builder.build()
                    )

                    result.success(true)

                } catch (e: Exception) {

                    Log.e(TAG, "Select text error", e)

                    result.error(
                        "SUBTITLE_ERROR",
                        e.message,
                        null
                    )
                }
            }

            // ----------------------------------------------------
            // DISABLE SUBTITLES
            // ----------------------------------------------------

            "disableSubtitles" -> {

                try {

                    val builder =
                        trackSelector.parameters.buildUpon()
                            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                            .setTrackTypeDisabled(
                                C.TRACK_TYPE_TEXT,
                                true
                            )

                    trackSelector.setParameters(
                        builder.build()
                    )

                    result.success(true)

                } catch (e: Exception) {

                    result.error(
                        "SUBTITLE_ERROR",
                        e.message,
                        null
                    )
                }
            }

            // ----------------------------------------------------
            // QUALITY
            // ----------------------------------------------------

            "setQuality" -> {

                try {

                    val quality =
                        call.argument<String>("quality") ?: "Auto"

                    val builder =
                        trackSelector.parameters.buildUpon()

                    if (quality == "Auto") {

                        // Remove SD restriction.
                        builder.clearOverridesOfType(
                            C.TRACK_TYPE_VIDEO
                        )

                        builder.setMinVideoSize(
                            0,
                            0
                        )

                        builder.setMaxVideoSize(
                            Int.MAX_VALUE,
                            Int.MAX_VALUE
                        )

                    } else {

                        val height =
                            quality.removeSuffix("p")
                                .toIntOrNull() ?: 1080

                        builder.setMinVideoSize(
                            0,
                            0
                        )

                        builder.setMaxVideoSize(
                            Int.MAX_VALUE,
                            height
                        )
                    }

                    trackSelector.setParameters(
                        builder.build()
                    )

                    result.success(true)

                } catch (e: Exception) {

                    result.error(
                        "QUALITY_ERROR",
                        e.message,
                        null
                    )
                }
            }

            // ----------------------------------------------------
            // ROTATION
            // ----------------------------------------------------

            "setRotation" -> {
                result.success(true)
            }

            // ----------------------------------------------------
            // AD OVERLAY
            // ----------------------------------------------------

            "adOverlayStarted" -> {

                isAdOverlayShowing = true

                player.pause()

                updateWakelock()

                result.success(true)
            }

            "adOverlayClosed" -> {

                isAdOverlayShowing = false

                updateWakelock()

                result.success(true)
            }

            // ----------------------------------------------------
            // APP BACKGROUND
            // ----------------------------------------------------

            "appBackgrounded" -> {

                isAppInBackground = true

                player.pause()

                updateWakelock()

                result.success(true)
            }

            "appForegrounded" -> {

                isAppInBackground = false

                updateWakelock()

                result.success(true)
            }

            // ----------------------------------------------------
            // DISPOSE
            // ----------------------------------------------------

            "dispose" -> {

                releaseAll()

                result.success(true)
            }

            else -> {
                result.notImplemented()
            }
        }
    }

    // ============================================================
    // RELEASE
    // ============================================================

    @Synchronized
    fun releaseAll() {

        releaseWakelock()

        progressHandler.removeCallbacksAndMessages(null)

        retryRunnable?.let {
            handler.removeCallbacks(it)
        }

        seekRunnable?.let {
            handler.removeCallbacks(it)
        }

        retryRunnable = null
        seekRunnable = null

        try {

            detachPlayerView()

        } catch (e: Exception) {

            Log.w(
                TAG,
                "View detach failed: ${e.message}"
            )
        }

        try {

            if (this::player.isInitialized) {

                player.removeListener(
                    proPlayerListener
                )

                player.release()
            }

        } catch (e: Exception) {

            Log.e(
                TAG,
                "Player release failed",
                e
            )
        }

        try {

            simpleCache?.release()

        } catch (e: Exception) {

            Log.e(
                TAG,
                "Cache release failed",
                e
            )
        }

        simpleCache = null

        currentSource = null

        retryCount = 0
        lastFailedSource = null
        isRetrying = false
        headerStrategyLevel = 0

        isAppInBackground = false
        isAdOverlayShowing = false

        seekSuppressBuffering = false

        isMuted = false
        preMuteVolume = -1

        playerView = null

        isInitialized = false

        Log.d(
            TAG,
            "Native player released"
        )
    }

    // ============================================================
    // EVENT SENDER
    // ============================================================

    private fun sendEvent(
        method: String,
        arguments: Any
    ) {

        if (
            !isInitialized ||
            !::channel.isInitialized
        ) {
            return
        }

        handler.post {

            try {

                if (isInitialized) {
                    channel.invokeMethod(
                        method,
                        arguments
                    )
                }

            } catch (e: Exception) {

                Log.w(
                    TAG,
                    "Event delivery failed: ${e.message}"
                )
            }
        }
    }
}