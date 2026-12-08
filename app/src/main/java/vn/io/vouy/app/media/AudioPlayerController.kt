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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.PlaybackUiState
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class AudioPlayerController(
    private val context: Context,
    private val onPlaybackError: (trackId: String, title: String, wasLocalFile: Boolean, fallbackAttempted: Boolean) -> Unit = { _, _, _, _ -> }
) {

    enum class QueueMode {
        LATEST_9,
        CATEGORY,
        OFFLINE_ONLY
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var tickerJob: Job? = null
    private var sleepTimerObserverJob: Job? = null
    private var continuationJob: Job? = null
    private var pendingAction: (() -> Unit)? = null
    private val currentTracksMap = ConcurrentHashMap<String, AudioTrack>()
    private val retriedRemoteIds = mutableSetOf<String>()
    private val playSessionGen = AtomicLong(0L)

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    fun connect() {
        startSleepTimerObserverIfNeeded()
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
        sleepTimerObserverJob?.cancel()
        sleepTimerObserverJob = null
        continuationJob?.cancel()
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
    }

    private fun startSleepTimerObserverIfNeeded() {
        if (sleepTimerObserverJob?.isActive == true) return
        sleepTimerObserverJob = scope.launch {
            VouyAudioService.sleepEndTimeMs.collectLatest { endMs ->
                publishState()
                if (endMs > 0L) {
                    while (isActive && VouyAudioService.sleepEndTimeMs.value > 0L) {
                        publishState()
                        delay(1_000L)
                    }
                    publishState()
                }
            }
        }
    }

    fun getCurrentTrackModel(): AudioTrack? {
        val id = _state.value.trackId
        if (id.isBlank()) return null
        return currentTracksMap[id] ?: VouyApplication.instance.database.getTrack(id)
    }

    private fun buildMediaItem(
        track: AudioTrack,
        forceRemoteForId: String? = null,
        isLatestPrefix: Boolean = false,
        isContinuationEntry: Boolean = false
    ): MediaItem {
        val repo = VouyApplication.instance.downloadRepository
        val localUri = if (forceRemoteForId == track.id) null else repo.resolvePlayableLocalUri(track.id)
        val uri = localUri ?: Uri.parse(track.remoteUrl)
        val extras = Bundle().apply {
            putBoolean("is_offline", localUri != null)
            putString("category_name", track.categoryName)
            putString("category", track.category)
            putString("remote_url", track.remoteUrl)
            putBoolean(VouyAudioService.EXTRA_IS_LATEST_PREFIX, isLatestPrefix)
            putBoolean(VouyAudioService.EXTRA_IS_CONTINUATION_ENTRY, isContinuationEntry)
        }
        val artworkBytes = VouyNotificationArtwork.getArtworkBytes(context)
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.categoryName.ifBlank { "Radio Vô Úy" })
            .setAlbumTitle("Radio Vô Úy Blog")
            .setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            .setExtras(extras)
            .build()

        return MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    fun playPlaylist(
        tracks: List<AudioTrack>,
        startIndex: Int = 0,
        forceRemoteForId: String? = null,
        queueMode: QueueMode = QueueMode.CATEGORY
    ) {
        if (tracks.isEmpty()) return
        val sessionGen = playSessionGen.incrementAndGet()
        continuationJob?.cancel()
        currentTracksMap.clear()
        tracks.forEach { currentTracksMap[it.id] = it }
        if (forceRemoteForId == null) retriedRemoteIds.clear()

        val action: () -> Unit = playBlock@{
            val mc = controller ?: return@playBlock
            scope.launch {
                val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
                val isLatestMode = queueMode == QueueMode.LATEST_9
                val (items, startPosMs) = withContext(Dispatchers.IO) {
                    val db = VouyApplication.instance.database
                    val builtItems = tracks.map { track ->
                        buildMediaItem(
                            track = track,
                            forceRemoteForId = forceRemoteForId,
                            isLatestPrefix = isLatestMode,
                            isContinuationEntry = false
                        )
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

                if (playSessionGen.get() != sessionGen) return@launch
                mc.volume = 1.0f
                mc.repeatMode = getSavedRepeatMode()
                mc.setMediaItems(items, safeIndex, startPosMs)
                mc.prepare()
                mc.play()
                publishState()
                startTickerIfNeeded()

                // Nếu đang phát danh sách 9 bài mới nhất -> nạp sẵn chuỗi nối tiếp theo danh mục của bài số 9
                // (bỏ qua toàn bộ các bài đã nằm trong 9 bài mới nhất để không bao giờ phát ngược lại danh sách 9 bài)
                if (isLatestMode) {
                    val lastTrack = tracks.lastOrNull()
                    if (lastTrack != null && lastTrack.category.isNotBlank()) {
                        val alreadyPlayedIds = tracks.map { it.id }.toSet()
                        continuationJob = scope.launch {
                            val tailTracks = withContext(Dispatchers.IO) {
                                val catList = PlaylistContinuityHelper.fetchCategoryTracks(lastTrack.category)
                                PlaylistContinuityHelper.buildCategoryContinuationTail(
                                    lastTrackId = lastTrack.id,
                                    categoryTracks = catList,
                                    alreadyPlayedIds = alreadyPlayedIds
                                )
                            }
                            if (tailTracks.isEmpty() || playSessionGen.get() != sessionGen) return@launch
                            val tailItems = withContext(Dispatchers.IO) {
                                tailTracks.mapIndexed { idx, track ->
                                    currentTracksMap[track.id] = track
                                    buildMediaItem(
                                        track = track,
                                        forceRemoteForId = null,
                                        isLatestPrefix = false,
                                        isContinuationEntry = (idx == 0)
                                    )
                                }
                            }
                            if (playSessionGen.get() != sessionGen) return@launch
                            controller?.addMediaItems(tailItems)
                        }
                    }
                }
            }
        }

        if (controller != null) {
            action()
        } else {
            pendingAction = action
            connect()
        }
    }

    /**
     * Phát danh sách Pháp Thoại Đã Tải Về / Playlist riêng với ƯU TIÊN CAO NHẤT:
     *  1. Luôn phát trọn vẹn danh sách bài đã tải về / playlist riêng từ bài đang bấm cho đến bài cuối cùng.
     *  2. CHỈ KHI NÀO ĐÃ PHÁT HẾT bài cuối cùng của playlist đã tải:
     *     - Nếu có mạng (online): tự động nối tiếp sang danh mục CMS của bài cuối cùng đó (bỏ qua bài đã phát ->
     *       thường là bài đầu tiên của danh mục) và lặp vòng liên tục.
     *     - Nếu ngoại tuyến (offline): lặp vòng liên tục ngay trong chính danh sách đã tải về.
     *  3. Tách biệt hoàn toàn với tính năng Hẹn giờ tắt.
     */
    fun playDownloadedPlaylistWithPriority(
        clickedTrack: AudioTrack,
        downloadedPlaylist: List<AudioTrack>,
        isOnline: Boolean
    ) {
        val baseList = if (downloadedPlaylist.any { it.id == clickedTrack.id }) {
            downloadedPlaylist
        } else {
            listOf(clickedTrack) + downloadedPlaylist
        }
        if (baseList.isEmpty()) return

        val startIdx = baseList.indexOfFirst { it.id == clickedTrack.id }.coerceAtLeast(0)
        val sessionGen = playSessionGen.incrementAndGet()
        continuationJob?.cancel()
        currentTracksMap.clear()
        baseList.forEach { currentTracksMap[it.id] = it }
        retriedRemoteIds.clear()

        val action: () -> Unit = playBlock@{
            val mc = controller ?: return@playBlock
            scope.launch {
                val (items, startPosMs) = withContext(Dispatchers.IO) {
                    val db = VouyApplication.instance.database
                    val builtItems = baseList.map { track ->
                        buildMediaItem(
                            track = track,
                            forceRemoteForId = null,
                            isLatestPrefix = isOnline,
                            isContinuationEntry = false
                        )
                    }
                    val (savedPos, savedDur) = db.getPlaybackPositionInfo(baseList[startIdx].id)
                    val safeResume = if (savedPos > 4_000L && (savedDur <= 0L || savedPos < savedDur - 15_000L)) {
                        savedPos
                    } else {
                        if (savedPos > 0L) db.savePlaybackPosition(baseList[startIdx].id, 0L, savedDur)
                        0L
                    }
                    Pair(builtItems, safeResume)
                }

                if (playSessionGen.get() != sessionGen) return@launch
                mc.volume = 1.0f
                mc.repeatMode = getSavedRepeatMode()
                mc.setMediaItems(items, startIdx, startPosMs)
                mc.prepare()
                mc.play()
                publishState()
                startTickerIfNeeded()

                // Chỉ nối thêm đuôi CMS sau bài cuối của playlist đã tải khi có kết nối mạng
                if (isOnline) {
                    val lastTrack = baseList.lastOrNull()
                    if (lastTrack != null) {
                        continuationJob = scope.launch {
                            val tailTracks = withContext(Dispatchers.IO) {
                                val catTracks = if (lastTrack.category.isNotBlank()) {
                                    PlaylistContinuityHelper.fetchCategoryTracks(lastTrack.category)
                                } else {
                                    val latest9 = PlaylistContinuityHelper.fetchLatestNineTracks()
                                    val fallbackCat = latest9.lastOrNull()?.category.orEmpty()
                                    if (fallbackCat.isNotBlank()) PlaylistContinuityHelper.fetchCategoryTracks(fallbackCat) else latest9
                                }
                                PlaylistContinuityHelper.buildPriorityDownloadedPlaylistPlan(
                                    clickedTrack = clickedTrack,
                                    downloadedPlaylist = baseList,
                                    categoryOfLastTrack = catTracks
                                ).continuationTail
                            }
                            if (tailTracks.isEmpty() || playSessionGen.get() != sessionGen) return@launch
                            val tailItems = withContext(Dispatchers.IO) {
                                tailTracks.mapIndexed { idx, track ->
                                    currentTracksMap[track.id] = track
                                    buildMediaItem(
                                        track = track,
                                        forceRemoteForId = null,
                                        isLatestPrefix = false,
                                        isContinuationEntry = (idx == 0)
                                    )
                                }
                            }
                            if (playSessionGen.get() != sessionGen) return@launch
                            controller?.addMediaItems(tailItems)
                        }
                    }
                }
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
        controller?.let {
            if (it.hasNextMediaItem()) {
                it.seekToNextMediaItem()
            } else if (it.mediaItemCount > 0) {
                it.seekTo(0, 0L)
                it.play()
            }
        }
    }

    fun seekPrev() {
        controller?.let {
            val isFirstPrefix = it.currentMediaItemIndex == 0 &&
                it.currentMediaItem?.mediaMetadata?.extras?.getBoolean(VouyAudioService.EXTRA_IS_LATEST_PREFIX, false) == true
            if (it.currentPosition > 4_000L || isFirstPrefix) {
                it.seekTo(0L)
            } else if (it.hasPreviousMediaItem()) {
                it.seekToPreviousMediaItem()
            } else {
                it.seekTo(0L)
            }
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

    fun getSavedRepeatMode(): Int {
        val saved = context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .getInt(VouyAudioService.PREF_REPEAT_MODE, Player.REPEAT_MODE_ALL)
        return if (saved == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_ALL
    }

    fun toggleRepeatMode(): Int {
        val current = controller?.repeatMode
            ?.takeIf { it == Player.REPEAT_MODE_ONE || it == Player.REPEAT_MODE_ALL }
            ?: getSavedRepeatMode()
        val next = if (current == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_ONE
        context.getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .edit()
            .putInt(VouyAudioService.PREF_REPEAT_MODE, next)
            .apply()
        controller?.repeatMode = next
        publishState()
        return next
    }

    fun stopPlayback() {
        controller?.let { mc ->
            saveCurrentPositionAsync(mc)
            mc.sendCustomCommand(VouyAudioService.CMD_STOP_AND_CLOSE, Bundle.EMPTY)
            mc.stop()
            mc.clearMediaItems()
        }
        publishState()
    }

    fun setSleepTimerMinutes(minutes: Int) {
        val args = Bundle().apply {
            putInt(VouyAudioService.EXTRA_SLEEP_MINUTES, minutes.coerceAtLeast(0))
        }
        controller?.sendCustomCommand(VouyAudioService.CMD_SET_SLEEP_TIMER, args)
        publishState()
    }

    fun cancelSleepTimer() {
        setSleepTimerMinutes(0)
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            publishState()
            startTickerIfNeeded()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            publishState()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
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
                    category = meta.extras?.getString("category").orEmpty(),
                    categoryName = meta.artist?.toString().orEmpty(),
                    remoteUrl = remoteUrl
                )
                val curIdx = mc.currentMediaItemIndex
                val isPrefix = meta.extras?.getBoolean(VouyAudioService.EXTRA_IS_LATEST_PREFIX, false) ?: false
                val isEntry = meta.extras?.getBoolean(VouyAudioService.EXTRA_IS_CONTINUATION_ENTRY, false) ?: false
                onPlaybackError(trackId, title, true, true)
                if (curIdx >= 0 && curIdx < mc.mediaItemCount) {
                    val remoteItem = buildMediaItem(
                        track = track,
                        forceRemoteForId = trackId,
                        isLatestPrefix = isPrefix,
                        isContinuationEntry = isEntry
                    )
                    mc.replaceMediaItem(curIdx, remoteItem)
                    mc.prepare()
                    mc.play()
                    publishState()
                } else {
                    playPlaylist(listOf(track), 0, forceRemoteForId = trackId)
                }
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
        val endMs = VouyAudioService.sleepEndTimeMs.value
        val remainingSleep = if (endMs > 0L) (endMs - System.currentTimeMillis()).coerceAtLeast(0L) else 0L
        val currentRepeat = mc.repeatMode
            .takeIf { it == Player.REPEAT_MODE_ONE || it == Player.REPEAT_MODE_ALL }
            ?: getSavedRepeatMode()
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
            isOfflineSource = meta.extras?.getBoolean("is_offline", false) ?: false,
            repeatMode = currentRepeat
        )
    }
}
