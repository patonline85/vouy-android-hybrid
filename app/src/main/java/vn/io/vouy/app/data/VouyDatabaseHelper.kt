package vn.io.vouy.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class VouyDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_DOWNLOADS (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT '',
                category_name TEXT NOT NULL DEFAULT 'Pháp Thoại',
                duration_text TEXT NOT NULL DEFAULT '',
                created_date TEXT NOT NULL DEFAULT '',
                remote_url TEXT NOT NULL DEFAULT '',
                local_path TEXT NOT NULL DEFAULT '',
                file_size_bytes INTEGER NOT NULL DEFAULT 0,
                downloaded_at INTEGER NOT NULL DEFAULT 0,
                last_position_ms INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'QUEUED',
                progress INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_POSITIONS (
                track_id TEXT PRIMARY KEY,
                position_ms INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PLAYLISTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PLAYLIST_ITEMS (
                playlist_id INTEGER NOT NULL,
                track_id TEXT NOT NULL,
                position INTEGER NOT NULL DEFAULT 0,
                added_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (playlist_id, track_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_status ON $TABLE_DOWNLOADS(status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_category ON $TABLE_DOWNLOADS(category)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_playlist_items_pid ON $TABLE_PLAYLIST_ITEMS(playlist_id, position)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    @Synchronized
    fun upsertTrack(track: AudioTrack) {
        val cv = buildTrackContentValues(track)
        writableDatabase.insertWithOnConflict(TABLE_DOWNLOADS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * Nâng cấp bản ghi bài đã khôi phục (ví dụ từ id `local_xxx` sang đúng record ID của CMS)
     * mà không gây trùng lặp, đồng thời bảo toàn liên kết trong Playlist riêng & vị trí nghe dở.
     */
    @Synchronized
    fun replaceTrackId(oldId: String, updatedTrack: AudioTrack) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (oldId.isNotBlank() && oldId != updatedTrack.id) {
                db.execSQL(
                    "UPDATE OR IGNORE $TABLE_PLAYLIST_ITEMS SET track_id = ? WHERE track_id = ?",
                    arrayOf(updatedTrack.id, oldId)
                )
                db.delete(TABLE_PLAYLIST_ITEMS, "track_id = ?", arrayOf(oldId))

                db.execSQL(
                    "UPDATE OR IGNORE $TABLE_POSITIONS SET track_id = ? WHERE track_id = ?",
                    arrayOf(updatedTrack.id, oldId)
                )
                db.delete(TABLE_POSITIONS, "track_id = ?", arrayOf(oldId))

                db.delete(TABLE_DOWNLOADS, "id = ?", arrayOf(oldId))
            }
            val cv = buildTrackContentValues(updatedTrack)
            db.insertWithOnConflict(TABLE_DOWNLOADS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun updateProgress(id: String, status: String, progress: Int, fileSizeBytes: Long = -1L, localPath: String? = null) {
        val cv = ContentValues().apply {
            put("status", status)
            put("progress", progress.coerceIn(0, 100))
            if (fileSizeBytes >= 0L) put("file_size_bytes", fileSizeBytes)
            if (localPath != null) put("local_path", localPath)
            if (status == DownloadStatus.COMPLETED) put("downloaded_at", System.currentTimeMillis())
        }
        writableDatabase.update(TABLE_DOWNLOADS, cv, "id = ?", arrayOf(id))
    }

    @Synchronized
    fun getTrack(id: String): AudioTrack? {
        readableDatabase.query(
            TABLE_DOWNLOADS, null, "id = ?", arrayOf(id), null, null, null
        ).use { cursor ->
            return if (cursor.moveToFirst()) readTrack(cursor) else null
        }
    }

    @Synchronized
    fun getAllTracks(): List<AudioTrack> {
        val result = mutableListOf<AudioTrack>()
        readableDatabase.query(
            TABLE_DOWNLOADS,
            null,
            null,
            null,
            null,
            null,
            "CASE status WHEN 'DOWNLOADING' THEN 0 WHEN 'QUEUED' THEN 1 WHEN 'FAILED' THEN 2 ELSE 3 END, downloaded_at DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(readTrack(cursor))
            }
        }
        return result
    }

    @Synchronized
    fun deleteTrack(id: String) {
        writableDatabase.delete(TABLE_DOWNLOADS, "id = ?", arrayOf(id))
        writableDatabase.delete(TABLE_PLAYLIST_ITEMS, "track_id = ?", arrayOf(id))
    }

    @Synchronized
    fun createPlaylist(name: String, initialTrackIds: List<String> = emptyList()): Long {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return -1L
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("name", cleanName)
            put("created_at", now)
        }
        val playlistId = writableDatabase.insert(TABLE_PLAYLISTS, null, cv)
        if (playlistId > 0L && initialTrackIds.isNotEmpty()) {
            setPlaylistTracks(playlistId, initialTrackIds)
        }
        return playlistId
    }

    @Synchronized
    fun renamePlaylist(playlistId: Long, newName: String) {
        val cleanName = newName.trim()
        if (playlistId <= 0L || cleanName.isEmpty()) return
        val cv = ContentValues().apply { put("name", cleanName) }
        writableDatabase.update(TABLE_PLAYLISTS, cv, "id = ?", arrayOf(playlistId.toString()))
    }

    @Synchronized
    fun deletePlaylist(playlistId: Long) {
        if (playlistId <= 0L) return
        writableDatabase.delete(TABLE_PLAYLIST_ITEMS, "playlist_id = ?", arrayOf(playlistId.toString()))
        writableDatabase.delete(TABLE_PLAYLISTS, "id = ?", arrayOf(playlistId.toString()))
    }

    @Synchronized
    fun setPlaylistTracks(playlistId: Long, trackIds: List<String>) {
        if (playlistId <= 0L) return
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.delete(TABLE_PLAYLIST_ITEMS, "playlist_id = ?", arrayOf(playlistId.toString()))
            trackIds.distinct().forEachIndexed { idx, tid ->
                if (tid.isNotBlank()) {
                    val cv = ContentValues().apply {
                        put("playlist_id", playlistId)
                        put("track_id", tid)
                        put("position", idx)
                        put("added_at", now)
                    }
                    db.insertWithOnConflict(TABLE_PLAYLIST_ITEMS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun addTrackToPlaylist(playlistId: Long, trackId: String) {
        if (playlistId <= 0L || trackId.isBlank()) return
        val currentIds = getPlaylistTrackIds(playlistId)
        if (trackId in currentIds) return
        val cv = ContentValues().apply {
            put("playlist_id", playlistId)
            put("track_id", trackId)
            put("position", currentIds.size)
            put("added_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict(TABLE_PLAYLIST_ITEMS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    @Synchronized
    fun removeTrackFromPlaylist(playlistId: Long, trackId: String) {
        if (playlistId <= 0L || trackId.isBlank()) return
        writableDatabase.delete(
            TABLE_PLAYLIST_ITEMS,
            "playlist_id = ? AND track_id = ?",
            arrayOf(playlistId.toString(), trackId)
        )
    }

    @Synchronized
    fun getPlaylistTrackIds(playlistId: Long): List<String> {
        val ids = mutableListOf<String>()
        readableDatabase.query(
            TABLE_PLAYLIST_ITEMS,
            arrayOf("track_id"),
            "playlist_id = ?",
            arrayOf(playlistId.toString()),
            null,
            null,
            "position ASC, added_at ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                ids.add(cursor.getString(0))
            }
        }
        return ids
    }

    @Synchronized
    fun getAllPlaylists(): List<CustomPlaylist> {
        val result = mutableListOf<CustomPlaylist>()
        readableDatabase.query(
            TABLE_PLAYLISTS,
            arrayOf("id", "name", "created_at"),
            null,
            null,
            null,
            null,
            "created_at DESC, id DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val pid = cursor.getLong(0)
                val name = cursor.getString(1)
                val createdAt = cursor.getLong(2)
                result.add(
                    CustomPlaylist(
                        id = pid,
                        name = name,
                        trackIds = getPlaylistTrackIds(pid),
                        createdAt = createdAt
                    )
                )
            }
        }
        return result
    }

    @Synchronized
    fun savePlaybackPosition(trackId: String, positionMs: Long, durationMs: Long) {
        if (trackId.isBlank()) return
        val safeDur = durationMs.coerceAtLeast(0L)
        // Bug 2 fix: nếu đã nghe gần hết bài (còn <= 12 giây) -> tự reset vị trí về 0 để lần sau bấm phát từ đầu
        val safePos = if (safeDur > 15_000L && positionMs >= safeDur - 12_000L) 0L else positionMs.coerceAtLeast(0L)
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("track_id", trackId)
            put("position_ms", safePos)
            put("duration_ms", safeDur)
            put("updated_at", now)
        }
        writableDatabase.insertWithOnConflict(TABLE_POSITIONS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)

        val dlCv = ContentValues().apply {
            put("last_position_ms", safePos)
            if (safeDur > 0L) put("duration_ms", safeDur)
        }
        writableDatabase.update(TABLE_DOWNLOADS, dlCv, "id = ?", arrayOf(trackId))
    }

    @Synchronized
    fun getPlaybackPositionInfo(trackId: String): Pair<Long, Long> {
        if (trackId.isBlank()) return Pair(0L, 0L)
        readableDatabase.query(
            TABLE_POSITIONS,
            arrayOf("position_ms", "duration_ms"),
            "track_id = ?",
            arrayOf(trackId),
            null,
            null,
            null
        ).use { cursor ->
            return if (cursor.moveToFirst()) Pair(cursor.getLong(0), cursor.getLong(1)) else Pair(0L, 0L)
        }
    }

    @Synchronized
    fun getPlaybackPosition(trackId: String): Long = getPlaybackPositionInfo(trackId).first

    private fun buildTrackContentValues(track: AudioTrack): ContentValues = ContentValues().apply {
        put("id", track.id)
        put("title", track.title)
        put("category", track.category)
        put("category_name", track.categoryName)
        put("duration_text", track.durationText)
        put("created_date", track.createdDate)
        put("remote_url", track.remoteUrl)
        put("local_path", track.localPath)
        put("file_size_bytes", track.fileSizeBytes)
        put("downloaded_at", track.downloadedAt)
        put("last_position_ms", track.lastPositionMs)
        put("duration_ms", track.durationMs)
        put("status", track.status)
        put("progress", track.progress)
    }

    private fun readTrack(c: Cursor): AudioTrack = AudioTrack(
        id = c.getString(c.getColumnIndexOrThrow("id")),
        title = c.getString(c.getColumnIndexOrThrow("title")),
        category = c.getString(c.getColumnIndexOrThrow("category")),
        categoryName = c.getString(c.getColumnIndexOrThrow("category_name")),
        durationText = c.getString(c.getColumnIndexOrThrow("duration_text")),
        createdDate = c.getString(c.getColumnIndexOrThrow("created_date")),
        remoteUrl = c.getString(c.getColumnIndexOrThrow("remote_url")),
        localPath = c.getString(c.getColumnIndexOrThrow("local_path")),
        fileSizeBytes = c.getLong(c.getColumnIndexOrThrow("file_size_bytes")),
        downloadedAt = c.getLong(c.getColumnIndexOrThrow("downloaded_at")),
        lastPositionMs = c.getLong(c.getColumnIndexOrThrow("last_position_ms")),
        durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms")),
        status = c.getString(c.getColumnIndexOrThrow("status")),
        progress = c.getInt(c.getColumnIndexOrThrow("progress"))
    )

    companion object {
        private const val DB_NAME = "vouy_hybrid.db"
        private const val DB_VERSION = 2
        private const val TABLE_DOWNLOADS = "downloaded_tracks"
        private const val TABLE_POSITIONS = "play_positions"
        private const val TABLE_PLAYLISTS = "custom_playlists"
        private const val TABLE_PLAYLIST_ITEMS = "custom_playlist_items"
    }
}