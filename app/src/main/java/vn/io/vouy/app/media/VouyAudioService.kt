package vn.io.vouy.app.media

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.ui.MainActivity

/**
 * Foreground Service chuẩn Jetpack Media3 (ExoPlayer + MediaSessionService):
 *  - Phát Pháp Thoại nền ổn định ngay cả khi tắt màn hình hoặc chuyển ứng dụng.
 *  - Tùy biến trình phát trên Thanh thông báo & Màn hình khóa mang nhận diện Vô Úy:
 *      + Icon Hoa Sen Vô Úy + Ảnh bìa Trầm Hương đồng bộ bảng màu Android 13–15.
 *      + 2 nút phụ đồng bộ 2 chiều với trình phát tổng: Hẹn giờ tắt (15/30/45/60p) & Tắt hẳn trình phát.
 *      + Chạm vào thẻ thông báo mở thẳng trình phát toàn màn hình (Full Player).
 *  - Tự xử lý Audio Focus (tạm dừng khi có cuộc gọi) & Becoming Noisy (tạm dừng khi rút tai nghe).
 *  - Tự lưu vị trí nghe dở vào SQLite để nghe tiếp lần sau.
 */
class VouyAudioService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sleepTimerJob: Job? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelId(MEDIA_CHANNEL_ID)
            .setChannelName(R.string.notif_channel_media_name)
            .build()
            .apply {
                setSmallIcon(R.drawable.ic_lotus_notif)
            }
        setMediaNotificationProvider(notificationProvider)

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setAudioProcessors(arrayOf<AudioProcessor>(ZenSpectrumAudioProcessor()))
                    .build()
            }
        }

        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        // Khôi phục chế độ lặp lại người dùng đã chọn (Lặp 1 bài hoặc Lặp danh sách phát; mặc định Lặp danh sách)
        val savedRepeat = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .getInt(PREF_REPEAT_MODE, Player.REPEAT_MODE_ALL)
        exoPlayer.repeatMode = if (savedRepeat == Player.REPEAT_MODE_ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_ALL
        }

        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) {
                    ZenAudioSpectrum.clear()
                    persistCurrentPosition(exoPlayer)
                }
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                refreshNotificationButtons()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                persistCurrentPosition(exoPlayer)
                // Khi đã phát xong bài số 9 của danh sách mới nhất và chuyển sang bài nối tiếp của danh mục CMS:
                // tự động lược bỏ phần đầu 9 bài cũ để danh sách từ đó xoay vòng thuần trong danh mục đó mãi mãi.
                if (mediaItem != null &&
                    mediaItem.mediaMetadata.extras?.getBoolean(EXTRA_IS_CONTINUATION_ENTRY, false) == true
                ) {
                    val curIdx = exoPlayer.currentMediaItemIndex
                    var prefixCount = 0
                    while (prefixCount < curIdx &&
                        exoPlayer.getMediaItemAt(prefixCount).mediaMetadata.extras?.getBoolean(EXTRA_IS_LATEST_PREFIX, false) == true
                    ) {
                        prefixCount++
                    }
                    if (prefixCount > 0) {
                        exoPlayer.removeMediaItems(0, prefixCount)
                    }
                }
            }
        })

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_FULL_PLAYER
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val sessionCallback = object : MediaSession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo
            ): MediaSession.ConnectionResult {
                val base = super.onConnect(session, controller)
                val sessionCommands = base.availableSessionCommands.buildUpon()
                    .add(CMD_CYCLE_SLEEP_TIMER)
                    .add(CMD_SET_SLEEP_TIMER)
                    .add(CMD_TOGGLE_REPEAT_MODE)
                    .add(CMD_STOP_AND_CLOSE)
                    .build()
                return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(sessionCommands)
                    .setAvailablePlayerCommands(base.availablePlayerCommands)
                    .build()
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle
            ): ListenableFuture<SessionResult> {
                when (customCommand.customAction) {
                    ACTION_CYCLE_SLEEP_TIMER -> {
                        val nextMinutes = nextSleepPresetMinutes(_sleepEndTimeMs.value)
                        applySleepTimerMinutes(nextMinutes, showToast = true)
                    }
                    ACTION_SET_SLEEP_TIMER -> {
                        val minutes = args.getInt(EXTRA_SLEEP_MINUTES, 0)
                        applySleepTimerMinutes(minutes, showToast = false)
                    }
                    ACTION_TOGGLE_REPEAT_MODE -> {
                        toggleRepeatModeFromNotification()
                    }
                    ACTION_STOP_AND_CLOSE -> {
                        stopPlaybackAndDismiss()
                    }
                }
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
        }

        player = exoPlayer
        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setSessionActivity(sessionActivityIntent)
            .setCallback(sessionCallback)
            .setCustomLayout(buildCustomLayout())
            .build()
    }

    @OptIn(UnstableApi::class)
    private fun buildCustomLayout(): ImmutableList<CommandButton> {
        val endMs = _sleepEndTimeMs.value
        val remainingMs = if (endMs > 0L) (endMs - System.currentTimeMillis()).coerceAtLeast(0L) else 0L
        val sleepActive = remainingMs > 0L
        val remainMins = if (sleepActive) ((remainingMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1) else 0

        val sleepButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(if (sleepActive) R.drawable.ic_timer_active_notif else R.drawable.ic_timer_notif)
            .setDisplayName(if (sleepActive) "Hẹn tắt: ${remainMins}p" else "Hẹn giờ tắt")
            .setSessionCommand(CMD_CYCLE_SLEEP_TIMER)
            .setSlots(CommandButton.SLOT_BACK_SECONDARY)
            .build()

        val isRepeatOne = player?.repeatMode == Player.REPEAT_MODE_ONE
        val repeatButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setCustomIconResId(if (isRepeatOne) R.drawable.ic_repeat_one_notif else R.drawable.ic_repeat_all_notif)
            .setDisplayName(if (isRepeatOne) "Lặp 1 bài" else "Lặp danh sách")
            .setSessionCommand(CMD_TOGGLE_REPEAT_MODE)
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY)
            .build()

        return ImmutableList.of(sleepButton, repeatButton)
    }

    private fun toggleRepeatModeFromNotification() {
        val p = player ?: return
        val next = if (p.repeatMode == Player.REPEAT_MODE_ONE) {
            Player.REPEAT_MODE_ALL
        } else {
            Player.REPEAT_MODE_ONE
        }
        getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .edit()
            .putInt(PREF_REPEAT_MODE, next)
            .apply()
        p.repeatMode = next
        refreshNotificationButtons()
        val msg = if (next == Player.REPEAT_MODE_ONE) {
            "Đang lặp lại 1 bài hiện tại"
        } else {
            "Đang lặp lại toàn danh sách phát"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun refreshNotificationButtons() {
        mediaSession?.setCustomLayout(buildCustomLayout())
    }

    private fun applySleepTimerMinutes(minutes: Int, showToast: Boolean) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        player?.volume = 1.0f

        if (minutes <= 0) {
            _sleepEndTimeMs.value = 0L
            refreshNotificationButtons()
            if (showToast) {
                Toast.makeText(this, "Đã tắt hẹn giờ dừng Pháp Thoại", Toast.LENGTH_SHORT).show()
            }
            return
        }

        val targetEnd = System.currentTimeMillis() + minutes * 60_000L
        _sleepEndTimeMs.value = targetEnd
        refreshNotificationButtons()
        if (showToast) {
            Toast.makeText(this, "Hẹn giờ tắt sau $minutes phút", Toast.LENGTH_SHORT).show()
        }

        sleepTimerJob = serviceScope.launch {
            var lastRenderedMin = minutes
            while (isActive) {
                val remaining = _sleepEndTimeMs.value - System.currentTimeMillis()
                if (remaining <= 0L) {
                    player?.pause()
                    player?.volume = 1.0f
                    _sleepEndTimeMs.value = 0L
                    refreshNotificationButtons()
                    break
                }
                if (remaining in 1L..5_000L) {
                    player?.volume = (remaining / 5_000f).coerceIn(0.05f, 1.0f)
                }
                val curMin = ((remaining + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                if (curMin != lastRenderedMin) {
                    lastRenderedMin = curMin
                    refreshNotificationButtons()
                }
                delay(1_000L)
            }
        }
    }

    private fun stopPlaybackAndDismiss() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepEndTimeMs.value = 0L
        ZenAudioSpectrum.clear()
        player?.let { p ->
            persistCurrentPosition(p)
            p.volume = 1.0f
            p.stop()
            p.clearMediaItems()
        }
        refreshNotificationButtons()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepEndTimeMs.value = 0L
        serviceScope.cancel()
        player?.let { persistCurrentPosition(it) }
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        player = null
        super.onDestroy()
    }

    private fun persistCurrentPosition(p: Player) {
        val item = p.currentMediaItem ?: return
        val trackId = item.mediaId
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.coerceAtLeast(0L)
        if (trackId.isNotBlank() && pos > 2000L) {
            // Nếu đã nghe gần hết (còn < 10 giây) -> reset về 0
            val savePos = if (dur > 15_000L && pos >= dur - 10_000L) 0L else pos
            VouyApplication.instance.database.savePlaybackPosition(trackId, savePos, dur)
        }
    }

    companion object {
        const val MEDIA_CHANNEL_ID = "vouy_media_playback_v2"
        const val PREF_REPEAT_MODE = "audio_repeat_mode"
        const val EXTRA_IS_LATEST_PREFIX = "is_latest_prefix"
        const val EXTRA_IS_CONTINUATION_ENTRY = "is_continuation_entry"
        const val EXTRA_SLEEP_MINUTES = "sleep_minutes"

        const val ACTION_CYCLE_SLEEP_TIMER = "vn.io.vouy.app.media.CYCLE_SLEEP_TIMER"
        const val ACTION_SET_SLEEP_TIMER = "vn.io.vouy.app.media.SET_SLEEP_TIMER"
        const val ACTION_TOGGLE_REPEAT_MODE = "vn.io.vouy.app.media.TOGGLE_REPEAT_MODE"
        const val ACTION_STOP_AND_CLOSE = "vn.io.vouy.app.media.STOP_AND_CLOSE"

        val CMD_CYCLE_SLEEP_TIMER: SessionCommand by lazy { SessionCommand(ACTION_CYCLE_SLEEP_TIMER, Bundle.EMPTY) }
        val CMD_SET_SLEEP_TIMER: SessionCommand by lazy { SessionCommand(ACTION_SET_SLEEP_TIMER, Bundle.EMPTY) }
        val CMD_TOGGLE_REPEAT_MODE: SessionCommand by lazy { SessionCommand(ACTION_TOGGLE_REPEAT_MODE, Bundle.EMPTY) }
        val CMD_STOP_AND_CLOSE: SessionCommand by lazy { SessionCommand(ACTION_STOP_AND_CLOSE, Bundle.EMPTY) }

        private val SLEEP_PRESETS_MINUTES = intArrayOf(15, 30, 45, 60)

        private val _sleepEndTimeMs = MutableStateFlow(0L)
        val sleepEndTimeMs: StateFlow<Long> = _sleepEndTimeMs.asStateFlow()

        /**
         * Xoay vòng mốc hẹn giờ khi bấm trực tiếp trên thanh thông báo:
         * Tắt -> 15p -> 30p -> 45p -> 60p -> Tắt.
         */
        fun nextSleepPresetMinutes(currentEndTimeMs: Long, nowMs: Long = System.currentTimeMillis()): Int {
            val remainingMs = if (currentEndTimeMs > 0L) (currentEndTimeMs - nowMs).coerceAtLeast(0L) else 0L
            if (remainingMs <= 0L) return SLEEP_PRESETS_MINUTES.first()
            val remainingMin = ((remainingMs + 59_999L) / 60_000L).toInt()
            return SLEEP_PRESETS_MINUTES.firstOrNull { it > remainingMin } ?: 0
        }
    }
}
