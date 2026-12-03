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
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_status ON $TABLE_DOWNLOADS(status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_category ON $TABLE_DOWNLOADS(category)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    @Synchronized
    fun upsertTrack(track: AudioTrack) {
        val cv = ContentValues().apply {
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
        writableDatabase.insertWithOnConflict(TABLE_DOWNLOADS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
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
        private const val DB_VERSION = 1
        private const val TABLE_DOWNLOADS = "downloaded_tracks"
        private const val TABLE_POSITIONS = "play_positions"
    }
}
