package vn.io.vouy.app.auth

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import vn.io.vouy.app.BuildConfig

/**
 * Tầng 1 Đăng nhập Google Native (Android Credential Manager):
 *  - Tự động đọc `default_web_client_id` sinh ra từ `google-services.json` (hoặc `BuildConfig.GOOGLE_WEB_CLIENT_ID`).
 *  - Nếu chưa có Web Client ID / thiếu SHA-1 / máy không có Play Services -> trả `FallbackToCustomTabs`
 *    để MainActivity chuyển mượt sang Tầng 2 (`vouy.io.vn/auth.html` + `vouyapp://auth-callback`).
 */
object GoogleAuthHelper {

    sealed class NativeSignInOutcome {
        data class Success(val idToken: String) : NativeSignInOutcome()
        data object Cancelled : NativeSignInOutcome()
        data class FallbackToCustomTabs(val reason: String) : NativeSignInOutcome()
    }

    fun resolveWebClientId(context: Context): String {
        val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (resId != 0) {
            val fromRes = runCatching { context.getString(resId).trim() }.getOrDefault("")
            if (fromRes.endsWith(".apps.googleusercontent.com")) return fromRes
        }
        val fromBuild = BuildConfig.GOOGLE_WEB_CLIENT_ID.trim()
        if (fromBuild.endsWith(".apps.googleusercontent.com")) return fromBuild
        return ""
    }

    suspend fun signInWithCredentialManager(activityContext: Context): NativeSignInOutcome {
        val webClientId = resolveWebClientId(activityContext)
        if (webClientId.isBlank()) {
            return NativeSignInOutcome.FallbackToCustomTabs("missing_web_client_id")
        }

        val credentialManager = CredentialManager.create(activityContext)
        val signInOption = GetSignInWithGoogleOption.Builder(webClientId)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        return try {
            val result = credentialManager.getCredential(
                context = activityContext,
                request = request
            )
            val credential = result.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCred = GoogleIdTokenCredential.createFrom(credential.data)
                if (googleCred.idToken.isNotBlank()) {
                    NativeSignInOutcome.Success(googleCred.idToken)
                } else {
                    NativeSignInOutcome.FallbackToCustomTabs("empty_id_token")
                }
            } else {
                NativeSignInOutcome.FallbackToCustomTabs("unexpected_credential_type")
            }
        } catch (_: GetCredentialCancellationException) {
            NativeSignInOutcome.Cancelled
        } catch (e: GetCredentialException) {
            NativeSignInOutcome.FallbackToCustomTabs(e.errorMessage?.toString() ?: e.type)
        } catch (e: Exception) {
            NativeSignInOutcome.FallbackToCustomTabs(e.localizedMessage ?: "unknown_error")
        }
    }

    suspend fun clearCredentialState(context: Context) {
        runCatching {
            CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
        }
    }
}
