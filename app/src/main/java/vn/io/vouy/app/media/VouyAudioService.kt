package vn.io.vouy.app.media

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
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

        // Phát liên tục xoay vòng toàn danh sách (tách biệt hoàn toàn với Hẹn giờ tắt)
        exoPlayer.repeatMode = Player.REPEAT_MODE_ALL

        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) {
                    ZenAudioSpectrum.clear()
                    persistCurrentPosition(exoPlayer)
                }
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

    companion object {
        const val EXTRA_IS_LATEST_PREFIX = "is_latest_prefix"
        const val EXTRA_IS_CONTINUATION_ENTRY = "is_continuation_entry"
    }
}
