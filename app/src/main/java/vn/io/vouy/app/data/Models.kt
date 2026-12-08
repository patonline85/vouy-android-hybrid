package vn.io.vouy.app.data

import org.json.JSONObject

object DownloadStatus {
    const val QUEUED = "QUEUED"
    const val DOWNLOADING = "DOWNLOADING"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
}

data class AudioTrack(
    val id: String,
    val title: String,
    val category: String = "",
    val categoryName: String = "Pháp Thoại",
    val durationText: String = "",
    val createdDate: String = "",
    val remoteUrl: String = "",
    val localPath: String = "",
    val fileSizeBytes: Long = 0L,
    val downloadedAt: Long = 0L,
    val lastPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val status: String = DownloadStatus.COMPLETED,
    val progress: Int = 0
) {
    fun toStateJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("category", category)
        put("categoryName", categoryName)
        put("status", status)
        put("progress", progress)
        put("fileSizeBytes", fileSizeBytes)
        put("lastPositionMs", lastPositionMs)
    }

    companion object {
        fun fromWebJson(obj: JSONObject): AudioTrack {
            val id = obj.optString("id").trim()
            val title = obj.optString("title").trim().ifEmpty { "Bài Pháp Thoại" }
            val category = obj.optString("category").trim()
            val categoryName = obj.optString("categoryName").trim().ifEmpty {
                when (category) {
                    "phat-phap-trong-doi-song" -> "Phật Pháp trong Đời Sống"
                    "phap-thoai" -> "Trích Đoạn Pháp Thoại"
                    "nhac-phat-giao" -> "Nhạc Phật Giáo"
                    else -> "Pháp Thoại"
                }
            }
            val audioUrl = obj.optString("audioUrl").trim().ifEmpty {
                val audioFile = obj.optString("audio").trim()
                if (id.isNotEmpty() && audioFile.isNotEmpty()) {
                    "https://cms.vouy.io.vn/api/files/playlist/$id/$audioFile"
                } else ""
            }
            return AudioTrack(
                id = id.ifEmpty { audioUrl.hashCode().toString() },
                title = title,
                category = category,
                categoryName = categoryName,
                durationText = obj.optString("duration").trim(),
                createdDate = obj.optString("created").trim(),
                remoteUrl = audioUrl,
                status = DownloadStatus.QUEUED,
                progress = 0
            )
        }
    }
}

data class CustomPlaylist(
    val id: Long,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val createdAt: Long = 0L
)

data class PlaybackUiState(
    val hasTrack: Boolean = false,
    val isPlaying: Boolean = false,
    val trackId: String = "",
    val title: String = "",
    val categoryName: String = "Radio Vô Úy",
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val sleepTimerRemainingMs: Long = 0L,
    val isOfflineSource: Boolean = false,
    val repeatMode: Int = 2
) {
    fun toWebJson(): String = JSONObject().apply {
        put("hasTrack", hasTrack)
        put("isPlaying", isPlaying)
        put("trackId", trackId)
        put("title", title)
        put("categoryName", categoryName)
        put("currentTime", currentPositionMs / 1000.0)
        put("duration", durationMs / 1000.0)
        put("isOffline", isOfflineSource)
        put("repeatMode", repeatMode)
    }.toString()
}
