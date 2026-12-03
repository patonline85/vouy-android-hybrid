package vn.io.vouy.app.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Activity trong suốt nhận Deep Link `vouyapp://auth-callback#...` từ Chrome Custom Tabs,
 * tự đóng Custom Tab đang đè phía trên (`FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP`)
 * và bàn giao token về đúng `MainActivity.onNewIntent()` đang chạy.
 */
class AuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val forward = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_AUTH_CALLBACK
            data = intent?.data
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(forward)
        finish()
    }
}
