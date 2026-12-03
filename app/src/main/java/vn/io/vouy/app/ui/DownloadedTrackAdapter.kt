package vn.io.vouy.app.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import vn.io.vouy.app.R
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.DownloadStatus
import vn.io.vouy.app.databinding.ItemDownloadedTrackBinding
import java.util.Locale

class DownloadedTrackAdapter(
    private val onPlayClick: (AudioTrack) -> Unit,
    private val onMoreClick: (View, AudioTrack) -> Unit
) : ListAdapter<AudioTrack, DownloadedTrackAdapter.TrackViewHolder>(DIFF) {

    private var activeTrackId: String = ""
    private var isPlayingNow: Boolean = false
    private var isDarkMode: Boolean = false

    fun updatePlaybackHighlight(trackId: String, isPlaying: Boolean) {
        if (activeTrackId == trackId && isPlayingNow == isPlaying) return
        activeTrackId = trackId
        isPlayingNow = isPlaying
        notifyDataSetChanged()
    }

    fun setDarkTheme(isDark: Boolean) {
        if (isDarkMode == isDark) return
        isDarkMode = isDark
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TrackViewHolder {
        val binding = ItemDownloadedTrackBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return TrackViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TrackViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class TrackViewHolder(
        private val binding: ItemDownloadedTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: AudioTrack) {
            val surfaceColor = Color.parseColor(if (isDarkMode) "#2A2424" else "#FFFFFF")
            val strokeColor = Color.parseColor(if (isDarkMode) "#2EE8DCC4" else "#268C4A4A")
            val inkColor = Color.parseColor(if (isDarkMode) "#E8DCC4" else "#5D2E2E")
            val mutedColor = Color.parseColor(if (isDarkMode) "#B8A995" else "#8A6C64")
            val clayColor = Color.parseColor(if (isDarkMode) "#D49090" else "#8C4A4A")
            val pillBgColor = Color.parseColor(if (isDarkMode) "#29D49090" else "#1A8C4A4A")

            binding.cardTrackRoot.setCardBackgroundColor(surfaceColor)
            binding.cardTrackRoot.strokeColor = strokeColor
            binding.tvTrackTitle.setTextColor(inkColor)
            binding.tvTrackMeta.setTextColor(mutedColor)
            binding.btnTrackPlay.imageTintList = ColorStateList.valueOf(clayColor)
            binding.btnTrackPlay.backgroundTintList = ColorStateList.valueOf(pillBgColor)
            binding.btnTrackMore.imageTintList = ColorStateList.valueOf(mutedColor)
            binding.pbTrackDownload.progressTintList = ColorStateList.valueOf(clayColor)

            binding.tvTrackTitle.text = track.title
            val isCurrent = track.id == activeTrackId
            val isReady = track.status == DownloadStatus.COMPLETED

            binding.btnTrackPlay.setImageResource(
                if (isCurrent && isPlayingNow) R.drawable.ic_pause else R.drawable.ic_play
            )
            binding.btnTrackPlay.alpha = if (isReady) 1.0f else 0.45f

            val metaParts = mutableListOf<String>()
            if (track.categoryName.isNotBlank()) metaParts.add(track.categoryName)

            when (track.status) {
                DownloadStatus.DOWNLOADING -> {
                    metaParts.add("Đang tải ${track.progress}%")
                    binding.pbTrackDownload.visibility = View.VISIBLE
                    binding.pbTrackDownload.progress = track.progress
                }
                DownloadStatus.QUEUED -> {
                    metaParts.add("Đang chờ tải...")
                    binding.pbTrackDownload.visibility = View.VISIBLE
                    binding.pbTrackDownload.progress = 0
                }
                DownloadStatus.FAILED -> {
                    metaParts.add("Tệp lỗi / thiếu — Chạm để tải lại hoặc nghe trực tuyến")
                    binding.pbTrackDownload.visibility = View.GONE
                }
                else -> {
                    binding.pbTrackDownload.visibility = View.GONE
                    if (track.durationText.isNotBlank()) metaParts.add(track.durationText)
                    if (track.fileSizeBytes > 0L) metaParts.add(formatBytes(track.fileSizeBytes))
                    if (track.lastPositionMs > 5000L) {
                        metaParts.add("Đang nghe ${formatClock(track.lastPositionMs)}")
                    }
                }
            }

            binding.tvTrackMeta.text = metaParts.joinToString(" • ")

            binding.root.setOnClickListener {
                if (isReady || track.status == DownloadStatus.FAILED) onPlayClick(track)
            }
            binding.btnTrackPlay.setOnClickListener {
                if (isReady || track.status == DownloadStatus.FAILED) onPlayClick(track)
            }
            binding.btnTrackMore.setOnClickListener {
                onMoreClick(it, track)
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<AudioTrack>() {
            override fun areItemsTheSame(oldItem: AudioTrack, newItem: AudioTrack): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: AudioTrack, newItem: AudioTrack): Boolean =
                oldItem == newItem
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
            val mb = kb / 1024.0
            return String.format(Locale.US, "%.1f MB", mb)
        }

        fun formatClock(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%02d:%02d", m, s)
            }
        }
    }
}
