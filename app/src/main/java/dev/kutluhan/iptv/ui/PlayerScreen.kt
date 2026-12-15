package dev.kutluhan.iptv.ui

import android.content.Context
import android.os.SystemClock
import android.view.ViewGroup
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusProperties
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import dev.kutluhan.iptv.data.Http
import dev.kutluhan.iptv.data.PlayItem
import kotlinx.coroutines.delay
import java.util.Locale
import dev.kutluhan.iptv.data.PlayerMode
import dev.kutluhan.iptv.data.FavKeys

private const val ZAP_SETTLE_MS = 400L

internal fun buildPlayer(context: Context, mode: PlayerMode, light: Boolean = false): ExoPlayer {
    val http = OkHttpDataSource.Factory(Http.client)
    val extractors = DefaultExtractorsFactory()
        .setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        )
        .setConstantBitrateSeekingEnabled(true)
    val mediaSources = DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http), extractors)
    val renderers = DefaultRenderersFactory(context)
        .setEnableDecoderFallback(true)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
    // Tunneling hands frames straight to the TV chip, which paces 50fps on the 60Hz panel far
    // more evenly than app-side rendering. ExoPlayer falls back on its own when a stream's
    // codecs don't support it.
    val trackSelector = DefaultTrackSelector(context).apply {
        setParameters(buildUponParameters().setTunnelingEnabled(mode == PlayerMode.TUNNELED))
    }
    return ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(mediaSources)
        .setTrackSelector(trackSelector)
        .apply {
            // The channel preview runs next to the menus on a TV with little free RAM: keep its buffer small.
            if (light) setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1500, 4000, 500, 1000).build())
        }
        .build()
        .apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage("tr")
                .setPreferredTextLanguage("tr")
                .build()
            // The panel only runs at 60Hz, so don't ask it to switch for 50fps content.
            videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
        }
}

internal fun mediaItemFor(item: PlayItem): MediaItem {
    val path = item.url.lowercase(Locale.ROOT).substringBefore('?')
    return MediaItem.Builder()
        .setUri(item.url)
        .apply { if (path.endsWith(".m3u8") || path.contains("/hls/")) setMimeType(MimeTypes.APPLICATION_M3U8) }
        .build()
}

private val parsingErrors = setOf(
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
)

private fun describe(e: PlaybackException, live: Boolean): String = when (e.errorCode) {
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Sunucu yayını reddetti (HTTP hatası). Hesabınızda aynı anda izleme sınırı dolmuş olabilir."
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Bağlantı kurulamadı. İnternetinizi kontrol edin."
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
        if (live) "Yayın formatı okunamadı. Ayarlardan canlı yayın formatını değiştirmeyi deneyin."
        else "Bu dosya okunamadı. Sunucu video yerine başka bir şey gönderdi ya da dosya bozuk."
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "Bu TV yayının kodekini desteklemiyor."
    else -> "Oynatılamadı: ${e.errorCodeName}"
}

