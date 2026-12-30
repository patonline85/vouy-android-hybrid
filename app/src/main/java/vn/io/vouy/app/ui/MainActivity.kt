package vn.io.vouy.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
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
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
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
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import vn.io.vouy.app.BuildConfig
import vn.io.vouy.app.R
import vn.io.vouy.app.VouyApplication
import vn.io.vouy.app.auth.GoogleAuthHelper
import vn.io.vouy.app.data.AudioTrack
import vn.io.vouy.app.data.CustomPlaylist
import vn.io.vouy.app.data.DownloadStatus
import vn.io.vouy.app.data.PlaybackUiState
import vn.io.vouy.app.databinding.ActivityMainBinding
import vn.io.vouy.app.databinding.DialogFullPlayerBinding
import vn.io.vouy.app.databinding.DialogPermissionsBinding
import vn.io.vouy.app.databinding.DialogPracticeSheetBinding
import vn.io.vouy.app.databinding.DialogSettingsBinding
import vn.io.vouy.app.databinding.DialogUpdateProgressBinding
import vn.io.vouy.app.download.ChunkedBlobExporter
import vn.io.vouy.app.download.DownloadFileNameResolver
import vn.io.vouy.app.download.DownloadRepository
import vn.io.vouy.app.location.NativeLocationHelper
import vn.io.vouy.app.media.AudioPlayerController
import vn.io.vouy.app.media.PlaylistContinuityHelper
import vn.io.vouy.app.media.ZenAudioSpectrum
import vn.io.vouy.app.notifications.LunarReminderScheduler
import vn.io.vouy.app.notifications.VouyFirebaseMessagingService
import vn.io.vouy.app.security.VouySecurityPolicy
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONObject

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
    private var allPlaylistsCache: List<CustomPlaylist> = emptyList()
    private var selectedCustomPlaylistId: Long? = null
    private var currentFilterCategory: String = FILTER_ALL
    private var currentSearchQuery: String = ""
    private var currentSortMode: LibrarySortMode = LibrarySortMode.DEFAULT
    private var isLibraryVisible: Boolean = false
    private var isBottomMenuHidden: Boolean = false
    private var isMiniPlayerCollapsed: Boolean = false
    private var isMiniPlayerAnimating: Boolean = false
    private var lotusPulseAnimator: android.animation.AnimatorSet? = null
    @Volatile
    private var isCurrentThemeDark: Boolean = false
    @Volatile
    private var cachedThemePreference: String = THEME_SYSTEM
    private val clipboardResults = ConcurrentHashMap<String, String>()
    private val pendingClipboardReqIds = mutableListOf<String>()
    private var isClipboardPromptVisible = false
    private val pendingDownloadNameHints = ConcurrentHashMap<String, Pair<String, Long>>()
    private var isBridgeReady: Boolean = false
    private var isFirstPaintReady: Boolean = false
    private var splashStartMs: Long = 0L
    private var lastBackPressedMs: Long = 0L
    private var pendingDeepLinkUrl: String? = null
    private var pendingNavCommand: Triple<String, String, String>? = null
    private var networkCallbackRegistered: Boolean = false
    private var permissionsDialogRefresh: (() -> Unit)? = null
    private var settingsSheetRefresh: (() -> Unit)? = null
    private var statusBarTopInsetPx: Int = 0
    private var navBarBottomInsetPx: Int = 0
    private var swipeStartX: Float = 0f
    private var swipeStartY: Float = 0f
    private var canTrackLeftOpen: Boolean = false
    private var canTrackRightClose: Boolean = false
    private var canTrackTopHideMenu: Boolean = false
    private var canTrackBottomShowMenu: Boolean = false
    private var isSidebarOpenWeb: Boolean = false
    private var currentWebRouteMode: String = "home"
    private var currentWebRouteHost: String = "vouy.io.vn"
    private var isActivityResumed: Boolean = false
    private var wasPausedInBackground: Boolean = false
    private var webViewRepaintRunnable: Runnable? = null
    private var webViewDelayedRepaintRunnable: Runnable? = null
    private var isFullPlayerShowing: Boolean = false
    private var fullPlayerSheet: BottomSheetDialog? = null
    private var lastToolAutoHideMs: Long = 0L
    private var lastSidebarHudState: Boolean? = null
    private var lastSidebarHudMs: Long = 0L
    private var gestureHudHideRunnable: Runnable? = null
    private var isLoggedInWeb: Boolean = false
    private var currentWebRole: String = ""
    private var adminReleaseJwt: String = ""
    private var pendingAuthTarget: String? = null
    private var pendingAuthNonce: String? = null
    private var pendingRestoreAfterStoragePerm: Boolean = false
    private var isGoogleAuthInFlight: Boolean = false
    private var latestAvailableUpdate: AppUpdateInfo? = null
    private var latestPublicRelease: AppUpdateInfo? = null
    private var latestStagingRelease: AppUpdateInfo? = null
    private var isUpdateBannerDismissedThisSession: Boolean = false
    private var isAdminBannerDismissedThisSession: Boolean = false
    private var lastAutoUpdateCheckMs: Long = 0L
    private var lastAdminStagingCheckMs: Long = 0L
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
        refreshActiveSheets()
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
        refreshActiveSheets()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        refreshActiveSheets()
    }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val shouldRestore = pendingRestoreAfterStoragePerm
        pendingRestoreAfterStoragePerm = false
        refreshActiveSheets()
        if (granted) {
            if (shouldRestore) {
                triggerRestoreLibraryTracks(interactive = true)
            } else {
                VouyApplication.instance.downloadRepository.scanAndRestoreDownloadedTracks(force = true) { restored ->
                    if (restored > 0) {
                        runOnUiThread {
                            Toast.makeText(this, "Đã khôi phục $restored bài Pháp Thoại trong máy", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        runOnUiThread {
                            Toast.makeText(this, "Đã cấp quyền Bộ nhớ & Âm thanh", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } else {
            Toast.makeText(
                this,
                "Chưa cấp quyền Bộ nhớ — bạn có thể bấm 'Cài đặt Android' để bật thủ công",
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
        refreshActiveSheets()
        Toast.makeText(this, "Đã chọn vị trí lưu mới: $label — đang quét tệp...", Toast.LENGTH_SHORT).show()
        VouyApplication.instance.downloadRepository.scanAndRestoreDownloadedTracks(force = true) { restored ->
            runOnUiThread {
                if (restored > 0) {
                    Toast.makeText(this, "Đã khôi phục $restored bài Pháp Thoại từ $label", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val studioSafFolderPickerLauncher = registerForActivityResult(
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
        blobExporter.setCustomSafFolder(treeUri, label)
        refreshActiveSheets()
        Toast.makeText(this, "Đã chọn vị trí lưu tệp ứng dụng con: $label", Toast.LENGTH_LONG).show()
    }

    private val deleteMediaLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            Toast.makeText(this, "Đã xóa tệp âm thanh khỏi bộ nhớ máy", Toast.LENGTH_SHORT).show()
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            VouyApplication.instance.snapshotStore.refreshHomeSnapshotsInBackground()
            VouyApplication.instance.downloadRepository.reconcileRestoredTracksWithCmsAsync(force = true)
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

        // Khởi tạo sớm trạng thái Sáng / Tối trước khi cấu hình WebView để DOCUMENT_START đọc chính xác 100% từ khung hình 0
        cachedThemePreference = getSavedThemePreference()
        isCurrentThemeDark = resolveEffectiveDark(cachedThemePreference)

        setupEdgeToEdgeInsets()
        setupTopUpdateBanner()
        setupWebView()
        setupBottomNavigation()
        setupLibraryPanel()
        setupMiniPlayer()
        setupBackNavigation()
        observeAppFlows()
        registerNetworkMonitor()
        VouyFirebaseMessagingService.syncTopicSubscriptions(this)

        // Đồng bộ màu Native ngay theo chế độ Hệ thống / Sáng / Tối đã lưu
        applyLiveNativeTheme(isCurrentThemeDark)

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

        // Làm nóng sẵn danh sách 9 bài mới nhất để phát từ Thư viện Đã tải về đồng bộ tức thì
        if (offlineInterceptor.isNetworkAvailable()) {
            lifecycleScope.launch(Dispatchers.IO) {
                PlaylistContinuityHelper.fetchLatestNineTracks()
            }
        }

        // Tự động kiểm tra bản cập nhật mới từ Cloudflare dl.vouy.io.vn MỖI KHI MỞ APP -> hiện thanh nhỏ phía trên màn hình
        mainHandler.postDelayed({
            if (!isFinishing && !isDestroyed && offlineInterceptor.isNetworkAvailable()) {
                checkAppUpdate(forceManual = false, fromAppLaunch = true)
            }
        }, 1400L)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, isInitialLaunch = false)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (getSavedThemePreference() == THEME_SYSTEM) {
            val osDark = isSystemDarkMode(newConfig)
            applyLiveNativeTheme(osDark)
            syncThemeToWeb(THEME_SYSTEM, osDark)
            refreshActiveSheets()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        binding.mainWebView.onResume()
        if (wasPausedInBackground) {
            scheduleWebViewRepaintIfVisible()
        }
        updateOfflineBanner(!offlineInterceptor.isNetworkAvailable())
        if (getSavedThemePreference() == THEME_SYSTEM) {
            val osDark = isSystemDarkMode()
            if (isCurrentThemeDark != osDark) {
                applyLiveNativeTheme(osDark)
                syncThemeToWeb(THEME_SYSTEM, osDark)
            }
        }
        syncZenVisualizerState()
        refreshActiveSheets()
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

        // Khi quay lại app sau > 5 phút (và chưa tự đóng banner trong phiên) -> kiểm tra âm thầm bản cập nhật mới
        if (!BuildConfig.IS_PLAY_STORE && BuildConfig.ENABLE_SELF_UPDATE &&
            !isUpdateBannerDismissedThisSession &&
            offlineInterceptor.isNetworkAvailable() &&
            System.currentTimeMillis() - lastAutoUpdateCheckMs > 5L * 60L * 1000L
        ) {
            checkAppUpdate(forceManual = false, fromAppLaunch = true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && wasPausedInBackground) {
            wasPausedInBackground = false
            scheduleWebViewRepaintIfVisible()
        }
    }

    override fun onPause() {
        isActivityResumed = false
        wasPausedInBackground = true
        cancelScheduledWebViewRepaint()
        ZenAudioSpectrum.isAnalysisActive = false
        binding.zenTopVisualizer.pauseAnimationImmediate()
        CookieManager.getInstance().flush()
        // Không gọi mainWebView.onPause() để tránh Chromium WebView đóng băng/thu hồi GPU surface trên HyperOS/MIUI khi chuyển app qua lại;
        // âm thanh Pháp Thoại nền đã do VouyAudioService (Jetpack Media3) quản lý độc lập.
        super.onPause()
    }

    private fun cancelScheduledWebViewRepaint() {
        webViewRepaintRunnable?.let {
            binding.mainWebView.removeCallbacks(it)
            mainHandler.removeCallbacks(it)
        }
        webViewDelayedRepaintRunnable?.let { mainHandler.removeCallbacks(it) }
        webViewRepaintRunnable = null
        webViewDelayedRepaintRunnable = null
    }

    private fun scheduleWebViewRepaintIfVisible() {
        if (isFinishing || isDestroyed || isLibraryVisible) return
        cancelScheduledWebViewRepaint()
        val immediate = Runnable {
            if (!isFinishing && !isDestroyed && !isLibraryVisible) {
                nudgeWebViewCompositor()
            }
        }
        val delayed = Runnable {
            if (!isFinishing && !isDestroyed && !isLibraryVisible) {
                nudgeWebViewCompositor()
            }
        }
        webViewRepaintRunnable = immediate
        webViewDelayedRepaintRunnable = delayed
        binding.mainWebView.post(immediate)
        mainHandler.postDelayed(delayed, 140L)
    }

    private fun nudgeWebViewCompositor() {
        val wv = binding.mainWebView
        if (wv.visibility != View.VISIBLE || isLibraryVisible) return
        binding.contentArea.invalidate()
        wv.invalidate()
        wv.postInvalidateOnAnimation()
        // Đổi alpha cực nhỏ rồi trả lại ở frame kế tiếp: buộc HWUI dựng lại layer của WebView
        // (mắt thường không thấy) – tương đương hiệu ứng "chạm vào màn hình là hiện lại"
        wv.alpha = 0.999f
        wv.postOnAnimation { wv.alpha = 1f }
        // Kích composite vô hình cho cả trang chính lẫn các iframe đang hiển thị (content/radio/blog/home):
        // ảnh chụp lỗi cho thấy header của trang chính vẫn vẽ nhưng vùng iframe bên dưới trống,
        // nên phải ép từng iframe tạo lại compositor layer.
        wv.evaluateJavascript(
            """
            (function(){
                if (typeof requestAnimationFrame !== 'function') return;
                function nudgeDoc(doc){
                    try {
                        var root = doc.body || doc.documentElement;
                        if (!root) return;
                        var el = doc.getElementById('vouy-repaint-nudge');
                        if (!el) {
                            el = doc.createElement('div');
                            el.id = 'vouy-repaint-nudge';
                            el.setAttribute('aria-hidden', 'true');
                            el.style.cssText = 'position:fixed;top:0;left:0;width:1px;height:1px;pointer-events:none;z-index:-9999;opacity:0.001;';
                            root.appendChild(el);
                        }
                        el.textContent = el.textContent === '1' ? '0' : '1';
                    } catch (e) {}
                }
                requestAnimationFrame(function(){
                    nudgeDoc(document);
                    var frames = document.querySelectorAll('iframe');
                    for (var i = 0; i < frames.length; i++) {
                        var f = frames[i];
                        try {
                            var cs = getComputedStyle(f);
                            if (cs.display === 'none' || cs.visibility === 'hidden' || f.offsetWidth === 0) continue;
                            var prev = f.style.transform;
                            f.style.transform = 'translateZ(0)';
                            void f.offsetHeight;
                            (function(frame, p){
                                requestAnimationFrame(function(){ frame.style.transform = p; });
                            })(f, prev);
                            if (f.contentDocument) nudgeDoc(f.contentDocument);
                            if (f.contentWindow) f.contentWindow.postMessage({ type: 'vouy-repaint-nudge' }, '*');
                        } catch (e) {}
                    }
                });
            })();
            """.trimIndent(),
            null
        )
    }

    private fun resetGestureTracking() {
        canTrackLeftOpen = false
        canTrackRightClose = false
        canTrackTopHideMenu = false
        canTrackBottomShowMenu = false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (ev.pointerCount == 1) {
                    swipeStartX = ev.x
                    swipeStartY = ev.y
                    val winH = binding.rootContainer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                    val visibleTop = statusBarTopInsetPx.toFloat()
                    val visibleBottom = (winH - navBarBottomInsetPx).toFloat()

                    val leftMin = 12f * density
                    val leftMax = 58f * density
                    val topBand = 68f * density
                    val bottomBand = 68f * density

                    canTrackRightClose = isLoggedInWeb && !isLibraryVisible && isSidebarOpenWeb
                    canTrackLeftOpen = isLoggedInWeb && !isLibraryVisible && !isSidebarOpenWeb && (swipeStartX in leftMin..leftMax)
                    canTrackBottomShowMenu = !isSidebarOpenWeb && isBottomMenuHidden && (swipeStartY >= visibleBottom - bottomBand)
                    canTrackTopHideMenu = !isSidebarOpenWeb && !isBottomMenuHidden && (swipeStartY in visibleTop..(visibleTop + topBand))
                } else {
                    resetGestureTracking()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                resetGestureTracking()
            }
            MotionEvent.ACTION_UP -> {
                val dx = ev.x - swipeStartX
                val dy = ev.y - swipeStartY
                val absDx = kotlin.math.abs(dx)
                val absDy = kotlin.math.abs(dy)

                if (absDy > absDx * 1.4f) {
                    // Cử chỉ dọc: vuốt lên từ đáy -> hiện thanh menu; vuốt xuống ở đỉnh -> ẩn thanh menu
                    if (canTrackBottomShowMenu && dy < -(48f * density)) {
                        setBottomMenuHidden(hidden = false, showHud = true)
                    } else if (canTrackTopHideMenu && dy > (56f * density)) {
                        setBottomMenuHidden(hidden = true, showHud = true)
                    }
                } else if (absDx > absDy * 1.6f) {
                    // Cử chỉ ngang: vuốt từ mép trái -> mở bảng menu Vô Úy; vuốt sang trái -> đóng bảng menu Vô Úy
                    if (canTrackLeftOpen && dx > (60f * density)) {
                        binding.mainWebView.evaluateJavascript(
                            "(function(){ return window.__VOUY_OPEN_SIDEBAR_IF_LOGGED_IN__ ? window.__VOUY_OPEN_SIDEBAR_IF_LOGGED_IN__() : false; })()"
                        ) { res ->
                            if (res == "true") {
                                handleSidebarStateChanged(isOpen = true, showHud = true)
                            }
                        }
                    } else if (canTrackRightClose && dx < -(56f * density)) {
                        binding.mainWebView.evaluateJavascript(
                            "(function(){ if (window.__VOUY_CLOSE_SIDEBAR_IF_OPEN__) return window.__VOUY_CLOSE_SIDEBAR_IF_OPEN__(); var s=document.getElementById('sidebar'); if (s && !s.classList.contains('-translate-x-full') && typeof closeSidebar==='function') { closeSidebar(); return true; } return false; })()"
                        ) { res ->
                            if (res == "true") {
                                handleSidebarStateChanged(isOpen = false, showHud = true)
                            }
                        }
                    }
                }
                resetGestureTracking()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        lotusPulseAnimator?.cancel()
        lotusPulseAnimator = null
        updateDownloadJob?.cancel()
        unregisterNetworkMonitor()
        cancelScheduledWebViewRepaint()
        mainHandler.removeCallbacksAndMessages(null)
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        runCatching { fullPlayerSheet?.dismiss() }
        fullPlayerSheet = null
        audioController.release()
        binding.mainWebView.destroy()
        super.onDestroy()
    }

    private fun setupEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            statusBarTopInsetPx = sysBars.top
            navBarBottomInsetPx = maxOf(sysBars.bottom, ime.bottom)
            view.setPadding(sysBars.left, sysBars.top, sysBars.right, navBarBottomInsetPx)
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

        // Khóa chế độ tự động đảo màu ngầm của Android 10-15 / MIUI / OneUI để bảng màu Sáng/Tối Vô Úy luôn đồng nhất tuyệt đối
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, false)
        }
        @Suppress("DEPRECATION")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            WebSettingsCompat.setForceDark(wv.settings, WebSettingsCompat.FORCE_DARK_OFF)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.OFF_SCREEN_PRERASTER)) {
            WebSettingsCompat.setOffscreenPreRaster(wv.settings, true)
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

        // B13: Tự động tiêm bridge cho tên miền vouy.io.vn & cầu nối xuất tệp cho TẤT CẢ ứng dụng con (*.vouy.io.vn + iframe lồng)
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
            val subappExportScript = runCatching {
                assets.open("offline_bundle/subapp-export-bridge.js").bufferedReader().use { it.readText() }
            }.getOrNull()
            if (!subappExportScript.isNullOrBlank()) {
                WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    subappExportScript,
                    setOf("https://vouy.io.vn", "https://*.vouy.io.vn")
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
                val pref = getSavedThemePreference()
                val targetDark = resolveEffectiveDark(pref)
                if (isCurrentThemeDark != targetDark) applyLiveNativeTheme(targetDark)
                syncThemeToWeb(pref, targetDark)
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
            val downloadHint = consumePendingDownloadName(url)
            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val guessedName = DownloadFileNameResolver.resolve(
                    url = url,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                    downloadAttrHint = downloadHint
                )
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

            enqueueHttpDownload(url, userAgent, contentDisposition, mimeType, downloadHint)
        }
    }

    private fun enqueueHttpDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String,
        downloadAttrHint: String? = null
    ) {
        val fileName = DownloadFileNameResolver.resolve(
            url = url,
            contentDisposition = contentDisposition,
            mimeType = mimeType,
            downloadAttrHint = downloadAttrHint
        )
        val cleanMime = mimeType.substringBefore(';').trim().lowercase()
        val storageMode = blobExporter.getStorageMode()

        // Nếu người dùng chọn Thư mục tùy chọn (SAF / Thẻ SD) hoặc Bộ nhớ riêng -> tải stream thẳng vào đúng vị trí đã cấu hình
        if (storageMode == ChunkedBlobExporter.MODE_CUSTOM_SAF || storageMode == ChunkedBlobExporter.MODE_APP_PRIVATE) {
            Toast.makeText(this, "Đang tải tệp: $fileName...", Toast.LENGTH_SHORT).show()
            lifecycleScope.launch(Dispatchers.IO) {
                var sessionId: String? = null
                var finalDisplayName = fileName
                val result = runCatching {
                    // Chỉ gắn Cookie Vô Úy cho đúng tên miền *.vouy.io.vn HTTPS và gỡ sạch khi redirect sang miền ngoài
                    val client = OkHttpClient.Builder()
                        .followRedirects(true)
                        .addNetworkInterceptor { chain ->
                            val orig = chain.request()
                            val hopUrl = orig.url.toString()
                            val nextReq = if (VouySecurityPolicy.shouldAttachVouyCookies(hopUrl)) {
                                val hopCookie = runCatching { CookieManager.getInstance().getCookie(hopUrl) }.getOrNull().orEmpty()
                                if (hopCookie.isNotBlank()) orig.newBuilder().header("Cookie", hopCookie).build()
                                else orig.newBuilder().removeHeader("Cookie").build()
                            } else {
                                orig.newBuilder().removeHeader("Cookie").build()
                            }
                            chain.proceed(nextReq)
                        }
                        .build()
                    val reqBuilder = Request.Builder().url(url)
                    if (userAgent.isNotBlank()) reqBuilder.header("User-Agent", userAgent)
                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val body = resp.body ?: error("Empty body")
                        val resolvedMime = cleanMime.ifBlank {
                            resp.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                        }
                        val responseCd = resp.header("Content-Disposition")
                        finalDisplayName = DownloadFileNameResolver.resolve(
                            url = resp.request.url.toString(),
                            contentDisposition = responseCd ?: contentDisposition,
                            mimeType = resolvedMime,
                            downloadAttrHint = downloadAttrHint
                        )
                        sessionId = blobExporter.begin(finalDisplayName, resolvedMime)
                            ?: error("Không thể mở thư mục lưu tệp")
                        val sid = sessionId!!
                        val buf = ByteArray(64 * 1024)
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                if (!blobExporter.writeRawBytes(sid, buf, read)) {
                                    error("Lỗi ghi dữ liệu vào bộ nhớ")
                                }
                            }
                        }
                        blobExporter.commit(sid) ?: error("Lỗi hoàn tất lưu tệp")
                    }
                }.onFailure {
                    sessionId?.let { blobExporter.cancel(it) }
                }.getOrNull()

                withContext(Dispatchers.Main) {
                    if (result != null) {
                        onFileSavedToast(result.fileName, result.locationLabel)
                    } else {
                        onFileExportError(finalDisplayName)
                    }
                }
            }
            return
        }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            Toast.makeText(this, "Vui lòng cấp quyền lưu trữ rồi thử tải lại", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val publicDir = if (storageMode == ChunkedBlobExporter.MODE_PUBLIC_DOWNLOADS) {
                Environment.DIRECTORY_DOWNLOADS
            } else {
                when {
                    cleanMime.startsWith("audio/") -> Environment.DIRECTORY_MUSIC
                    cleanMime.startsWith("video/") -> Environment.DIRECTORY_MOVIES
                    cleanMime.startsWith("image/") -> Environment.DIRECTORY_PICTURES
                    else -> Environment.DIRECTORY_DOWNLOADS
                }
            }
            val req = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(fileName)
                setDescription("Lưu vào $publicDir/VoUy")
                if (cleanMime.isNotBlank()) setMimeType(cleanMime)
                addRequestHeader("User-Agent", userAgent)
                if (VouySecurityPolicy.shouldAttachVouyCookies(url)) {
                    CookieManager.getInstance().getCookie(url)?.let { cookie ->
                        addRequestHeader("Cookie", cookie)
                    }
                }
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(publicDir, "VoUy/$fileName")
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(req)
            Toast.makeText(this, "Đang tải $fileName vào $publicDir/VoUy", Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(this, "Không thể tải tệp lúc này", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> {
                    switchToWebTab("home", "", "Trang Chủ")
                    true
                }
                R.id.nav_radio -> {
                    if (!offlineInterceptor.isNetworkAvailable()) {
                        Toast.makeText(this, "Đang ngoại tuyến — Mở kho Pháp Thoại đã tải về", Toast.LENGTH_SHORT).show()
                        setLibraryVisible(true)
                        binding.bottomNav.post { binding.bottomNav.selectedItemId = R.id.nav_library }
                        true
                    } else {
                        switchToWebTab("eco", "https://radio.vouy.io.vn/", "Nghe Pháp Thoại")
                        true
                    }
                }
                R.id.nav_blog -> {
                    switchToWebTab("eco", "https://blog.vouy.io.vn/", "Vô Úy Blog")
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

        // B15: Bấm lại tab đang chọn -> chỉ cuộn lên đầu nếu thực sự đang ở sẵn Trang Chủ; nếu quay về từ Tu Học / Công cụ thì giữ nguyên vị trí đọc
        binding.bottomNav.setOnItemReselectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> {
                    val alreadyOnHome = !isLibraryVisible && currentWebRouteMode == "home"
                    if (alreadyOnHome) {
                        callWebNavigation("home_top", "", "Trang Chủ")
                    } else {
                        switchToWebTab("home", "", "Trang Chủ")
                    }
                }
                R.id.nav_radio -> {
                    if (!offlineInterceptor.isNetworkAvailable()) {
                        Toast.makeText(this, "Đang ngoại tuyến — Mở kho Pháp Thoại đã tải về", Toast.LENGTH_SHORT).show()
                        setLibraryVisible(true)
                        binding.bottomNav.post { binding.bottomNav.selectedItemId = R.id.nav_library }
                    } else {
                        val alreadyOnRadio = !isLibraryVisible && currentWebRouteMode == "eco" && currentWebRouteHost == "radio.vouy.io.vn"
                        switchToWebTab(if (alreadyOnRadio) "eco_reload" else "eco", "https://radio.vouy.io.vn/", "Nghe Pháp Thoại")
                    }
                }
                R.id.nav_blog -> {
                    val alreadyOnBlog = !isLibraryVisible && currentWebRouteMode == "eco" && currentWebRouteHost == "blog.vouy.io.vn"
                    switchToWebTab(if (alreadyOnBlog) "eco_reload" else "eco", "https://blog.vouy.io.vn/", "Vô Úy Blog")
                }
                R.id.nav_practice -> showPracticeBottomSheet()
                R.id.nav_library -> binding.libraryPanel.rvDownloadedTracks.smoothScrollToPosition(0)
            }
        }

        binding.btnOfflineOpenLibrary.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_library
        }

        binding.btnExitStudioBar.setOnClickListener {
            setBottomMenuHidden(hidden = false, showHud = true)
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
            binding.bottomNav.menu.findItem(R.id.nav_practice)?.isChecked = true
            switchToWebTab("eco", "https://niemkinh.vouy.io.vn/", "Tiện Ích Niệm Kinh")
        }
        sheetBinding.cardPracticeLich.setOnClickListener {
            sheet.dismiss()
            binding.bottomNav.menu.findItem(R.id.nav_practice)?.isChecked = true
            switchToWebTab("eco", "https://lich.vouy.io.vn/", "Lịch Âm Lễ Phật")
        }
        sheetBinding.cardPracticeKinhVan.setOnClickListener {
            sheet.dismiss()
            binding.bottomNav.menu.findItem(R.id.nav_practice)?.isChecked = true
            switchToWebTab("eco", "https://k.vouy.io.vn/", "Kinh Văn Phật Giáo")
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
                        refreshActiveSheets()
                        dialog.dismiss()
                        Toast.makeText(this, "Bài tải mới sẽ lưu vào thư mục Music/VoUy", Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        repo.setStorageMode(DownloadRepository.STORAGE_APP_PRIVATE)
                        renderFilteredDownloads()
                        refreshActiveSheets()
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
            .setNeutralButton("Quét tệp đã tải") { dialog, _ ->
                dialog.dismiss()
                triggerRestoreLibraryTracks(interactive = true)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun triggerRestoreLibraryTracks(interactive: Boolean) {
        if (isFinishing || isDestroyed) return
        val repo = VouyApplication.instance.downloadRepository
        val reqPerm = requiredStoragePermission()
        if (interactive && reqPerm != null && !isStoragePermissionGranted()) {
            pendingRestoreAfterStoragePerm = true
            storagePermissionLauncher.launch(reqPerm)
            return
        }
        if (interactive) {
            Toast.makeText(this, "Đang quét thư mục Pháp Thoại đã tải...", Toast.LENGTH_SHORT).show()
        }
        repo.scanAndRestoreDownloadedTracks(force = interactive) { restored ->
            if (!interactive) return@scanAndRestoreDownloadedTracks
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    restored > 0 -> Toast.makeText(
                        this,
                        "Đã khôi phục và phân loại $restored bài Pháp Thoại vào Thư Viện",
                        Toast.LENGTH_LONG
                    ).show()
                    BuildConfig.IS_PLAY_STORE && repo.getCustomSafTreeUri() == null -> {
                        MaterialAlertDialogBuilder(themedDialogContext())
                            .setTitle("Chọn thư mục Pháp Thoại cũ")
                            .setMessage("Bản Google Play không tự đọc trực tiếp thư mục của lần cài đặt trước. Bạn hãy chọn thư mục Music/VoUy (hoặc thư mục từng lưu) để khôi phục toàn bộ bài đã tải.")
                            .setPositiveButton("Chọn thư mục") { _, _ ->
                                runCatching { safFolderPickerLauncher.launch(null) }
                            }
                            .setNegativeButton("Để sau", null)
                            .show()
                    }
                    else -> Toast.makeText(
                        this,
                        "Không tìm thấy tệp Pháp Thoại mới nào chưa có trong Thư Viện",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    // Hộp thoại chọn vị trí lưu tệp xuất ra từ các ứng dụng con (Cắt nhạc, Tạo video, Tạo ảnh, Studio, PDF...)
    private fun showStudioStorageLocationDialog() {
        if (isFinishing || isDestroyed) return
        val options = arrayOf(
            "Tự phân loại công khai (Music / Movies / Pictures / Download) — Khuyên dùng",
            "Gom chung vào Download/VoUy (Công khai, dễ tìm tại 1 thư mục)",
            "Chọn thư mục tùy ý (Bộ nhớ trong / Thẻ nhớ SD)...",
            "Bộ nhớ riêng của ứng dụng (Ẩn khỏi thư viện máy)"
        )
        val currentIdx = when (blobExporter.getStorageMode()) {
            ChunkedBlobExporter.MODE_PUBLIC_AUTO -> 0
            ChunkedBlobExporter.MODE_PUBLIC_DOWNLOADS -> 1
            ChunkedBlobExporter.MODE_CUSTOM_SAF -> 2
            ChunkedBlobExporter.MODE_APP_PRIVATE -> 3
            else -> 0
        }
        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Vị Trí Lưu Tệp Ứng Dụng Con")
            .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                when (which) {
                    0 -> {
                        blobExporter.setStorageMode(ChunkedBlobExporter.MODE_PUBLIC_AUTO)
                        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !isStoragePermissionGranted()) {
                            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                        refreshActiveSheets()
                        dialog.dismiss()
                        Toast.makeText(
                            this,
                            "Tệp xuất ra sẽ tự lưu công khai vào Music / Movies / Pictures / Download/VoUy",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    1 -> {
                        blobExporter.setStorageMode(ChunkedBlobExporter.MODE_PUBLIC_DOWNLOADS)
                        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !isStoragePermissionGranted()) {
                            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                        refreshActiveSheets()
                        dialog.dismiss()
                        Toast.makeText(this, "Mọi tệp xuất ra sẽ lưu chung tại Download/VoUy", Toast.LENGTH_LONG).show()
                    }
                    2 -> {
                        dialog.dismiss()
                        runCatching {
                            studioSafFolderPickerLauncher.launch(null)
                        }.onFailure {
                            Toast.makeText(this, "Thiết bị không hỗ trợ trình chọn thư mục hệ thống", Toast.LENGTH_SHORT).show()
                        }
                    }
                    3 -> {
                        blobExporter.setStorageMode(ChunkedBlobExporter.MODE_APP_PRIVATE)
                        refreshActiveSheets()
                        dialog.dismiss()
                        Toast.makeText(this, "Tệp xuất ra sẽ lưu vào bộ nhớ riêng ứng dụng", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun refreshActiveSheets() {
        permissionsDialogRefresh?.invoke()
        settingsSheetRefresh?.invoke()
    }

    private fun configureVouyBottomSheet(sheet: BottomSheetDialog, scrollContent: View? = null) {
        if (scrollContent != null) {
            val baseBottom = scrollContent.paddingBottom
            ViewCompat.setOnApplyWindowInsetsListener(scrollContent) { view, insets ->
                val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, baseBottom + navBottom)
                insets
            }
        }
        sheet.setOnShowListener {
            val bottomSheet = sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            bottomSheet?.setBackgroundColor(Color.TRANSPARENT)
            if (bottomSheet != null) {
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
    }

    private fun styleVouySwitch(sw: MaterialSwitch, isDark: Boolean) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val onClayColor = Color.parseColor(if (isDark) "#1E1919" else "#FFFFFF")
        val offTrack = Color.parseColor(if (isDark) "#3A3131" else "#E6DDD3")
        val offThumb = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val offStroke = Color.parseColor(if (isDark) "#4CE8DCC4" else "#388C4A4A")

        sw.thumbTintList = ColorStateList(states, intArrayOf(onClayColor, offThumb))
        sw.trackTintList = ColorStateList(states, intArrayOf(clayColor, offTrack))
        sw.trackDecorationTintList = ColorStateList(states, intArrayOf(Color.TRANSPARENT, offStroke))
    }

    private fun countGrantedPermissions(): Pair<Int, Int> {
        val notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val locGranted = NativeLocationHelper.hasAnyLocationPermission(this)
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val storageGranted = isStoragePermissionGranted()
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryExempt = pm?.isIgnoringBatteryOptimizations(packageName) == true

        val checks = mutableListOf(notifGranted, locGranted, micGranted, storageGranted, batteryExempt)
        if (!BuildConfig.IS_PLAY_STORE) {
            checks.add(LunarReminderScheduler.canUseExactAlarms(this))
        }
        return checks.count { it } to checks.size
    }

    private fun stylePermBadge(badge: TextView, granted: Boolean, isDark: Boolean) {
        if (granted) {
            badge.text = "Đã cấp"
            badge.setTextColor(Color.parseColor(if (isDark) "#6EE7B7" else "#15803D"))
            badge.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isDark) "#2434D399" else "#1A15803D"))
        } else {
            badge.text = "Cấp quyền"
            badge.setTextColor(Color.parseColor(if (isDark) "#D49090" else "#8C4A4A"))
            badge.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A"))
        }
    }

    // Trung Tâm Cấp Quyền Vô Úy dạng BottomSheet đồng bộ hệ sinh thái
    private fun showPermissionsCenterDialog() {
        if (isFinishing || isDestroyed) return
        val isDarkInitial = isCurrentThemeDark
        val themeRes = if (isDarkInitial) R.style.Theme_Vouy_BottomSheet_Dark else R.style.Theme_Vouy_BottomSheet_Light
        val sheet = BottomSheetDialog(this, themeRes)
        val pb = DialogPermissionsBinding.inflate(LayoutInflater.from(themedDialogContext()))
        val repo = VouyApplication.instance.downloadRepository

        fun applyPermTheme(isDark: Boolean) {
            val paperColor = Color.parseColor(if (isDark) "#1E1919" else "#F9F7F2")
            val surfaceColor = Color.parseColor(if (isDark) "#2A2424" else "#FFFFFF")
            val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
            val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
            val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
            val onClayColor = Color.parseColor(if (isDark) "#1E1919" else "#FFFFFF")
            val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
            val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")

            pb.permDialogRoot.backgroundTintList = ColorStateList.valueOf(paperColor)
            pb.permHandle.backgroundTintList = ColorStateList.valueOf(dividerColor)
            pb.permHeaderDivider.setBackgroundColor(dividerColor)
            pb.ivPermHeaderIcon.imageTintList = ColorStateList.valueOf(clayColor)
            pb.ivPermHeaderIcon.backgroundTintList = ColorStateList.valueOf(pillBgColor)
            pb.tvPermHeading.setTextColor(inkColor)
            pb.tvPermSubtitle.setTextColor(mutedColor)
            pb.btnPermClose.imageTintList = ColorStateList.valueOf(mutedColor)
            pb.btnPermClose.backgroundTintList = ColorStateList.valueOf(pillBgColor)

            pb.cardPermList.setCardBackgroundColor(surfaceColor)
            pb.cardPermList.strokeColor = dividerColor

            listOf(
                pb.divPerm1, pb.divPerm2, pb.divPermClipboard, pb.divPerm3, pb.divPerm4,
                pb.divPermStudioFolder, pb.divPermAlarm, pb.divPerm5
            ).forEach {
                it.setBackgroundColor(dividerColor)
            }
            listOf(
                pb.ivPermNotif, pb.ivPermLocation, pb.ivPermMic, pb.ivPermClipboard,
                pb.ivPermStorage, pb.ivPermFolder, pb.ivPermStudioFolder, pb.ivPermAlarm, pb.ivPermBattery
            ).forEach { iv ->
                iv.imageTintList = ColorStateList.valueOf(clayColor)
                iv.backgroundTintList = ColorStateList.valueOf(pillBgColor)
            }
            listOf(
                pb.tvPermNotifTitle, pb.tvPermLocationTitle, pb.tvPermMicTitle, pb.tvPermClipboardTitle,
                pb.tvPermStorageTitle, pb.tvPermFolderTitle, pb.tvPermStudioFolderTitle,
                pb.tvPermAlarmTitle, pb.tvPermBatteryTitle
            ).forEach { it.setTextColor(inkColor) }
            listOf(
                pb.tvPermNotifSub, pb.tvPermLocationSub, pb.tvPermMicSub, pb.tvPermClipboardSub,
                pb.tvPermStorageSub, pb.tvPermFolderSub, pb.tvPermStudioFolderSub,
                pb.tvPermAlarmSub, pb.tvPermBatterySub
            ).forEach { it.setTextColor(mutedColor) }

            listOf(pb.badgePermFolder, pb.badgePermStudioFolder).forEach { badge ->
                badge.setTextColor(clayColor)
                badge.backgroundTintList = ColorStateList.valueOf(pillBgColor)
            }

            pb.btnPermSystemSettings.setTextColor(clayColor)
            pb.btnPermSystemSettings.strokeColor = ColorStateList.valueOf(dividerColor)
            pb.btnPermDone.backgroundTintList = ColorStateList.valueOf(clayColor)
            pb.btnPermDone.setTextColor(onClayColor)
        }

        fun refreshStatuses() {
            val isDark = isCurrentThemeDark
            applyPermTheme(isDark)

            val notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val locGranted = NativeLocationHelper.hasAnyLocationPermission(this)
            val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val clipboardGranted = getClipboardConsentState() == CLIPBOARD_GRANTED
            val storageGranted = isStoragePermissionGranted()
            val alarmGranted = LunarReminderScheduler.canUseExactAlarms(this)
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val batteryExempt = pm?.isIgnoringBatteryOptimizations(packageName) == true

            stylePermBadge(pb.badgePermNotif, notifGranted, isDark)
            stylePermBadge(pb.badgePermLocation, locGranted, isDark)
            stylePermBadge(pb.badgePermMic, micGranted, isDark)
            stylePermBadge(pb.badgePermClipboard, clipboardGranted, isDark)
            pb.tvPermStorageSub.text = when {
                BuildConfig.IS_PLAY_STORE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    "Bộ nhớ an toàn Android 10+ (Scoped MediaStore / SAF)"
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    "Đọc & lưu tệp Pháp Thoại ngoại tuyến"
                else ->
                    "Bộ nhớ lưu trữ Pháp Thoại & Studio"
            }
            stylePermBadge(pb.badgePermStorage, storageGranted, isDark)
            pb.tvPermFolderSub.text = repo.getStorageDisplayLabel()
            pb.tvPermStudioFolderSub.text = blobExporter.getStorageDisplayLabel()

            if (BuildConfig.IS_PLAY_STORE) {
                pb.divPermAlarm.visibility = View.GONE
                pb.permRowAlarm.visibility = View.GONE
            } else {
                pb.divPermAlarm.visibility = View.VISIBLE
                pb.permRowAlarm.visibility = View.VISIBLE
                stylePermBadge(pb.badgePermAlarm, alarmGranted, isDark)
            }
            stylePermBadge(pb.badgePermBattery, batteryExempt, isDark)
        }

        permissionsDialogRefresh = { refreshStatuses() }
        refreshStatuses()

        pb.btnPermClose.setOnClickListener { sheet.dismiss() }
        pb.btnPermDone.setOnClickListener { sheet.dismiss() }
        pb.btnPermSystemSettings.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
        pb.permRowNotification.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                Toast.makeText(this, "Quyền Thông báo đã được bật sẵn", Toast.LENGTH_SHORT).show()
            }
        }
        pb.permRowLocation.setOnClickListener {
            locationPermissionLauncher.launch(LOCATION_PERMISSIONS)
        }
        pb.permRowMic.setOnClickListener {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        pb.permRowClipboard.setOnClickListener {
            if (getClipboardConsentState() == CLIPBOARD_GRANTED) {
                setClipboardConsentState(CLIPBOARD_DENIED)
                Toast.makeText(this, "Đã tắt quyền dán nhanh từ bộ nhớ tạm", Toast.LENGTH_SHORT).show()
            } else {
                setClipboardConsentState(CLIPBOARD_GRANTED)
                Toast.makeText(this, "Đã cấp quyền dán nhanh từ bộ nhớ tạm", Toast.LENGTH_SHORT).show()
            }
            refreshStatuses()
        }
        pb.permRowStorage.setOnClickListener {
            val reqPerm = requiredStoragePermission()
            if (reqPerm == null || isStoragePermissionGranted()) {
                Toast.makeText(this, "Quyền lưu trữ đã sẵn sàng", Toast.LENGTH_SHORT).show()
            } else {
                storagePermissionLauncher.launch(reqPerm)
            }
        }
        pb.permRowStorageFolder.setOnClickListener {
            showStorageLocationDialog()
        }
        pb.permRowStudioFolder.setOnClickListener {
            showStudioStorageLocationDialog()
        }
        pb.permRowAlarm.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                }.onFailure {
                    Toast.makeText(this, "Mở Cài đặt Android để cấp quyền Báo thức & Nhắc nhở", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Thiết bị đã tự hỗ trợ Báo thức chính xác", Toast.LENGTH_SHORT).show()
            }
        }
        pb.permRowBattery.setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }.onFailure {
                runCatching {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
        }

        sheet.setContentView(pb.root)
        configureVouyBottomSheet(sheet, pb.permScrollContent)
        sheet.setOnDismissListener {
            permissionsDialogRefresh = null
            settingsSheetRefresh?.invoke()
        }
        runCatching { sheet.show() }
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
        currentSortMode = loadSavedLibrarySortMode()

        downloadedAdapter = DownloadedTrackAdapter(
            onPlayClick = { track ->
                if (track.status == DownloadStatus.FAILED) {
                    showPlaybackErrorDialog(track.id, track.title, wasLocalFile = true)
                    return@DownloadedTrackAdapter
                }
                val completed = getFilteredTracks().filter { it.status == DownloadStatus.COMPLETED }
                if (audioController.state.value.trackId == track.id && audioController.state.value.hasTrack) {
                    audioController.togglePlayPause()
                } else {
                    audioController.playDownloadedPlaylistWithPriority(
                        clickedTrack = track,
                        downloadedPlaylist = completed,
                        isOnline = offlineInterceptor.isNetworkAvailable()
                    )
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
                updateSearchButtonTint()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        lib.etSearchDownloads.setOnEditorActionListener { v, _, _ ->
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(v.windowToken, 0)
            v.clearFocus()
            true
        }

        lib.btnToggleSearch.setOnClickListener {
            val isOpen = lib.searchBarContainer.visibility == View.VISIBLE
            setLibrarySearchVisible(!isOpen)
        }

        lib.btnCloseSearch.setOnClickListener {
            setLibrarySearchVisible(false)
        }

        lib.cardSelectPlaylist.setOnClickListener {
            showLibraryPlaylistSelectorSheet()
        }

        lib.cardSortTracks.setOnClickListener {
            showLibrarySortSheet()
        }
        updateSortButtonUi()

        lib.btnBackToAllTracks.setOnClickListener {
            selectedCustomPlaylistId = null
            currentFilterCategory = FILTER_ALL
            updateLibrarySelectorUi()
            renderFilteredDownloads()
        }

        lib.btnCreatePlaylist.setOnClickListener {
            showCreatePlaylistDialog()
        }

        lib.btnEditPlaylistTracks.setOnClickListener {
            val active = allPlaylistsCache.find { it.id == selectedCustomPlaylistId } ?: return@setOnClickListener
            showEditPlaylistTracksDialog(active)
        }

        lib.btnRenamePlaylist.setOnClickListener {
            val active = allPlaylistsCache.find { it.id == selectedCustomPlaylistId } ?: return@setOnClickListener
            showRenamePlaylistDialog(active)
        }

        lib.btnDeletePlaylist.setOnClickListener {
            val active = allPlaylistsCache.find { it.id == selectedCustomPlaylistId } ?: return@setOnClickListener
            MaterialAlertDialogBuilder(themedDialogContext())
                .setTitle("Xóa playlist \"${active.name}\"?")
                .setMessage("Chỉ xóa danh sách phát này; các tệp Pháp Thoại đã tải trong máy vẫn được giữ nguyên.")
                .setPositiveButton("Xóa playlist") { _, _ ->
                    VouyApplication.instance.downloadRepository.deletePlaylist(active.id)
                    if (selectedCustomPlaylistId == active.id) selectedCustomPlaylistId = null
                    updateLibrarySelectorUi()
                    renderFilteredDownloads()
                    Toast.makeText(this, "Đã xóa playlist ${active.name}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }

        lib.btnPlayAllOffline.setOnClickListener {
            val completed = getFilteredTracks().filter { it.status == DownloadStatus.COMPLETED }
            if (completed.isEmpty()) {
                Toast.makeText(this, "Chưa có bài Pháp Thoại nào đã tải xong", Toast.LENGTH_SHORT).show()
            } else {
                audioController.playDownloadedPlaylistWithPriority(
                    clickedTrack = completed.first(),
                    downloadedPlaylist = completed,
                    isOnline = offlineInterceptor.isNetworkAvailable()
                )
            }
        }

        lib.btnGoToRadio.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_radio
        }

        lib.btnRestoreDownloads.setOnClickListener {
            triggerRestoreLibraryTracks(interactive = true)
        }

        lib.btnOpenSettings.setOnClickListener { showSettingsDialog() }
    }

    private fun showTrackOptionsMenu(anchor: View, track: AudioTrack) {
        val popup = PopupMenu(themedDialogContext(), anchor)
        if (track.status == DownloadStatus.FAILED && track.remoteUrl.isNotBlank()) popup.menu.add(0, 1, 0, "Thử tải lại")
        if (track.status == DownloadStatus.COMPLETED) {
            popup.menu.add(0, 6, 0, "Thêm vào Playlist...")
            if (selectedCustomPlaylistId != null) {
                popup.menu.add(0, 7, 1, "Gỡ khỏi playlist này")
            }
            if (track.remoteUrl.isNotBlank()) {
                popup.menu.add(0, 5, 2, "Tải lại tệp âm thanh")
            }
            popup.menu.add(0, 2, 3, "Xuất bản sao vào Music/VoUy")
            popup.menu.add(0, 3, 4, "Chia sẻ tệp âm thanh")
        }
        popup.menu.add(0, 4, 5, "Xóa khỏi bộ nhớ máy")

        popup.setOnMenuItemClickListener { item ->
            val repo = VouyApplication.instance.downloadRepository
            when (item.itemId) {
                6 -> showAddTrackToPlaylistDialog(track)
                7 -> {
                    val pid = selectedCustomPlaylistId
                    if (pid != null) {
                        repo.removeTrackFromPlaylist(pid, track.id)
                        Toast.makeText(this, "Đã gỡ \"${track.title}\" khỏi playlist", Toast.LENGTH_SHORT).show()
                    }
                }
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
                            val pendingDeleteSender = repo.deleteTrack(track.id)
                            if (pendingDeleteSender != null) {
                                runCatching {
                                    deleteMediaLauncher.launch(
                                        IntentSenderRequest.Builder(pendingDeleteSender).build()
                                    )
                                }
                            }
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

    private fun showCreatePlaylistDialog(preselectTrackId: String? = null) {
        if (isFinishing || isDestroyed) return
        val dlgCtx = themedDialogContext()
        val density = resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padV = (12 * density).toInt()
        val input = EditText(dlgCtx).apply {
            hint = "VD: Nghe buổi tối, Nhạc thiền sáng..."
            setSingleLine(true)
            setTextColor(Color.parseColor(if (isCurrentThemeDark) "#E8DCC4" else "#5D2E2E"))
            setHintTextColor(Color.parseColor(if (isCurrentThemeDark) "#B8A995" else "#8A6C64"))
        }
        val wrap = LinearLayout(dlgCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, (4 * density).toInt())
            addView(input)
        }
        val completedTracks = allTracksCache.filter { it.status == DownloadStatus.COMPLETED }
        MaterialAlertDialogBuilder(dlgCtx)
            .setTitle("Tạo Playlist Đã Tải Về")
            .setMessage("Đặt tên danh sách phát riêng cho các bài Pháp Thoại đã tải trên máy:")
            .setView(wrap)
            .setPositiveButton("Tiếp tục") { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) {
                    Toast.makeText(this, "Vui lòng nhập tên playlist", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val initialIds = if (preselectTrackId != null) listOf(preselectTrackId) else emptyList()
                val newId = VouyApplication.instance.downloadRepository.createPlaylist(name, initialIds)
                if (newId > 0L) {
                    selectedCustomPlaylistId = newId
                    updateLibrarySelectorUi()
                    renderFilteredDownloads()
                    Toast.makeText(this, "Đã tạo playlist \"$name\"", Toast.LENGTH_SHORT).show()
                    if (preselectTrackId == null && completedTracks.isNotEmpty()) {
                        val created = VouyApplication.instance.downloadRepository.playlists.value.find { it.id == newId }
                        if (created != null) showEditPlaylistTracksDialog(created)
                    }
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showRenamePlaylistDialog(playlist: CustomPlaylist) {
        if (isFinishing || isDestroyed) return
        val dlgCtx = themedDialogContext()
        val density = resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val input = EditText(dlgCtx).apply {
            setText(playlist.name)
            setSelection(playlist.name.length)
            setSingleLine(true)
            setTextColor(Color.parseColor(if (isCurrentThemeDark) "#E8DCC4" else "#5D2E2E"))
        }
        val wrap = LinearLayout(dlgCtx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, (10 * density).toInt(), padH, (4 * density).toInt())
            addView(input)
        }
        MaterialAlertDialogBuilder(dlgCtx)
            .setTitle("Đổi tên Playlist")
            .setView(wrap)
            .setPositiveButton("Lưu") { _, _ ->
                val newName = input.text?.toString()?.trim().orEmpty()
                if (newName.isNotBlank()) {
                    VouyApplication.instance.downloadRepository.renamePlaylist(playlist.id, newName)
                    Toast.makeText(this, "Đã đổi tên thành \"$newName\"", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showEditPlaylistTracksDialog(playlist: CustomPlaylist) {
        if (isFinishing || isDestroyed) return
        val completed = allTracksCache.filter { it.status == DownloadStatus.COMPLETED }
        if (completed.isEmpty()) {
            Toast.makeText(this, "Hãy tải ít nhất 1 bài Pháp Thoại về máy trước khi thêm vào playlist", Toast.LENGTH_LONG).show()
            return
        }
        val labels = completed.map { it.title }.toTypedArray()
        val selectedSet = playlist.trackIds.toMutableSet()
        val checked = BooleanArray(completed.size) { idx -> completed[idx].id in selectedSet }

        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Chọn bài cho \"${playlist.name}\"")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val tid = completed[which].id
                if (isChecked) selectedSet.add(tid) else selectedSet.remove(tid)
            }
            .setPositiveButton("Lưu danh sách") { _, _ ->
                // Giữ thứ tự cũ cho bài đã có, nối thêm bài mới chọn xuống dưới
                val ordered = mutableListOf<String>()
                playlist.trackIds.forEach { if (it in selectedSet) ordered.add(it) }
                completed.forEach { if (it.id in selectedSet && it.id !in ordered) ordered.add(it.id) }
                VouyApplication.instance.downloadRepository.setPlaylistTracks(playlist.id, ordered)
                Toast.makeText(this, "Đã cập nhật ${ordered.size} bài vào \"${playlist.name}\"", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun showAddTrackToPlaylistDialog(track: AudioTrack) {
        if (isFinishing || isDestroyed) return
        val playlists = allPlaylistsCache
        if (playlists.isEmpty()) {
            showCreatePlaylistDialog(preselectTrackId = track.id)
            return
        }
        val labels = playlists.map { pl ->
            val count = pl.trackIds.count { tid -> allTracksCache.any { it.id == tid && it.status == DownloadStatus.COMPLETED } }
            "${pl.name} ($count bài)"
        }.toTypedArray()
        val checked = BooleanArray(playlists.size) { idx -> track.id in playlists[idx].trackIds }
        val chosen = checked.copyOf()

        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Thêm vào Playlist")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                chosen[which] = isChecked
            }
            .setPositiveButton("Lưu") { _, _ ->
                val repo = VouyApplication.instance.downloadRepository
                playlists.forEachIndexed { idx, pl ->
                    if (chosen[idx] && track.id !in pl.trackIds) {
                        repo.addTrackToPlaylist(pl.id, track.id)
                    } else if (!chosen[idx] && track.id in pl.trackIds) {
                        repo.removeTrackFromPlaylist(pl.id, track.id)
                    }
                }
                Toast.makeText(this, "Đã cập nhật playlist cho \"${track.title}\"", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("+ Tạo playlist mới") { _, _ ->
                showCreatePlaylistDialog(preselectTrackId = track.id)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun setLibrarySearchVisible(visible: Boolean) {
        val lib = binding.libraryPanel
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (visible) {
            lib.searchBarContainer.visibility = View.VISIBLE
            lib.etSearchDownloads.requestFocus()
            lib.etSearchDownloads.post {
                imm?.showSoftInput(lib.etSearchDownloads, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            if (!lib.etSearchDownloads.text.isNullOrEmpty()) {
                lib.etSearchDownloads.setText("")
            }
            currentSearchQuery = ""
            lib.etSearchDownloads.clearFocus()
            imm?.hideSoftInputFromWindow(lib.etSearchDownloads.windowToken, 0)
            lib.searchBarContainer.visibility = View.GONE
            renderFilteredDownloads()
        }
        updateSearchButtonTint()
    }

    private fun updateSearchButtonTint() {
        val lib = binding.libraryPanel
        val isDark = isCurrentThemeDark
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val onClayColor = Color.parseColor(if (isDark) "#1E1919" else "#FFFFFF")
        val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")
        val isActive = lib.searchBarContainer.visibility == View.VISIBLE || currentSearchQuery.isNotBlank()
        lib.btnToggleSearch.backgroundTintList = ColorStateList.valueOf(if (isActive) clayColor else pillBgColor)
        lib.btnToggleSearch.imageTintList = ColorStateList.valueOf(if (isActive) onClayColor else clayColor)
    }

    private fun countTracksForCategory(categoryKey: String): Int = when (categoryKey) {
        FILTER_ALL -> allTracksCache.size
        FILTER_DOWNLOADING -> allTracksCache.count {
            it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.FAILED
        }
        else -> allTracksCache.count { it.category == categoryKey }
    }

    private fun updateLibrarySelectorUi() {
        val lib = binding.libraryPanel
        val completedIds = allTracksCache.filter { it.status == DownloadStatus.COMPLETED }.map { it.id }.toSet()
        val activePl = selectedCustomPlaylistId?.let { pid -> allPlaylistsCache.find { it.id == pid } }

        if (activePl != null) {
            val validCount = activePl.trackIds.count { it in completedIds }
            lib.tvSelectedPlaylistLabel.text = "♫ ${activePl.name} ($validCount)"
            lib.activePlaylistBar.visibility = View.VISIBLE
            lib.btnEditPlaylistTracks.visibility = View.VISIBLE
            lib.btnRenamePlaylist.visibility = View.VISIBLE
            lib.btnDeletePlaylist.visibility = View.VISIBLE
            return
        }

        val count = countTracksForCategory(currentFilterCategory)
        val label = when (currentFilterCategory) {
            "phat-phap-trong-doi-song" -> "Phật Pháp Đời Sống ($count)"
            "phap-thoai" -> "Trích Đoạn Pháp Thoại ($count)"
            "nhac-phat-giao" -> "Nhạc Phật Giáo ($count)"
            FILTER_DOWNLOADING -> "Đang tải ($count)"
            else -> "Tất cả ($count)"
        }
        lib.tvSelectedPlaylistLabel.text = label

        if (currentFilterCategory == FILTER_ALL) {
            lib.activePlaylistBar.visibility = View.GONE
        } else {
            lib.activePlaylistBar.visibility = View.VISIBLE
            lib.btnEditPlaylistTracks.visibility = View.GONE
            lib.btnRenamePlaylist.visibility = View.GONE
            lib.btnDeletePlaylist.visibility = View.GONE
        }
    }

    private fun loadSavedLibrarySortMode(): LibrarySortMode {
        val raw = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .getString("library_sort_mode", LibrarySortMode.DEFAULT.prefKey)
        return LibrarySortMode.fromPrefKey(raw)
    }

    private fun saveLibrarySortMode(mode: LibrarySortMode) {
        currentSortMode = mode
        getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .edit()
            .putString("library_sort_mode", mode.prefKey)
            .apply()
    }

    private fun updateSortButtonUi() {
        val lib = binding.libraryPanel
        val isDark = isCurrentThemeDark
        val surfaceColor = Color.parseColor(if (isDark) "#2A2424" else "#FFFFFF")
        val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val onClayColor = Color.parseColor(if (isDark) "#1E1919" else "#FFFFFF")
        val isCustomSort = currentSortMode != LibrarySortMode.DEFAULT

        if (isCustomSort) {
            lib.cardSortTracks.setCardBackgroundColor(clayColor)
            lib.cardSortTracks.strokeColor = clayColor
            lib.ivSortTracksIcon.imageTintList = ColorStateList.valueOf(onClayColor)
        } else {
            lib.cardSortTracks.setCardBackgroundColor(surfaceColor)
            lib.cardSortTracks.strokeColor = dividerColor
            lib.ivSortTracksIcon.imageTintList = ColorStateList.valueOf(clayColor)
        }
    }

    private fun showLibrarySortSheet() {
        if (isFinishing || isDestroyed) return
        val isDark = isCurrentThemeDark
        val themeRes = if (isDark) R.style.Theme_Vouy_BottomSheet_Dark else R.style.Theme_Vouy_BottomSheet_Light
        val sheet = BottomSheetDialog(this, themeRes)
        val ctx = themedDialogContext()
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val paperColor = Color.parseColor(if (isDark) "#1E1919" else "#F9F7F2")
        val surfaceColor = Color.parseColor(if (isDark) "#2A2424" else "#FFFFFF")
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
        val activeBgColor = Color.parseColor(if (isDark) "#30D49090" else "#1A8C4A4A")

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet_top_rounded)
            backgroundTintList = ColorStateList.valueOf(paperColor)
            setPadding(dp(16), dp(10), dp(16), dp(20))
        }

        val handle = View(ctx).apply {
            setBackgroundResource(R.drawable.bg_pill_soft)
            backgroundTintList = ColorStateList.valueOf(dividerColor)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(12)
            }
        }
        root.addView(handle)

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val titleView = TextView(ctx).apply {
            text = "Sắp Xếp Pháp Thoại Đã Tải"
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(inkColor)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(ctx).apply {
            text = "Đóng"
            textSize = 12.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(clayColor)
            setPadding(dp(10), dp(6), dp(6), dp(6))
            setOnClickListener { sheet.dismiss() }
        }
        header.addView(titleView)
        header.addView(closeBtn)
        root.addView(header)

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val listWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        LibrarySortMode.entries.forEach { mode ->
            val isSelected = mode == currentSortMode
            val card = com.google.android.material.card.MaterialCardView(ctx).apply {
                radius = dp(14).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                strokeColor = if (isSelected) clayColor else dividerColor
                setCardBackgroundColor(if (isSelected) activeBgColor else surfaceColor)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(14), dp(11))
            }

            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvTitle = TextView(ctx).apply {
                text = mode.label
                textSize = 14f
                setTypeface(typeface, if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (isSelected) clayColor else inkColor)
            }
            val tvSub = TextView(ctx).apply {
                text = mode.subtitle
                textSize = 11.5f
                setTextColor(mutedColor)
                setPadding(0, dp(2), 0, 0)
            }
            textCol.addView(tvTitle)
            textCol.addView(tvSub)
            row.addView(textCol)

            if (isSelected) {
                val badge = TextView(ctx).apply {
                    text = "✓ Đang chọn"
                    textSize = 11.5f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(clayColor)
                    setPadding(dp(8), 0, 0, 0)
                }
                row.addView(badge)
            }

            card.addView(row)
            card.setOnClickListener {
                saveLibrarySortMode(mode)
                updateSortButtonUi()
                renderFilteredDownloads()
                binding.libraryPanel.rvDownloadedTracks.scrollToPosition(0)
                sheet.dismiss()
                Toast.makeText(this, "Đã sắp xếp: ${mode.label}", Toast.LENGTH_SHORT).show()
            }
            listWrap.addView(card)
        }

        scroll.addView(listWrap)
        root.addView(scroll)
        sheet.setContentView(root)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        }
        runCatching { sheet.show() }
    }

    private fun showLibraryPlaylistSelectorSheet() {
        if (isFinishing || isDestroyed) return
        val isDark = isCurrentThemeDark
        val themeRes = if (isDark) R.style.Theme_Vouy_BottomSheet_Dark else R.style.Theme_Vouy_BottomSheet_Light
        val sheet = BottomSheetDialog(this, themeRes)
        val ctx = themedDialogContext()
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val paperColor = Color.parseColor(if (isDark) "#1E1919" else "#F9F7F2")
        val surfaceColor = Color.parseColor(if (isDark) "#2A2424" else "#FFFFFF")
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
        val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet_top_rounded)
            backgroundTintList = ColorStateList.valueOf(paperColor)
            setPadding(dp(16), dp(10), dp(16), dp(18))
        }

        // Thanh kéo nhỏ phía trên
        val handle = View(ctx).apply {
            setBackgroundResource(R.drawable.bg_pill_soft)
            backgroundTintList = ColorStateList.valueOf(dividerColor)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(12)
            }
        }
        root.addView(handle)

        // Tiêu đề sheet
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val titleView = TextView(ctx).apply {
            text = "Chọn Danh Sách / Playlist"
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(inkColor)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(ctx).apply {
            text = "Đóng"
            textSize = 12.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(clayColor)
            setPadding(dp(10), dp(6), dp(6), dp(6))
            setOnClickListener { sheet.dismiss() }
        }
        header.addView(titleView)
        header.addView(closeBtn)
        root.addView(header)

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val listWrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun addSectionLabel(textLabel: String, actionText: String? = null, onAction: (() -> Unit)? = null) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(8), dp(4), dp(6))
            }
            val tv = TextView(ctx).apply {
                text = textLabel
                textSize = 11.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(clayColor)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(tv)
            if (actionText != null && onAction != null) {
                val act = TextView(ctx).apply {
                    text = actionText
                    textSize = 11.5f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(clayColor)
                    setBackgroundResource(R.drawable.bg_pill_soft)
                    backgroundTintList = ColorStateList.valueOf(pillBgColor)
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    setOnClickListener {
                        sheet.dismiss()
                        onAction()
                    }
                }
                row.addView(act)
            }
            listWrap.addView(row)
        }

        fun addOptionRow(title: String, countText: String, selected: Boolean, onClick: () -> Unit) {
            val rowBg = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(if (selected) pillBgColor else surfaceColor)
                setStroke(dp(1), if (selected) clayColor else dividerColor)
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rowBg
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    sheet.dismiss()
                    onClick()
                }
            }
            val tvTitle = TextView(ctx).apply {
                text = title
                textSize = 13.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTypeface(typeface, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (selected) clayColor else inkColor)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val tvCount = TextView(ctx).apply {
                text = if (selected) "$countText  ✓" else countText
                textSize = 12f
                maxLines = 1
                setTypeface(typeface, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (selected) clayColor else mutedColor)
            }
            row.addView(tvTitle)
            row.addView(tvCount)
            listWrap.addView(row)
        }

        // Nhóm 1: Danh sách mặc định (luôn có 'Tất cả' đứng đầu tiên)
        addSectionLabel("DANH SÁCH PHÂN LOẠI")
        val builtInOptions = listOf(
            Triple(FILTER_ALL, "Tất cả bài đã tải", countTracksForCategory(FILTER_ALL)),
            Triple("phat-phap-trong-doi-song", "Phật Pháp trong Đời Sống", countTracksForCategory("phat-phap-trong-doi-song")),
            Triple("phap-thoai", "Trích Đoạn Pháp Thoại", countTracksForCategory("phap-thoai")),
            Triple("nhac-phat-giao", "Nhạc Phật Giáo", countTracksForCategory("nhac-phat-giao")),
            Triple(FILTER_DOWNLOADING, "Đang tải / Chờ tải", countTracksForCategory(FILTER_DOWNLOADING))
        )
        builtInOptions.forEach { (key, title, count) ->
            val isSelected = selectedCustomPlaylistId == null && currentFilterCategory == key
            addOptionRow(title, "$count bài", isSelected) {
                selectedCustomPlaylistId = null
                currentFilterCategory = key
                updateLibrarySelectorUi()
                renderFilteredDownloads()
            }
        }

        // Nhóm 2: Playlist riêng của người dùng
        addSectionLabel("PLAYLIST CỦA BẠN", "+ Tạo mới") {
            showCreatePlaylistDialog()
        }
        val completedIds = allTracksCache.filter { it.status == DownloadStatus.COMPLETED }.map { it.id }.toSet()
        if (allPlaylistsCache.isEmpty()) {
            val emptyHint = TextView(ctx).apply {
                text = "Chưa có playlist riêng. Bấm '+ Tạo mới' để sắp xếp danh sách nghe theo ý thích."
                textSize = 12f
                setTextColor(mutedColor)
                setPadding(dp(6), dp(4), dp(6), dp(10))
            }
            listWrap.addView(emptyHint)
        } else {
            allPlaylistsCache.forEach { pl ->
                val validCount = pl.trackIds.count { it in completedIds }
                val isSelected = selectedCustomPlaylistId == pl.id
                addOptionRow("♫ ${pl.name}", "$validCount bài", isSelected) {
                    selectedCustomPlaylistId = pl.id
                    updateLibrarySelectorUi()
                    renderFilteredDownloads()
                }
            }
        }

        scroll.addView(listWrap)
        root.addView(scroll)
        sheet.setContentView(root)
        configureVouyBottomSheet(sheet, listWrap)
        runCatching { sheet.show() }
    }

    private fun showSettingsDialog() {
        if (isFinishing || isDestroyed) return
        val themeRes = if (isCurrentThemeDark) R.style.Theme_Vouy_BottomSheet_Dark else R.style.Theme_Vouy_BottomSheet_Light
        val sheet = BottomSheetDialog(this, themeRes)
        val sb = DialogSettingsBinding.inflate(LayoutInflater.from(themedDialogContext()))
        val prefs = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        val repo = VouyApplication.instance.downloadRepository
        val curVer = AppUpdateManager.currentVersionName()
        var isBindingState = false

        fun applySettingsTheme(isDark: Boolean) {
            val paperColor = Color.parseColor(if (isDark) "#1E1919" else "#F9F7F2")
            val surfaceColor = Color.parseColor(if (isDark) "#2A2424" else "#FFFFFF")
            val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
            val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
            val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
            val dividerColor = Color.parseColor(if (isDark) "#2EE8DCC4" else "#268C4A4A")
            val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")

            sb.settingsDialogRoot.backgroundTintList = ColorStateList.valueOf(paperColor)
            sb.settingsHandle.backgroundTintList = ColorStateList.valueOf(dividerColor)
            sb.settingsHeaderDivider.setBackgroundColor(dividerColor)
            sb.cardSettingsLogo.setCardBackgroundColor(surfaceColor)
            sb.cardSettingsLogo.strokeColor = dividerColor
            sb.tvSettingsHeading.setTextColor(inkColor)
            sb.tvSettingsVersion.setTextColor(mutedColor)
            sb.btnSettingsClose.imageTintList = ColorStateList.valueOf(mutedColor)
            sb.btnSettingsClose.backgroundTintList = ColorStateList.valueOf(pillBgColor)
            sb.tvSettingsFooter.setTextColor(mutedColor)

            listOf(sb.tvSecAppearance, sb.tvSecNotifications, sb.tvSecStorage, sb.tvSecApp).forEach {
                it.setTextColor(clayColor)
            }
            listOf(
                sb.cardSettingsAppearance,
                sb.cardSettingsNotifications,
                sb.cardSettingsStorage,
                sb.cardSettingsApp
            ).forEach { card ->
                card.setCardBackgroundColor(surfaceColor)
                card.strokeColor = dividerColor
            }
            listOf(
                sb.divAppearanceViz, sb.divNotif1, sb.divNotif2, sb.divNotif3, sb.divNotif4,
                sb.divStorage1, sb.divStorage2, sb.divAdminStaging, sb.divApp1, sb.divApp2
            ).forEach { it.setBackgroundColor(dividerColor) }

            listOf(
                sb.ivThemeIcon, sb.ivVisualizerIcon, sb.ivRemindLunar, sb.ivRemindChant, sb.ivPushRadio,
                sb.ivPushBlog, sb.ivTestNotif, sb.ivWifiOnly, sb.ivStorageFolder,
                sb.ivStudioStorageFolder, sb.ivCheckUpdate, sb.ivAdminStaging, sb.ivPermissions, sb.ivPrivacy
            ).forEach { iv ->
                iv.imageTintList = ColorStateList.valueOf(clayColor)
                iv.backgroundTintList = ColorStateList.valueOf(pillBgColor)
            }

            listOf(
                sb.tvThemeTitle, sb.tvVisualizerTitle, sb.tvRemindLunarTitle, sb.tvRemindChantTitle,
                sb.tvPushRadioTitle, sb.tvPushBlogTitle, sb.tvTestNotifTitle,
                sb.tvWifiOnlyTitle, sb.tvStorageFolderTitle, sb.tvStudioStorageTitle,
                sb.tvCheckUpdateTitle, sb.tvAdminStagingTitle, sb.tvPermissionsTitle, sb.tvPrivacyTitle
            ).forEach { it.setTextColor(inkColor) }

            listOf(
                sb.tvThemeSub, sb.tvVisualizerSub, sb.tvVisualizerStyleLabel, sb.tvVisualizerAutoDimLabel,
                sb.tvRemindLunarSub, sb.tvRemindChantSub,
                sb.tvChantTimeLabel, sb.tvPushRadioSub, sb.tvPushBlogSub,
                sb.tvTestNotifSub, sb.tvWifiOnlySub, sb.tvStorageFolderSub,
                sb.tvStudioStorageSub, sb.tvCheckUpdateSub, sb.tvAdminStagingSub, sb.tvPermissionsSub, sb.tvPrivacySub
            ).forEach { it.setTextColor(mutedColor) }

            listOf(
                sb.ivVisualizerStyleChevron, sb.ivChantTimeChevron, sb.ivTestNotifChevron, sb.ivStorageChevron,
                sb.ivStudioStorageChevron, sb.ivUpdateChevron, sb.ivAdminStagingChevron, sb.ivPermChevron, sb.ivPrivacyChevron
            ).forEach { it.imageTintList = ColorStateList.valueOf(mutedColor) }

            listOf(
                sb.switchVisualizerEnabled, sb.switchVisualizerAutoDim,
                sb.switchRemindLunar, sb.switchRemindChant,
                sb.switchPushRadio, sb.switchPushBlog, sb.switchWifiOnly
            ).forEach { styleVouySwitch(it, isDark) }

            sb.tvVisualizerStyleBadge.setTextColor(clayColor)
            sb.tvVisualizerStyleBadge.backgroundTintList = ColorStateList.valueOf(pillBgColor)
            sb.tvChantTimeBadge.setTextColor(clayColor)
            sb.tvChantTimeBadge.backgroundTintList = ColorStateList.valueOf(pillBgColor)

            // Cập nhật thanh chọn 3 chế độ: Hệ thống / Sáng / Tối
            val themePref = getSavedThemePreference()
            val onClayColor = Color.parseColor(if (isDark) "#1E1919" else "#FFFFFF")
            val segBgColor = Color.parseColor(if (isDark) "#221C1C" else "#F2ECE1")
            sb.themeSegmentContainer.backgroundTintList = ColorStateList.valueOf(segBgColor)

            val segItems = listOf(
                THEME_SYSTEM to sb.btnThemeSystem,
                THEME_LIGHT to sb.btnThemeLight,
                THEME_DARK to sb.btnThemeDark
            )
            segItems.forEach { (modeKey, btn) ->
                val selected = themePref == modeKey
                btn.backgroundTintList = ColorStateList.valueOf(if (selected) clayColor else Color.TRANSPARENT)
                btn.setTextColor(if (selected) onClayColor else inkColor)
            }

            sb.ivThemeIcon.setImageResource(
                when (themePref) {
                    THEME_SYSTEM -> R.drawable.ic_theme_auto
                    THEME_DARK -> R.drawable.ic_theme_moon
                    else -> R.drawable.ic_theme_sun
                }
            )
            sb.tvThemeSub.text = when (themePref) {
                THEME_SYSTEM -> if (isDark) {
                    "Đang theo hệ thống Android (Nền Tối)"
                } else {
                    "Đang theo hệ thống Android (Nền Sáng)"
                }
                THEME_DARK -> "Luôn dùng nền Tối Trầm Hương • Dịu mắt ban đêm"
                else -> "Luôn dùng nền Sáng Giấy Dó • Đồng bộ toàn ứng dụng"
            }
        }

        fun refreshSettingsUi() {
            val isDark = isCurrentThemeDark
            applySettingsTheme(isDark)

            val chHour = prefs.getInt("chant_hour", 19)
            val chMin = prefs.getInt("chant_minute", 30)
            val timeLabel = String.format(Locale.US, "%02d:%02d", chHour, chMin)
            val remindChant = prefs.getBoolean("remind_daily_chant", false)
            val vizEnabled = ZenVisualizerConfig.isEnabled(this)
            val vizAutoDim = ZenVisualizerConfig.isAutoDimEnabled(this)
            val vizStyle = ZenVisualizerConfig.getStyle(this)

            isBindingState = true
            sb.switchVisualizerEnabled.isChecked = vizEnabled
            sb.switchVisualizerAutoDim.isChecked = vizAutoDim
            sb.switchRemindLunar.isChecked = prefs.getBoolean("remind_lunar", true)
            sb.switchRemindChant.isChecked = remindChant
            sb.switchPushRadio.isChecked = prefs.getBoolean("push_radio", true)
            sb.switchPushBlog.isChecked = prefs.getBoolean("push_blog", true)
            sb.switchWifiOnly.isChecked = repo.isWifiOnlyEnabled()
            isBindingState = false

            sb.tvVisualizerSub.text = if (vizEnabled) {
                "${vizStyle.numberedLabel()} • Đỉnh màn hình & Hoa Sen Full Player"
            } else {
                "Đang tắt hiệu ứng sóng âm Phật giáo"
            }
            sb.tvVisualizerStyleBadge.text = vizStyle.numberedLabel()
            sb.rowVisualizerStyle.alpha = if (vizEnabled) 1.0f else 0.55f
            sb.rowVisualizerAutoDim.alpha = if (vizEnabled) 1.0f else 0.55f
            sb.switchVisualizerAutoDim.isEnabled = vizEnabled

            sb.tvSettingsVersion.text = "Phiên bản v$curVer • Hệ sinh thái Vô Úy"
            sb.tvRemindChantSub.text = if (remindChant) {
                "Nhắc đều đặn hằng ngày lúc $timeLabel"
            } else {
                "Đang tắt • Giờ đã chọn: $timeLabel"
            }
            sb.tvChantTimeBadge.text = timeLabel
            sb.rowChantTime.alpha = if (remindChant) 1.0f else 0.65f
            sb.tvStorageFolderSub.text = repo.getStorageDisplayLabel()
            sb.tvStudioStorageSub.text = blobExporter.getStorageDisplayLabel()

            val knownUpdate = latestAvailableUpdate
            val hasNewUpdate = !BuildConfig.IS_PLAY_STORE &&
                knownUpdate != null &&
                AppUpdateManager.compareVersions(knownUpdate.versionName, curVer) > 0

            val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
            val pillBgColor = Color.parseColor(if (isDark) "#29D49090" else "#1A8C4A4A")
            val successColor = Color.parseColor(if (isDark) "#6EE7B7" else "#15803D")
            val successBg = Color.parseColor(if (isDark) "#2434D399" else "#1A15803D")

            when {
                BuildConfig.IS_PLAY_STORE -> {
                    sb.tvCheckUpdateTitle.text = "Kiểm tra cập nhật"
                    sb.tvCheckUpdateSub.text = "Cập nhật chính thức qua Google Play"
                    sb.tvUpdateBadge.text = "v$curVer"
                    sb.tvUpdateBadge.setTextColor(clayColor)
                    sb.tvUpdateBadge.backgroundTintList = ColorStateList.valueOf(pillBgColor)
                }
                hasNewUpdate && knownUpdate != null -> {
                    sb.tvCheckUpdateTitle.text = "Có bản cập nhật mới!"
                    sb.tvCheckUpdateSub.text = "Chạm để tải và cài đặt từ dl.vouy.io.vn"
                    sb.tvUpdateBadge.text = "v${knownUpdate.versionName}"
                    sb.tvUpdateBadge.setTextColor(successColor)
                    sb.tvUpdateBadge.backgroundTintList = ColorStateList.valueOf(successBg)
                }
                else -> {
                    sb.tvCheckUpdateTitle.text = "Kiểm tra cập nhật"
                    sb.tvCheckUpdateSub.text = "Nguồn: dl.vouy.io.vn"
                    sb.tvUpdateBadge.text = "v$curVer"
                    sb.tvUpdateBadge.setTextColor(clayColor)
                    sb.tvUpdateBadge.backgroundTintList = ColorStateList.valueOf(pillBgColor)
                }
            }

            if (isSuperAdminActive()) {
                sb.divAdminStaging.visibility = View.VISIBLE
                sb.rowAdminStaging.visibility = View.VISIBLE
                val st = latestStagingRelease
                when {
                    hasNewerStagingToTest() && st != null -> {
                        sb.tvAdminStagingTitle.text = "Có bản thử nghiệm mới (Admin)"
                        sb.tvAdminStagingSub.text = "Chạm để cài thử v${st.versionName} trước khi công khai"
                        sb.tvAdminStagingBadge.text = "Test v${st.versionName}"
                        sb.tvAdminStagingBadge.setTextColor(clayColor)
                        sb.tvAdminStagingBadge.backgroundTintList = ColorStateList.valueOf(pillBgColor)
                    }
                    hasCurrentStagingReadyToPromote() && st != null -> {
                        sb.tvAdminStagingTitle.text = "Công khai bản v${st.versionName}"
                        sb.tvAdminStagingSub.text = "Đã test ổn định? Chạm để phát hành lên dl.vouy.io.vn"
                        sb.tvAdminStagingBadge.text = "Công khai"
                        sb.tvAdminStagingBadge.setTextColor(successColor)
                        sb.tvAdminStagingBadge.backgroundTintList = ColorStateList.valueOf(successBg)
                    }
                    else -> {
                        val pubLabel = latestPublicRelease?.let { "v${it.versionName}" } ?: "v$curVer"
                        sb.tvAdminStagingTitle.text = "Kênh thử nghiệm (Admin)"
                        sb.tvAdminStagingSub.text = "Bản công khai hiện tại: $pubLabel • Chạm để kiểm tra"
                        sb.tvAdminStagingBadge.text = "Admin"
                        sb.tvAdminStagingBadge.setTextColor(clayColor)
                        sb.tvAdminStagingBadge.backgroundTintList = ColorStateList.valueOf(pillBgColor)
                    }
                }
            } else {
                sb.divAdminStaging.visibility = View.GONE
                sb.rowAdminStaging.visibility = View.GONE
            }

            val (grantedCount, totalCount) = countGrantedPermissions()
            sb.tvPermSummaryBadge.text = "$grantedCount/$totalCount"
            val allGranted = grantedCount == totalCount
            sb.tvPermSummaryBadge.setTextColor(if (allGranted) successColor else clayColor)
            sb.tvPermSummaryBadge.backgroundTintList = ColorStateList.valueOf(if (allGranted) successBg else pillBgColor)
        }

        fun persistNotificationSettings(requestPermIfNeeded: Boolean) {
            val remindLunar = sb.switchRemindLunar.isChecked
            val remindChant = sb.switchRemindChant.isChecked
            val pushRadio = sb.switchPushRadio.isChecked
            val pushBlog = sb.switchPushBlog.isChecked

            if (requestPermIfNeeded &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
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
            LunarReminderScheduler.clearTodayDeliveredFlags(this)
            LunarReminderScheduler.scheduleAll(this)
            VouyFirebaseMessagingService.syncTopicSubscriptions(this)
            vn.io.vouy.app.notifications.ContentUpdateWorker.ensureScheduled(this)
        }

        settingsSheetRefresh = { refreshSettingsUi() }
        refreshSettingsUi()

        sb.btnSettingsClose.setOnClickListener { sheet.dismiss() }

        // Chuyển đổi Giao diện 3 chế độ (Hệ thống / Sáng / Tối) đồng bộ tức thì Native + WebView + mọi ứng dụng con
        sb.btnThemeSystem.setOnClickListener {
            applyUserThemePreference(THEME_SYSTEM, syncWeb = true)
        }
        sb.btnThemeLight.setOnClickListener {
            applyUserThemePreference(THEME_LIGHT, syncWeb = true)
        }
        sb.btnThemeDark.setOnClickListener {
            applyUserThemePreference(THEME_DARK, syncWeb = true)
        }

        // Hiệu ứng Music Visualizer Phật giáo (10 mẫu + Bật/Tắt + Tự mờ nhẹ)
        sb.rowVisualizerEnabled.setOnClickListener { sb.switchVisualizerEnabled.toggle() }
        sb.switchVisualizerEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingState) return@setOnCheckedChangeListener
            ZenVisualizerConfig.setEnabled(this, isChecked)
            syncZenVisualizerState()
            refreshSettingsUi()
        }

        sb.rowVisualizerStyle.setOnClickListener {
            showVisualizerStylePickerDialog {
                refreshSettingsUi()
            }
        }

        sb.rowVisualizerAutoDim.setOnClickListener {
            if (sb.switchVisualizerAutoDim.isEnabled) {
                sb.switchVisualizerAutoDim.toggle()
            }
        }
        sb.switchVisualizerAutoDim.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingState) return@setOnCheckedChangeListener
            ZenVisualizerConfig.setAutoDimEnabled(this, isChecked)
            syncZenVisualizerState()
        }

        // Các công tắc Thông báo & Nhắc tu học — tự động lưu ngay lập tức
        sb.rowRemindLunar.setOnClickListener { sb.switchRemindLunar.toggle() }
        sb.switchRemindLunar.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingState) return@setOnCheckedChangeListener
            persistNotificationSettings(requestPermIfNeeded = isChecked)
        }

        sb.rowRemindChant.setOnClickListener { sb.switchRemindChant.toggle() }
        sb.switchRemindChant.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingState) return@setOnCheckedChangeListener
            persistNotificationSettings(requestPermIfNeeded = isChecked)
            refreshSettingsUi()
        }

        sb.rowChantTime.setOnClickListener {
            showChantTimePicker()
        }

        sb.rowPushRadio.setOnClickListener { sb.switchPushRadio.toggle() }
        sb.switchPushRadio.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingState) return@setOnCheckedChangeListener
            persistNotificationSettings(requestPermIfNeeded = isChecked)
        }

        sb.rowPushBlog.setOnClickListener { sb.switchPushBlog.toggle() }
        sb.switchPushBlog.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingState) return@setOnCheckedChangeListener
            persistNotificationSettings(requestPermIfNeeded = isChecked)
        }

        sb.rowTestNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                Toast.makeText(this, "Vui lòng cấp quyền Thông báo rồi bấm thử lại", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            LunarReminderScheduler.sendTestNotification(this)
            Toast.makeText(this, "Đã gửi thông báo thử Vô Úy!", Toast.LENGTH_SHORT).show()
        }

        // Lưu trữ & Tải ngoại tuyến
        sb.rowWifiOnly.setOnClickListener { sb.switchWifiOnly.toggle() }
        sb.switchWifiOnly.setOnCheckedChangeListener { _, isChecked ->
            if (isBindingState) return@setOnCheckedChangeListener
            repo.setWifiOnlyEnabled(isChecked)
        }

        sb.rowStorageFolder.setOnClickListener {
            showStorageLocationDialog()
        }

        sb.rowStudioStorageFolder.setOnClickListener {
            showStudioStorageLocationDialog()
        }

        // Ứng dụng & Quyền riêng tư
        sb.rowCheckUpdate.setOnClickListener {
            sheet.dismiss()
            checkAppUpdate(forceManual = true)
        }

        sb.rowAdminStaging.setOnClickListener {
            sheet.dismiss()
            if (latestStagingRelease != null) {
                showAdminStagingDialog()
            } else {
                Toast.makeText(this, "Đang kiểm tra kênh thử nghiệm Admin...", Toast.LENGTH_SHORT).show()
                checkAdminStagingChannel(forceManual = true)
            }
        }

        sb.rowPermissions.setOnClickListener {
            showPermissionsCenterDialog()
        }

        sb.rowPrivacy.setOnClickListener {
            sheet.dismiss()
            webViewClient.openCustomTab(Uri.parse("https://vouy.io.vn/privacy.html"))
        }

        sheet.setContentView(sb.root)
        configureVouyBottomSheet(sheet, sb.settingsScrollContent)
        sheet.setOnDismissListener { settingsSheetRefresh = null }
        runCatching { sheet.show() }
    }

    private fun isSuperAdminActive(): Boolean =
        !BuildConfig.IS_PLAY_STORE &&
            BuildConfig.ENABLE_SELF_UPDATE &&
            isLoggedInWeb &&
            currentWebRole.equals("super_admin", ignoreCase = true) &&
            adminReleaseJwt.isNotBlank()

    private fun hasNewerStagingToTest(): Boolean {
        if (!isSuperAdminActive()) return false
        val st = latestStagingRelease ?: return false
        return AppUpdateManager.compareVersions(st.versionName, AppUpdateManager.currentVersionName()) > 0
    }

    private fun hasCurrentStagingReadyToPromote(): Boolean {
        if (!isSuperAdminActive()) return false
        val st = latestStagingRelease ?: return false
        val curVer = AppUpdateManager.currentVersionName()
        if (AppUpdateManager.compareVersions(curVer, st.versionName) < 0) return false
        val pub = latestPublicRelease
        return pub == null || AppUpdateManager.compareVersions(st.versionName, pub.versionName) > 0
    }

    private fun setupTopUpdateBanner() {
        binding.btnUpdateBannerAction.setOnClickListener {
            when {
                hasNewerStagingToTest() -> {
                    val st = latestStagingRelease ?: return@setOnClickListener
                    hideTopUpdateBanner()
                    startUpdateDownloadAndInstall(st)
                }
                hasCurrentStagingReadyToPromote() -> {
                    val st = latestStagingRelease ?: return@setOnClickListener
                    confirmAndPromoteStagingRelease(st)
                }
                else -> {
                    val info = latestAvailableUpdate ?: return@setOnClickListener
                    AppUpdateManager.clearSkippedVersion(this)
                    hideTopUpdateBanner()
                    startUpdateDownloadAndInstall(info)
                }
            }
        }
        binding.updateBannerTextArea.setOnClickListener {
            if (hasNewerStagingToTest() || hasCurrentStagingReadyToPromote()) {
                showAdminStagingDialog()
            } else {
                val info = latestAvailableUpdate ?: return@setOnClickListener
                showUpdateAvailableDialog(info)
            }
        }
        binding.btnUpdateBannerDismiss.setOnClickListener {
            if (hasNewerStagingToTest() || hasCurrentStagingReadyToPromote()) {
                isAdminBannerDismissedThisSession = true
            } else {
                isUpdateBannerDismissedThisSession = true
            }
            hideTopUpdateBanner()
        }
    }

    private fun revealTopUpdateBannerCard() {
        val card = binding.updateBannerCard
        if (card.visibility != View.VISIBLE) {
            card.alpha = 0f
            card.translationY = -12f * resources.displayMetrics.density
            card.visibility = View.VISIBLE
            card.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    private fun refreshTopUpdateBanner(forceShow: Boolean = false) {
        if (isFinishing || isDestroyed || BuildConfig.IS_PLAY_STORE || !BuildConfig.ENABLE_SELF_UPDATE) return
        val curVer = AppUpdateManager.currentVersionName()

        if (hasNewerStagingToTest()) {
            val st = latestStagingRelease ?: return
            if (isAdminBannerDismissedThisSession && !forceShow) return
            binding.tvUpdateBannerTitle.text = "Bản thử nghiệm v${st.versionName} (Admin)"
            binding.tvUpdateBannerSub.text = if (st.sizeLabel.isNotBlank()) {
                "Chưa công khai (${st.sizeLabel}) • Chạm để cài thử"
            } else {
                "Bản chờ duyệt trên staging • Chạm để cài thử"
            }
            binding.btnUpdateBannerAction.text = "Cài thử"
            revealTopUpdateBannerCard()
            return
        }

        if (hasCurrentStagingReadyToPromote()) {
            val st = latestStagingRelease ?: return
            if (isAdminBannerDismissedThisSession && !forceShow) return
            val pubLabel = latestPublicRelease?.let { "v${it.versionName}" } ?: "chưa có"
            binding.tvUpdateBannerTitle.text = "Đang test bản v${st.versionName} (Chưa công khai)"
            binding.tvUpdateBannerSub.text = "Công khai hiện tại: $pubLabel • Ổn định thì công khai"
            binding.btnUpdateBannerAction.text = "Công khai"
            revealTopUpdateBannerCard()
            return
        }

        val pubUpdate = latestAvailableUpdate
        if (pubUpdate != null && AppUpdateManager.compareVersions(pubUpdate.versionName, curVer) > 0) {
            if (isUpdateBannerDismissedThisSession && !forceShow) return
            showTopUpdateBanner(pubUpdate)
            return
        }

        hideTopUpdateBanner()
    }

    private fun showTopUpdateBanner(info: AppUpdateInfo) {
        if (isFinishing || isDestroyed || BuildConfig.IS_PLAY_STORE || !BuildConfig.ENABLE_SELF_UPDATE) return
        binding.tvUpdateBannerTitle.text = "Có bản cập nhật mới v${info.versionName}"
        binding.tvUpdateBannerSub.text = if (info.sizeLabel.isNotBlank()) {
            "Phiên bản mới (${info.sizeLabel}) • Chạm để nâng cấp"
        } else {
            "Đã có phiên bản mới trên dl.vouy.io.vn"
        }
        binding.btnUpdateBannerAction.text = "Cập nhật"
        revealTopUpdateBannerCard()
    }

    private fun hideTopUpdateBanner() {
        val card = binding.updateBannerCard
        if (card.visibility != View.VISIBLE) return
        card.animate()
            .alpha(0f)
            .translationY(-10f * resources.displayMetrics.density)
            .setDuration(160L)
            .withEndAction {
                card.visibility = View.GONE
                card.alpha = 1f
                card.translationY = 0f
            }
            .start()
    }

    private fun checkAdminStagingChannel(forceManual: Boolean) {
        if (!isSuperAdminActive() || !offlineInterceptor.isNetworkAvailable()) return
        val now = System.currentTimeMillis()
        if (!forceManual && (now - lastAdminStagingCheckMs) < 60_000L) return
        lastAdminStagingCheckMs = now

        val tokenSnapshot = adminReleaseJwt
        lifecycleScope.launch {
            val res = AppUpdateManager.fetchAdminStagingStatus(tokenSnapshot)
            if (isFinishing || isDestroyed) return@launch
            res.onSuccess { status ->
                latestPublicRelease = status.publicLatest
                latestStagingRelease = status.stagingLatest
                if (forceManual) {
                    isAdminBannerDismissedThisSession = false
                }
                refreshTopUpdateBanner(forceShow = forceManual)
                refreshActiveSheets()
                if (forceManual) {
                    showAdminStagingDialog()
                }
            }.onFailure { err ->
                if (forceManual) {
                    Toast.makeText(
                        this@MainActivity,
                        err.localizedMessage ?: "Không thể kiểm tra kênh thử nghiệm Admin",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showAdminStagingDialog() {
        if (isFinishing || isDestroyed || !isSuperAdminActive()) return
        val curVer = AppUpdateManager.currentVersionName()
        val pub = latestPublicRelease
        val st = latestStagingRelease

        val pubLine = pub?.let { "v${it.versionName} (${it.sizeLabel.ifBlank { it.fileName }})" } ?: "Chưa có"
        val stLine = st?.let { "v${it.versionName} (${it.sizeLabel.ifBlank { it.fileName }})" } ?: "Không có bản chờ duyệt"
        val statusNote = when {
            st == null -> "Hiện chưa có bản APK thử nghiệm nào trong ngăn staging/."
            AppUpdateManager.compareVersions(st.versionName, curVer) > 0 ->
                "Bạn đang chạy v$curVer. Nên bấm 'Cài thử' để kiểm thử trên máy trước khi công khai cho toàn bộ người dùng."
            pub == null || AppUpdateManager.compareVersions(st.versionName, pub.versionName) > 0 ->
                "Máy bạn đã cài bản thử nghiệm v${st.versionName}. Nếu đã kiểm tra ổn định, bấm 'Công khai' để đẩy lên nút Tải về trên dl.vouy.io.vn và thông báo cho người dùng."
            else ->
                "Bản v${st.versionName} không mới hơn bản công khai hiện tại."
        }

        val message = "Phiên bản đang chạy: v$curVer\n" +
            "Bản công khai (người dùng): $pubLine\n" +
            "Bản thử nghiệm (Admin): $stLine\n\n$statusNote"

        val builder = MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Kênh Thử Nghiệm & Phát Hành (Admin)")
            .setMessage(message)

        when {
            st != null && AppUpdateManager.compareVersions(st.versionName, curVer) > 0 -> {
                builder.setPositiveButton("Cài thử v${st.versionName}") { _, _ ->
                    startUpdateDownloadAndInstall(st)
                }
                builder.setNeutralButton("Công khai luôn") { _, _ ->
                    confirmAndPromoteStagingRelease(st)
                }
                builder.setNegativeButton("Xóa bản nháp") { _, _ ->
                    confirmAndDiscardStagingRelease(st)
                }
            }
            st != null && (pub == null || AppUpdateManager.compareVersions(st.versionName, pub.versionName) > 0) -> {
                builder.setPositiveButton("Công khai v${st.versionName}") { _, _ ->
                    confirmAndPromoteStagingRelease(st)
                }
                builder.setNeutralButton("Xóa bản nháp") { _, _ ->
                    confirmAndDiscardStagingRelease(st)
                }
                builder.setNegativeButton("Đóng", null)
            }
            else -> {
                builder.setPositiveButton("Quét lại") { _, _ ->
                    checkAdminStagingChannel(forceManual = true)
                }
                builder.setNegativeButton("Đóng", null)
            }
        }
        builder.show()
    }

    private fun confirmAndPromoteStagingRelease(staging: AppUpdateInfo) {
        if (isFinishing || isDestroyed || !isSuperAdminActive()) return
        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Công khai Vô Úy v${staging.versionName}?")
            .setMessage(
                "Tệp ${staging.fileName} sẽ được chuyển ra kênh công khai trên dl.vouy.io.vn:\n" +
                    "• Nút 'Tải về ứng dụng Android' sẽ cập nhật ngay sang v${staging.versionName}.\n" +
                    "• Toàn bộ người dùng Android sẽ nhận được thông báo cập nhật mới.\n\n" +
                    "Xác nhận bản này đã test ổn định?"
            )
            .setPositiveButton("Xác nhận công khai") { _, _ ->
                executePromoteStagingRelease(staging)
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun executePromoteStagingRelease(staging: AppUpdateInfo) {
        val tokenSnapshot = adminReleaseJwt
        Toast.makeText(this, "Đang công khai v${staging.versionName} lên dl.vouy.io.vn...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = AppUpdateManager.promoteStagingRelease(tokenSnapshot, staging.fileName)
            if (isFinishing || isDestroyed) return@launch
            res.onSuccess { promoted ->
                latestPublicRelease = promoted
                latestStagingRelease = null
                latestAvailableUpdate = null
                isAdminBannerDismissedThisSession = false
                refreshTopUpdateBanner()
                refreshActiveSheets()
                Toast.makeText(
                    this@MainActivity,
                    "Đã công khai Vô Úy v${promoted.versionName} lên dl.vouy.io.vn!",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    err.localizedMessage ?: "Không thể công khai phiên bản lúc này",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun confirmAndDiscardStagingRelease(staging: AppUpdateInfo) {
        if (isFinishing || isDestroyed || !isSuperAdminActive()) return
        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Xóa bản thử nghiệm v${staging.versionName}?")
            .setMessage("Xóa tệp ${staging.fileName} khỏi ngăn staging/? Bản công khai hiện tại của người dùng vẫn giữ nguyên.")
            .setPositiveButton("Xóa bản thử nghiệm") { _, _ ->
                val tokenSnapshot = adminReleaseJwt
                lifecycleScope.launch {
                    val res = AppUpdateManager.discardStagingRelease(tokenSnapshot, staging.fileName)
                    if (isFinishing || isDestroyed) return@launch
                    res.onSuccess {
                        latestStagingRelease = null
                        refreshTopUpdateBanner()
                        refreshActiveSheets()
                        Toast.makeText(this@MainActivity, "Đã xóa bản thử nghiệm v${staging.versionName}", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            this@MainActivity,
                            err.localizedMessage ?: "Không thể xóa bản thử nghiệm",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    // Kiểm tra cập nhật: bản Google Play dùng Play In-App Updates API, bản Direct dùng Cloudflare dl.vouy.io.vn
    private fun checkAppUpdate(forceManual: Boolean, fromAppLaunch: Boolean = false) {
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
        lastAutoUpdateCheckMs = System.currentTimeMillis()
        if (forceManual) {
            Toast.makeText(this, "Đang quét bản mới nhất từ dl.vouy.io.vn...", Toast.LENGTH_SHORT).show()
        }

        lifecycleScope.launch {
            val latest = runCatching {
                AppUpdateManager.checkForUpdate(
                    this@MainActivity,
                    forceManual = forceManual,
                    ignoreThrottle = fromAppLaunch
                )
            }.getOrNull()

            if (isSuperAdminActive()) {
                val stStatus = AppUpdateManager.fetchAdminStagingStatus(adminReleaseJwt).getOrNull()
                if (stStatus != null) {
                    latestPublicRelease = stStatus.publicLatest
                    latestStagingRelease = stStatus.stagingLatest
                    lastAdminStagingCheckMs = System.currentTimeMillis()
                }
            }

            if (isFinishing || isDestroyed) return@launch

            if (latest != null) {
                latestAvailableUpdate = latest
                AppUpdateManager.notifyUpdateAvailableIfNew(this@MainActivity, latest)
                if (forceManual) {
                    isUpdateBannerDismissedThisSession = false
                    refreshTopUpdateBanner(forceShow = true)
                    showUpdateAvailableDialog(latest)
                } else {
                    refreshTopUpdateBanner(forceShow = false)
                }
            } else {
                refreshTopUpdateBanner(forceShow = forceManual)
                if (forceManual) {
                    if (hasNewerStagingToTest() || hasCurrentStagingReadyToPromote()) {
                        showAdminStagingDialog()
                    } else {
                        val remoteRaw = runCatching { AppUpdateManager.fetchLatestRelease() }.getOrNull()
                        if (remoteRaw == null) {
                            Toast.makeText(this@MainActivity, "Không thể kết nối dl.vouy.io.vn lúc này", Toast.LENGTH_LONG).show()
                        } else {
                            latestPublicRelease = remoteRaw
                            Toast.makeText(
                                this@MainActivity,
                                "Bạn đang dùng phiên bản mới nhất (v${AppUpdateManager.currentVersionName()})",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            refreshActiveSheets()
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
                isUpdateBannerDismissedThisSession = true
                hideTopUpdateBanner()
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
            val authToken = if (info.isStaging) adminReleaseJwt else ""
            val result = AppUpdateManager.downloadApk(this@MainActivity, info, authToken = authToken) { pct, doneBytes, totalBytes ->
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
                val errBuilder = MaterialAlertDialogBuilder(themedDialogContext())
                    .setTitle(if (info.isStaging) "Không thể tải bản thử nghiệm" else "Không thể tải bản cập nhật")
                if (info.isStaging) {
                    errBuilder
                        .setMessage("${err.localizedMessage ?: "Lỗi kết nối mạng"}.\n\nVui lòng kiểm tra kết nối hoặc đăng nhập lại tài khoản Super Admin rồi thử lại.")
                        .setPositiveButton("Thử lại") { _, _ -> startUpdateDownloadAndInstall(info) }
                        .setNegativeButton("Đóng", null)
                } else {
                    errBuilder
                        .setMessage("${err.localizedMessage ?: "Lỗi kết nối mạng"}.\n\nBạn có muốn mở trang dl.vouy.io.vn trên trình duyệt để tải trực tiếp không?")
                        .setPositiveButton("Mở dl.vouy.io.vn") { _, _ ->
                            val fallbackUrl = if (VouySecurityPolicy.isTrustedUpdateApkUrl(info.downloadUrl)) {
                                info.downloadUrl
                            } else {
                                AppUpdateManager.UPDATE_BASE_URL
                            }
                            webViewClient.openCustomTab(Uri.parse(fallbackUrl))
                        }
                        .setNegativeButton("Đóng", null)
                }
                errBuilder.show()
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
            refreshActiveSheets()
            val label = String.format(Locale.US, "%02d:%02d", picker.hour, picker.minute)
            Toast.makeText(this, "Đã đặt lịch nhắc Niệm Kinh lúc $label", Toast.LENGTH_SHORT).show()
        }
        picker.show(supportFragmentManager, "vouy_chant_time")
    }

    private fun setupMiniPlayer() {
        val prefs = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        isMiniPlayerCollapsed = prefs.getBoolean(PREF_MINI_PLAYER_COLLAPSED, false)

        binding.miniPlayerLotusOrb.setShowStateBadge(false)
        binding.miniPlayerCollapsedOrb.setShowStateBadge(true)

        binding.btnMiniPlayPause.setOnClickListener { audioController.togglePlayPause() }
        binding.btnMiniNext.setOnClickListener { audioController.seekNext() }
        binding.btnMiniClose.setOnClickListener { audioController.stopPlayback() }
        binding.btnMiniSpeed.setOnClickListener { showSpeedDialog() }
        binding.btnMiniTimer.setOnClickListener { showSleepTimerDialog() }
        binding.miniPlayerLotusOrb.setOnClickListener { view ->
            view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            setMiniPlayerCollapsed(collapsed = true, animate = true)
        }
        binding.btnMiniCollapse.setOnClickListener { view ->
            view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            setMiniPlayerCollapsed(collapsed = true, animate = true)
        }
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

        binding.miniPlayerCollapsedCard.setOnClickListener { view ->
            view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            setMiniPlayerCollapsed(collapsed = false, animate = true)
        }
        binding.miniPlayerCollapsedCard.setOnLongClickListener { view ->
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            audioController.togglePlayPause()
            true
        }

        // Cho phép vuốt xuống trên trình phát mini để thu gọn về bông hoa sen, và vuốt lên trên bông hoa sen để mở rộng
        val swipeThresholdPx = 28f * resources.displayMetrics.density
        var miniStartY = 0f
        var miniDragged = false
        binding.miniPlayerCard.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    miniStartY = event.rawY
                    miniDragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.rawY - miniStartY > swipeThresholdPx) {
                        miniDragged = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (miniDragged && event.rawY - miniStartY > swipeThresholdPx) {
                        v.isPressed = false
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        setMiniPlayerCollapsed(collapsed = true, animate = true)
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }

        var orbStartY = 0f
        var orbDragged = false
        binding.miniPlayerCollapsedCard.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    orbStartY = event.rawY
                    orbDragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (orbStartY - event.rawY > swipeThresholdPx) {
                        orbDragged = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (orbDragged && orbStartY - event.rawY > swipeThresholdPx) {
                        v.isPressed = false
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        setMiniPlayerCollapsed(collapsed = false, animate = true)
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
    }

    private fun resetMiniPlayerViewTransforms() {
        binding.miniPlayerCard.animate().cancel()
        binding.miniPlayerCollapsedCard.animate().cancel()
        binding.miniPlayerCard.alpha = 1f
        binding.miniPlayerCard.translationY = 0f
        binding.miniPlayerCard.scaleX = 1f
        binding.miniPlayerCard.scaleY = 1f
        binding.miniPlayerCollapsedCard.alpha = 1f
        binding.miniPlayerCollapsedCard.translationY = 0f
        binding.miniPlayerCollapsedCard.scaleX = 1f
        binding.miniPlayerCollapsedCard.scaleY = 1f
        isMiniPlayerAnimating = false
    }

    private fun updateLotusPulseAnimation(shouldPulse: Boolean) {
        val pulseView = binding.miniPlayerLotusPulse
        if (!shouldPulse) {
            lotusPulseAnimator?.cancel()
            lotusPulseAnimator = null
            pulseView.visibility = View.GONE
            pulseView.alpha = 0f
            pulseView.scaleX = 0.8f
            pulseView.scaleY = 0.8f
            return
        }
        pulseView.visibility = View.VISIBLE
        if (lotusPulseAnimator?.isRunning == true) return

        val scaleX = android.animation.ObjectAnimator.ofFloat(pulseView, View.SCALE_X, 0.78f, 1.08f).apply {
            duration = 2800L
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.RESTART
        }
        val scaleY = android.animation.ObjectAnimator.ofFloat(pulseView, View.SCALE_Y, 0.78f, 1.08f).apply {
            duration = 2800L
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.RESTART
        }
        val alpha = android.animation.ObjectAnimator.ofFloat(pulseView, View.ALPHA, 0.45f, 0.0f).apply {
            duration = 2800L
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.RESTART
        }
        lotusPulseAnimator = android.animation.AnimatorSet().apply {
            interpolator = android.view.animation.DecelerateInterpolator()
            playTogether(scaleX, scaleY, alpha)
            start()
        }
    }

    private fun setMiniPlayerCollapsed(collapsed: Boolean, animate: Boolean) {
        isMiniPlayerCollapsed = collapsed
        getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .edit()
            .putBoolean(PREF_MINI_PLAYER_COLLAPSED, collapsed)
            .apply()

        val state = audioController.state.value
        val hasTrack = state.hasTrack
        resetMiniPlayerViewTransforms()

        if (!hasTrack) {
            binding.miniPlayerCard.visibility = View.GONE
            binding.miniPlayerCollapsedCard.visibility = View.GONE
            updateLotusPulseAnimation(shouldPulse = false)
            updateMiniPlayerFloatingInsets(isMiniVisible = false)
            return
        }

        if (collapsed) {
            binding.miniPlayerCollapsedOrb.syncRotationFrom(binding.miniPlayerLotusOrb)
        } else {
            binding.miniPlayerLotusOrb.syncRotationFrom(binding.miniPlayerCollapsedOrb)
        }

        updateMiniPlayerFloatingInsets(isMiniVisible = true)

        if (!animate) {
            binding.miniPlayerCard.visibility = if (collapsed) View.GONE else View.VISIBLE
            binding.miniPlayerCollapsedCard.visibility = if (collapsed) View.VISIBLE else View.GONE
            updateLotusPulseAnimation(shouldPulse = collapsed && state.isPlaying)
            return
        }

        isMiniPlayerAnimating = true
        if (collapsed) {
            if (binding.miniPlayerCard.width > 0) {
                binding.miniPlayerCard.pivotX = binding.miniPlayerCard.width.toFloat()
                binding.miniPlayerCard.pivotY = binding.miniPlayerCard.height * 0.5f
            }
            binding.miniPlayerCard.animate()
                .alpha(0f)
                .scaleX(0.82f)
                .scaleY(0.88f)
                .setDuration(150L)
                .withEndAction {
                    binding.miniPlayerCard.visibility = View.GONE
                    binding.miniPlayerCard.alpha = 1f
                    binding.miniPlayerCard.scaleX = 1f
                    binding.miniPlayerCard.scaleY = 1f
                }
                .start()

            binding.miniPlayerCollapsedCard.apply {
                alpha = 0f
                scaleX = 0.72f
                scaleY = 0.72f
                visibility = View.VISIBLE
                animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(190L)
                    .withEndAction {
                        isMiniPlayerAnimating = false
                        updateLotusPulseAnimation(shouldPulse = audioController.state.value.let { it.hasTrack && it.isPlaying && isMiniPlayerCollapsed })
                    }
                    .start()
            }
        } else {
            updateLotusPulseAnimation(shouldPulse = false)
            binding.miniPlayerCollapsedCard.animate()
                .alpha(0f)
                .scaleX(0.76f)
                .scaleY(0.76f)
                .setDuration(130L)
                .withEndAction {
                    binding.miniPlayerCollapsedCard.visibility = View.GONE
                    binding.miniPlayerCollapsedCard.alpha = 1f
                    binding.miniPlayerCollapsedCard.scaleX = 1f
                    binding.miniPlayerCollapsedCard.scaleY = 1f
                }
                .start()

            binding.miniPlayerCard.apply {
                alpha = 0f
                if (width > 0) {
                    pivotX = width.toFloat()
                    pivotY = height * 0.5f
                }
                scaleX = 0.86f
                scaleY = 0.90f
                visibility = View.VISIBLE
                animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(190L)
                    .withEndAction {
                        isMiniPlayerAnimating = false
                    }
                    .start()
            }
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
        if (fullPlayerSheet?.isShowing == true || isFullPlayerShowing) return
        val initialState = audioController.state.value
        if (!initialState.hasTrack) return

        val themeRes = if (isCurrentThemeDark) R.style.Theme_Vouy_BottomSheet_Dark else R.style.Theme_Vouy_BottomSheet_Light
        val sheet = BottomSheetDialog(this, themeRes)
        val fb = DialogFullPlayerBinding.inflate(LayoutInflater.from(this))

        val isDark = isCurrentThemeDark
        val density = resources.displayMetrics.density
        val paperColor = Color.parseColor(if (isDark) "#D91E1919" else "#E6F9F7F2")
        val inkColor = Color.parseColor(if (isDark) "#E8DCC4" else "#5D2E2E")
        val mutedColor = Color.parseColor(if (isDark) "#B8A995" else "#8A6C64")
        val clayColor = Color.parseColor(if (isDark) "#D49090" else "#8C4A4A")
        val dividerColor = Color.parseColor(if (isDark) "#3AE8DCC4" else "#308C4A4A")
        val pillBgColor = Color.parseColor(if (isDark) "#33D49090" else "#1E8C4A4A")

        // Nền trình phát chính dạng kính mờ (frosted translucent) bo tròn đỉnh mềm mại
        val sheetCorner = 28f * density
        val sheetBg = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            if (isDark) {
                intArrayOf(Color.parseColor("#E02A2222"), Color.parseColor("#D41B1616"))
            } else {
                intArrayOf(Color.parseColor("#E8FAF7F2"), Color.parseColor("#DCFFFDF9"))
            }
        ).apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(
                sheetCorner, sheetCorner,
                sheetCorner, sheetCorner,
                0f, 0f,
                0f, 0f
            )
            setStroke(
                (1f * density).toInt().coerceAtLeast(1),
                Color.parseColor(if (isDark) "#3DE8DCC4" else "#408C4A4A")
            )
        }
        fb.fullPlayerRoot.background = sheetBg
        fb.fullPlayerRoot.backgroundTintList = null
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

        // Nút Play/Pause nổi bật trung tâm với vòng hào quang nhẹ & nền chuyển sắc đậm rõ nét
        val playHaloBg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(Color.parseColor(if (isDark) "#2ED49090" else "#228C4A4A"))
            setStroke(
                (1f * density).toInt().coerceAtLeast(1),
                Color.parseColor(if (isDark) "#4DF4D794" else "#388C4A4A")
            )
        }
        fb.fullPlayPauseHalo.background = playHaloBg

        val playBtnBg = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            if (isDark) {
                intArrayOf(Color.parseColor("#DC8282"), Color.parseColor("#A54848"))
            } else {
                intArrayOf(Color.parseColor("#AC5353"), Color.parseColor("#7A3535"))
            }
        ).apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setStroke(
                (1.5f * density).toInt().coerceAtLeast(1),
                Color.parseColor(if (isDark) "#73F4D794" else "#66FFF5E6")
            )
        }
        fb.btnFullPlayPause.background = playBtnBg
        fb.btnFullPlayPause.backgroundTintList = null
        fb.btnFullPlayPause.imageTintList = ColorStateList.valueOf(Color.parseColor("#FFFDF9"))
        fb.btnFullPlayPause.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        fb.btnFullPlayPause.elevation = 8f * density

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
        fb.btnFullRepeat.setOnClickListener {
            val nextMode = audioController.toggleRepeatMode()
            val msg = if (nextMode == androidx.media3.common.Player.REPEAT_MODE_ONE) {
                "Đang lặp lại 1 bài hiện tại"
            } else {
                "Đang lặp lại toàn danh sách phát"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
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
            fb.fullPlayerVisualizer.updateState(
                enabled = ZenVisualizerConfig.isEnabled(this),
                isPlaying = st.isPlaying,
                isDark = isCurrentThemeDark
            )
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

            val isRepeatOne = st.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE
            fb.ivFullRepeatIcon.setImageResource(if (isRepeatOne) R.drawable.ic_repeat_one else R.drawable.ic_repeat_all)
            fb.tvFullRepeatLabel.text = if (isRepeatOne) "Lặp lại: Chính bài này" else "Lặp lại: Danh sách phát"
            val density = resources.displayMetrics.density
            val repeatBg = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 999f * density
                if (isRepeatOne) {
                    setColor(Color.parseColor(if (isCurrentThemeDark) "#A84D4D" else "#8C4A4A"))
                    setStroke(
                        (1.5f * density).toInt().coerceAtLeast(1),
                        Color.parseColor(if (isCurrentThemeDark) "#F4D794" else "#6E3535")
                    )
                } else {
                    setColor(pillBgColor)
                }
            }
            fb.btnFullRepeat.background = repeatBg
            fb.btnFullRepeat.backgroundTintList = null
            val repeatFg = ColorStateList.valueOf(if (isRepeatOne) Color.WHITE else clayColor)
            fb.ivFullRepeatIcon.imageTintList = repeatFg
            fb.tvFullRepeatLabel.setTextColor(repeatFg)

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

        fullPlayerSheet = sheet
        isFullPlayerShowing = true
        syncZenVisualizerState()
        updateFullUi(initialState)
        sheet.setContentView(fb.root)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
            sheet.window?.let { win ->
                win.setDimAmount(if (isDark) 0.42f else 0.26f)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching {
                        win.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                        win.attributes = win.attributes.apply {
                            blurBehindRadius = 32
                        }
                    }
                }
            }
        }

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
        sheet.setOnDismissListener {
            sheetJob.cancel()
            if (fullPlayerSheet === sheet) {
                fullPlayerSheet = null
            }
            isFullPlayerShowing = false
            syncZenVisualizerState()
        }
        runCatching { sheet.show() }.onFailure {
            if (fullPlayerSheet === sheet) {
                fullPlayerSheet = null
            }
            isFullPlayerShowing = false
            syncZenVisualizerState()
        }
    }

    private fun showVisualizerStylePickerDialog(onUpdated: () -> Unit = {}) {
        if (isFinishing || isDestroyed) return
        val styles = ZenVisualizerStyle.entries
        val currentStyle = ZenVisualizerConfig.getStyle(this)
        val currentIdx = styles.indexOf(currentStyle).coerceAtLeast(0)
        val labels = styles.map { it.pickerLabel() }.toTypedArray()

        MaterialAlertDialogBuilder(themedDialogContext())
            .setTitle("Chọn Mẫu Sóng Âm Phật Giáo (10 Mẫu)")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val chosen = styles.getOrNull(which) ?: ZenVisualizerStyle.DEFAULT
                ZenVisualizerConfig.setStyle(this, chosen)
                if (!ZenVisualizerConfig.isEnabled(this)) {
                    ZenVisualizerConfig.setEnabled(this, true)
                }
                syncZenVisualizerState()
                onUpdated()
                dialog.dismiss()
                Toast.makeText(this, "Đã chọn mẫu: ${chosen.numberedLabel()}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun syncZenVisualizerState() {
        val vizEnabled = ZenVisualizerConfig.isEnabled(this)
        val isPlaying = audioController.state.value.isPlaying
        val style = ZenVisualizerConfig.getStyle(this)
        val autoDimEnabled = ZenVisualizerConfig.isAutoDimEnabled(this)

        ZenAudioSpectrum.isAnalysisActive = isActivityResumed && vizEnabled && isPlaying

        val shouldDim = ZenVisualizerConfig.shouldAutoDim(
            autoDimEnabled = autoDimEnabled,
            routeMode = currentWebRouteMode,
            routeHost = currentWebRouteHost,
            selectedNavId = binding.bottomNav.selectedItemId,
            navBlogId = R.id.nav_blog,
            isLibraryVisible = isLibraryVisible
        )

        binding.zenTopVisualizer.updateState(
            enabled = isActivityResumed && vizEnabled && !isFullPlayerShowing,
            isPlaying = isPlaying,
            style = style,
            isDark = isCurrentThemeDark,
            isDimmed = shouldDim
        )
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
                        updateLibrarySelectorUi()
                        renderFilteredDownloads()
                        pushDownloadStatesToWeb()
                    }
                }
                launch {
                    VouyApplication.instance.downloadRepository.playlists.collect { playlists ->
                        allPlaylistsCache = playlists
                        if (selectedCustomPlaylistId != null && playlists.none { it.id == selectedCustomPlaylistId }) {
                            selectedCustomPlaylistId = null
                        }
                        updateLibrarySelectorUi()
                        renderFilteredDownloads()
                    }
                }
                launch {
                    audioController.state.collect { state ->
                        renderMiniPlayer(state)
                        downloadedAdapter.updatePlaybackHighlight(state.trackId, state.isPlaying)
                        pushAudioStateToWeb(state)
                        syncZenVisualizerState()
                    }
                }
            }
        }
    }

    private fun getFilteredTracks(): List<AudioTrack> {
        val q = currentSearchQuery.lowercase(Locale.ROOT)
        val activePlaylist = selectedCustomPlaylistId?.let { pid -> allPlaylistsCache.find { it.id == pid } }
        val filtered = if (activePlaylist != null) {
            val byId = allTracksCache.associateBy { it.id }
            activePlaylist.trackIds.mapNotNull { byId[it] }.filter { t ->
                val queryOk = q.isEmpty() ||
                    t.title.lowercase(Locale.ROOT).contains(q) ||
                    t.categoryName.lowercase(Locale.ROOT).contains(q)
                queryOk
            }
        } else {
            allTracksCache.filter { t ->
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
        return LibraryTrackSorter.sort(filtered, currentSortMode)
    }

    private fun renderFilteredDownloads() {
        val lib = binding.libraryPanel
        val repo = VouyApplication.instance.downloadRepository
        val completedCount = allTracksCache.count { it.status == DownloadStatus.COMPLETED }
        val totalBytes = repo.getTotalStorageBytes()
        lib.tvLibraryStats.text = "$completedCount bài • ${DownloadedTrackAdapter.formatBytes(totalBytes)} • Sắp xếp: ${currentSortMode.shortLabel}"
        lib.tvStorageLocationLabel.text = "Lưu tại: ${repo.getStorageDisplayLabel()}"

        val activePlaylist = selectedCustomPlaylistId?.let { pid -> allPlaylistsCache.find { it.id == pid } }
        val filtered = getFilteredTracks()
        downloadedAdapter.submitList(filtered)
        lib.emptyDownloadsView.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        lib.rvDownloadedTracks.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE

        if (filtered.isEmpty()) {
            lib.btnRestoreDownloads.visibility = View.GONE
            when {
                currentSearchQuery.isNotBlank() -> {
                    lib.tvEmptyTitle.text = "Không tìm thấy bài phù hợp"
                    lib.tvEmptySub.text = "Không có bài nào khớp với từ khóa \"$currentSearchQuery\" trong danh sách đang chọn."
                    lib.btnGoToRadio.text = "Xóa tìm kiếm"
                    lib.btnGoToRadio.setOnClickListener { setLibrarySearchVisible(false) }
                }
                activePlaylist != null -> {
                    lib.tvEmptyTitle.text = "Playlist \"${activePlaylist.name}\" chưa có bài nào"
                    lib.tvEmptySub.text = "Chạm nút 'Chọn bài' ở phía trên để thêm các bài Pháp Thoại đã tải vào danh sách phát này."
                    lib.btnGoToRadio.text = "Chọn bài vào Playlist"
                    lib.btnGoToRadio.setOnClickListener { showEditPlaylistTracksDialog(activePlaylist) }
                }
                currentFilterCategory != FILTER_ALL -> {
                    val hasUncategorized = currentFilterCategory != FILTER_DOWNLOADING && allTracksCache.any {
                        it.status == DownloadStatus.COMPLETED &&
                            (it.category.isBlank() || it.category == DownloadRepository.CATEGORY_RESTORED_LOCAL)
                    }
                    lib.tvEmptyTitle.text = "Chưa có bài trong danh mục này"
                    lib.tvEmptySub.text = if (hasUncategorized) {
                        "Có bài đã tải chưa được phân loại danh mục. Hãy bật mạng và bấm nút bên dưới để tự gom về đúng danh sách."
                    } else {
                        "Bạn có thể quay về danh sách Tất cả để xem toàn bộ Pháp Thoại đã tải trong máy."
                    }
                    lib.btnGoToRadio.text = "Xem tất cả bài đã tải"
                    lib.btnGoToRadio.setOnClickListener {
                        selectedCustomPlaylistId = null
                        currentFilterCategory = FILTER_ALL
                        updateLibrarySelectorUi()
                        renderFilteredDownloads()
                    }
                    if (hasUncategorized) {
                        lib.btnRestoreDownloads.text = "Đồng bộ & phân loại lại"
                        lib.btnRestoreDownloads.visibility = View.VISIBLE
                    }
                }
                else -> {
                    lib.tvEmptyTitle.text = "Chưa có Pháp Thoại nào trong máy"
                    lib.tvEmptySub.text = "Chạm biểu tượng Tải xuống bên cạnh mỗi bài Pháp Thoại ở Trang Chủ hoặc Radio, hoặc quét lại thư mục đã tải cũ nếu bạn vừa cài lại ứng dụng."
                    lib.btnGoToRadio.text = "Mở Radio Pháp Thoại"
                    lib.btnGoToRadio.setOnClickListener { binding.bottomNav.selectedItemId = R.id.nav_radio }
                    lib.btnRestoreDownloads.text = "Quét tệp đã tải trong máy"
                    lib.btnRestoreDownloads.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun renderMiniPlayer(state: PlaybackUiState) {
        if (!state.hasTrack) {
            resetMiniPlayerViewTransforms()
            binding.miniPlayerCard.visibility = View.GONE
            binding.miniPlayerCollapsedCard.visibility = View.GONE
            binding.miniPlayerLotusOrb.updatePlayback(isPlaying = false, progress = 0f)
            binding.miniPlayerCollapsedOrb.updatePlayback(isPlaying = false, progress = 0f)
            updateLotusPulseAnimation(shouldPulse = false)
            updateMiniPlayerFloatingInsets(isMiniVisible = false)
            return
        }
        if (!isMiniPlayerAnimating) {
            binding.miniPlayerCard.visibility = if (isMiniPlayerCollapsed) View.GONE else View.VISIBLE
            binding.miniPlayerCollapsedCard.visibility = if (isMiniPlayerCollapsed) View.VISIBLE else View.GONE
            updateLotusPulseAnimation(shouldPulse = isMiniPlayerCollapsed && state.isPlaying)
        }
        updateMiniPlayerFloatingInsets(isMiniVisible = true)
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

        val playPauseIcon = if (state.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val progressFraction = if (state.durationMs > 0L) {
            (state.currentPositionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
        } else 0f

        binding.btnMiniDownload.visibility = if (state.isOfflineSource) View.GONE else View.VISIBLE
        binding.btnMiniPlayPause.setImageResource(playPauseIcon)
        // B22: Hiển thị chính xác 1.25x, 1.75x, 1x
        binding.btnMiniSpeed.text = "${speedFormatter.format(state.playbackSpeed)}x"
        binding.miniPlayerLotusOrb.updatePlayback(state.isPlaying, progressFraction)
        binding.miniPlayerCollapsedOrb.updatePlayback(state.isPlaying, progressFraction)
    }

    private fun updateMiniPlayerFloatingInsets(isMiniVisible: Boolean) {
        val density = resources.displayMetrics.density
        val desiredBottomMargin = ((if (isBottomMenuHidden) 28f else 6f) * density).toInt()
        val pulseBottomMargin = (desiredBottomMargin - (6f * density).toInt()).coerceAtLeast(0)
        (binding.miniPlayerCard.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
            if (lp.bottomMargin != desiredBottomMargin) {
                lp.bottomMargin = desiredBottomMargin
                binding.miniPlayerCard.layoutParams = lp
            }
        }
        (binding.miniPlayerCollapsedCard.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
            if (lp.bottomMargin != desiredBottomMargin) {
                lp.bottomMargin = desiredBottomMargin
                binding.miniPlayerCollapsedCard.layoutParams = lp
            }
        }
        (binding.miniPlayerLotusPulse.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
            if (lp.bottomMargin != pulseBottomMargin) {
                lp.bottomMargin = pulseBottomMargin
                binding.miniPlayerLotusPulse.layoutParams = lp
            }
        }
        val rv = binding.libraryPanel.rvDownloadedTracks
        val desiredPadDp = when {
            !isMiniVisible -> 18f
            isMiniPlayerCollapsed -> 64f
            else -> 76f
        }
        val desiredBottomPad = (desiredPadDp * density).toInt()
        if (rv.paddingBottom != desiredBottomPad) {
            rv.setPadding(rv.paddingLeft, rv.paddingTop, rv.paddingRight, desiredBottomPad)
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isLibraryVisible) {
                    if (binding.libraryPanel.searchBarContainer.visibility == View.VISIBLE) {
                        setLibrarySearchVisible(false)
                        return
                    }
                    setLibraryVisible(false)
                    binding.bottomNav.selectedItemId = R.id.nav_home
                    return
                }
                if (isBottomMenuHidden && !isSidebarOpenWeb && currentWebRouteMode != "tool") {
                    setBottomMenuHidden(hidden = false, showHud = true)
                    return
                }

                binding.mainWebView.evaluateJavascript(
                    "(function(){ return window.__VOUY_HANDLE_ANDROID_BACK__ ? window.__VOUY_HANDLE_ANDROID_BACK__() : false; })()"
                ) { result ->
                    if (result == "true") {
                        if (!isSidebarOpenWeb && currentWebRouteMode == "home") {
                            binding.bottomNav.menu.findItem(R.id.nav_home)?.isChecked = true
                        }
                    } else {
                        val currentMainUrl = binding.mainWebView.url.orEmpty()
                        val isOnVouyHomeShell = currentMainUrl.startsWith("https://vouy.io.vn/") &&
                            (currentMainUrl == "https://vouy.io.vn/" ||
                                currentMainUrl.startsWith("https://vouy.io.vn/?") ||
                                currentMainUrl.startsWith("https://vouy.io.vn/#"))
                        if (!isOnVouyHomeShell && binding.mainWebView.canGoBack()) {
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
            }
        })
    }

    private fun setLibraryVisible(visible: Boolean) {
        isLibraryVisible = visible
        binding.libraryPanel.root.visibility = if (visible) View.VISIBLE else View.GONE
        binding.mainWebView.visibility = if (visible) View.INVISIBLE else View.VISIBLE
        if (visible) {
            setBottomMenuHidden(hidden = false, showHud = false)
            val repo = VouyApplication.instance.downloadRepository
            repo.scanAndRestoreDownloadedTracks()
            repo.reconcileRestoredTracksWithCmsAsync(force = false)
            renderFilteredDownloads()
        } else if (binding.libraryPanel.searchBarContainer.visibility == View.VISIBLE) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(binding.libraryPanel.etSearchDownloads.windowToken, 0)
            binding.libraryPanel.etSearchDownloads.clearFocus()
        }
        syncZenVisualizerState()
    }

    private fun setBottomMenuHidden(hidden: Boolean, showHud: Boolean, isToolAutoHide: Boolean = false) {
        val changed = isBottomMenuHidden != hidden
        isBottomMenuHidden = hidden
        binding.bottomNav.visibility = if (hidden) View.GONE else View.VISIBLE
        binding.bottomNavDivider.visibility = if (hidden) View.GONE else View.VISIBLE
        binding.btnExitStudioBar.visibility = if (hidden) View.VISIBLE else View.GONE
        updateMiniPlayerFloatingInsets(isMiniVisible = audioController.state.value.hasTrack)

        if (hidden && currentWebRouteMode == "tool") {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        if (isToolAutoHide && hidden) {
            lastToolAutoHideMs = System.currentTimeMillis()
        }

        if (showHud && changed) {
            if (hidden) {
                showCenterGestureHud(
                    iconRes = R.drawable.ic_chevron_down,
                    title = "Đã ẩn thanh menu ứng dụng",
                    subtitle = "Vuốt lên từ đáy hoặc chạm nút đáy để hiện"
                )
            } else {
                showCenterGestureHud(
                    iconRes = R.drawable.ic_chevron_up,
                    title = "Đã hiện thanh menu ứng dụng",
                    subtitle = "Vuốt xuống ở đỉnh màn hình để ẩn"
                )
            }
        }
    }

    private fun handleSidebarStateChanged(isOpen: Boolean, showHud: Boolean) {
        val prevOpen = isSidebarOpenWeb
        isSidebarOpenWeb = isOpen
        if (!showHud) return

        val now = System.currentTimeMillis()
        // Nếu sidebar vừa tự đóng ngay khi chọn 1 ứng dụng con (đã hiển thị HUD ẩn thanh menu), không ghi đè HUD
        if (!isOpen && (now - lastToolAutoHideMs) < 550L) {
            lastSidebarHudState = false
            lastSidebarHudMs = now
            return
        }
        // Chống hiện lặp 2 lần liên tiếp nếu cả JS callback & MutationObserver cùng báo trong 600ms
        if (lastSidebarHudState == isOpen && (now - lastSidebarHudMs) < 600L) return
        if (!isOpen && !prevOpen && lastSidebarHudState == null) return

        lastSidebarHudState = isOpen
        lastSidebarHudMs = now
        if (isOpen) {
            showCenterGestureHud(
                iconRes = R.drawable.ic_menu_sidebar,
                title = "Đã hiện bảng menu Vô Úy",
                subtitle = "Vuốt sang trái hoặc chạm ra ngoài để ẩn"
            )
        } else {
            showCenterGestureHud(
                iconRes = R.drawable.ic_menu_sidebar,
                title = "Đã ẩn bảng menu Vô Úy",
                subtitle = "Vuốt từ mép trái màn hình để mở lại"
            )
        }
    }

    private fun showCenterGestureHud(@DrawableRes iconRes: Int, title: String, subtitle: String) {
        if (isFinishing || isDestroyed) return
        val hud = binding.gestureHudCard
        gestureHudHideRunnable?.let { mainHandler.removeCallbacks(it) }
        hud.animate().cancel()

        binding.ivGestureHudIcon.setImageResource(iconRes)
        binding.tvGestureHudTitle.text = title
        binding.tvGestureHudSub.text = subtitle
        binding.tvGestureHudSub.visibility = if (subtitle.isNotBlank()) View.VISIBLE else View.GONE

        runCatching {
            binding.rootContainer.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }

        hud.visibility = View.VISIBLE
        hud.alpha = 0f
        hud.scaleX = 0.90f
        hud.scaleY = 0.90f
        hud.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(160L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        val hideTask = Runnable {
            if (isFinishing || isDestroyed) return@Runnable
            hud.animate()
                .alpha(0f)
                .scaleX(0.94f)
                .scaleY(0.94f)
                .setDuration(240L)
                .withEndAction {
                    hud.visibility = View.GONE
                }
                .start()
        }
        gestureHudHideRunnable = hideTask
        mainHandler.postDelayed(hideTask, 1300L)
    }

    private fun ensureWebSidebarObserver() {
        val js = """
            (function(){
                if (window.__VOUY_SIDEBAR_OBS_BOUND__) return;
                var s = document.getElementById('sidebar');
                if (!s || typeof MutationObserver === 'undefined') return;
                window.__VOUY_SIDEBAR_OBS_BOUND__ = true;
                var lastOpen = !s.classList.contains('-translate-x-full');
                new MutationObserver(function(){
                    var open = !s.classList.contains('-translate-x-full');
                    if (open !== lastOpen) {
                        lastOpen = open;
                        try { window.VouyNative && window.VouyNative.onSidebarStateChanged && window.VouyNative.onSidebarStateChanged(open); } catch(e){}
                    }
                }).observe(s, { attributes: true, attributeFilter: ['class'] });
            })();
        """.trimIndent()
        binding.mainWebView.evaluateJavascript(js, null)
    }

    private fun updateOfflineBanner(isOffline: Boolean) {
        binding.offlineBanner.visibility = if (isOffline) View.VISIBLE else View.GONE
    }

    // Chuyển từ màn hình Thư Viện Native sang Tab Web mượt mà: đợi WebView lật đúng khung DOM xong mới ẩn Thư Viện để không bao giờ chớp khung cũ
    private fun switchToWebTab(action: String, url: String, title: String) {
        if (!isLibraryVisible) {
            callWebNavigation(action, url, title)
            return
        }
        var revealed = false
        val revealTask = Runnable {
            if (!revealed && !isFinishing && !isDestroyed) {
                revealed = true
                setLibraryVisible(false)
            }
        }
        mainHandler.postDelayed(revealTask, 90L)
        callWebNavigation(action, url, title) {
            mainHandler.removeCallbacks(revealTask)
            revealTask.run()
        }
    }

    // A6: Hàng đợi điều hướng đảm bảo bấm bất kỳ tab nào (kể cả Kinh Văn k.vouy.io.vn) không bao giờ bị nuốt
    private fun callWebNavigation(action: String, url: String, title: String, onDispatched: (() -> Unit)? = null) {
        if (action == "home" || action == "home_top") {
            currentWebRouteMode = "home"
            currentWebRouteHost = "vouy.io.vn"
            syncZenVisualizerState()
        } else if (url.isNotBlank()) {
            val parsedHost = runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
            if (parsedHost.isNotBlank()) {
                currentWebRouteMode = "eco"
                currentWebRouteHost = parsedHost
                syncZenVisualizerState()
            }
        }
        if (!isBridgeReady) {
            pendingNavCommand = Triple(action, url, title)
            onDispatched?.invoke()
            mainHandler.postDelayed({
                val queued = pendingNavCommand ?: return@postDelayed
                if (queued.first == action && queued.second == url) {
                    pendingNavCommand = null
                    executeWebNavigationJs(queued.first, queued.second, queued.third)
                }
            }, 1500L)
            return
        }
        executeWebNavigationJs(action, url, title, onDispatched)
    }

    private fun executeWebNavigationJs(action: String, url: String, title: String, onDispatched: (() -> Unit)? = null) {
        val qAction = JSONObject.quote(action)
        val qUrl = JSONObject.quote(url)
        val qTitle = JSONObject.quote(title)
        binding.mainWebView.evaluateJavascript(
            "(function(){ return window.__VOUY_NAVIGATE_FROM_NATIVE__ ? window.__VOUY_NAVIGATE_FROM_NATIVE__($qAction, $qUrl, $qTitle) : false; })()"
        ) { result ->
            // Dự phòng tối thượng nếu trang chủ chưa khởi tạo xong hàm openEcosystemApp
            if (result != "true" && (action == "eco" || action == "eco_reload") && VouySecurityPolicy.isTrustedVouyHttpsUrl(url)) {
                val forceFlag = if (action == "eco_reload") "true" else "false"
                binding.mainWebView.evaluateJavascript(
                    "typeof openEcosystemApp === 'function' && openEcosystemApp(null, $qUrl, $qTitle, 'fa-spa', '', $forceFlag);",
                    null
                )
            }
            onDispatched?.invoke()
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
        if (intent.action == ACTION_OPEN_FULL_PLAYER) {
            mainHandler.post {
                if (audioController.state.value.hasTrack) {
                    showFullPlayerSheet()
                }
            }
            return
        }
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

        val safeTarget = VouySecurityPolicy.sanitizeAuthTarget(target)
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
        val expectedTarget = pendingAuthTarget
        pendingAuthNonce = null
        pendingAuthTarget = null
        isGoogleAuthInFlight = false

        // Xác thực nonce chống giả mạo Intent từ ứng dụng ngoài
        if (expectedNonce.isNullOrBlank() || nonce != expectedNonce) {
            return
        }

        // Ưu tiên target nội bộ đã lưu trước khi mở Custom Tab (không tin tham số từ URI ngoài)
        val target = VouySecurityPolicy.sanitizeAuthTarget(expectedTarget ?: map["target"])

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
        if (!VouySecurityPolicy.isTrustedVouyHttpsUrl(url)) return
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

        // 1. Khung chính, WebView, BottomNav, Nút đáy & HUD mờ giữa màn hình
        binding.rootContainer.setBackgroundColor(paperColor)
        binding.mainWebView.setBackgroundColor(paperColor)
        syncZenVisualizerState()
        binding.bottomNavDivider.setBackgroundColor(dividerColor)
        binding.bottomNav.setBackgroundColor(surfaceColor)
        binding.btnExitStudioBar.backgroundTintList = ColorStateList.valueOf(clayColor)
        binding.ivExitStudioIcon.imageTintList = ColorStateList.valueOf(onClayColor)
        binding.tvExitStudioLabel.setTextColor(onClayColor)

        val hudBgColor = Color.parseColor(if (isDark) "#E62A2222" else "#DE3B2323")
        val hudStrokeColor = Color.parseColor(if (isDark) "#4CE8DCC4" else "#40E8DCC4")
        val hudIconTint = Color.parseColor(if (isDark) "#D49090" else "#F3C4C4")
        val hudIconBg = Color.parseColor(if (isDark) "#29D49090" else "#29F3C4C4")
        binding.gestureHudCard.setCardBackgroundColor(hudBgColor)
        binding.gestureHudCard.strokeColor = hudStrokeColor
        binding.ivGestureHudIcon.imageTintList = ColorStateList.valueOf(hudIconTint)
        binding.ivGestureHudIcon.backgroundTintList = ColorStateList.valueOf(hudIconBg)
        binding.tvGestureHudTitle.setTextColor(Color.parseColor("#FFFBF7"))
        binding.tvGestureHudSub.setTextColor(Color.parseColor(if (isDark) "#B8A995" else "#D8C7BC"))

        val miniPlayerBgColor = Color.parseColor(if (isDark) "#F02A2424" else "#F7FFFFFF")
        val miniPlayerStrokeColor = Color.parseColor(if (isDark) "#33E8DCC4" else "#388C4A4A")
        val lotusPulseColor = Color.parseColor(if (isDark) "#40D49090" else "#388C4A4A")
        val lotusPrimaryBtnBg = Color.parseColor("#8C4A4A")
        binding.miniPlayerCard.setCardBackgroundColor(miniPlayerBgColor)
        binding.miniPlayerCard.strokeColor = miniPlayerStrokeColor
        binding.miniPlayerCollapsedCard.setCardBackgroundColor(miniPlayerBgColor)
        binding.miniPlayerCollapsedCard.strokeColor = miniPlayerStrokeColor
        binding.miniPlayerLotusOrb.setDarkTheme(isDark)
        binding.miniPlayerCollapsedOrb.setDarkTheme(isDark)
        binding.miniPlayerLotusPulse.backgroundTintList = ColorStateList.valueOf(lotusPulseColor)

        // Thanh thông báo cập nhật gọn phía trên màn hình đồng bộ Sáng / Tối Vô Úy
        binding.updateBannerCard.setCardBackgroundColor(surfaceColor)
        binding.updateBannerCard.strokeColor = dividerColor
        binding.ivUpdateBannerIcon.imageTintList = ColorStateList.valueOf(clayColor)
        binding.ivUpdateBannerIcon.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        binding.tvUpdateBannerTitle.setTextColor(inkColor)
        binding.tvUpdateBannerSub.setTextColor(mutedColor)
        binding.btnUpdateBannerAction.backgroundTintList = ColorStateList.valueOf(clayColor)
        binding.btnUpdateBannerAction.setTextColor(onClayColor)
        binding.btnUpdateBannerDismiss.imageTintList = ColorStateList.valueOf(mutedColor)
        binding.miniPlayerTitle.setTextColor(inkColor)
        binding.miniPlayerSub.setTextColor(mutedColor)
        binding.btnMiniDownload.imageTintList = ColorStateList.valueOf(clayColor)
        binding.btnMiniSpeed.setTextColor(clayColor)
        binding.btnMiniSpeed.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        binding.btnMiniTimer.imageTintList = ColorStateList.valueOf(mutedColor)
        binding.btnMiniPlayPause.imageTintList = ColorStateList.valueOf(Color.WHITE)
        binding.btnMiniPlayPause.backgroundTintList = ColorStateList.valueOf(lotusPrimaryBtnBg)
        binding.btnMiniNext.imageTintList = ColorStateList.valueOf(inkColor)
        binding.btnMiniCollapse.imageTintList = ColorStateList.valueOf(mutedColor)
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
        updateSearchButtonTint()

        lib.searchBarContainer.setCardBackgroundColor(surfaceColor)
        lib.searchBarContainer.strokeColor = dividerColor
        lib.ivSearchInputIcon.imageTintList = ColorStateList.valueOf(mutedColor)
        lib.etSearchDownloads.setTextColor(inkColor)
        lib.etSearchDownloads.setHintTextColor(mutedColor)
        lib.btnCloseSearch.imageTintList = ColorStateList.valueOf(mutedColor)

        lib.cardSelectPlaylist.setCardBackgroundColor(surfaceColor)
        lib.cardSelectPlaylist.strokeColor = dividerColor
        lib.ivSelectPlaylistIcon.imageTintList = ColorStateList.valueOf(clayColor)
        lib.tvSelectedPlaylistLabel.setTextColor(inkColor)
        lib.ivSelectPlaylistArrow.imageTintList = ColorStateList.valueOf(clayColor)
        updateSortButtonUi()

        lib.btnCreatePlaylist.backgroundTintList = ColorStateList.valueOf(surfaceColor)
        lib.btnCreatePlaylist.strokeColor = ColorStateList.valueOf(dividerColor)
        lib.btnCreatePlaylist.setTextColor(clayColor)
        lib.btnCreatePlaylist.iconTint = ColorStateList.valueOf(clayColor)

        lib.activePlaylistBar.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        lib.btnBackToAllTracks.backgroundTintList = ColorStateList.valueOf(clayColor)
        lib.btnBackToAllTracks.setTextColor(onClayColor)
        lib.btnEditPlaylistTracks.setTextColor(clayColor)
        lib.btnRenamePlaylist.setTextColor(mutedColor)
        updateLibrarySelectorUi()

        lib.storageLocationBar.backgroundTintList = ColorStateList.valueOf(pillBgColor)
        lib.tvStorageLocationLabel.setTextColor(inkColor)
        lib.tvStorageChangeBtn.setTextColor(clayColor)

        lib.tvEmptyTitle.setTextColor(inkColor)
        lib.tvEmptySub.setTextColor(mutedColor)
        lib.btnGoToRadio.backgroundTintList = ColorStateList.valueOf(clayColor)
        lib.btnGoToRadio.setTextColor(onClayColor)

        // 3. Cập nhật toàn bộ thẻ bài Pháp Thoại trong RecyclerView
        downloadedAdapter.setDarkTheme(isDark)

        // 5. Thanh trạng thái & thanh điều hướng hệ thống
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = !isDark
        insetsController.isAppearanceLightNavigationBars = !isDark
    }

    // =========================================================================
    // BridgeCallbacks
    // =========================================================================

    private fun getSavedThemePreference(): String {
        val pref = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .getString("theme_mode", THEME_SYSTEM)
            ?.takeIf { it == THEME_SYSTEM || it == THEME_LIGHT || it == THEME_DARK }
            ?: THEME_SYSTEM
        cachedThemePreference = pref
        return pref
    }

    override fun onGetResolvedTheme(): String = if (isCurrentThemeDark) "dark" else "light"

    override fun onGetThemePreference(): String = cachedThemePreference

    private fun isSystemDarkMode(config: Configuration = resources.configuration): Boolean =
        (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun resolveEffectiveDark(prefMode: String, config: Configuration = resources.configuration): Boolean =
        when (prefMode) {
            THEME_DARK -> true
            THEME_LIGHT -> false
            else -> isSystemDarkMode(config)
        }

    private fun syncThemeToWeb(prefMode: String, targetDark: Boolean) {
        val resolved = if (targetDark) "dark" else "light"
        val js = """
            (function(){
                var applied = false;
                window.__VOUY_APPLYING_NATIVE_THEME__ = true;
                try {
                    if (window.__VOUY_APPLY_NATIVE_THEME__) {
                        applied = Boolean(window.__VOUY_APPLY_NATIVE_THEME__('$prefMode', '$resolved'));
                    }
                    if (!applied) {
                        try {
                            try { localStorage.setItem('theme', '$resolved'); } catch(_e){}
                            if (window.VouyTheme && typeof window.VouyTheme.apply === 'function') {
                                window.VouyTheme.apply('$resolved', { propagate: true, userInitiated: false });
                                applied = true;
                            } else if (window.VouyTheme && typeof window.VouyTheme.set === 'function') {
                                window.VouyTheme.set('$resolved');
                                applied = true;
                            }
                        } catch(_e){}
                    }
                    try {
                        if (window.VouyTheme && typeof window.VouyTheme.syncIframes === 'function') {
                            window.VouyTheme.syncIframes('$resolved');
                        } else {
                            document.querySelectorAll('iframe').forEach(function(f){
                                try { f.contentWindow && f.contentWindow.postMessage({ type: 'VOUY_THEME_CHANGE', theme: '$resolved' }, '*'); } catch(_e){}
                            });
                        }
                    } catch(_e){}
                } finally {
                    window.__VOUY_APPLYING_NATIVE_THEME__ = false;
                }
            })();
        """.trimIndent()
        binding.mainWebView.evaluateJavascript(js, null)
    }

    private fun applyUserThemePreference(prefMode: String, syncWeb: Boolean = true) {
        val cleanPref = prefMode.takeIf { it == THEME_SYSTEM || it == THEME_LIGHT || it == THEME_DARK } ?: THEME_SYSTEM
        cachedThemePreference = cleanPref
        getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .edit()
            .putString("theme_mode", cleanPref)
            .apply()
        val targetDark = resolveEffectiveDark(cleanPref)
        applyLiveNativeTheme(targetDark)
        if (syncWeb) {
            syncThemeToWeb(cleanPref, targetDark)
        }
        refreshActiveSheets()
    }

    override fun onBridgeReady() {
        runOnUiThread {
            isBridgeReady = true
            isFirstPaintReady = true
            ensureWebSidebarObserver()
            val pref = getSavedThemePreference()
            val targetDark = resolveEffectiveDark(pref)
            if (isCurrentThemeDark != targetDark) applyLiveNativeTheme(targetDark)
            syncThemeToWeb(pref, targetDark)
            pendingNavCommand?.let { (action, url, title) ->
                pendingNavCommand = null
                executeWebNavigationJs(action, url, title)
            }
        }
    }

    override fun onThemeChanged(mode: String) {
        runOnUiThread {
            if (!isBridgeReady && getSavedThemePreference() == THEME_SYSTEM) {
                val osDark = isSystemDarkMode()
                if (isCurrentThemeDark != osDark) applyLiveNativeTheme(osDark)
                syncThemeToWeb(THEME_SYSTEM, osDark)
                return@runOnUiThread
            }
            val isDark = mode == "dark"
            if (getSavedThemePreference() == THEME_SYSTEM && isDark == isCurrentThemeDark) {
                return@runOnUiThread
            }
            val newPref = if (isDark) THEME_DARK else THEME_LIGHT
            cachedThemePreference = newPref
            getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
                .edit()
                .putString("theme_mode", newPref)
                .apply()
            if (isCurrentThemeDark != isDark) {
                applyLiveNativeTheme(isDark)
            }
            refreshActiveSheets()
            syncThemeToWeb(newPref, isDark)
        }
    }

    override fun onPlayAudioTrack(track: AudioTrack, playlist: List<AudioTrack>, queueMode: String) {
        runOnUiThread {
            val startIdx = playlist.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
            val resolvedMode = if (PlaylistContinuityHelper.inferIsLatestMode(queueMode, playlist)) {
                AudioPlayerController.QueueMode.LATEST_9
            } else {
                AudioPlayerController.QueueMode.CATEGORY
            }
            audioController.playPlaylist(playlist, startIdx, queueMode = resolvedMode)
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
        runOnUiThread {
            val clean = pageUrl.trim().lowercase()
            if (isStudio) {
                currentWebRouteMode = "tool"
                setBottomMenuHidden(hidden = true, showHud = true, isToolAutoHide = true)
            } else if (currentWebRouteMode == "tool") {
                val isHomeOrEco = clean.isBlank() ||
                    clean == "home" ||
                    clean == "https://vouy.io.vn/" ||
                    clean == "https://vouy.io.vn" ||
                    clean.contains("radio.vouy.io.vn") ||
                    clean.contains("blog.vouy.io.vn") ||
                    clean.contains("niemkinh.vouy.io.vn") ||
                    clean.contains("lich.vouy.io.vn") ||
                    clean.contains("k.vouy.io.vn")
                if (isHomeOrEco) {
                    currentWebRouteMode = if (clean == "home" || clean.startsWith("https://vouy.io.vn")) "home" else "eco"
                    currentWebRouteHost = runCatching { Uri.parse(clean).host.orEmpty().lowercase() }.getOrDefault("").ifBlank { "vouy.io.vn" }
                    setBottomMenuHidden(hidden = false, showHud = false)
                }
            }
            syncZenVisualizerState()
        }
    }

    // B16: Đồng bộ tab BottomNav + tự động ẩn thanh menu khi mở bất kỳ ứng dụng con nào trong bảng menu bên Vô Úy
    override fun onRouteChanged(host: String, mode: String) {
        runOnUiThread {
            val prevMode = currentWebRouteMode
            currentWebRouteMode = mode
            if (host.isNotBlank()) {
                currentWebRouteHost = host.trim().lowercase()
            } else if (mode == "home") {
                currentWebRouteHost = "vouy.io.vn"
            }
            if (mode == "tool") {
                setBottomMenuHidden(hidden = true, showHud = true, isToolAutoHide = true)
                syncZenVisualizerState()
                return@runOnUiThread
            }
            if (prevMode == "tool" && (mode == "home" || mode == "eco")) {
                setBottomMenuHidden(hidden = false, showHud = false)
            }
            if (isLibraryVisible) {
                syncZenVisualizerState()
                return@runOnUiThread
            }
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
            syncZenVisualizerState()
        }
    }

    override fun onSidebarStateChanged(isOpen: Boolean) {
        runOnUiThread {
            handleSidebarStateChanged(isOpen = isOpen, showHud = true)
        }
    }

    override fun onAuthStateChanged(loggedIn: Boolean, email: String, role: String) {
        runOnUiThread {
            isLoggedInWeb = loggedIn
            currentWebRole = if (loggedIn) role.trim() else ""
            if (!loggedIn || !currentWebRole.equals("super_admin", ignoreCase = true)) {
                adminReleaseJwt = ""
                latestStagingRelease = null
                refreshTopUpdateBanner()
                refreshActiveSheets()
            } else if (adminReleaseJwt.isNotBlank()) {
                checkAdminStagingChannel(forceManual = false)
            }
        }
    }

    override fun onAdminReleaseTokenSynced(token: String) {
        runOnUiThread {
            val clean = token.trim()
            val changed = clean != adminReleaseJwt
            adminReleaseJwt = if (isLoggedInWeb && currentWebRole.equals("super_admin", ignoreCase = true)) clean else ""
            if (adminReleaseJwt.isNotBlank()) {
                if (changed || latestStagingRelease == null) {
                    checkAdminStagingChannel(forceManual = false)
                }
            } else {
                latestStagingRelease = null
                refreshTopUpdateBanner()
            }
            refreshActiveSheets()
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

    override fun onFileExportStarted(fileName: String) {
        runOnUiThread {
            Toast.makeText(this, "Đang lưu tệp: $fileName...", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onFileSavedToast(fileName: String, locationLabel: String) {
        runOnUiThread {
            showCenterGestureHud(
                iconRes = R.drawable.ic_download,
                title = "Đã lưu vào $locationLabel",
                subtitle = fileName
            )
            Toast.makeText(this, "Đã lưu $fileName vào $locationLabel", Toast.LENGTH_LONG).show()
        }
    }

    override fun onFileExportError(fileName: String) {
        runOnUiThread {
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && !isStoragePermissionGranted()) {
                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                Toast.makeText(this, "Vui lòng cấp quyền bộ nhớ rồi xuất lại tệp $fileName", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(
                    this,
                    "Không thể lưu $fileName — hãy kiểm tra mục Vị trí lưu tệp ứng dụng con trong Cài Đặt",
                    Toast.LENGTH_LONG
                ).show()
            }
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

    private fun getClipboardConsentState(): String {
        val prefs = getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
        return when (prefs.getString(PREF_CLIPBOARD_CONSENT, CLIPBOARD_PROMPT)) {
            CLIPBOARD_GRANTED -> CLIPBOARD_GRANTED
            CLIPBOARD_DENIED -> CLIPBOARD_DENIED
            else -> CLIPBOARD_PROMPT
        }
    }

    private fun setClipboardConsentState(state: String) {
        getSharedPreferences("vouy_settings", Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_CLIPBOARD_CONSENT, state)
            .apply()
    }

    private fun readClipboardTextOnMainThread(): String {
        fun readNow(): String = runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return@runCatching ""
            val clip = cm.primaryClip ?: return@runCatching ""
            if (clip.itemCount <= 0) return@runCatching ""
            clip.getItemAt(0).coerceToText(this)?.toString().orEmpty()
        }.getOrDefault("")

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return readNow()
        }
        var result = ""
        val latch = CountDownLatch(1)
        runOnUiThread {
            result = readNow()
            latch.countDown()
        }
        latch.await(450, TimeUnit.MILLISECONDS)
        return result
    }

    private fun writeClipboardTextOnMainThread(text: String): Boolean {
        fun writeNow(): Boolean = runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return@runCatching false
            cm.setPrimaryClip(ClipData.newPlainText("Vô Úy", text))
            true
        }.getOrDefault(false)

        if (Looper.myLooper() == Looper.getMainLooper()) {
            return writeNow()
        }
        var ok = false
        val latch = CountDownLatch(1)
        runOnUiThread {
            ok = writeNow()
            latch.countDown()
        }
        latch.await(450, TimeUnit.MILLISECONDS)
        return ok
    }

    private fun finishPendingClipboardRequests(granted: Boolean) {
        val text = if (granted) readClipboardTextOnMainThread() else ""
        val payload = JSONObject().apply {
            put("state", if (granted) CLIPBOARD_GRANTED else CLIPBOARD_DENIED)
            put("text", text)
        }.toString()
        val ids = synchronized(pendingClipboardReqIds) {
            val copy = pendingClipboardReqIds.toList()
            pendingClipboardReqIds.clear()
            isClipboardPromptVisible = false
            copy
        }
        ids.forEach { reqId ->
            clipboardResults[reqId] = payload
        }
        if (clipboardResults.size > 32) {
            clipboardResults.keys.take(clipboardResults.size - 32).forEach { clipboardResults.remove(it) }
        }
    }

    override fun onGetClipboardPermissionState(): String = getClipboardConsentState()

    override fun onReadClipboardText(): String {
        if (getClipboardConsentState() != CLIPBOARD_GRANTED) return ""
        return readClipboardTextOnMainThread()
    }

    override fun onRequestClipboardReadAsync(): String {
        val reqId = UUID.randomUUID().toString()
        when (getClipboardConsentState()) {
            CLIPBOARD_GRANTED -> {
                val payload = JSONObject().apply {
                    put("state", CLIPBOARD_GRANTED)
                    put("text", readClipboardTextOnMainThread())
                }.toString()
                clipboardResults[reqId] = payload
                return reqId
            }
            CLIPBOARD_DENIED -> {
                val payload = JSONObject().apply {
                    put("state", CLIPBOARD_DENIED)
                    put("text", "")
                }.toString()
                clipboardResults[reqId] = payload
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Hãy bật quyền Bộ nhớ tạm trong Cài Đặt → Trung Tâm Cấp Quyền để dùng nút Dán nhanh",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return reqId
            }
        }

        val shouldShowDialog = synchronized(pendingClipboardReqIds) {
            pendingClipboardReqIds.add(reqId)
            if (isClipboardPromptVisible) {
                false
            } else {
                isClipboardPromptVisible = true
                true
            }
        }

        if (shouldShowDialog) {
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    finishPendingClipboardRequests(false)
                    return@runOnUiThread
                }
                var decided = false
                val clipboardIcon = ContextCompat.getDrawable(this, R.drawable.ic_clipboard)?.mutate()?.apply {
                    setTint(Color.parseColor(if (isCurrentThemeDark) "#D49090" else "#8C4A4A"))
                }
                MaterialAlertDialogBuilder(themedDialogContext())
                    .setIcon(clipboardIcon)
                    .setTitle("Cho phép dán từ bộ nhớ tạm?")
                    .setMessage(
                        "Ứng dụng con trong Vô Úy muốn đọc nội dung bạn vừa sao chép để nút Dán hoạt động tự động. " +
                            "Bạn có thể bật hoặc tắt lại bất cứ lúc nào trong Trung Tâm Cấp Quyền."
                    )
                    .setPositiveButton("Cho phép") { _, _ ->
                        decided = true
                        setClipboardConsentState(CLIPBOARD_GRANTED)
                        permissionsDialogRefresh?.invoke()
                        // Chờ hộp thoại đóng hẳn để MainActivity lấy lại focus trước khi đọc Clipboard (an toàn Android 10-15 / HyperOS)
                        mainHandler.postDelayed({
                            finishPendingClipboardRequests(true)
                        }, 140L)
                    }
                    .setNegativeButton("Từ chối") { _, _ ->
                        decided = true
                        setClipboardConsentState(CLIPBOARD_DENIED)
                        permissionsDialogRefresh?.invoke()
                        finishPendingClipboardRequests(false)
                    }
                    .setOnDismissListener {
                        if (!decided) {
                            finishPendingClipboardRequests(false)
                        }
                    }
                    .show()
            }
        }
        return reqId
    }

    override fun onPollClipboardReadResult(reqId: String): String {
        return clipboardResults.remove(reqId) ?: ""
    }

    override fun onWriteClipboardText(text: String): Boolean {
        return writeClipboardTextOnMainThread(text)
    }

    override fun onRememberPendingDownloadName(url: String, fileName: String) {
        val now = System.currentTimeMillis()
        val cleanName = fileName.trim()
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank() || cleanName.isBlank()) return
        // Dọn các mục quá hạn > 45 giây
        pendingDownloadNameHints.entries.removeIf { now - it.value.second > 45_000L }
        pendingDownloadNameHints[cleanUrl] = Pair(cleanName, now)
        val noQuery = cleanUrl.substringBefore('?')
        if (noQuery != cleanUrl) {
            pendingDownloadNameHints[noQuery] = Pair(cleanName, now)
        }
    }

    private fun consumePendingDownloadName(url: String): String? {
        val now = System.currentTimeMillis()
        val direct = pendingDownloadNameHints.remove(url)
            ?: pendingDownloadNameHints.remove(url.substringBefore('?'))
        if (direct != null && now - direct.second <= 45_000L) {
            return direct.first
        }
        return null
    }

    companion object {
        private const val HOME_URL = "https://vouy.io.vn/"
        private const val FILTER_ALL = "__ALL__"
        private const val FILTER_DOWNLOADING = "__DOWNLOADING__"
        private const val THEME_SYSTEM = "system"
        private const val THEME_LIGHT = "light"
        private const val THEME_DARK = "dark"
        private const val PREF_CLIPBOARD_CONSENT = "clipboard_paste_consent"
        private const val PREF_MINI_PLAYER_COLLAPSED = "mini_player_collapsed"
        private const val CLIPBOARD_GRANTED = "granted"
        private const val CLIPBOARD_DENIED = "denied"
        private const val CLIPBOARD_PROMPT = "prompt"
        const val ACTION_OPEN_DOWNLOADS = "vn.io.vouy.app.ACTION_OPEN_DOWNLOADS"
        const val ACTION_OPEN_FULL_PLAYER = "vn.io.vouy.app.ACTION_OPEN_FULL_PLAYER"
        const val ACTION_AUTH_CALLBACK = "vn.io.vouy.app.ACTION_AUTH_CALLBACK"
        const val ACTION_CHECK_UPDATE = "vn.io.vouy.app.ACTION_CHECK_UPDATE"
        private val LOCATION_PERMISSIONS = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }
}
