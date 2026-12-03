package vn.io.vouy.app.media

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.PlaybackUiState

class AudioPlayerController(
    private val context: Context,
    private val onPlaybackError: (trackId: String, title: String, wasLocalFile: Boolean, fallbackAttempted: Boolean) -> Unit = { _, _, _, _ -> }
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var tickerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var sleepEndTimeMs: Long = 0L
    private var pendingAction: (() -> Unit)? = null
    private var currentTracksMap: Map<String, AudioTrack> = emptyMap()
    private val retriedRemoteIds = mutableSetOf<String>()

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    fun connect() {
        if (controllerFuture != null) return
        val token = SessionToken(context, ComponentName(context, VouyAudioService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val mc = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = mc
            mc.addListener(playerListener)
            publishState()
            startTickerIfNeeded()
            pendingAction?.invoke()
            pendingAction = null
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        tickerJob?.cancel()
        sleepTimerJob?.cancel()
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
    }

    fun getCurrentTrackModel(): AudioTrack? {
        val id = _state.value.trackId
        if (id.isBlank()) return null
        return currentTracksMap[id] ?: VouyApplication.instance.database.getTrack(id)
    }

    fun playPlaylist(tracks: List<AudioTrack>, startIndex: Int = 0, forceRemoteForId: String? = null) {
        if (tracks.isEmpty()) return
        currentTracksMap = tracks.associateBy { it.id }
        if (forceRemoteForId == null) retriedRemoteIds.clear()

        val action: () -> Unit = playBlock@{
            val mc = controller ?: return@playBlock
            scope.launch {
                val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
                val (items, startPosMs) = withContext(Dispatchers.IO) {
                    val repo = VouyApplication.instance.downloadRepository
                    val db = VouyApplication.instance.database
                    val builtItems = tracks.map { track ->
                        val localUri = if (forceRemoteForId == track.id) null else repo.resolvePlayableLocalUri(track.id)
                        val uri = localUri ?: Uri.parse(track.remoteUrl)
                        val extras = Bundle().apply {
                            putBoolean("is_offline", localUri != null)
                            putString("category_name", track.categoryName)
                            putString("remote_url", track.remoteUrl)
                        }
                        val metadata = MediaMetadata.Builder()
                            .setTitle(track.title)
                            .setArtist(track.categoryName.ifBlank { "Radio Vô Úy" })
                            .setAlbumTitle("Radio Vô Úy Blog")
                            .setArtworkUri(Uri.parse("https://vouy.io.vn/logo.png"))
                            .setExtras(extras)
                            .build()

                        MediaItem.Builder()
                            .setMediaId(track.id)
                            .setUri(uri)
                            .setMediaMetadata(metadata)
                            .build()
                    }
                    val (savedPos, savedDur) = db.getPlaybackPositionInfo(tracks[safeIndex].id)
                    // Bug 2 fix: Chỉ phát tiếp nếu vị trí còn cách cuối bài > 15 giây; nếu đã nghe hết -> phát từ 0
                    val safeResume = if (savedPos > 4_000L && (savedDur <= 0L || savedPos < savedDur - 15_000L)) {
                        savedPos
                    } else {
                        if (savedPos > 0L) db.savePlaybackPosition(tracks[safeIndex].id, 0L, savedDur)
                        0L
                    }
                    Pair(builtItems, safeResume)
                }

                mc.volume = 1.0f
                mc.setMediaItems(items, safeIndex, startPosMs)
                mc.prepare()
                mc.play()
                publishState()
                startTickerIfNeeded()
            }
        }

        if (controller != null) {
            action()
        } else {
            pendingAction = action
            connect()
        }
    }

    // Bug 2 fix: xử lý đúng STATE_ENDED (seekTo(0) rồi play) và STATE_IDLE (prepare() rồi play)
    fun togglePlayPause() {
        val mc = controller ?: return
        if (mc.isPlaying) {
            mc.pause()
        } else {
            mc.volume = 1.0f
            when (mc.playbackState) {
                Player.STATE_ENDED -> {
                    mc.seekTo(0L)
                    mc.play()
                }
                Player.STATE_IDLE -> {
                    mc.prepare()
                    mc.play()
                }
                else -> mc.play()
            }
        }
        publishState()
        startTickerIfNeeded()
    }

    fun pausePlayback() {
        controller?.let {
            if (it.isPlaying) {
                it.pause()
                publishState()
            }
        }
    }

    fun seekNext() {
        controller?.let { if (it.hasNextMediaItem()) it.seekToNextMediaItem() }
    }

    fun seekPrev() {
        controller?.let {
            if (it.currentPosition > 4_000L) it.seekTo(0L)
            else if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem()
            else it.seekTo(0L)
        }
    }

    fun seekBy(deltaMs: Long) {
        controller?.let {
            val dur = it.duration.coerceAtLeast(0L)
            val target = (it.currentPosition + deltaMs).coerceAtLeast(0L)
            it.seekTo(if (dur > 0L) target.coerceAtMost(dur) else target)
            publishState()
        }
    }

    fun seekTo(positionMs: Long) {
        controller?.let {
            val dur = it.duration.coerceAtLeast(0L)
            val safePos = positionMs.coerceAtLeast(0L)
            it.seekTo(if (dur > 0L) safePos.coerceAtMost(dur) else safePos)
            publishState()
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        controller?.setPlaybackSpeed(speed.coerceIn(0.5f, 2.0f))
        publishState()
    }

    fun stopPlayback() {
        cancelSleepTimer()
        controller?.let {
            saveCurrentPositionAsync(it)
            it.stop()
            it.clearMediaItems()
        }
        publishState()
    }

    fun setSleepTimerMinutes(minutes: Int) {
        cancelSleepTimer()
        if (minutes <= 0) {
            publishState()
            return
        }
        sleepEndTimeMs = System.currentTimeMillis() + minutes * 60_000L
        sleepTimerJob = scope.launch {
            while (isActive) {
                val remaining = sleepEndTimeMs - System.currentTimeMillis()
                if (remaining <= 0L) {
                    controller?.pause()
                    controller?.volume = 1.0f
                    sleepEndTimeMs = 0L
                    publishState()
                    break
                }
                if (remaining in 1L..5000L) {
                    controller?.volume = (remaining / 5000f).coerceIn(0.05f, 1.0f)
                }
                publishState()
                delay(1000L)
            }
        }
        publishState()
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepEndTimeMs = 0L
        controller?.volume = 1.0f
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            publishState()
            startTickerIfNeeded()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            publishState()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                // Tự reset vị trí đã nghe về 0 khi kết thúc bài (đọc MediaController trên Main thread trước khi vào IO)
                val mc = controller
                val id = mc?.currentMediaItem?.mediaId.orEmpty()
                val dur = mc?.duration?.coerceAtLeast(0L) ?: 0L
                if (id.isNotBlank()) {
                    scope.launch(Dispatchers.IO) {
                        VouyApplication.instance.database.savePlaybackPosition(id, 0L, dur)
                    }
                }
            }
            publishState()
        }

        // Bug 2 fix: Bắt mọi lỗi đọc file cũ / file hỏng -> tự chuyển sang phát trực tuyến dự phòng + báo người dùng
        override fun onPlayerError(error: PlaybackException) {
            val mc = controller ?: return
            val item = mc.currentMediaItem ?: return
            val trackId = item.mediaId
            val meta = item.mediaMetadata
            val title = meta.title?.toString().orEmpty().ifBlank { "Pháp Thoại" }
            val wasOffline = meta.extras?.getBoolean("is_offline", false) ?: false
            val remoteUrl = meta.extras?.getString("remote_url").orEmpty()

            if (wasOffline && remoteUrl.isNotBlank() && retriedRemoteIds.add(trackId)) {
                val track = getCurrentTrackModel() ?: AudioTrack(
                    id = trackId,
                    title = title,
                    categoryName = meta.artist?.toString().orEmpty(),
                    remoteUrl = remoteUrl
                )
                onPlaybackError(trackId, title, true, true)
                playPlaylist(listOf(track), 0, forceRemoteForId = trackId)
            } else {
                onPlaybackError(trackId, title, wasOffline, false)
                publishState()
            }
        }
    }

    private fun startTickerIfNeeded() {
        val mc = controller ?: return
        if (mc.isPlaying) {
            if (tickerJob?.isActive == true) return
            tickerJob = scope.launch {
                var saveTick = 0
                while (isActive && controller?.isPlaying == true) {
                    publishState()
                    saveTick++
                    if (saveTick % 10 == 0) {
                        controller?.let { saveCurrentPositionAsync(it) }
                    }
                    delay(500L)
                }
            }
        } else {
            tickerJob?.cancel()
            tickerJob = null
        }
    }

    private fun saveCurrentPositionAsync(mc: MediaController) {
        val id = mc.currentMediaItem?.mediaId ?: return
        val pos = mc.currentPosition.coerceAtLeast(0L)
        val dur = mc.duration.coerceAtLeast(0L)
        if (id.isNotBlank() && pos > 2000L) {
            scope.launch(Dispatchers.IO) {
                VouyApplication.instance.database.savePlaybackPosition(id, pos, dur)
            }
        }
    }

    private fun publishState() {
        val mc = controller
        val item = mc?.currentMediaItem
        if (mc == null || item == null) {
            _state.value = PlaybackUiState()
            return
        }
        val meta = item.mediaMetadata
        val remainingSleep = if (sleepEndTimeMs > 0L) (sleepEndTimeMs - System.currentTimeMillis()).coerceAtLeast(0L) else 0L
        _state.value = PlaybackUiState(
            hasTrack = true,
            isPlaying = mc.isPlaying,
            trackId = item.mediaId,
            title = meta.title?.toString().orEmpty().ifBlank { "Radio Vô Úy" },
            categoryName = meta.extras?.getString("category_name") ?: meta.artist?.toString().orEmpty().ifBlank { "Radio Vô Úy" },
            currentPositionMs = mc.currentPosition.coerceAtLeast(0L),
            durationMs = mc.duration.coerceAtLeast(0L),
            playbackSpeed = mc.playbackParameters.speed,
            sleepTimerRemainingMs = remainingSleep,
            isOfflineSource = meta.extras?.getBoolean("is_offline", false) ?: false
        )
    }
}
