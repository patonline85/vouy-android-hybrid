package vn.io.vouy.app.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * Bản `direct` (sideload qua dl.vouy.io.vn) không sử dụng Google Play In-App Updates API.
 */
object StoreUpdateBridge {
    fun checkPlayStoreUpdate(activity: Activity, forceManual: Boolean) {
        if (forceManual) {
            openPlayStoreListing(activity)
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
