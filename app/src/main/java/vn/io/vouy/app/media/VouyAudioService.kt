package vn.io.vouy.app.media

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.ui.MainActivity

/**
 * Foreground Service chuẩn Jetpack Media3 (ExoPlayer + MediaSessionService):
 *  - Phát Pháp Thoại nền ổn định ngay cả khi tắt màn hình hoặc chuyển ứng dụng.
 *  - Hiển thị trình điều khiển trên Màn hình khóa, Thanh thông báo & Tai nghe Bluetooth.
 *  - Tự xử lý Audio Focus (tạm dừng khi có cuộc gọi) & Becoming Noisy (tạm dừng khi rút tai nghe).
 *  - Tự lưu vị trí nghe dở vào SQLite để nghe tiếp lần sau.
 */
class VouyAudioService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) {
                    persistCurrentPosition(exoPlayer)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                persistCurrentPosition(exoPlayer)
            }
        })

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, exoPlayer)
            .setSessionActivity(sessionActivityIntent)
            .build()

        player = exoPlayer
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
}
