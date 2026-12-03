package vn.io.vouy.app.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * Bản `play` (Google Play Store): sử dụng chính thức Google Play In-App Updates API,
 * tuân thủ 100% chính sách Device & Network Abuse của Google Play.
 */
object StoreUpdateBridge {
    private const val REQUEST_CODE_PLAY_UPDATE = 9301

    fun checkPlayStoreUpdate(activity: Activity, forceManual: Boolean) {
        val manager = AppUpdateManagerFactory.create(activity)
        manager.appUpdateInfo.addOnSuccessListener { info ->
            if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener
            val hasUpdate = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
            val flexibleAllowed = info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)
            val immediateAllowed = info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)

            if (hasUpdate && (flexibleAllowed || immediateAllowed)) {
                val updateType = if (flexibleAllowed) AppUpdateType.FLEXIBLE else AppUpdateType.IMMEDIATE
                runCatching {
                    manager.startUpdateFlowForResult(
                        info,
                        activity,
                        AppUpdateOptions.newBuilder(updateType).build(),
                        REQUEST_CODE_PLAY_UPDATE
                    )
                }.onFailure {
                    if (forceManual) openPlayStoreListing(activity)
                }
            } else if (forceManual) {
                Toast.makeText(
                    activity,
                    "Bạn đang dùng phiên bản mới nhất trên Google Play (v${AppUpdateManager.currentVersionName()})",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.addOnFailureListener {
            if (activity.isFinishing || activity.isDestroyed) return@addOnFailureListener
            if (forceManual) {
                Toast.makeText(activity, "Đang mở trang Vô Úy Blog trên Google Play...", Toast.LENGTH_SHORT).show()
                openPlayStoreListing(activity)
            }
        }
    }

    fun openPlayStoreListing(activity: Activity) {
        val pkg = activity.packageName
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
        }.onFailure {
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
            }.onFailure {
                Toast.makeText(activity, "Không thể mở Google Play lúc này", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
