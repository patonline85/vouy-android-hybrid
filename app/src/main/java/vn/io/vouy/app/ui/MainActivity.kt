package vn.io.vouy.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.DownloadStatus
import vn.io.vouy.app.data.PlaybackUiState
import vn.io.vouy.app.databinding.ActivityMainBinding
import vn.io.vouy.app.download.ChunkedBlobExporter
import vn.io.vouy.app.media.AudioPlayerController
import vn.io.vouy.app.notifications.VouyFirebaseMessagingService
import vn.io.vouy.app.webview.OfflineMirrorInterceptor
import vn.io.vouy.app.webview.VouyAndroidBridge
import vn.io.vouy.app.webview.VouyWebChromeClient
import vn.io.vouy.app.webview.VouyWebViewClient
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity(), VouyAndroidBridge.BridgeCallbacks {

    private lateinit var binding: ActivityMainBinding
    private lateinit var audioController: AudioPlayerController
    private lateinit var offlineInterceptor: OfflineMirrorInterceptor
    private lateinit var blobExporter: ChunkedBlobExporter
    private lateinit var webViewClient: VouyWebViewClient
    private lateinit var downloadedAdapter: DownloadedTrackAdapter

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingMediaPermRequest: PermissionRequest? = null

    private var allTracksCache: List<AudioTrack> = emptyList()
    private var currentFilterCategory: String = FILTER_ALL
    private var currentSearchQuery: String = ""
    private var isLibraryVisible: Boolean = false
    private var isStudioFullscreen: Boolean = false
    private var isLoggedInWeb: Boolean = false
    private var lastBackPressedMs: Long = 0L
    private var pendingDeepLinkUrl: String? = null
    private var safeTopPx: Int = 0
    private var safeBottomPx: Int = 0
    private var networkCallbackRegistered: Boolean = false

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }

        val data = result.data!!
        val uris = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        pendingGeoCallback?.invoke(pendingGeoOrigin, granted, false)
        pendingGeoOrigin = null
        pendingGeoCallback = null
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Hệ thống tự áp dụng quyền thông báo */ }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runOnUiThread { updateOfflineBanner(false) }
        }

        override fun onLost(network: Network) {
            runOnUiThread {
                updateOfflineBanner(!offlineInterceptor.isNetworkAvailable())
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val app = VouyApplication.instance
        offlineInterceptor = OfflineMirrorInterceptor(this, app.snapshotStore)
        blobExporter = ChunkedBlobExporter(this)
        audioController = AudioPlayerController(this)
        audioController.connect()

        setupEdgeToEdgeInsets()
        setupWebView()
        setupBottomNavigation()
        setupLibraryPanel()
        setupMiniPlayer()
        setupBackNavigation()
        observeAppFlows()
        registerNetworkMonitor()
        requestNotificationPermissionIfNeeded()
        VouyFirebaseMessagingService.syncTopicSubscriptions(this)

        // Xử lý Deep Link / App Shortcut mở từ bên ngoài
        handleIncomingIntent(intent, isInitialLaunch = true)

        // Nạp Trang Chủ Vô Úy (tự động dùng bản Offline Mirror nếu không có mạng)
        binding.mainWebView.loadUrl(HOME_URL)
        updateOfflineBanner(!offlineInterceptor.isNetworkAvailable())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, isInitialLaunch = false)
    }

    override fun onResume() {
        super.onResume()
        binding.mainWebView.onResume()
        updateOfflineBanner(!offlineInterceptor.isNetworkAvailable())
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        binding.mainWebView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterNetworkMonitor()
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        audioController.release()
        binding.mainWebView.destroy()
        super.onDestroy()
    }

    private fun setupEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            safeTopPx = sysBars.top
            safeBottomPx = maxOf(sysBars.bottom, ime.bottom)
            view.setPadding(sysBars.left, sysBars.top, sysBars.right, maxOf(sysBars.bottom, ime.bottom))
            pushSafeAreaToWeb()
            insets
        }
    }

    private fun pushSafeAreaToWeb() {
        // Vì rootContainer đã padding systemBars, trong WebView chỉ cần thêm nhẹ nếu cần
        binding.mainWebView.evaluateJavascript("window.__VOUY_SET_SAFE_AREA__ && window.__VOUY_SET_SAFE_AREA__(0, 0);", null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val wv = binding.mainWebView
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(wv, true)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            setGeolocationEnabled(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = "$userAgentString VouyAndroidApp/1.0"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }

        val bridge = VouyAndroidBridge(
            webViewProvider = { binding.mainWebView },
            blobExporter = blobExporter,
            callbacks = this
        )
        wv.addJavascriptInterface(bridge, "VouyNative")

        webViewClient = VouyWebViewClient(
            context = this,
            offlineInterceptor = offlineInterceptor,
            onPageLoadingChanged = { loading ->
                binding.pageProgressBar.visibility = if (loading) View.VISIBLE else View.GONE
            },
            onPageFinishedCallback = { _, _ ->
                pushSafeAreaToWeb()
                pushDownloadStatesToWeb()
                pushAudioStateToWeb(audioController.state.value)
                pendingDeepLinkUrl?.let { target ->
                    pendingDeepLinkUrl = null
                    navigateToWebUrl(target)
                }
            },
            onRenderProcessCrashed = {
                Toast.makeText(this, "Đang khôi phục giao diện Vô Úy...", Toast.LENGTH_SHORT).show()
                recreate()
            }
        )
        wv.webViewClient = webViewClient

        wv.webChromeClient = VouyWebChromeClient(
            onProgressChangedCb = { progress ->
                binding.pageProgressBar.progress = progress
                binding.pageProgressBar.visibility = if (progress in 1..99) View.VISIBLE else View.GONE
            },
            onFileChooserRequested = { callback, params ->
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                runCatching {
                    fileChooserLauncher.launch(VouyWebChromeClient.buildFileChooserIntent(params))
                }.onFailure {
                    filePathCallback?.onReceiveValue(null)
                    filePathCallback = null
                    Toast.makeText(this, "Không thể mở trình chọn tệp", Toast.LENGTH_SHORT).show()
                }
            },
            onGeolocationRequested = { origin, callback ->
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    callback.invoke(origin, true, false)
                } else {
                    pendingGeoOrigin = origin
                    pendingGeoCallback = callback
                    locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            },
            onPopupUrlRequested = { uri ->
                webViewClient.handleUrlNavigation(uri)
            },
            onMediaPermissionRequested = { request ->
                pendingMediaPermRequest = request
                val allowed = request.resources.filter {
                    it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                }.toTypedArray()
                if (allowed.isNotEmpty()) {
                    request.grant(allowed)
                } else {
                    request.deny()
                }
            }
        )

        // Xử lý tải file HTTP trực tiếp (kèm Cookie phiên đăng nhập)
        wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                // Đã được ChunkedBlobExporter trong android-bridge.js xử lý tự động
                return@setDownloadListener
            }
            enqueueHttpDownload(url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun enqueueHttpDownload(url: String, userAgent: String, contentDisposition: String, mimeType: String) {
        runCatching {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription("Đang tải tệp từ Vô Úy Blog")
                setMimeType(mimeType)
                addRequestHeader("User-Agent", userAgent)
                CookieManager.getInstance().getCookie(url)?.let { cookie ->
                    addRequestHeader("Cookie", cookie)
                }
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "VoUy/$fileName")
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(req)
            Toast.makeText(this, "Đang tải xuống: $fileName", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Không thể tải tệp lúc này", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> {
                    setLibraryVisible(false)
                    callWebNavigation("home", "", "Trang Chủ")
                    true
                }
                R.id.nav_radio -> {
                    if (!offlineInterceptor.isNetworkAvailable()) {
                        Toast.makeText(this, "Đang ngoại tuyến — Mở kho Pháp Thoại đã tải về", Toast.LENGTH_SHORT).show()
                        setLibraryVisible(true)
                        binding.bottomNav.post { binding.bottomNav.selectedItemId = R.id.nav_library }
                        true
                    } else {
                        setLibraryVisible(false)
                        callWebNavigation("eco", "https://radio.vouy.io.vn/", "Nghe Pháp Thoại")
                        true
                    }
                }
                R.id.nav_blog -> {
                    setLibraryVisible(false)
                    callWebNavigation("eco", "https://blog.vouy.io.vn/", "Vô Úy Blog")
                    true
                }
                R.id.nav_practice -> {
                    showPracticeSheet()
                    false
                }
                R.id.nav_library -> {
                    setLibraryVisible(true)
                    true
                }
                else -> false
            }
        }

        binding.btnOfflineOpenLibrary.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_library
        }

        binding.btnExitStudioBar.setOnClickListener {
            setStudioFullscreen(false)
        }
    }

    private fun showPracticeSheet() {
        val options = arrayOf(
            "Tiện Ích Niệm Kinh (niemkinh.vouy.io.vn)",
            "Lịch Âm Lễ Phật LPĐSHV (lich.vouy.io.vn)",
            "Kinh Văn Phật Giáo (k.vouy.io.vn)"
        )
        val urls = arrayOf(
            "https://niemkinh.vouy.io.vn/",
            "https://lich.vouy.io.vn/",
            "https://k.vouy.io.vn/"
        )
        val titles = arrayOf("Tiện Ích Niệm Kinh", "Lịch Âm Lễ Phật", "Kinh Văn Phật Giáo")

        MaterialAlertDialogBuilder(this)
            .setTitle("Tiện Ích Tu Học Vô Úy")
            .setItems(options) { _, which ->
                setLibraryVisible(false)
                callWebNavigation("eco", urls[which], titles[which])
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun setupLibraryPanel() {
        val lib = binding.libraryPanel

        downloadedAdapter = DownloadedTrackAdapter(
            onPlayClick = { track ->
                val completed = getFilteredTracks().filter { it.status == DownloadStatus.COMPLETED }
                val idx = completed.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                if (audioController.state.value.trackId == track.id && audioController.state.value.hasTrack) {
                    audioController.togglePlayPause()
                } else {
                    audioController.playPlaylist(completed, idx)
                }
            },
            onMoreClick = { anchor, track ->
                showTrackOptionsMenu(anchor, track)
            }
        )

        lib.rvDownloadedTracks.layoutManager = LinearLayoutManager(this)
        lib.rvDownloadedTracks.adapter = downloadedAdapter

        lib.etSearchDownloads.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentSearchQuery = s?.toString()?.trim().orEmpty()
                renderFilteredDownloads()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        lib.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilterCategory = when (checkedIds.firstOrNull()) {
                R.id.chipDoiSong -> "phat-phap-trong-doi-song"
                R.id.chipPhapThoai -> "phap-thoai"
                R.id.chipNhac -> "nhac-phat-giao"
                R.id.chipDownloading -> FILTER_DOWNLOADING
                else -> FILTER_ALL
            }
            renderFilteredDownloads()
        }

        lib.btnPlayAllOffline.setOnClickListener {
            val completed = getFilteredTracks().filter { it.status == DownloadStatus.COMPLETED }
            if (completed.isEmpty()) {
                Toast.makeText(this, "Chưa có bài Pháp Thoại nào đã tải xong", Toast.LENGTH_SHORT).show()
            } else {
                audioController.playPlaylist(completed, 0)
            }
        }

        lib.btnGoToRadio.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_radio
        }

        lib.cardToolsShortcut.setOnClickListener {
            setLibraryVisible(false)
            binding.bottomNav.selectedItemId = R.id.nav_home
            callWebNavigation("open_sidebar", "", "")
        }

        lib.btnOpenSettings.setOnClickListener {
            showSettingsDialog()
        }
    }

    private fun showTrackOptionsMenu(anchor: View, track: AudioTrack) {
        val popup = PopupMenu(this, anchor)
        if (track.status == DownloadStatus.FAILED) {
            popup.menu.add(0, 1, 0, "Thử tải lại")
        }
        if (track.status == DownloadStatus.COMPLETED) {
            popup.menu.add(0, 2, 1, "Lưu bản sao vào Music/VoUy")
            popup.menu.add(0, 3, 2, "Chia sẻ tệp MP3")
        }
        popup.menu.add(0, 4, 3, "Xóa khỏi bộ nhớ máy")

        popup.setOnMenuItemClickListener { item ->
            val repo = VouyApplication.instance.downloadRepository
            when (item.itemId) {
                1 -> {
                    repo.enqueueDownload(track)
                    Toast.makeText(this, "Đang tải lại: ${track.title}", Toast.LENGTH_SHORT).show()
                }
                2 -> {
                    val uri = repo.exportToDeviceMusic(track)
                    val msg = if (uri != null) "Đã lưu vào thư mục Music/VoUy" else "Không thể xuất tệp lúc này"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
                3 -> shareLocalAudioFile(track)
                4 -> {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Xóa Pháp Thoại đã tải?")
                        .setMessage("Xóa \"${track.title}\" khỏi bộ nhớ ngoại tuyến của ứng dụng?")
                        .setPositiveButton("Xóa") { _, _ ->
                            if (audioController.state.value.trackId == track.id) {
                                audioController.stopPlayback()
                            }
                            repo.deleteTrack(track.id)
                            Toast.makeText(this, "Đã xóa tệp khỏi máy", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Hủy", null)
                        .show()
                }
            }
            true
        }
        popup.show()
    }

    private fun shareLocalAudioFile(track: AudioTrack) {
        val file = File(track.localPath)
        if (!file.exists()) {
            Toast.makeText(this, "Không tìm thấy tệp âm thanh", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, track.title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Chia sẻ Pháp Thoại"))
        }.onFailure {
            Toast.makeText(this, "Không thể chia sẻ tệp này", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSettingsDialog() {
        val prefs = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val repo = VouyApplication.instance.downloadRepository

        val labels = arrayOf(
            "Nhắc ngày Mùng 1, Rằm & Lễ Phật (LPĐSHV)",
            "Nhắc thời khóa Niệm Kinh hàng ngày (19:00)",
            "Thông báo khi có Pháp Thoại mới",
            "Thông báo khi có Bài Viết Blog mới",
            "Chỉ tải Pháp Thoại khi có Wi-Fi"
        )
        val checked = booleanArrayOf(
            prefs.getBoolean("remind_lunar", true),
            prefs.getBoolean("remind_daily_chant", false),
            prefs.getBoolean("push_radio", true),
            prefs.getBoolean("push_blog", true),
            repo.isWifiOnlyEnabled()
        )

        MaterialAlertDialogBuilder(this)
            .setTitle("Cài Đặt Thông Báo & Tải Về")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Lưu cài đặt") { _, _ ->
                prefs.edit()
                    .putBoolean("remind_lunar", checked[0])
                    .putBoolean("remind_daily_chant", checked[1])
                    .putBoolean("push_radio", checked[2])
                    .putBoolean("push_blog", checked[3])
                    .apply()
                repo.setWifiOnlyEnabled(checked[4])
                VouyFirebaseMessagingService.syncTopicSubscriptions(this)
                Toast.makeText(this, "Đã lưu cài đặt Vô Úy", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Đổi Sáng/Tối") { _, _ ->
                callWebNavigation("toggle_theme", "", "")
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun setupMiniPlayer() {
        binding.btnMiniPlayPause.setOnClickListener { audioController.togglePlayPause() }
        binding.btnMiniNext.setOnClickListener { audioController.seekNext() }
        binding.btnMiniClose.setOnClickListener { audioController.stopPlayback() }
        binding.btnMiniSpeed.setOnClickListener { showSpeedDialog() }
        binding.btnMiniTimer.setOnClickListener { showSleepTimerDialog() }
        binding.miniPlayerCard.setOnClickListener {
            if (!isLibraryVisible && audioController.state.value.isOfflineSource) {
                binding.bottomNav.selectedItemId = R.id.nav_library
            }
        }
    }

    private fun showSpeedDialog() {
        val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        val labels = arrayOf("0.75x (Chậm)", "1.0x (Chuẩn)", "1.25x", "1.5x (Nhanh)", "1.75x", "2.0x")
        MaterialAlertDialogBuilder(this)
            .setTitle("Tốc Độ Phát Pháp Thoại")
            .setItems(labels) { _, which ->
                audioController.setPlaybackSpeed(speeds[which])
            }
            .show()
    }

    private fun showSleepTimerDialog() {
        val mins = intArrayOf(0, 15, 30, 45, 60)
        val labels = arrayOf("Tắt hẹn giờ", "15 phút", "30 phút", "45 phút", "60 phút")
        MaterialAlertDialogBuilder(this)
            .setTitle("Hẹn Giờ Tắt Pháp Thoại")
            .setItems(labels) { _, which ->
                audioController.setSleepTimerMinutes(mins[which])
                val msg = if (mins[which] == 0) "Đã tắt hẹn giờ" else "Sẽ tự dừng sau ${mins[which]} phút"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun observeAppFlows() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    VouyApplication.instance.downloadRepository.tracks.collect { tracks ->
                        allTracksCache = tracks
                        renderFilteredDownloads()
                        pushDownloadStatesToWeb()
                    }
                }
                launch {
                    audioController.state.collect { state ->
                        renderMiniPlayer(state)
                        downloadedAdapter.updatePlaybackHighlight(state.trackId, state.isPlaying)
                        pushAudioStateToWeb(state)
                    }
                }
            }
        }
    }

    private fun getFilteredTracks(): List<AudioTrack> {
        val q = currentSearchQuery.lowercase(Locale.ROOT)
        return allTracksCache.filter { t ->
            val catOk = when (currentFilterCategory) {
                FILTER_ALL -> true
                FILTER_DOWNLOADING -> t.status == DownloadStatus.DOWNLOADING || t.status == DownloadStatus.QUEUED || t.status == DownloadStatus.FAILED
                else -> t.category == currentFilterCategory
            }
            val queryOk = q.isEmpty() ||
                t.title.lowercase(Locale.ROOT).contains(q) ||
                t.categoryName.lowercase(Locale.ROOT).contains(q)
            catOk && queryOk
        }
    }

    private fun renderFilteredDownloads() {
        val lib = binding.libraryPanel
        val completedCount = allTracksCache.count { it.status == DownloadStatus.COMPLETED }
        val totalBytes = VouyApplication.instance.downloadRepository.getTotalStorageBytes()
        lib.tvLibraryStats.text = "$completedCount bài • ${DownloadedTrackAdapter.formatBytes(totalBytes)} • Nghe mọi lúc không cần mạng"

        val filtered = getFilteredTracks()
        downloadedAdapter.submitList(filtered)
        lib.emptyDownloadsView.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        lib.rvDownloadedTracks.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun renderMiniPlayer(state: PlaybackUiState) {
        if (!state.hasTrack) {
            binding.miniPlayerCard.visibility = View.GONE
            return
        }
        binding.miniPlayerCard.visibility = View.VISIBLE
        binding.miniPlayerTitle.text = state.title

        val sourceLabel = if (state.isOfflineSource) "Ngoại tuyến" else state.categoryName
        val clock = if (state.durationMs > 0L) {
            "${DownloadedTrackAdapter.formatClock(state.currentPositionMs)} / ${DownloadedTrackAdapter.formatClock(state.durationMs)}"
        } else {
            DownloadedTrackAdapter.formatClock(state.currentPositionMs)
        }
        val sleepSuffix = if (state.sleepTimerRemainingMs > 0L) {
            " • ⏱ ${(state.sleepTimerRemainingMs / 60_000L) + 1}p"
        } else ""
        binding.miniPlayerSub.text = "$sourceLabel • $clock$sleepSuffix"

        binding.btnMiniPlayPause.setImageResource(if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        binding.btnMiniSpeed.text = String.format(Locale.US, "%.2gx", state.playbackSpeed)
        binding.miniPlayerProgress.progress = if (state.durationMs > 0L) {
            ((state.currentPositionMs * 1000L) / state.durationMs).toInt().coerceIn(0, 1000)
        } else 0
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isStudioFullscreen) {
                    setStudioFullscreen(false)
                    return
                }
                if (isLibraryVisible) {
                    setLibraryVisible(false)
                    binding.bottomNav.selectedItemId = R.id.nav_home
                    return
                }

                binding.mainWebView.evaluateJavascript(
                    "(function(){ return window.__VOUY_HANDLE_ANDROID_BACK__ ? window.__VOUY_HANDLE_ANDROID_BACK__() : false; })()"
                ) { result ->
                    if (result == "true") {
                        binding.bottomNav.menu.findItem(R.id.nav_home)?.isChecked = true
                    } else if (binding.mainWebView.canGoBack()) {
                        binding.mainWebView.goBack()
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastBackPressedMs < 2000L) {
                            finish()
                        } else {
                            lastBackPressedMs = now
                            Toast.makeText(this@MainActivity, getString(R.string.press_back_again), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        })
    }

    private fun setLibraryVisible(visible: Boolean) {
        isLibraryVisible = visible
        binding.libraryPanel.root.visibility = if (visible) View.VISIBLE else View.GONE
        binding.mainWebView.visibility = if (visible) View.INVISIBLE else View.VISIBLE
        if (visible) {
            setStudioFullscreen(false)
            renderFilteredDownloads()
        }
    }

    private fun setStudioFullscreen(enabled: Boolean) {
        isStudioFullscreen = enabled
        binding.bottomNav.visibility = if (enabled) View.GONE else View.VISIBLE
        binding.bottomNavDivider.visibility = if (enabled) View.GONE else View.VISIBLE
        binding.btnExitStudioBar.visibility = if (enabled) View.VISIBLE else View.GONE
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun updateOfflineBanner(isOffline: Boolean) {
        binding.offlineBanner.visibility = if (isOffline) View.VISIBLE else View.GONE
    }

    private fun callWebNavigation(action: String, url: String, title: String) {
        val jsAction = escapeJs(action)
        val jsUrl = escapeJs(url)
        val jsTitle = escapeJs(title)
        binding.mainWebView.evaluateJavascript(
            "window.__VOUY_NAVIGATE_FROM_NATIVE__ && window.__VOUY_NAVIGATE_FROM_NATIVE__('$jsAction', '$jsUrl', '$jsTitle');",
            null
        )
    }

    private fun pushDownloadStatesToWeb() {
        val json = VouyApplication.instance.downloadRepository.toWebStatesJson()
        binding.mainWebView.evaluateJavascript(
            "window.__VOUY_ON_DOWNLOAD_STATE__ && window.__VOUY_ON_DOWNLOAD_STATE__(${org.json.JSONObject.quote(json)});",
            null
        )
    }

    private fun pushAudioStateToWeb(state: PlaybackUiState) {
        val json = state.toWebJson()
        binding.mainWebView.evaluateJavascript(
            "window.__VOUY_ON_NATIVE_AUDIO_STATE__ && window.__VOUY_ON_NATIVE_AUDIO_STATE__(${org.json.JSONObject.quote(json)});",
            null
        )
    }

    private fun handleIncomingIntent(intent: Intent?, isInitialLaunch: Boolean) {
        if (intent == null) return
        if (intent.action == ACTION_OPEN_DOWNLOADS) {
            setLibraryVisible(true)
            binding.bottomNav.selectedItemId = R.id.nav_library
            return
        }
        val dataUri = intent.data?.toString() ?: return
        if (dataUri.startsWith("https://") && dataUri != HOME_URL && dataUri != "https://vouy.io.vn") {
            if (isInitialLaunch) {
                pendingDeepLinkUrl = dataUri
            } else {
                navigateToWebUrl(dataUri)
            }
        }
    }

    private fun navigateToWebUrl(url: String) {
        val host = Uri.parse(url).host?.lowercase().orEmpty()
        setLibraryVisible(false)
        if (host.endsWith(".vouy.io.vn")) {
            callWebNavigation("eco", url, "Vô Úy")
        } else if (host == "vouy.io.vn") {
            callWebNavigation("home", "", "Trang Chủ")
        }
    }

    private fun registerNetworkMonitor() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(req, networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkMonitor() {
        if (!networkCallbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // =========================================================================
    // BridgeCallbacks — Nhận sự kiện từ Web (android-bridge.js)
    // =========================================================================

    override fun onThemeChanged(mode: String) {
        runOnUiThread {
            val isDark = mode == "dark"
            val desiredNight = if (isDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            if (AppCompatDelegate.getDefaultNightMode() != desiredNight) {
                AppCompatDelegate.setDefaultNightMode(desiredNight)
            }
            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.isAppearanceLightStatusBars = !isDark
            insetsController.isAppearanceLightNavigationBars = !isDark
        }
    }

    override fun onPlayAudioTrack(track: AudioTrack, playlist: List<AudioTrack>) {
        runOnUiThread {
            val startIdx = playlist.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            audioController.playPlaylist(playlist, startIdx)
        }
    }

    override fun onToggleAudioPlayback() {
        runOnUiThread { audioController.togglePlayPause() }
    }

    override fun onDownloadAudioTrack(track: AudioTrack) {
        runOnUiThread {
            VouyApplication.instance.downloadRepository.enqueueDownload(track)
            Toast.makeText(this, "Bắt đầu tải: ${track.title}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestDownloadStates() {
        runOnUiThread { pushDownloadStatesToWeb() }
    }

    override fun onOpenDownloadsTab() {
        runOnUiThread {
            setLibraryVisible(true)
            binding.bottomNav.selectedItemId = R.id.nav_library
        }
    }

    override fun onShareContent(title: String, text: String, url: String) {
        runOnUiThread {
            val shareText = buildString {
                if (title.isNotBlank()) append(title).append("\n")
                if (text.isNotBlank()) append(text).append("\n")
                append(url)
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            startActivity(Intent.createChooser(intent, "Chia sẻ từ Vô Úy Blog"))
        }
    }

    override fun onWorkspaceModeChanged(isStudio: Boolean, pageUrl: String) {
        runOnUiThread { setStudioFullscreen(isStudio) }
    }

    override fun onAuthStateChanged(loggedIn: Boolean, email: String, role: String) {
        runOnUiThread {
            isLoggedInWeb = loggedIn
            val lib = binding.libraryPanel
            if (loggedIn) {
                lib.tvToolsTitle.text = "Phòng Hoằng Pháp & Công Cụ (${if (role == "super_admin") "Admin" else "Thành viên"})"
                lib.tvToolsSub.text = "Đã đăng nhập: $email — Chạm để mở thanh công cụ"
            } else {
                lib.tvToolsTitle.text = "Phòng Hoằng Pháp & Công Cụ Media"
                lib.tvToolsSub.text = "Đăng nhập để mở Studio Audio/Video, PDF, Xóa Logo AI..."
            }
        }
    }

    override fun onSyncLunarCalendarData(rawMarkdown: String) {
        VouyApplication.instance.snapshotStore.saveLunarCalendarRaw(rawMarkdown)
    }

    override fun onFileSavedToast(fileName: String) {
        runOnUiThread {
            Toast.makeText(this, "Đã lưu thành công: $fileName", Toast.LENGTH_LONG).show()
        }
    }

    private fun escapeJs(s: String): String =
        s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n")

    companion object {
        private const val HOME_URL = "https://vouy.io.vn/"
        private const val FILTER_ALL = "__ALL__"
        private const val FILTER_DOWNLOADING = "__DOWNLOADING__"
        const val ACTION_OPEN_DOWNLOADS = "vn.io.vouy.app.ACTION_OPEN_DOWNLOADS"
    }
}
