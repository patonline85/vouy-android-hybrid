package vn.io.vouy.app.media

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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

class AudioPlayerController(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var tickerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var sleepEndTimeMs: Long = 0L
    private var pendingAction: (() -> Unit)? = null
    private var currentTracksMap: Map<String, AudioTrack> = emptyMap()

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
        return currentTracksMap[id]
    }

    // B25: Tra cứu SQLite & File trên Dispatchers.IO rồi mới nạp MediaController trên Main
    fun playPlaylist(tracks: List<AudioTrack>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        currentTracksMap = tracks.associateBy { it.id }

        val action: () -> Unit = playBlock@{
            val mc = controller ?: return@playBlock
            scope.launch {
                val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
                val (items, resumePos) = withContext(Dispatchers.IO) {
                    val repo = VouyApplication.instance.downloadRepository
                    val db = VouyApplication.instance.database
                    val builtItems = tracks.map { track ->
                        val localFile = repo.getCompletedLocalFile(track.id)
                        val uri = if (localFile != null) Uri.fromFile(localFile) else Uri.parse(track.remoteUrl)
                        val extras = Bundle().apply {
                            putBoolean("is_offline", localFile != null)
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
                    val savedPos = db.getPlaybackPosition(tracks[safeIndex].id)
                    Pair(builtItems, savedPos)
                }

                mc.volume = 1.0f
                mc.setMediaItems(items, safeIndex, if (resumePos > 4000L) resumePos else 0L)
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

    fun togglePlayPause() {
        val mc = controller ?: return
        if (mc.isPlaying) {
            mc.pause()
        } else {
            mc.volume = 1.0f
            mc.play()
        }
        publishState()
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
            if (it.hasPreviousMediaItem()) it.seekToPreviousMediaItem()
            else it.seekTo(0L)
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
            publishState()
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
