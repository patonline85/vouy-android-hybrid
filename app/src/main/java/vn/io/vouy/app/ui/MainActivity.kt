package vn.io.vouy.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import androidx.appcompat.view.ContextThemeWrapper
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import vn.io.vouy.app.BuildConfig
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.auth.GoogleAuthHelper
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.DownloadStatus
import vn.io.vouy.app.data.PlaybackUiState
import vn.io.vouy.app.databinding.ActivityMainBinding
import vn.io.vouy.app.databinding.DialogFullPlayerBinding
import vn.io.vouy.app.databinding.DialogPermissionsBinding
import vn.io.vouy.app.databinding.DialogPracticeSheetBinding
import vn.io.vouy.app.databinding.DialogSettingsBinding
import vn.io.vouy.app.databinding.DialogUpdateProgressBinding
import vn.io.vouy.app.download.ChunkedBlobExporter
import vn.io.vouy.app.download.DownloadRepository
import vn.io.vouy.app.location.NativeLocationHelper
import vn.io.vouy.app.media.AudioPlayerController
import vn.io.vouy.app.notifications.LunarReminderScheduler
import vn.io.vouy.app.notifications.VouyFirebaseMessagingService
import vn.io.vouy.app.update.AppUpdateInfo
import vn.io.vouy.app.update.AppUpdateManager
import vn.io.vouy.app.update.StoreUpdateBridge
import vn.io.vouy.app.webview.OfflineMirrorInterceptor
import vn.io.vouy.app.webview.VouyAndroidBridge
import vn.io.vouy.app.webview.VouyWebChromeClient
import vn.io.vouy.app.webview.VouyWebViewClient
import java.io.File
import java.net.URLDecoder
import java.text.DecimalFormat
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity(), VouyAndroidBridge.BridgeCallbacks {

    private lateinit var binding: ActivityMainBinding
    private lateinit var audioController: AudioPlayerController
    private lateinit var offlineInterceptor: OfflineMirrorInterceptor
    private lateinit var blobExporter: ChunkedBlobExporter
    private lateinit var webViewClient: VouyWebViewClient
    private lateinit var downloadedAdapter: DownloadedTrackAdapter

    private val mainHandler = Handler(Looper.getMainLooper())
    private val speedFormatter = DecimalFormat("0.##")

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingMediaPermRequest: PermissionRequest? = null
    private var pendingLocationToWeb: Boolean = false

    private var allTracksCache: List<AudioTrack> = emptyList()
    private var currentFilterCategory: String = FILTER_ALL
    private var currentSearchQuery: String = ""
    private var isLibraryVisible: Boolean = false
    private var isStudioFullscreen: Boolean = false
    private var isCurrentThemeDark: Boolean = false
    private var isBridgeReady: Boolean = false
    private var isFirstPaintReady: Boolean = false
    private var splashStartMs: Long = 0L
    private var lastBackPressedMs: Long = 0L
    private var pendingDeepLinkUrl: String? = null
    private var pendingNavCommand: Triple<String, String, String>? = null
    private var networkCallbackRegistered: Boolean = false
    private var permissionsDialogRefresh: (() -> Unit)? = null
    private var swipeStartX: Float = 0f
    private var swipeStartY: Float = 0f
    private var isTrackingLeftSwipe: Boolean = false
    private var isLoggedInWeb: Boolean = false
    private var pendingAuthTarget: String? = null
    private var pendingAuthNonce: String? = null
    private var isGoogleAuthInFlight: Boolean = false
    private var latestAvailableUpdate: AppUpdateInfo? = null
    private var pendingInstallApkFile: File? = null
    private var updateDownloadJob: Job? = null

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
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        pendingGeoCallback?.invoke(pendingGeoOrigin, granted, false)
        pendingGeoOrigin = null
        pendingGeoCallback = null
        if (pendingLocationToWeb) {
            pendingLocationToWeb = false
            if (!granted) {
                Toast.makeText(this, "Chưa bật quyền GPS — đang định vị gần đúng qua mạng...", Toast.LENGTH_SHORT).show()
            }
            fetchAndSendNativeLocation()
        }
        permissionsDialogRefresh?.invoke()
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val req = pendingMediaPermRequest
        pendingMediaPermRequest = null
        if (req != null) {
            if (granted) {
                req.grant(req.resources)
            } else {
                req.deny()
            }
        }
        permissionsDialogRefresh?.invoke()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        permissionsDialogRefresh?.invoke()
    }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionsDialogRefresh?.invoke()
        if (granted) {
            Toast.makeText(this, "Đã cấp quyền Bộ nhớ & Âm thanh", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                this,
                "Chưa cấp quyền Bộ nhớ — bạn có thể bấm 'Cài đặt ứng dụng' để bật thủ công",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val safFolderPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@registerForActivityResult
        val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { contentResolver.takePersistableUriPermission(treeUri, takeFlags) }
        val folderName = runCatching {
            DocumentFile.fromTreeUri(this, treeUri)?.name
        }.getOrNull().orEmpty().ifBlank {
            treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: "Thư mục đã chọn"
        }
        val label = "Thư mục: $folderName"
        VouyApplication.instance.downloadRepository.setCustomSafFolder(treeUri, label)
        renderFilteredDownloads()
        permissionsDialogRefresh?.invoke()
        Toast.makeText(this, "Đã chọn vị trí lưu mới: $label", Toast.LENGTH_LONG).show()
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runOnUiThread { updateOfflineBanner(false) }
        }

        override fun onLost(network: Network) {
            runOnUiThread { updateOfflineBanner(!offlineInterceptor.isNetworkAvailable()) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // A2: Giữ splash mượt cho đến khi khung Trang Chủ vẽ xong lần đầu (tối đa 2.2 giây)
        splashStartMs = System.currentTimeMillis()
        val splash = installSplashScreen()
        splash.setKeepOnScreenCondition {
            !isFirstPaintReady && (System.currentTimeMillis() - splashStartMs < 2200L)
        }
        splash.setOnExitAnimationListener { provider ->
            provider.view.animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction { provider.remove() }
                .start()
        }

        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val app = VouyApplication.instance
        offlineInterceptor = OfflineMirrorInterceptor(this, app.snapshotStore)
        blobExporter = ChunkedBlobExporter(this)
        audioController = AudioPlayerController(this) { trackId, title, wasLocalFile, fallbackAttempted ->
            runOnUiThread {
                if (fallbackAttempted) {
                    Toast.makeText(
                        this,
                        "Tệp ngoại tuyến bị lỗi — đang tự phát trực tuyến: $title",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    showPlaybackErrorDialog(trackId, title, wasLocalFile)
                }
            }
        }
        audioController.connect()

        setupEdgeToEdgeInsets()
        setupWebView()
        setupBottomNavigation()
        setupLibraryPanel()
        setupMiniPlayer()
        setupBackNavigation()
        observeAppFlows()
        registerNetworkMonitor()
        VouyFirebaseMessagingService.syncTopicSubscriptions(this)

        // Đồng bộ màu Native ngay theo chế độ Sáng/Tối đã lưu (không lệ thuộc Dark Mode hệ điều hành)
        val savedTheme = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE).getString("theme_mode", "system")
        val osDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val initialDark = when (savedTheme) {
            "dark" -> true
            "light" -> false
            else -> osDark
        }
        applyLiveNativeTheme(initialDark)

        handleIncomingIntent(intent, isInitialLaunch = true)

        binding.mainWebView.loadUrl(HOME_URL)
        updateOfflineBanner(!offlineInterceptor.isNetworkAvailable())

        // A4 + Bug 4: Hiển thị hộp thoại Cấp quyền gọn gàng lần đầu sử dụng hoặc khi nâng cấp lên v2.1 chưa cấp quyền Bộ nhớ
        val prefs = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val needOnboard = !prefs.getBoolean("permissions_onboarded_v2", false) ||
            (!prefs.getBoolean("permissions_onboarded_v21", false) && !isStoragePermissionGranted())
        if (needOnboard) {
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    prefs.edit()
                        .putBoolean("permissions_onboarded_v2", true)
                        .putBoolean("permissions_onboarded_v21", true)
                        .apply()
                    showPermissionsCenterDialog()
                }
            }, 1200L)
        }

        // Tự động kiểm tra bản cập nhật mới từ Cloudflare dl.vouy.io.vn (giới hạn 4 giờ/lần khi tự động)
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed && offlineInterceptor.isNetworkAvailable()) {
                checkAppUpdate(forceManual = false)
            }
        }, 3500L)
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
        permissionsDialogRefresh?.invoke()
        // Nếu người dùng bấm Back đóng Chrome Custom Tabs giữa chừng -> tắt loadingOverlay bên Web ngay
        val staleNonce = pendingAuthNonce
        val staleTarget = pendingAuthTarget
        if (staleNonce != null && staleTarget != null) {
            mainHandler.postDelayed({
                if (pendingAuthNonce == staleNonce) {
                    pendingAuthNonce = null
                    pendingAuthTarget = null
                    isGoogleAuthInFlight = false
                    deliverGoogleCredentialToWeb(staleTarget, "", "", "cancelled")
                }
            }, 450L)
        }

        // Sau khi người dùng bật quyền cài đặt từ nguồn này -> tự mở tiếp trình cài đặt APK cập nhật
        val apkToInstall = pendingInstallApkFile
        if (apkToInstall != null && apkToInstall.exists() &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls())
        ) {
            pendingInstallApkFile = null
            launchApkInstaller(apkToInstall)
        }
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        binding.mainWebView.onPause()
        super.onPause()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Bug 8 fix: Chỉ kích hoạt vuốt trái -> phải khi đã đăng nhập Web, tránh chạm nhầm khi cuộn nội dung hoặc đọc bài
        if (isLoggedInWeb && !isLibraryVisible && !isStudioFullscreen) {
            val density = resources.displayMetrics.density
            val edgeMin = 16f * density
            val edgeMax = 56f * density
            val swipeMinDx = 64f * density

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeStartX = ev.rawX
                    swipeStartY = ev.rawY
                    isTrackingLeftSwipe = swipeStartX in edgeMin..edgeMax
                }
                MotionEvent.ACTION_UP -> {
                    if (isTrackingLeftSwipe) {
                        val dx = ev.rawX - swipeStartX
                        val dy = kotlin.math.abs(ev.rawY - swipeStartY)
                        if (dx > swipeMinDx && dx > dy * 2.0f) {
                            binding.mainWebView.evaluateJavascript(
                                "window.__VOUY_OPEN_SIDEBAR_IF_LOGGED_IN__ && window.__VOUY_OPEN_SIDEBAR_IF_LOGGED_IN__();",
                                null
                            )
                        }
                    }
                    isTrackingLeftSwipe = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    isTrackingLeftSwipe = false
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        updateDownloadJob?.cancel()
        unregisterNetworkMonitor()
        mainHandler.removeCallbacksAndMessages(null)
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
            view.setPadding(sysBars.left, sysBars.top, sysBars.right, maxOf(sysBars.bottom, ime.bottom))
            pushSafeAreaToWeb()
            // Tiêu thụ inset sau khi rootContainer đã chừa lề an toàn để BottomNavigationView không cộng trùng trên máy có thanh 3 nút
            WindowInsetsCompat.CONSUMED
        }

        // Ghi đè listener nội bộ của Material3 BottomNavigationView: luôn giữ paddingBottom = 0dp
        // (khắc phục triệt để lỗi mất icon/chữ menu dưới khi điện thoại bật 3 nút điều hướng trong màn hình)
        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomNav) { v, _ ->
            v.setPadding(0, 0, 0, 0)
            for (i in 0 until binding.bottomNav.childCount) {
                binding.bottomNav.getChildAt(i).setPadding(0, 0, 0, 0)
            }
            WindowInsetsCompat.CONSUMED
        }
        binding.bottomNav.setPadding(0, 0, 0, 0)
        ViewCompat.requestApplyInsets(binding.rootContainer)
    }

    private fun pushSafeAreaToWeb() {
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
            // B24: Chặn trộn nội dung HTTP không an toàn trên trang HTTPS
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = "$userAgentString VouyAndroidApp/2.3"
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

        // B13: Tự động tiêm bridge cho tên miền vouy.io.vn nếu server chưa kịp nhúng thẻ script
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val bridgeScript = runCatching {
                assets.open("offline_bundle/android-bridge.js").bufferedReader().use { it.readText() }
            }.getOrNull()
            if (!bridgeScript.isNullOrBlank()) {
                WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    bridgeScript,
                    setOf("https://vouy.io.vn")
                )
            }
        }

        webViewClient = VouyWebViewClient(
            context = this,
            offlineInterceptor = offlineInterceptor,
            snapshotStore = VouyApplication.instance.snapshotStore,
            onPageLoadingChanged = { loading ->
                binding.pageProgressBar.visibility = if (loading) View.VISIBLE else View.GONE
            },
            onFirstVisualCommit = {
                isFirstPaintReady = true
            },
            onPageFinishedCallback = { _, _ ->
                isFirstPaintReady = true
                pushSafeAreaToWeb()
                pushDownloadStatesToWeb()
                pushAudioStateToWeb(audioController.state.value)
                pendingDeepLinkUrl?.let { target ->
                    pendingDeepLinkUrl = null
                    navigateToWebUrl(target)
                }
            },
            onCmsAudioDownloadRequested = { recordId, audioUrl ->
                runOnUiThread {
                    Toast.makeText(this, "Đang chuẩn bị tải Pháp Thoại về kho ngoại tuyến...", Toast.LENGTH_SHORT).show()
                }
                VouyApplication.instance.downloadRepository.enqueueFromCmsUrl(recordId, audioUrl) { resolvedTitle ->
                    runOnUiThread {
                        Toast.makeText(this, "Đang tải: $resolvedTitle", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onRenderProcessCrashed = {
                Toast.makeText(this, "Đang khôi phục giao diện Vô Úy...", Toast.LENGTH_SHORT).show()
                recreate()
            },
            onAuthUrlIntercepted = { target, _ ->
                runOnUiThread { startHybridGoogleSignIn(target) }
                true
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
                if (NativeLocationHelper.hasAnyLocationPermission(this)) {
                    callback.invoke(origin, true, false)
                } else {
                    pendingGeoOrigin = origin
                    pendingGeoCallback = callback
                    locationPermissionLauncher.launch(LOCATION_PERMISSIONS)
                }
            },
            onPopupUrlRequested = { uri ->
                webViewClient.handleUrlNavigation(uri)
            },
            onMediaPermissionRequested = { request ->
                val originHost = request.origin?.host?.lowercase().orEmpty()
                val isVouyOrigin = originHost == "vouy.io.vn" || originHost.endsWith(".vouy.io.vn")
                val wantsAudio = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                if (isVouyOrigin && wantsAudio) {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(request.resources)
                    } else {
                        pendingMediaPermRequest = request
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                } else {
                    val safeOnly = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }.toTypedArray()
                    if (safeOnly.isNotEmpty()) request.grant(safeOnly) else request.deny()
                }
            }
        )

        // A5 + B6: Bắt cả link tải Pháp Thoại CMS lẫn blob: URL từ bất kỳ thư viện Studio nào
        wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val guessedName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                val qUrl = org.json.JSONObject.quote(url)
                val qName = org.json.JSONObject.quote(guessedName)
                val qMime = org.json.JSONObject.quote(mimeType ?: "")
                wv.evaluateJavascript("window.__VOUY_EXPORT_BLOB__ && window.__VOUY_EXPORT_BLOB__($qUrl, $qName, $qMime);", null)
                return@setDownloadListener
            }

            val parsedUri = Uri.parse(url)
            val cmsRecordId = VouyWebViewClient.extractCmsAudioRecordId(parsedUri)
            if (cmsRecordId != null) {
                val cleanUrl = parsedUri.buildUpon().clearQuery().build().toString()
                Toast.makeText(this, "Đang thêm Pháp Thoại vào kho tải về...", Toast.LENGTH_SHORT).show()
                VouyApplication.instance.downloadRepository.enqueueFromCmsUrl(cmsRecordId, cleanUrl) { title ->
                    runOnUiThread { Toast.makeText(this, "Đang tải: $title", Toast.LENGTH_SHORT).show() }
                }
                return@setDownloadListener
            }

            enqueueHttpDownload(url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun enqueueHttpDownload(url: String, userAgent: String, contentDisposition: String, mimeType: String) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            Toast.makeText(this, "Vui lòng cấp quyền lưu trữ rồi thử tải lại", Toast.LENGTH_SHORT).show()
            return
        }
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
                    showPracticeBottomSheet()
                    false
                }
                R.id.nav_library -> {
                    setLibraryVisible(true)
                    true
                }
                else -> false
            }
        }

        // B15: Bấm lại tab đang chọn -> cuộn lên đầu hoặc tải lại trang gốc của tab
        binding.bottomNav.setOnItemReselectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> callWebNavigation("home", "", "Trang Chủ")
                R.id.nav_radio -> callWebNavigation("eco_reload", "https://radio.vouy.io.vn/", "Nghe Pháp Thoại")
                R.id.nav_blog -> callWebNavigation("eco_reload", "https://blog.vouy.io.vn/", "Vô Úy Blog")
                R.id.nav_practice -> showPracticeBottomSheet()
                R.id.nav_library -> binding.libraryPanel.rvDownloadedTracks.smoothScrollToPosition(0)
            }
        }

        binding.btnOfflineOpenLibrary.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_library
        }

        binding.btnExitStudioBar.setOnClickListener {
            setStudioFullscreen(false)
        }
    }

    // A6: Bottom Sheet Tu Học chuẩn Android mở chính xác Niệm Kinh, Lịch Âm & Kinh Văn k.vouy.io.vn
    private fun showPracticeBottomSheet() {
        if (isFinishing || isDestroyed) return
        val themeRes = if (isCurrentThemeDark) R.style.Theme_Vouy_BottomSheet_Dark else R.style.Theme_Vouy_BottomSheet_Light
        val sheet = BottomSheetDialog(this, themeRes)
        val sheetBinding = DialogPracticeSheetBinding.inflate(LayoutInflater.from(this))

        val isDark = isCurrentThemeDark
        val paperColor = Color.parseColor(if (isDark) "#1E1919" else "#F9F7F2")
        val surfaceColor = Color.parseColor(if (isDark) "#2A2424" else "#FFFFFF")
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
        val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")

        sheetBinding.practiceSheetRoot.setBackgroundColor(surfaceColor)
        sheetBinding.practiceHandle.backgroundTintList = ColorStateList.valueOf(dividerColor)
        sheetBinding.tvPracticeHeading.setTextColor(inkColor)
        sheetBinding.tvPracticeSubtitle.setTextColor(mutedColor)

        listOf(
            Triple(sheetBinding.cardPracticeNiemKinh, sheetBinding.ivPracticeNiemKinh, Pair(sheetBinding.tvNiemKinhTitle, sheetBinding.tvNiemKinhSub)),
            Triple(sheetBinding.cardPracticeLich, sheetBinding.ivPracticeLich, Pair(sheetBinding.tvLichTitle, sheetBinding.tvLichSub)),
            Triple(sheetBinding.cardPracticeKinhVan, sheetBinding.ivPracticeKinhVan, Pair(sheetBinding.tvKinhVanTitle, sheetBinding.tvKinhVanSub))
        ).forEach { (card, icon, texts) ->
            card.setCardBackgroundColor(paperColor)
            card.strokeColor = dividerColor
            icon.imageTintList = ColorStateList.valueOf(clayColor)
            icon.backgroundTintList = ColorStateList.valueOf(pillBgColor)
            texts.first.setTextColor(inkColor)
            texts.second.setTextColor(mutedColor)
        }

        sheet.setContentView(sheetBinding.root)

        sheetBinding.cardPracticeNiemKinh.setOnClickListener {
            sheet.dismiss()
            setLibraryVisible(false)
            binding.bottomNav.menu.findItem(R.id.nav_practice)?.isChecked = true
            callWebNavigation("eco", "https://niemkinh.vouy.io.vn/", "Tiện Ích Niệm Kinh")
        }
        sheetBinding.cardPracticeLich.setOnClickListener {
            sheet.dismiss()
            setLibraryVisible(false)
            binding.bottomNav.menu.findItem(R.id.nav_practice)?.isChecked = true
            callWebNavigation("eco", "https://lich.vouy.io.vn/", "Lịch Âm Lễ Phật")
        }
        sheetBinding.cardPracticeKinhVan.setOnClickListener {
            sheet.dismiss()
            setLibraryVisible(false)
            binding.bottomNav.menu.findItem(R.id.nav_practice)?.isChecked = true
            callWebNavigation("eco", "https://k.vouy.io.vn/", "Kinh Văn Phật Giáo")
        }
        runCatching { sheet.show() }
    }

    private fun requiredStoragePermission(): String? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            if (BuildConfig.IS_PLAY_STORE) null else Manifest.permission.READ_MEDIA_AUDIO
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
            if (BuildConfig.IS_PLAY_STORE) null else Manifest.permission.READ_EXTERNAL_STORAGE
        else -> Manifest.permission.WRITE_EXTERNAL_STORAGE
    }

    private fun isStoragePermissionGranted(): Boolean {
        val perm = requiredStoragePermission() ?: return true
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    // Bug 4: Hộp thoại chọn vị trí lưu Pháp Thoại đã tải về (Music/VoUy, Bộ nhớ riêng, hoặc Thư mục tùy chọn SAF / Thẻ SD)
    private fun showStorageLocationDialog() {
        if (isFinishing || isDestroyed) return
        val repo = VouyApplication.instance.downloadRepository
        val options = arrayOf(
            "Music/VoUy (Bộ nhớ công khai — Khuyên dùng)",
            "Bộ nhớ riêng của ứng dụng (Ẩn khỏi trình nghe nhạc khác)",
            "Chọn thư mục tùy ý (Bộ nhớ trong / Thẻ nhớ SD)..."
        )
        val currentIdx = when (repo.getStorageMode()) {
            DownloadRepository.STORAGE_PUBLIC_MUSIC -> 0
            DownloadRepository.STORAGE_APP_PRIVATE -> 1
            DownloadRepository.STORAGE_CUSTOM_SAF -> 2
            else -> 0
        }
        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Vị Trí Lưu Pháp Thoại Đã Tải")
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                when (which) {
                    0 -> {
                        repo.setStorageMode(DownloadRepository.STORAGE_PUBLIC_MUSIC)
                        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !isStoragePermissionGranted()) {
                            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                        renderFilteredDownloads()
                        permissionsDialogRefresh?.invoke()
                        dialog.dismiss()
                        Toast.makeText(this, "Bài tải mới sẽ lưu vào thư mục Music/VoUy", Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        repo.setStorageMode(DownloadRepository.STORAGE_APP_PRIVATE)
                        renderFilteredDownloads()
                        permissionsDialogRefresh?.invoke()
                        dialog.dismiss()
                        Toast.makeText(this, "Bài tải mới sẽ lưu vào bộ nhớ riêng ứng dụng", Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        dialog.dismiss()
                        runCatching {
                            safFolderPickerLauncher.launch(null)
                        }.onFailure {
                            Toast.makeText(this, "Thiết bị không hỗ trợ trình chọn thư mục hệ thống", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    // A4 + Bug 4: Trung Tâm Quyền Vô Úy (Thông báo, Vị trí, Micro, Bộ nhớ & Thư mục lưu, Báo thức, Pin)
    private fun showPermissionsCenterDialog() {
        if (isFinishing || isDestroyed) return
        val dlgCtx = themedDialogContext()
        val dlgBinding = DialogPermissionsBinding.inflate(LayoutInflater.from(dlgCtx))
        val repo = VouyApplication.instance.downloadRepository

        val isDark = isCurrentThemeDark
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")

        dlgBinding.tvPermHeading.setTextColor(inkColor)
        dlgBinding.tvPermSubtitle.setTextColor(mutedColor)
        listOf(
            dlgBinding.permRowNotification,
            dlgBinding.permRowLocation,
            dlgBinding.permRowMic,
            dlgBinding.permRowStorage,
            dlgBinding.permRowStorageFolder,
            dlgBinding.permRowAlarm,
            dlgBinding.permRowBattery
        ).forEach { row ->
            row.setTextColor(inkColor)
            row.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        }

        fun refreshStatuses() {
            val notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val locGranted = NativeLocationHelper.hasAnyLocationPermission(this)
            val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val storageGranted = isStoragePermissionGranted()
            val alarmGranted = LunarReminderScheduler.canUseExactAlarms(this)
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val batteryExempt = pm?.isIgnoringBatteryOptimizations(packageName) == true

            setPermText(dlgBinding.permRowNotification, "Thông báo (Radio nền, Tải file, Nhắc lịch)", notifGranted)
            setPermText(dlgBinding.permRowLocation, "Vị trí GPS & Mạng (Thời tiết địa phương)", locGranted)
            setPermText(dlgBinding.permRowMic, "Micro thu âm (Phòng Thu Studio)", micGranted)
            val storageLabel = when {
                BuildConfig.IS_PLAY_STORE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    "Bộ nhớ an toàn Android 10+ (Scoped MediaStore / SAF)"
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    "Bộ nhớ & Âm thanh (Đọc/Lưu tệp Pháp Thoại)"
                else ->
                    "Bộ nhớ lưu trữ (Pháp Thoại & Studio)"
            }
            setPermText(dlgBinding.permRowStorage, storageLabel, storageGranted)
            dlgBinding.permRowStorageFolder.text = "Vị trí lưu Pháp Thoại đã tải\n📂 ${repo.getStorageDisplayLabel()} — Chạm để đổi"
            if (BuildConfig.IS_PLAY_STORE) {
                dlgBinding.permRowAlarm.visibility = View.GONE
            } else {
                dlgBinding.permRowAlarm.visibility = View.VISIBLE
                setPermText(dlgBinding.permRowAlarm, "Báo thức chính xác (Nhắc Lịch Âm & Niệm Kinh đúng giờ)", alarmGranted)
            }
            setPermText(dlgBinding.permRowBattery, "Chạy nền không bị tắt (Miễn tối ưu pin)", batteryExempt)
        }

        permissionsDialogRefresh = { refreshStatuses() }
        refreshStatuses()

        dlgBinding.permRowNotification.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                Toast.makeText(this, "Quyền Thông báo đã được bật sẵn", Toast.LENGTH_SHORT).show()
            }
        }
        dlgBinding.permRowLocation.setOnClickListener {
            locationPermissionLauncher.launch(LOCATION_PERMISSIONS)
        }
        dlgBinding.permRowMic.setOnClickListener {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        dlgBinding.permRowStorage.setOnClickListener {
            val reqPerm = requiredStoragePermission()
            if (reqPerm == null || isStoragePermissionGranted()) {
                Toast.makeText(this, "Quyền lưu trữ đã sẵn sàng", Toast.LENGTH_SHORT).show()
            } else {
                storagePermissionLauncher.launch(reqPerm)
            }
        }
        dlgBinding.permRowStorageFolder.setOnClickListener {
            showStorageLocationDialog()
        }
        dlgBinding.permRowAlarm.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                }.onFailure {
                    Toast.makeText(this, "Mở Cài đặt ứng dụng để cấp quyền Báo thức & Nhắc nhở", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Thiết bị đã tự hỗ trợ Báo thức chính xác", Toast.LENGTH_SHORT).show()
            }
        }
        dlgBinding.permRowBattery.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }.onFailure {
                runCatching {
                    val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    startActivity(i)
                }
            }
        }

        val dialog = MaterialAlertDialogBuilder(dlgCtx)
            .setView(dlgBinding.root)
            .setPositiveButton("Hoàn tất", null)
            .setNeutralButton("Cài đặt ứng dụng") { _, _ ->
                runCatching {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
            .create()
        dialog.setOnDismissListener { permissionsDialogRefresh = null }
        dialog.show()
    }

    private fun setPermText(tv: TextView, label: String, granted: Boolean) {
        val badge = if (granted) "✅ Đã cấp" else "👉 Chạm để cấp"
        tv.text = "$label\n$badge"
    }

    private fun fetchAndSendNativeLocation() {
        lifecycleScope.launch {
            val resolved = NativeLocationHelper.resolveCurrentLocation(this@MainActivity)
            if (resolved != null) {
                sendLocationToWeb(resolved.latitude, resolved.longitude, resolved.cityName, resolved.sourceLabel)
                Toast.makeText(
                    this@MainActivity,
                    "Đã cập nhật thời tiết (${resolved.sourceLabel}): ${resolved.cityName}",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                binding.mainWebView.evaluateJavascript(
                    "window.__VOUY_ON_NATIVE_LOCATION_ERROR__ && window.__VOUY_ON_NATIVE_LOCATION_ERROR__();",
                    null
                )
                Toast.makeText(
                    this@MainActivity,
                    "Chưa lấy được vị trí — hãy kiểm tra GPS/kết nối mạng hoặc nhập tên tỉnh/thành",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun sendLocationToWeb(lat: Double, lon: Double, cityName: String, sourceLabel: String) {
        val qCity = org.json.JSONObject.quote(cityName)
        val qSource = org.json.JSONObject.quote(sourceLabel)
        binding.mainWebView.evaluateJavascript(
            "window.__VOUY_ON_NATIVE_LOCATION__ && window.__VOUY_ON_NATIVE_LOCATION__($lat, $lon, $qCity, $qSource);",
            null
        )
    }

    private fun setupLibraryPanel() {
        val lib = binding.libraryPanel

        downloadedAdapter = DownloadedTrackAdapter(
            onPlayClick = { track ->
                if (track.status == DownloadStatus.FAILED) {
                    showPlaybackErrorDialog(track.id, track.title, wasLocalFile = true)
                    return@DownloadedTrackAdapter
                }
                val completed = getFilteredTracks().filter { it.status == DownloadStatus.COMPLETED }
                val idx = completed.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                if (audioController.state.value.trackId == track.id && audioController.state.value.hasTrack) {
                    audioController.togglePlayPause()
                } else {
                    audioController.playPlaylist(completed, idx)
                }
            },
            onMoreClick = { anchor, track -> showTrackOptionsMenu(anchor, track) }
        )

        lib.rvDownloadedTracks.layoutManager = LinearLayoutManager(this)
        lib.rvDownloadedTracks.adapter = downloadedAdapter
        lib.storageLocationBar.setOnClickListener { showStorageLocationDialog() }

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

        lib.btnOpenSettings.setOnClickListener { showSettingsDialog() }
    }

    private fun showTrackOptionsMenu(anchor: View, track: AudioTrack) {
        val popup = PopupMenu(themedDialogContext(), anchor)
        if (track.status == DownloadStatus.FAILED) popup.menu.add(0, 1, 0, "Thử tải lại")
        if (track.status == DownloadStatus.COMPLETED) {
            popup.menu.add(0, 5, 0, "Tải lại tệp âm thanh")
            popup.menu.add(0, 2, 1, "Xuất bản sao vào Music/VoUy")
            popup.menu.add(0, 3, 2, "Chia sẻ tệp âm thanh")
        }
        popup.menu.add(0, 4, 3, "Xóa khỏi bộ nhớ máy")

        popup.setOnMenuItemClickListener { item ->
            val repo = VouyApplication.instance.downloadRepository
            when (item.itemId) {
                1, 5 -> {
                    repo.enqueueDownload(track, forceRedownload = true)
                    Toast.makeText(this, "Đang tải lại: ${track.title}", Toast.LENGTH_SHORT).show()
                }
                2 -> {
                    val uri = repo.exportToDeviceMusic(track)
                    Toast.makeText(this, if (uri != null) "Đã xuất bản sao vào Music/VoUy" else "Không thể xuất tệp lúc này", Toast.LENGTH_SHORT).show()
                }
                3 -> shareLocalAudioFile(track)
                4 -> {
                    MaterialAlertDialogBuilder(themedDialogContext())
                        .setTitle("Xóa Pháp Thoại đã tải?")
                        .setMessage("Xóa \"${track.title}\" khỏi bộ nhớ ngoại tuyến của ứng dụng?")
                        .setPositiveButton("Xóa") { _, _ ->
                            if (audioController.state.value.trackId == track.id) audioController.stopPlayback()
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
        if (track.localPath.isBlank()) {
            Toast.makeText(this, "Không tìm thấy tệp âm thanh", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val uri = if (track.localPath.startsWith("content://")) {
                Uri.parse(track.localPath)
            } else {
                val file = File(track.localPath)
                if (!file.exists()) {
                    Toast.makeText(this, "Không tìm thấy tệp âm thanh", Toast.LENGTH_SHORT).show()
                    return
                }
                FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            }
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
        if (isFinishing || isDestroyed) return
        val dlgCtx = themedDialogContext()
        val sb = DialogSettingsBinding.inflate(LayoutInflater.from(dlgCtx))
        val prefs = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val repo = VouyApplication.instance.downloadRepository
        val chHour = prefs.getInt("chant_hour", 19)
        val chMin = prefs.getInt("chant_minute", 30)
        val timeLabel = String.format(Locale.US, "%02d:%02d", chHour, chMin)
        val curVer = AppUpdateManager.currentVersionName()

        val isDark = isCurrentThemeDark
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
        val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")

        sb.tvSettingsHeading.setTextColor(inkColor)
        sb.tvSettingsVersion.setTextColor(mutedColor)
        sb.tvSettingsVersion.text = "Phiên bản hiện tại: v$curVer"
        sb.settingsDivider.setBackgroundColor(dividerColor)

        val checkTint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(clayColor, mutedColor)
        )
        listOf(sb.cbRemindLunar, sb.cbRemindChant, sb.cbPushRadio, sb.cbPushBlog, sb.cbWifiOnly).forEach { cb ->
            cb.setTextColor(inkColor)
            cb.buttonTintList = checkTint
        }

        sb.cbRemindLunar.isChecked = prefs.getBoolean("remind_lunar", true)
        sb.cbRemindChant.isChecked = prefs.getBoolean("remind_daily_chant", false)
        sb.cbRemindChant.text = "Nhắc thời khóa Niệm Kinh hằng ngày ($timeLabel)"
        sb.cbPushRadio.isChecked = prefs.getBoolean("push_radio", true)
        sb.cbPushBlog.isChecked = prefs.getBoolean("push_blog", true)
        sb.cbWifiOnly.isChecked = repo.isWifiOnlyEnabled()

        listOf(
            sb.btnSettingsCheckUpdate,
            sb.btnSettingsChantTime,
            sb.btnSettingsStorageFolder,
            sb.btnSettingsPermissions,
            sb.btnSettingsPrivacy
        ).forEach { btn ->
            btn.setTextColor(inkColor)
            btn.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        }

        val knownUpdate = latestAvailableUpdate
        sb.btnSettingsCheckUpdate.text = when {
            BuildConfig.IS_PLAY_STORE ->
                "🔄 Kiểm tra cập nhật trên Google Play\nHiện tại: v$curVer • Cập nhật chính thức qua Google Play"
            knownUpdate != null && AppUpdateManager.compareVersions(knownUpdate.versionName, curVer) > 0 ->
                "✨ Có bản cập nhật mới: v${knownUpdate.versionName}\nChạm để tải và cài đặt từ dl.vouy.io.vn"
            else ->
                "🔄 Kiểm tra cập nhật ứng dụng\nHiện tại: v$curVer • Nguồn: dl.vouy.io.vn"
        }
        sb.btnSettingsChantTime.text = "⏰ Chọn giờ nhắc Niệm Kinh hằng ngày\nGiờ hiện tại: $timeLabel"
        sb.btnSettingsStorageFolder.text = "📂 Vị trí lưu Pháp Thoại đã tải\n${repo.getStorageDisplayLabel()}"

        val dialog = MaterialAlertDialogBuilder(dlgCtx)
            .setView(sb.root)
            .setPositiveButton("Lưu & Thử") { _, _ ->
                val remindLunar = sb.cbRemindLunar.isChecked
                val remindChant = sb.cbRemindChant.isChecked
                val pushRadio = sb.cbPushRadio.isChecked
                val pushBlog = sb.cbPushBlog.isChecked
                val wifiOnly = sb.cbWifiOnly.isChecked

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    (remindLunar || remindChant || pushRadio || pushBlog) &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                prefs.edit()
                    .putBoolean("remind_lunar", remindLunar)
                    .putBoolean("remind_daily_chant", remindChant)
                    .putBoolean("push_radio", pushRadio)
                    .putBoolean("push_blog", pushBlog)
                    .apply()
                repo.setWifiOnlyEnabled(wifiOnly)
                LunarReminderScheduler.clearTodayDeliveredFlags(this)
                LunarReminderScheduler.scheduleAll(this)
                VouyFirebaseMessagingService.syncTopicSubscriptions(this)
                vn.io.vouy.app.notifications.ContentUpdateWorker.ensureScheduled(this)
                LunarReminderScheduler.sendTestNotification(this)
                Toast.makeText(this, "Đã lưu cài đặt & gửi thông báo thử!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Đóng", null)
            .create()

        sb.btnSettingsCheckUpdate.setOnClickListener {
            dialog.dismiss()
            checkAppUpdate(forceManual = true)
        }
        sb.btnSettingsChantTime.setOnClickListener {
            dialog.dismiss()
            showChantTimePicker()
        }
        sb.btnSettingsStorageFolder.setOnClickListener {
            dialog.dismiss()
            showStorageLocationDialog()
        }
        sb.btnSettingsPermissions.setOnClickListener {
            dialog.dismiss()
            showPermissionsCenterDialog()
        }
        sb.btnSettingsPrivacy.setOnClickListener {
            dialog.dismiss()
            webViewClient.openCustomTab(Uri.parse("https://vouy.io.vn/privacy.html"))
        }

        dialog.show()
    }

    // Kiểm tra cập nhật: bản Google Play dùng Play In-App Updates API, bản Direct dùng Cloudflare dl.vouy.io.vn
    private fun checkAppUpdate(forceManual: Boolean) {
        if (!offlineInterceptor.isNetworkAvailable()) {
            if (forceManual) {
                Toast.makeText(this, "Không có kết nối mạng để kiểm tra cập nhật", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (BuildConfig.IS_PLAY_STORE || !BuildConfig.ENABLE_SELF_UPDATE) {
            StoreUpdateBridge.checkPlayStoreUpdate(this, forceManual)
            return
        }
        if (forceManual) {
            Toast.makeText(this, "Đang quét bản mới nhất từ dl.vouy.io.vn...", Toast.LENGTH_SHORT).show()
        }

        lifecycleScope.launch {
            val latest = runCatching {
                AppUpdateManager.checkForUpdate(this@MainActivity, forceManual = forceManual)
            }.getOrNull()

            if (isFinishing || isDestroyed) return@launch

            if (latest != null) {
                latestAvailableUpdate = latest
                AppUpdateManager.notifyUpdateAvailableIfNew(this@MainActivity, latest)
                showUpdateAvailableDialog(latest)
            } else if (forceManual) {
                val remoteRaw = runCatching { AppUpdateManager.fetchLatestRelease() }.getOrNull()
                if (remoteRaw == null) {
                    Toast.makeText(this@MainActivity, "Không thể kết nối dl.vouy.io.vn lúc này", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        "Bạn đang dùng phiên bản mới nhất (v${AppUpdateManager.currentVersionName()})",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(info: AppUpdateInfo) {
        if (isFinishing || isDestroyed) return
        val curVer = AppUpdateManager.currentVersionName()
        val sizeLine = if (info.sizeLabel.isNotBlank()) "\nDung lượng: ${info.sizeLabel}" else ""
        val notesLine = if (info.changelog.isNotBlank()) "\n\nNội dung mới:\n${info.changelog}" else ""
        val message = "Phiên bản hiện tại: v$curVer\nPhiên bản mới nhất: v${info.versionName}$sizeLine\nTệp: ${info.fileName}$notesLine\n\nCập nhật ngay để nhận các bản sửa lỗi và tính năng mới nhất (dữ liệu cá nhân và Pháp Thoại đã tải sẽ được giữ nguyên)."

        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Có bản cập nhật Vô Úy mới!")
            .setMessage(message)
            .setPositiveButton("Cập nhật ngay") { _, _ ->
                AppUpdateManager.clearSkippedVersion(this)
                startUpdateDownloadAndInstall(info)
            }
            .setNegativeButton("Để sau", null)
            .setNeutralButton("Bỏ qua bản này") { _, _ ->
                AppUpdateManager.markVersionSkipped(this, info.versionName)
                Toast.makeText(this, "Đã ẩn nhắc nhở bản v${info.versionName}", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun startUpdateDownloadAndInstall(info: AppUpdateInfo) {
        if (isFinishing || isDestroyed) return
        updateDownloadJob?.cancel()

        val dlgCtx = themedDialogContext()
        val pb = DialogUpdateProgressBinding.inflate(LayoutInflater.from(dlgCtx))
        val isDark = isCurrentThemeDark
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")

        pb.tvUpdateProgressTitle.setTextColor(inkColor)
        pb.tvUpdateProgressTitle.text = "Đang tải Vô Úy v${info.versionName}..."
        pb.tvUpdateProgressSub.setTextColor(mutedColor)
        pb.pbUpdateDownload.progressTintList = ColorStateList.valueOf(clayColor)

        val progressDialog = MaterialAlertDialogBuilder(dlgCtx)
            .setView(pb.root)
            .setCancelable(false)
            .setNegativeButton("Hủy") { _, _ ->
                updateDownloadJob?.cancel()
                Toast.makeText(this, "Đã hủy tải bản cập nhật", Toast.LENGTH_SHORT).show()
            }
            .create()
        progressDialog.show()

        updateDownloadJob = lifecycleScope.launch {
            val result = AppUpdateManager.downloadApk(this@MainActivity, info) { pct, doneBytes, totalBytes ->
                runOnUiThread {
                    if (!progressDialog.isShowing) return@runOnUiThread
                    if (pct >= 0) {
                        pb.pbUpdateDownload.isIndeterminate = false
                        pb.pbUpdateDownload.progress = pct
                        pb.tvUpdateProgressSub.text =
                            "$pct% • ${DownloadedTrackAdapter.formatBytes(doneBytes)} / ${DownloadedTrackAdapter.formatBytes(totalBytes)}"
                    } else {
                        pb.pbUpdateDownload.isIndeterminate = true
                        pb.tvUpdateProgressSub.text = "Đã tải ${DownloadedTrackAdapter.formatBytes(doneBytes)}..."
                    }
                }
            }

            if (progressDialog.isShowing) progressDialog.dismiss()
            if (isFinishing || isDestroyed) return@launch

            result.onSuccess { apkFile ->
                launchApkInstaller(apkFile)
            }.onFailure { err ->
                if (err is java.util.concurrent.CancellationException) return@onFailure
                MaterialAlertDialogBuilder(themedDialogContext())
                    .setTitle("Không thể tải bản cập nhật")
                    .setMessage("${err.localizedMessage ?: "Lỗi kết nối mạng"}.\n\nBạn có muốn mở trang dl.vouy.io.vn trên trình duyệt để tải trực tiếp không?")
                    .setPositiveButton("Mở dl.vouy.io.vn") { _, _ ->
                        webViewClient.openCustomTab(Uri.parse(info.downloadUrl))
                    }
                    .setNegativeButton("Đóng", null)
                    .show()
            }
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        if (!apkFile.exists()) {
            Toast.makeText(this, "Không tìm thấy tệp APK đã tải", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingInstallApkFile = apkFile
            MaterialAlertDialogBuilder(themedDialogContext())
                .setTitle("Cấp quyền cài đặt bản cập nhật")
                .setMessage("Android yêu cầu bật mục 'Cho phép từ nguồn này' cho Vô Úy Blog để cài đặt bản cập nhật mới. Sau khi bật xong, chỉ cần bấm Quay lại.")
                .setPositiveButton("Mở cài đặt") { _, _ ->
                    runCatching {
                        startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:$packageName")
                            )
                        )
                    }.onFailure {
                        Toast.makeText(this, "Hãy bật quyền Cài đặt ứng dụng không xác định cho Vô Úy", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Để sau") { _, _ -> pendingInstallApkFile = null }
                .show()
            return
        }

        runCatching {
            val contentUri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(installIntent)
        }.onFailure {
            Toast.makeText(this, "Không thể mở trình cài đặt APK lúc này", Toast.LENGTH_LONG).show()
        }
    }

    private fun showChantTimePicker() {
        val prefs = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setHour(prefs.getInt("chant_hour", 19))
            .setMinute(prefs.getInt("chant_minute", 30))
            .setTitleText("Chọn giờ nhắc Niệm Kinh hằng ngày")
            .build()
        picker.addOnPositiveButtonClickListener {
            prefs.edit()
                .putInt("chant_hour", picker.hour)
                .putInt("chant_minute", picker.minute)
                .putBoolean("remind_daily_chant", true)
                .apply()
            LunarReminderScheduler.clearTodayDeliveredFlags(this)
            LunarReminderScheduler.scheduleAll(this)
            val label = String.format(Locale.US, "%02d:%02d", picker.hour, picker.minute)
            Toast.makeText(this, "Đã đặt lịch nhắc Niệm Kinh lúc $label", Toast.LENGTH_SHORT).show()
        }
        picker.show(supportFragmentManager, "vouy_chant_time")
    }

    private fun setupMiniPlayer() {
        binding.btnMiniPlayPause.setOnClickListener { audioController.togglePlayPause() }
        binding.btnMiniNext.setOnClickListener { audioController.seekNext() }
        binding.btnMiniClose.setOnClickListener { audioController.stopPlayback() }
        binding.btnMiniSpeed.setOnClickListener { showSpeedDialog() }
        binding.btnMiniTimer.setOnClickListener { showSleepTimerDialog() }
        binding.btnMiniDownload.setOnClickListener {
            val current = audioController.getCurrentTrackModel()
            if (current != null && current.remoteUrl.isNotBlank()) {
                VouyApplication.instance.downloadRepository.enqueueDownload(current)
                Toast.makeText(this, "Đang tải: ${current.title}", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Bài này đã có trong máy", Toast.LENGTH_SHORT).show()
            }
        }
        binding.miniPlayerCard.setOnClickListener {
            showFullPlayerSheet()
        }
    }

    // Bug 2 fix: Hộp thoại khi tệp ngoại tuyến cũ hỏng hoặc lỗi phát -> cho tải lại hoặc nghe trực tuyến ngay
    private fun showPlaybackErrorDialog(trackId: String, title: String, wasLocalFile: Boolean) {
        if (isFinishing || isDestroyed) return
        val repo = VouyApplication.instance.downloadRepository
        val track = allTracksCache.find { it.id == trackId } ?: VouyApplication.instance.database.getTrack(trackId)

        val message = if (wasLocalFile) {
            "Tệp ngoại tuyến của bài \"$title\" bị hỏng hoặc không còn đọc được trong bộ nhớ.\n\nBạn muốn tải lại tệp mới hay phát trực tuyến?"
        } else {
            "Không thể phát bài \"$title\" lúc này. Vui lòng kiểm tra kết nối mạng hoặc thử tải lại."
        }

        val builder = MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Không thể phát Pháp Thoại")
            .setMessage(message)
            .setNegativeButton("Đóng", null)

        if (track != null && track.remoteUrl.isNotBlank()) {
            builder.setPositiveButton("Tải lại bài này") { _, _ ->
                repo.enqueueDownload(track, forceRedownload = true)
                Toast.makeText(this, "Đang tải lại: ${track.title}", Toast.LENGTH_SHORT).show()
            }
            if (offlineInterceptor.isNetworkAvailable()) {
                builder.setNeutralButton("Nghe trực tuyến") { _, _ ->
                    audioController.playPlaylist(listOf(track), 0, forceRemoteForId = track.id)
                }
            }
        }
        builder.show()
    }

    // Bug 3 fix: Trình phát Pháp Thoại toàn màn hình chuẩn Vô Úy đồng bộ 2 chiều với Trang Chủ, Radio, Blog & Thư Viện
    private fun showFullPlayerSheet() {
        if (isFinishing || isDestroyed) return
        val initialState = audioController.state.value
        if (!initialState.hasTrack) return

        val themeRes = if (isCurrentThemeDark) R.style.Theme_Vouy_BottomSheet_Dark else R.style.Theme_Vouy_BottomSheet_Light
        val sheet = BottomSheetDialog(this, themeRes)
        val fb = DialogFullPlayerBinding.inflate(LayoutInflater.from(this))

        val isDark = isCurrentThemeDark
        val paperColor = Color.parseColor(if (isDark) "#1E1919" else "#F9F7F2")
        val surfaceColor = Color.parseColor(if (isDark) "#2A2424" else "#FFFFFF")
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val onClayColor = Color.parseColor(if (isDark) "#1E1919" else "#FFFFFF")
        val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
        val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")

        fb.fullPlayerRoot.setBackgroundColor(surfaceColor)
        fb.fullPlayerHandle.backgroundTintList = ColorStateList.valueOf(dividerColor)
        fb.tvFullBadge.setTextColor(clayColor)
        fb.tvFullBadge.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        fb.btnFullClose.imageTintList = ColorStateList.valueOf(mutedColor)
        fb.cardFullArtwork.setCardBackgroundColor(paperColor)
        fb.cardFullArtwork.strokeColor = dividerColor
        fb.tvFullTitle.setTextColor(inkColor)
        fb.tvFullCategory.setTextColor(mutedColor)
        fb.tvFullCurrent.setTextColor(mutedColor)
        fb.tvFullDuration.setTextColor(mutedColor)
        fb.seekFullPlayer.progressTintList = ColorStateList.valueOf(clayColor)
        fb.seekFullPlayer.thumbTintList = ColorStateList.valueOf(clayColor)

        fb.btnFullPrev.imageTintList = ColorStateList.valueOf(inkColor)
        fb.btnFullNext.imageTintList = ColorStateList.valueOf(inkColor)
        fb.btnFullRew15.setTextColor(inkColor)
        fb.btnFullRew15.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        fb.btnFullFwd15.setTextColor(inkColor)
        fb.btnFullFwd15.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        fb.btnFullPlayPause.backgroundTintList = ColorStateList.valueOf(clayColor)
        fb.btnFullPlayPause.imageTintList = ColorStateList.valueOf(onClayColor)

        listOf(fb.btnFullSpeed, fb.btnFullTimer, fb.btnFullDownload, fb.btnFullOpenRadio).forEach { pill ->
            pill.setTextColor(clayColor)
            pill.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        }

        var isUserSeeking = false
        fb.seekFullPlayer.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = audioController.state.value.durationMs
                    if (dur > 0L) {
                        val previewMs = (dur * progress.toLong()) / 1000L
                        fb.tvFullCurrent.text = DownloadedTrackAdapter.formatClock(previewMs)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
                val dur = audioController.state.value.durationMs
                if (dur > 0L && seekBar != null) {
                    val targetMs = (dur * seekBar.progress.toLong()) / 1000L
                    audioController.seekTo(targetMs)
                }
            }
        })

        fb.btnFullClose.setOnClickListener { sheet.dismiss() }
        fb.btnFullPrev.setOnClickListener { audioController.seekPrev() }
        fb.btnFullRew15.setOnClickListener { audioController.seekBy(-15_000L) }
        fb.btnFullPlayPause.setOnClickListener { audioController.togglePlayPause() }
        fb.btnFullFwd15.setOnClickListener { audioController.seekBy(15_000L) }
        fb.btnFullNext.setOnClickListener { audioController.seekNext() }
        fb.btnFullSpeed.setOnClickListener { showSpeedDialog() }
        fb.btnFullTimer.setOnClickListener { showSleepTimerDialog() }
        fb.btnFullOpenRadio.setOnClickListener {
            sheet.dismiss()
            if (offlineInterceptor.isNetworkAvailable()) {
                binding.bottomNav.selectedItemId = R.id.nav_radio
            } else {
                binding.bottomNav.selectedItemId = R.id.nav_library
            }
        }
        fb.btnFullDownload.setOnClickListener {
            val st = audioController.state.value
            val downloaded = allTracksCache.find { it.id == st.trackId }
            if (st.isOfflineSource || downloaded?.status == DownloadStatus.COMPLETED) {
                sheet.dismiss()
                binding.bottomNav.selectedItemId = R.id.nav_library
            } else {
                val model = audioController.getCurrentTrackModel()
                if (model != null && model.remoteUrl.isNotBlank()) {
                    VouyApplication.instance.downloadRepository.enqueueDownload(model)
                    Toast.makeText(this, "Đang tải: ${model.title}", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Không thể tải bài này lúc này", Toast.LENGTH_SHORT).show()
                }
            }
        }

        fun updateFullUi(st: PlaybackUiState) {
            fb.tvFullBadge.text = if (st.isOfflineSource) "PHÁP THOẠI • NGOẠI TUYẾN" else "RADIO VÔ ÚY • TRỰC TUYẾN"
            fb.tvFullTitle.text = st.title
            fb.tvFullCategory.text = st.categoryName.ifBlank { "Radio Vô Úy" }
            fb.btnFullPlayPause.setImageResource(if (st.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            fb.btnFullSpeed.text = "${speedFormatter.format(st.playbackSpeed)}x"
            fb.btnFullTimer.text = if (st.sleepTimerRemainingMs > 0L) {
                "⏱ ${(st.sleepTimerRemainingMs / 60_000L) + 1}p"
            } else {
                "Hẹn giờ"
            }

            val dlInfo = allTracksCache.find { it.id == st.trackId }
            fb.btnFullDownload.text = when {
                st.isOfflineSource || dlInfo?.status == DownloadStatus.COMPLETED -> "Đã tải ✓"
                dlInfo?.status == DownloadStatus.DOWNLOADING -> "Đang tải ${dlInfo.progress}%"
                dlInfo?.status == DownloadStatus.QUEUED -> "Chờ tải..."
                else -> "Tải về"
            }

            fb.tvFullDuration.text = DownloadedTrackAdapter.formatClock(st.durationMs)
            if (!isUserSeeking) {
                fb.tvFullCurrent.text = DownloadedTrackAdapter.formatClock(st.currentPositionMs)
                fb.seekFullPlayer.progress = if (st.durationMs > 0L) {
                    ((st.currentPositionMs * 1000L) / st.durationMs).toInt().coerceIn(0, 1000)
                } else 0
            }
        }

        updateFullUi(initialState)
        sheet.setContentView(fb.root)

        val sheetJob = lifecycleScope.launch {
            launch {
                audioController.state.collect { st ->
                    if (!st.hasTrack) {
                        if (sheet.isShowing) sheet.dismiss()
                        return@collect
                    }
                    updateFullUi(st)
                }
            }
            launch {
                VouyApplication.instance.downloadRepository.tracks.collect {
                    val st = audioController.state.value
                    if (st.hasTrack) updateFullUi(st)
                }
            }
        }
        sheet.setOnDismissListener { sheetJob.cancel() }
        runCatching { sheet.show() }
    }

    private fun showSpeedDialog() {
        val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        val labels = arrayOf("0.75x (Chậm)", "1x (Chuẩn)", "1.25x", "1.5x (Nhanh)", "1.75x", "2x")
        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Tốc Độ Phát Pháp Thoại")
            .setItems(labels) { _, which -> audioController.setPlaybackSpeed(speeds[which]) }
            .show()
    }

    private fun showSleepTimerDialog() {
        val mins = intArrayOf(0, 15, 30, 45, 60)
        val labels = arrayOf("Tắt hẹn giờ", "15 phút", "30 phút", "45 phút", "60 phút")
        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Hẹn Giờ Tắt Pháp Thoại")
            .setItems(labels) { _, which ->
                audioController.setSleepTimerMinutes(mins[which])
                Toast.makeText(
                    this,
                    if (mins[which] == 0) "Đã tắt hẹn giờ" else "Sẽ tự dừng sau ${mins[which]} phút",
                    Toast.LENGTH_SHORT
                ).show()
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
        val repo = VouyApplication.instance.downloadRepository
        val completedCount = allTracksCache.count { it.status == DownloadStatus.COMPLETED }
        val totalBytes = repo.getTotalStorageBytes()
        lib.tvLibraryStats.text = "$completedCount bài • ${DownloadedTrackAdapter.formatBytes(totalBytes)} • Nghe mọi lúc không cần mạng"
        lib.tvStorageLocationLabel.text = "Lưu tại: ${repo.getStorageDisplayLabel()}"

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

        binding.btnMiniDownload.visibility = if (state.isOfflineSource) View.GONE else View.VISIBLE
        binding.btnMiniPlayPause.setImageResource(if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        // B22: Hiển thị chính xác 1.25x, 1.75x, 1x
        binding.btnMiniSpeed.text = "${speedFormatter.format(state.playbackSpeed)}x"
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
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun updateOfflineBanner(isOffline: Boolean) {
        binding.offlineBanner.visibility = if (isOffline) View.VISIBLE else View.GONE
    }

    // A6: Hàng đợi điều hướng đảm bảo bấm bất kỳ tab nào (kể cả Kinh Văn k.vouy.io.vn) không bao giờ bị nuốt
    private fun callWebNavigation(action: String, url: String, title: String) {
        if (!isBridgeReady) {
            pendingNavCommand = Triple(action, url, title)
            mainHandler.postDelayed({
                val queued = pendingNavCommand ?: return@postDelayed
                if (queued.first == action && queued.second == url) {
                    pendingNavCommand = null
                    executeWebNavigationJs(queued.first, queued.second, queued.third)
                }
            }, 1500L)
            return
        }
        executeWebNavigationJs(action, url, title)
    }

    private fun executeWebNavigationJs(action: String, url: String, title: String) {
        val jsAction = escapeJs(action)
        val jsUrl = escapeJs(url)
        val jsTitle = escapeJs(title)
        binding.mainWebView.evaluateJavascript(
            "(function(){ return window.__VOUY_NAVIGATE_FROM_NATIVE__ ? window.__VOUY_NAVIGATE_FROM_NATIVE__('$jsAction', '$jsUrl', '$jsTitle') : false; })()"
        ) { result ->
            // Dự phòng tối thượng nếu trang chủ chưa khởi tạo xong hàm openEcosystemApp
            if (result != "true" && action == "eco" && url.startsWith("https://")) {
                binding.mainWebView.evaluateJavascript(
                    "typeof openEcosystemApp === 'function' && openEcosystemApp(null, '$jsUrl', '$jsTitle', 'fa-spa', '');",
                    null
                )
            }
        }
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
        if (intent.action == ACTION_CHECK_UPDATE) {
            mainHandler.postDelayed({ checkAppUpdate(forceManual = true) }, 400L)
            return
        }
        val uri = intent.data
        if (intent.action == ACTION_AUTH_CALLBACK || (uri != null && uri.scheme == "vouyapp" && uri.host == "auth-callback")) {
            if (uri != null) handleAuthCallbackUri(uri)
            return
        }
        val dataUri = uri?.toString() ?: return
        if (dataUri.startsWith("https://") && dataUri != HOME_URL && dataUri != "https://vouy.io.vn") {
            if (isInitialLaunch) pendingDeepLinkUrl = dataUri else navigateToWebUrl(dataUri)
        }
    }

    // Đăng nhập Google 2 tầng cho Quản Lý API (vouy) & Niệm Kinh (niemkinh):
    //   Tầng 1: Android Credential Manager Native (1 chạm ngay trong app, không mở trình duyệt)
    //   Tầng 2: Tự động dự phòng Chrome Custom Tabs (vouy.io.vn/auth.html?android_bridge=1) -> vouyapp://auth-callback
    private fun startHybridGoogleSignIn(target: String) {
        if (isFinishing || isDestroyed) return
        if (isGoogleAuthInFlight) return
        isGoogleAuthInFlight = true

        val safeTarget = target.trim().lowercase().ifEmpty { "vouy" }
        lifecycleScope.launch {
            when (val outcome = GoogleAuthHelper.signInWithCredentialManager(this@MainActivity)) {
                is GoogleAuthHelper.NativeSignInOutcome.Success -> {
                    isGoogleAuthInFlight = false
                    Toast.makeText(this@MainActivity, "Đang đồng bộ tài khoản Google...", Toast.LENGTH_SHORT).show()
                    deliverGoogleCredentialToWeb(safeTarget, outcome.idToken, "", "")
                }
                is GoogleAuthHelper.NativeSignInOutcome.Cancelled -> {
                    isGoogleAuthInFlight = false
                    deliverGoogleCredentialToWeb(safeTarget, "", "", "cancelled")
                }
                is GoogleAuthHelper.NativeSignInOutcome.FallbackToCustomTabs -> {
                    val nonce = UUID.randomUUID().toString()
                    pendingAuthTarget = safeTarget
                    pendingAuthNonce = nonce
                    val authUri = Uri.parse("https://vouy.io.vn/auth.html").buildUpon()
                        .appendQueryParameter("android_bridge", "1")
                        .appendQueryParameter("target", safeTarget)
                        .appendQueryParameter("nonce", nonce)
                        .build()
                    webViewClient.openCustomTab(authUri)
                }
            }
        }
    }

    private fun handleAuthCallbackUri(uri: Uri) {
        val rawParams = uri.encodedFragment?.takeIf { it.isNotBlank() } ?: uri.encodedQuery.orEmpty()
        val map = mutableMapOf<String, String>()
        rawParams.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotBlank()) map[k] = v
            }
        }

        val nonce = map["nonce"].orEmpty()
        val expectedNonce = pendingAuthNonce
        val target = (map["target"].orEmpty().ifBlank { pendingAuthTarget.orEmpty() }).ifBlank { "vouy" }
        pendingAuthNonce = null
        pendingAuthTarget = null
        isGoogleAuthInFlight = false

        // Xác thực nonce chống giả mạo Intent từ ứng dụng ngoài
        if (expectedNonce.isNullOrBlank() || nonce != expectedNonce) {
            return
        }

        val idToken = map["id_token"].orEmpty()
        val accessToken = map["access_token"].orEmpty()
        val error = map["error"].orEmpty()

        if (idToken.isNotBlank() || accessToken.isNotBlank()) {
            Toast.makeText(this, "Đang hoàn tất đăng nhập Google...", Toast.LENGTH_SHORT).show()
        }
        deliverGoogleCredentialToWeb(target, idToken, accessToken, error)
    }

    private fun deliverGoogleCredentialToWeb(target: String, idToken: String, accessToken: String, error: String) {
        val qTarget = org.json.JSONObject.quote(target)
        val qId = org.json.JSONObject.quote(idToken)
        val qAccess = org.json.JSONObject.quote(accessToken)
        val qErr = org.json.JSONObject.quote(error)
        binding.mainWebView.evaluateJavascript(
            "window.__VOUY_ON_NATIVE_GOOGLE_CREDENTIAL__ && window.__VOUY_ON_NATIVE_GOOGLE_CREDENTIAL__($qTarget, $qId, $qAccess, $qErr);",
            null
        )
    }

    private fun navigateToWebUrl(url: String) {
        val host = Uri.parse(url).host?.lowercase().orEmpty()
        setLibraryVisible(false)
        if (host.endsWith(".vouy.io.vn")) callWebNavigation("eco", url, "Vô Úy")
        else if (host == "vouy.io.vn") callWebNavigation("home", "", "Trang Chủ")
    }

    private fun registerNetworkMonitor() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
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

    /**
     * Bọc trực tiếp Activity `this` bằng ContextThemeWrapper với Theme.Vouy.Light / Theme.Vouy.Dark cố định:
     *  - GIỮ NGUYÊN Activity Window Token (tuyệt đối không dùng createConfigurationContext -> không bao giờ bị BadTokenException!).
     *  - Ép đúng bảng màu Sáng/Tối Vô Úy cho mọi Dialog & PopupMenu độc lập với Dark Mode hệ thống.
     */
    private fun themedDialogContext(): Context {
        val styleRes = if (isCurrentThemeDark) R.style.Theme_Vouy_Dark else R.style.Theme_Vouy_Light
        return ContextThemeWrapper(this, styleRes)
    }

    // B5: Đổi màu TOÀN BỘ giao diện Native (Trang Thư Viện, Cards, Chips, MiniPlayer, BottomNav, StatusBar) không nháy, không reload WebView
    private fun applyLiveNativeTheme(isDark: Boolean) {
        isCurrentThemeDark = isDark

        val paperColor = Color.parseColor(if (isDark) "#1E1919" else "#F9F7F2")
        val surfaceColor = Color.parseColor(if (isDark) "#2A2424" else "#FFFFFF")
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val onClayColor = Color.parseColor(if (isDark) "#1E1919" else "#FFFFFF")
        val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
        val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")

        // 1. Khung chính, WebView, BottomNav & MiniPlayer
        binding.rootContainer.setBackgroundColor(paperColor)
        binding.mainWebView.setBackgroundColor(paperColor)
        binding.bottomNavDivider.setBackgroundColor(dividerColor)
        binding.bottomNav.setBackgroundColor(surfaceColor)

        binding.miniPlayerCard.setCardBackgroundColor(surfaceColor)
        binding.miniPlayerCard.strokeColor = dividerColor
        binding.miniPlayerTitle.setTextColor(inkColor)
        binding.miniPlayerSub.setTextColor(mutedColor)
        binding.miniPlayerProgress.progressTintList = ColorStateList.valueOf(clayColor)
        binding.btnMiniDownload.imageTintList = ColorStateList.valueOf(clayColor)
        binding.btnMiniSpeed.setTextColor(clayColor)
        binding.btnMiniSpeed.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        binding.btnMiniTimer.imageTintList = ColorStateList.valueOf(mutedColor)
        binding.btnMiniPlayPause.imageTintList = ColorStateList.valueOf(clayColor)
        binding.btnMiniPlayPause.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        binding.btnMiniNext.imageTintList = ColorStateList.valueOf(inkColor)
        binding.btnMiniClose.imageTintList = ColorStateList.valueOf(mutedColor)

        val navColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(clayColor, mutedColor)
        )
        binding.bottomNav.itemIconTintList = navColors
        binding.bottomNav.itemTextColor = navColors

        // 2. Toàn bộ màn hình Thư Viện Pháp Thoại Đã Tải Về
        val lib = binding.libraryPanel
        lib.root.setBackgroundColor(paperColor)
        lib.libraryHeader.setBackgroundColor(surfaceColor)
        lib.libraryDivider.setBackgroundColor(dividerColor)
        lib.tvLibraryHeading.setTextColor(inkColor)
        lib.tvLibraryStats.setTextColor(mutedColor)
        lib.btnPlayAllOffline.backgroundTintList = ColorStateList.valueOf(clayColor)
        lib.btnPlayAllOffline.setTextColor(onClayColor)
        lib.btnOpenSettings.imageTintList = ColorStateList.valueOf(clayColor)
        lib.btnOpenSettings.backgroundTintList = ColorStateList.valueOf(pillBgColor)

        lib.etSearchDownloads.setTextColor(inkColor)
        lib.etSearchDownloads.setHintTextColor(mutedColor)
        lib.etSearchDownloads.backgroundTintList = ColorStateList.valueOf(pillBgColor)

        lib.storageLocationBar.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        lib.tvStorageLocationLabel.setTextColor(inkColor)
        lib.tvStorageChangeBtn.setTextColor(clayColor)

        lib.tvEmptyTitle.setTextColor(inkColor)
        lib.tvEmptySub.setTextColor(mutedColor)
        lib.btnGoToRadio.backgroundTintList = ColorStateList.valueOf(clayColor)
        lib.btnGoToRadio.setTextColor(onClayColor)

        // 3. Đồng bộ 5 Chip lọc chuyên mục theo tông Đất Đỏ / Giấy Dó (loại bỏ màu tím mặc định của Material)
        val chipBgStates = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(clayColor, surfaceColor)
        )
        val chipTextStates = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(onClayColor, inkColor)
        )
        val chipStrokeStates = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(clayColor, dividerColor)
        )
        listOf(lib.chipAll, lib.chipDoiSong, lib.chipPhapThoai, lib.chipNhac, lib.chipDownloading).forEach { chip ->
            chip.chipBackgroundColor = chipBgStates
            chip.setTextColor(chipTextStates)
            chip.checkedIconTint = ColorStateList.valueOf(onClayColor)
            chip.chipStrokeColor = chipStrokeStates
            chip.chipStrokeWidth = resources.displayMetrics.density * 1f
        }

        // 4. Cập nhật toàn bộ thẻ bài Pháp Thoại trong RecyclerView
        downloadedAdapter.setDarkTheme(isDark)

        // 5. Thanh trạng thái & thanh điều hướng hệ thống
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = !isDark
        insetsController.isAppearanceLightNavigationBars = !isDark
    }

    // =========================================================================
    // BridgeCallbacks
    // =========================================================================

    override fun onBridgeReady() {
        runOnUiThread {
            isBridgeReady = true
            isFirstPaintReady = true
            pendingNavCommand?.let { (action, url, title) ->
                pendingNavCommand = null
                executeWebNavigationJs(action, url, title)
            }
        }
    }

    override fun onThemeChanged(mode: String) {
        runOnUiThread {
            val isDark = mode == "dark"
            getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
                .edit()
                .putString("theme_mode", if (isDark) "dark" else "light")
                .apply()
            applyLiveNativeTheme(isDark)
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

    override fun onPauseAudioPlayback() {
        runOnUiThread { audioController.pausePlayback() }
    }

    override fun onNextAudioTrack() {
        runOnUiThread { audioController.seekNext() }
    }

    override fun onPrevAudioTrack() {
        runOnUiThread { audioController.seekPrev() }
    }

    override fun onStopAudioPlayback() {
        runOnUiThread { audioController.stopPlayback() }
    }

    override fun onSeekAudioToSeconds(seconds: Double) {
        runOnUiThread {
            if (seconds.isFinite() && seconds >= 0.0) {
                audioController.seekTo((seconds * 1000.0).toLong())
            }
        }
    }

    override fun onSetAudioSleepMinutes(minutes: Int) {
        runOnUiThread { audioController.setSleepTimerMinutes(minutes.coerceAtLeast(0)) }
    }

    override fun onDownloadAudioTrack(track: AudioTrack) {
        runOnUiThread {
            VouyApplication.instance.downloadRepository.enqueueDownload(track)
            Toast.makeText(this, "Đang tải về máy: ${track.title}", Toast.LENGTH_SHORT).show()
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

    // B16: Đồng bộ tab BottomNav khi người dùng bấm menu/link bên trong Web
    override fun onRouteChanged(host: String, mode: String) {
        runOnUiThread {
            if (isLibraryVisible) return@runOnUiThread
            val menuId = when {
                mode == "home" -> R.id.nav_home
                host == "radio.vouy.io.vn" -> R.id.nav_radio
                host == "blog.vouy.io.vn" -> R.id.nav_blog
                host in setOf("niemkinh.vouy.io.vn", "lich.vouy.io.vn", "k.vouy.io.vn") -> R.id.nav_practice
                else -> null
            }
            if (menuId != null) {
                binding.bottomNav.menu.findItem(menuId)?.isChecked = true
            }
        }
    }

    override fun onAuthStateChanged(loggedIn: Boolean, email: String, role: String) {
        runOnUiThread {
            isLoggedInWeb = loggedIn
        }
    }

    override fun onSyncLunarCalendarData(rawMarkdown: String) {
        VouyApplication.instance.snapshotStore.saveLunarCalendarRaw(rawMarkdown)
    }

    override fun onRequestCurrentLocation() {
        runOnUiThread {
            if (NativeLocationHelper.hasAnyLocationPermission(this)) {
                fetchAndSendNativeLocation()
            } else {
                pendingLocationToWeb = true
                locationPermissionLauncher.launch(LOCATION_PERMISSIONS)
            }
        }
    }

    override fun onFileSavedToast(fileName: String) {
        runOnUiThread {
            Toast.makeText(this, "Đã lưu thành công: $fileName", Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestGoogleSignIn(target: String) {
        runOnUiThread {
            startHybridGoogleSignIn(target)
        }
    }

    override fun onRequestGoogleSignOut() {
        runOnUiThread {
            lifecycleScope.launch {
                GoogleAuthHelper.clearCredentialState(this@MainActivity)
            }
        }
    }

    private fun escapeJs(s: String): String =
        s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n")

    companion object {
        private const val HOME_URL = "https://vouy.io.vn/"
        private const val FILTER_ALL = "__ALL__"
        private const val FILTER_DOWNLOADING = "__DOWNLOADING__"
        const val ACTION_OPEN_DOWNLOADS = "vn.io.vouy.app.ACTION_OPEN_DOWNLOADS"
        const val ACTION_AUTH_CALLBACK = "vn.io.vouy.app.ACTION_AUTH_CALLBACK"
        const val ACTION_CHECK_UPDATE = "vn.io.vouy.app.ACTION_CHECK_UPDATE"
        private val LOCATION_PERMISSIONS = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }
}