private fun formatTime(ms: Long): String {
    if (ms <= 0 || ms == C.TIME_UNSET) return "0:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

@Composable
fun PlayerScreen(vm: AppViewModel, items: List<PlayItem>, startIndex: Int, onIndexChange: (Int) -> Unit) {
    val context = LocalContext.current
    val player = remember { buildPlayer(context, vm.playerMode) }
    var index by remember { mutableIntStateOf(startIndex.coerceIn(0, items.lastIndex)) }
    val item = items[index]
    val currentItem by rememberUpdatedState(item)
    val currentIndex by rememberUpdatedState(index)

    var error by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var playing by remember { mutableStateOf(false) }
    var overlay by remember { mutableStateOf(true) }
    var overlayTick by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var retries by remember { mutableIntStateOf(0) }
    var digits by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    var tracks by remember { mutableStateOf(Tracks.EMPTY) }
    var trackMenu by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var centerLongFired by remember { mutableStateOf(false) }
    var closeArmed by remember { mutableStateOf(false) }
    var probeUrl by remember { mutableStateOf<String?>(null) }
    var probeResult by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(probeUrl) {
        val url = probeUrl ?: return@LaunchedEffect
        probeResult = null
        val result = Http.probe(url)
        val ext = url.substringBefore('?').substringAfterLast('.', "?")
        android.util.Log.w("IPTV-VOD", "playback failed for .$ext: $result")
        probeResult = result
        // This provider answers an empty web page instead of the file when it won't serve it.
        if (result.startsWith("HTTP 200") && result.contains("text/html")) {
            error = "Sağlayıcı bu içeriği şu an göndermiyor (video yerine boş sayfa geldi). " +
                "Başka bir uygulamada da açılmıyorsa sorun sağlayıcıda."
        }
    }

    fun closeTrackMenu() {
        trackMenu = false
    }

    // Focus has to come back to the player once the menu is gone; requesting it while the menu
    // is still composed loses it, and the remote then does nothing.
    LaunchedEffect(trackMenu) {
        if (!trackMenu) {
            delay(50)
            runCatching { focus.requestFocus() }
        }
    }

    BackHandler(enabled = trackMenu) { closeTrackMenu() }

    fun showOverlay() {
        overlay = true
        overlayTick++
    }

    fun goTo(newIndex: Int) {
        if (items.isEmpty()) return
        index = ((newIndex % items.size) + items.size) % items.size
        onIndexChange(index)
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY) error = null
                if (state == Player.STATE_ENDED && !currentItem.isLive && currentIndex < items.lastIndex) {
                    goTo(currentIndex + 1)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                if (isPlaying) retries = 0
            }

            override fun onTracksChanged(newTracks: Tracks) {
                tracks = newTracks
            }

            override fun onPlayerError(e: PlaybackException) {
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player.seekToDefaultPosition()
                    player.prepare()
                    return
                }
                error = describe(e, currentItem.isLive)
                // For files the player can't read, show what the server really answered.
                if (!currentItem.isLive && e.errorCode in parsingErrors) probeUrl = currentItem.url
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    // Leaving the app (Home, input switch) must silence it. Live streams are stopped outright so
    // the provider connection is freed too, then picked up again at the live edge on return.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, player) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    player.pause()
                    if (currentItem.isLive) player.stop()
                }
                Lifecycle.Event.ON_RESUME -> if (currentItem.isLive && player.playbackState == Player.STATE_IDLE) {
                    player.seekToDefaultPosition()
                    player.prepare()
                    player.play()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // While the remote keeps zapping, only the channel it stops on is opened: opening and tearing
    // down a hardware decoder for every channel passed over made the remote lag behind.
    val lastZap = remember { longArrayOf(0L) }
    LaunchedEffect(index) {
        error = null
        retries = 0
        showOverlay()
        val now = SystemClock.uptimeMillis()
        val rapid = now - lastZap[0] < ZAP_SETTLE_MS * 2
        lastZap[0] = now
        if (rapid) delay(ZAP_SETTLE_MS)
        player.setMediaItem(mediaItemFor(item))
        player.prepare()
        player.playWhenReady = true
        item.channel?.let { vm.loadEpg(it) }
    }

    // Live streams drop now and then; quietly reconnect a few times before giving up.
    LaunchedEffect(error) {
        if (error != null && currentItem.isLive && retries < 3) {
            delay(2000)
            retries++
            error = null
            player.prepare()
            player.playWhenReady = true
        }
    }

    LaunchedEffect(overlayTick, playing, error) {
        if (playing && error == null) {
            delay(5000)
            overlay = false
        }
    }

    LaunchedEffect(overlay, index) {
        while (overlay) {
            position = player.currentPosition
            duration = player.duration
            delay(500)
        }
    }

    // Typing a channel number with the remote jumps to it.
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        delay(1500)
        val number = digits.toIntOrNull()
        val target = items.indexOfFirst { it.channel?.number == number }
        if (target >= 0) goTo(target)
        digits = ""
    }

    LaunchedEffect(Unit) {
        delay(50)
        runCatching { focus.requestFocus() }
    }

    LaunchedEffect(notice) {
        if (notice != null) {
            delay(2000)
            notice = null
        }
    }

    fun toggleFavorite() {
        val ch = currentItem.channel ?: return
        val key = FavKeys.live(ch.id)
        vm.toggleFavorite(key)
        notice = if (vm.isFavorite(key)) "★ Favorilere eklendi" else "Favorilerden çıkarıldı"
        showOverlay()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            // Back (and the audio/menu key again) closes the track menu wherever focus is. Compose
            // would otherwise use Back to try moving focus out of the menu, which the menu refuses,
            // so the key got swallowed and the menu could never be closed. It closes on key-up so
            // the same press doesn't also leave the player.
            .onPreviewKeyEvent { event ->
                if (!trackMenu) return@onPreviewKeyEvent false
                val code = event.nativeKeyEvent.keyCode
                val closes = event.key == Key.Back || code == AndroidKeyEvent.KEYCODE_MENU ||
                    code == AndroidKeyEvent.KEYCODE_CAPTIONS || code == AndroidKeyEvent.KEYCODE_MEDIA_AUDIO_TRACK
                if (!closes) return@onPreviewKeyEvent false
                // Only a press that started while the menu was open closes it; otherwise the
                // key-up of the very press that opened the menu would shut it straight away.
                if (event.type == KeyEventType.KeyDown) closeArmed = true
                else if (event.type == KeyEventType.KeyUp && closeArmed) {
                    closeArmed = false
                    closeTrackMenu()
                }
                true
            }
            .onKeyEvent { event ->
                // While the track menu is open, let D-pad keys move focus inside it.
                if (trackMenu) return@onKeyEvent false
                val isCenter = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                // OK acts on release so that holding it can toggle the channel as a favorite instead.
                if (isCenter && currentItem.isLive && error == null) {
                    if (event.type == KeyEventType.KeyDown) {
                        if (event.nativeKeyEvent.repeatCount == 0) {
                            centerLongFired = false
                        } else if (!centerLongFired && event.nativeKeyEvent.isLongPress) {
                            centerLongFired = true
                            toggleFavorite()
                        }
                    } else if (event.type == KeyEventType.KeyUp && !centerLongFired) {
                        if (overlay) overlay = false else showOverlay()
                    }
                    return@onKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val code = event.nativeKeyEvent.keyCode
                if (code == AndroidKeyEvent.KEYCODE_MENU || code == AndroidKeyEvent.KEYCODE_CAPTIONS ||
                    code == AndroidKeyEvent.KEYCODE_MEDIA_AUDIO_TRACK
                ) {
                    trackMenu = true
                    return@onKeyEvent true
                }
                val live = currentItem.isLive
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        when {
                            error != null -> {
                                error = null
                                retries = 0
                                player.prepare()
                                player.playWhenReady = true
                            }
                            live -> if (overlay) overlay = false else showOverlay()
                            else -> {
                                if (player.isPlaying) player.pause() else player.play()
                                showOverlay()
                            }
                        }
                        true
                    }
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> {
                        if (player.isPlaying) player.pause() else player.play()
                        showOverlay()
                        true
                    }
                    Key.DirectionUp -> {
                        if (live) {
                            goTo(currentIndex - 1)
                        } else {
                            trackMenu = true
                        }
                        true
                    }
                    Key.DirectionDown -> {
                        if (live) goTo(currentIndex + 1) else showOverlay()
                        true
                    }
                    Key.ChannelUp, Key.MediaNext -> {
                        goTo(currentIndex + 1)
                        true
                    }
                    Key.ChannelDown, Key.MediaPrevious -> {
                        goTo(currentIndex - 1)
                        true
                    }
                    Key.DirectionLeft, Key.MediaRewind -> {
                        if (!live) player.seekTo((player.currentPosition - if (event.key == Key.MediaRewind) 60_000 else 10_000).coerceAtLeast(0))
                        showOverlay()
                        true
                    }
                    Key.DirectionRight, Key.MediaFastForward -> {
                        if (!live) player.seekTo(player.currentPosition + if (event.key == Key.MediaFastForward) 60_000 else 10_000)
                        showOverlay()
                        true
                    }
                    else -> {
                        val digit = digitOf(event.key)
                        if (digit != null && live) {
                            digits = (digits + digit).takeLast(5)
                            true
                        } else {
                            false
                        }
                    }
                }
            }
            .focusable(),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    keepScreenOn = true
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    this.player = player
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (buffering && error == null) {
            Text(
                "Yükleniyor...",
                color = Color.White,
                fontSize = 18.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }

        if (digits.isNotEmpty()) {
            Text(
                digits,
                color = Color.White,
                fontSize = 40.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 18.dp, vertical = 6.dp),
            )
        }

        if (error != null) {
            Column(
                Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.8f))
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(item.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(error!!, color = Palette.error, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                probeResult?.let {
                    Text(it, color = Palette.textDim, fontSize = 12.sp, maxLines = 2)
                    Spacer(Modifier.height(8.dp))
                }
                Text("OK: tekrar dene   ·   Geri: çık", color = Palette.textDim, fontSize = 13.sp)
            }
        }

        if (notice != null) {
            Text(
                notice!!,
                color = Color.White,
                fontSize = 18.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.75f))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }

        if ((overlay || !playing) && !trackMenu) {
            InfoOverlay(vm, item, index, items.size, position, duration, playing, Modifier.align(Alignment.BottomCenter))
        }

        if (trackMenu) {
            TrackMenu(
                player = player,
                tracks = tracks,
                modifier = Modifier.align(Alignment.CenterEnd),
                onDone = { closeTrackMenu() },
            )
        }
    }
}

private fun digitOf(key: Key): Int? = when (key) {
    Key.Zero, Key.NumPad0 -> 0
    Key.One, Key.NumPad1 -> 1
    Key.Two, Key.NumPad2 -> 2
    Key.Three, Key.NumPad3 -> 3
    Key.Four, Key.NumPad4 -> 4
    Key.Five, Key.NumPad5 -> 5
    Key.Six, Key.NumPad6 -> 6
    Key.Seven, Key.NumPad7 -> 7
    Key.Eight, Key.NumPad8 -> 8
    Key.Nine, Key.NumPad9 -> 9
    else -> null
}

@Composable
private fun InfoOverlay(
    vm: AppViewModel,
    item: PlayItem,
    index: Int,
    count: Int,
    position: Long,
    duration: Long,
    playing: Boolean,
    modifier: Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f))))
            .padding(start = 40.dp, end = 40.dp, top = 60.dp, bottom = 28.dp),
    ) {
        val channel = item.channel
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (channel?.logo != null) {
                AsyncImage(
                    model = channel.logo,
                    contentDescription = null,
                    modifier = Modifier.size(width = 90.dp, height = 52.dp),
                    contentScale = ContentScale.Fit,
                )
                Spacer(Modifier.width(16.dp))
            }
            Column(Modifier.weight(1f)) {
                val number = channel?.number?.takeIf { it > 0 }?.let { "$it  " } ?: ""
                val star = if (channel != null && vm.isFavorite(FavKeys.live(channel.id))) "  ★" else ""
                Text(number + item.title + star, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (count > 1) {
                    Text("${index + 1} / $count", color = Palette.textDim, fontSize = 13.sp)
                }
            }
            if (!playing) {
                Text("Duraklatıldı", color = Palette.textDim, fontSize = 16.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (item.isLive && channel != null) {
            val programs = vm.epg[channel.id].orEmpty()
            val now = programs.firstOrNull { it.isNow() }
            val next = programs.firstOrNull { it.start >= (now?.end ?: System.currentTimeMillis()) }
            if (now != null) {
                Text("${now.timeRange()}  ${now.title}", color = Color.White, fontSize = 16.sp, maxLines = 1)
                val progress = ((System.currentTimeMillis() - now.start).toFloat() / (now.end - now.start)).coerceIn(0f, 1f)
                ProgressLine(progress, Modifier.padding(vertical = 6.dp))
            }
            if (next != null) {
                Text("Sonra: ${next.timeRange()}  ${next.title}", color = Palette.textDim, fontSize = 14.sp, maxLines = 1)
            }
            Text("▲▼ kanal değiştir   ·   rakamlar: kanal numarası   ·   OK: bilgiyi gizle   ·   OK basılı tut: favori", color = Palette.textDim, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        } else if (!item.isLive) {
            val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            ProgressLine(progress)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Text(formatTime(position), color = Color.White, fontSize = 14.sp)
                Spacer(Modifier.weight(1f))
                Text(formatTime(duration), color = Color.White, fontSize = 14.sp)
            }
            Text("OK: oynat/duraklat   ·   ◀▶ 10 sn   ·   ⏪⏩ 1 dk   ·   ▲ ses ve altyazı", color = Palette.textDim, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

private class TrackOption(val label: String, val selected: Boolean, val select: () -> Unit)

private fun languageName(code: String?): String? {
    if (code.isNullOrBlank() || code == "und") return null
    val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale("tr"))
    return name.ifBlank { code }.replaceFirstChar { it.titlecase(Locale("tr")) }
}

private fun trackLabel(format: Format, type: Int, n: Int): String {
    val parts = mutableListOf<String>()
    (format.label ?: languageName(format.language))?.let { parts += it }
    if (type == C.TRACK_TYPE_AUDIO) {
        when {
            format.channelCount >= 6 -> parts += "5.1"
            format.channelCount == 2 -> parts += "Stereo"
        }
    }
    if (format.selectionFlags and C.SELECTION_FLAG_FORCED != 0) parts += "zorunlu"
    return if (parts.isEmpty()) "Parça $n" else parts.joinToString(" · ")
}

private fun optionsFor(player: ExoPlayer, tracks: Tracks, type: Int): List<TrackOption> {
    val out = ArrayList<TrackOption>()
    var n = 0
    tracks.groups.filter { it.type == type }.forEach { group ->
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            n++
            val format = group.getTrackFormat(i)
            out += TrackOption(trackLabel(format, type, n), group.isTrackSelected(i)) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(type, false)
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                    .build()
            }
        }
    }
    return out
}

@Composable
private fun TrackMenu(player: ExoPlayer, tracks: Tracks, modifier: Modifier, onDone: () -> Unit) {
    val audio = optionsFor(player, tracks, C.TRACK_TYPE_AUDIO)
    val text = optionsFor(player, tracks, C.TRACK_TYPE_TEXT)
    val textOff = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) ||
        text.none { it.selected }
    val firstItem = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(50)
        runCatching { firstItem.requestFocus() }
    }
    Column(
        modifier
            .width(340.dp)
            .fillMaxHeight()
            .background(Color.Black.copy(alpha = 0.88f))
            .padding(20.dp)
            // Keep D-pad focus inside the menu; it stays open until Back.
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .verticalScroll(rememberScrollState()),
    ) {
        Text("Ses", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        if (audio.isEmpty()) {
            Text("Ses parçası bilgisi yok", color = Palette.textDim, fontSize = 14.sp, modifier = Modifier.padding(vertical = 6.dp))
        }
        audio.forEachIndexed { i, o ->
            TvRow(
                text = (if (o.selected) "✓ " else "") + o.label,
                selected = o.selected,
                modifier = if (i == 0) Modifier.focusRequester(firstItem) else Modifier,
                onClick = {
                    o.select()
                },
            )
        }
        Spacer(Modifier.height(16.dp))
        Text("Altyazı", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        TvRow(
            text = (if (textOff) "✓ " else "") + "Kapalı",
            selected = textOff,
            modifier = if (audio.isEmpty()) Modifier.focusRequester(firstItem) else Modifier,
            onClick = {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            },
        )
        if (text.isEmpty()) {
            Text("Bu yayında altyazı yok", color = Palette.textDim, fontSize = 14.sp, modifier = Modifier.padding(vertical = 6.dp))
        }
        text.forEach { o ->
            TvRow(
                text = (if (o.selected && !textOff) "✓ " else "") + o.label,
                selected = o.selected && !textOff,
                onClick = {
                    o.select()
                },
            )
        }
        Spacer(Modifier.height(12.dp))
        Text("Geri: kapat", color = Palette.textDim, fontSize = 12.sp)
    }
}
