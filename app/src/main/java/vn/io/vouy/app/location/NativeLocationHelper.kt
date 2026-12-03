package vn.io.vouy.app.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

data class ResolvedLocation(
    val latitude: Double,
    val longitude: Double,
    val cityName: String,
    val sourceLabel: String
)

/**
 * Bộ định vị đa nguồn chuẩn hóa cho Thời tiết Vô Úy:
 *  1. Lấy tọa độ mới nhất (< 15 phút) từ FUSED / GPS / NETWORK / PASSIVE.
 *  2. Chạy song song GPS + Mạng di động/Wi-Fi (tối đa 6.5 giây) — lấy nguồn nào trả về sớm & chính xác trước.
 *  3. Tự động dự phòng định vị qua IP mạng Internet (ipwho.is -> geojs.io) khi ở trong nhà kín / tắt GPS.
 *  4. Giải mã tên tỉnh/quận tiếng Việt ngay trên Native (Android Geocoder -> BigDataCloud -> Nominatim).
 */
object NativeLocationHelper {

    private const val FRESH_FIX_MAX_AGE_MS = 15L * 60L * 1000L
    private const val ACTIVE_FIX_TIMEOUT_MS = 6_500L

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    fun hasAnyLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasFineLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    suspend fun resolveCurrentLocation(context: Context): ResolvedLocation? {
        val appCtx = context.applicationContext
        val hasFine = hasFineLocationPermission(appCtx)
        val hasAny = hasAnyLocationPermission(appCtx)

        if (hasAny) {
            val lm = appCtx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (lm != null) {
                val candidateProviders = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
                    if (hasFine) add(LocationManager.GPS_PROVIDER)
                    add(LocationManager.NETWORK_PROVIDER)
                    add(LocationManager.PASSIVE_PROVIDER)
                }

                // 1. Ưu tiên tọa độ gần đây còn mới (< 15 phút)
                val lastKnown = pickBestLastKnown(lm, candidateProviders)
                val nowMs = System.currentTimeMillis()
                if (lastKnown != null && (nowMs - lastKnown.time) in 0L..FRESH_FIX_MAX_AGE_MS) {
                    val city = reverseGeocodeVietnamese(appCtx, lastKnown.latitude, lastKnown.longitude)
                    return ResolvedLocation(
                        latitude = lastKnown.latitude,
                        longitude = lastKnown.longitude,
                        cityName = city,
                        sourceLabel = providerLabel(lastKnown.provider)
                    )
                }

                // 2. Lấy tọa độ chủ động song song trên cả FUSED / GPS / NETWORK (tối đa 6.5 giây)
                val activeProviders = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isProviderReady(lm, LocationManager.FUSED_PROVIDER)) {
                        add(LocationManager.FUSED_PROVIDER)
                    }
                    if (isProviderReady(lm, LocationManager.NETWORK_PROVIDER)) {
                        add(LocationManager.NETWORK_PROVIDER)
                    }
                    if (hasFine && isProviderReady(lm, LocationManager.GPS_PROVIDER)) {
                        add(LocationManager.GPS_PROVIDER)
                    }
                }

                if (activeProviders.isNotEmpty()) {
                    val fresh = withTimeoutOrNull(ACTIVE_FIX_TIMEOUT_MS) {
                        requestActiveFixFromAnyProvider(appCtx, lm, activeProviders)
                    }
                    if (fresh != null) {
                        val city = reverseGeocodeVietnamese(appCtx, fresh.latitude, fresh.longitude)
                        return ResolvedLocation(
                            latitude = fresh.latitude,
                            longitude = fresh.longitude,
                            cityName = city,
                            sourceLabel = providerLabel(fresh.provider)
                        )
                    }
                }

                // 3. Nếu hết thời gian chờ GPS trong nhà, dùng tọa độ lưu gần nhất (nếu có)
                if (lastKnown != null) {
                    val city = reverseGeocodeVietnamese(appCtx, lastKnown.latitude, lastKnown.longitude)
                    return ResolvedLocation(
                        latitude = lastKnown.latitude,
                        longitude = lastKnown.longitude,
                        cityName = city,
                        sourceLabel = providerLabel(lastKnown.provider)
                    )
                }
            }
        }

        // 4. Dự phòng định vị qua mạng Internet (Wi-Fi / 4G / 5G) — chạy cực nhanh kể cả trong nhà kín hoặc tắt GPS
        return fetchLocationByNetworkIp()
    }

    private fun isProviderReady(lm: LocationManager, provider: String): Boolean =
        runCatching { lm.allProviders.contains(provider) && lm.isProviderEnabled(provider) }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    private fun pickBestLastKnown(lm: LocationManager, providers: List<String>): Location? {
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null) {
                best = loc
            } else {
                val timeDelta = loc.time - best.time
                val isMuchNewer = timeDelta > 120_000L
                val isMuchOlder = timeDelta < -120_000L
                val isMoreAccurate = loc.accuracy > 0f && (best.accuracy <= 0f || loc.accuracy < best.accuracy)
                if (isMuchNewer || (!isMuchOlder && isMoreAccurate)) {
                    best = loc
                }
            }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestActiveFixFromAnyProvider(
        context: Context,
        lm: LocationManager,
        providers: List<String>
    ): Location? = suspendCancellableCoroutine { cont ->
        val done = AtomicBoolean(false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val signals = mutableListOf<CancellationSignal>()
            val remaining = java.util.concurrent.atomic.AtomicInteger(providers.size)
            val executor = ContextCompat.getMainExecutor(context)

            cont.invokeOnCancellation {
                signals.forEach { runCatching { it.cancel() } }
            }

            providers.forEach { provider ->
                val signal = CancellationSignal()
                signals.add(signal)
                runCatching {
                    lm.getCurrentLocation(provider, signal, executor) { loc ->
                        if (loc != null && done.compareAndSet(false, true)) {
                            signals.forEach { runCatching { it.cancel() } }
                            if (cont.isActive) cont.resume(loc)
                        } else if (remaining.decrementAndGet() <= 0 && done.compareAndSet(false, true)) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }.onFailure {
                    if (remaining.decrementAndGet() <= 0 && done.compareAndSet(false, true)) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        } else {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (done.compareAndSet(false, true)) {
                        runCatching { lm.removeUpdates(this) }
                        if (cont.isActive) cont.resume(location)
                    }
                }
                @Deprecated("Deprecated in Android Q")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }

            cont.invokeOnCancellation {
                runCatching { lm.removeUpdates(listener) }
            }

            var registeredAny = false
            providers.forEach { provider ->
                val ok = runCatching {
                    lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    true
                }.getOrDefault(false)
                if (ok) registeredAny = true
            }
            if (!registeredAny && done.compareAndSet(false, true)) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private suspend fun fetchLocationByNetworkIp(): ResolvedLocation? = withContext(Dispatchers.IO) {
        // Nguồn 1: ipwho.is (miễn phí, hỗ trợ HTTPS & không cần API key)
        runCatching {
            val req = Request.Builder()
                .url("https://ipwho.is/")
                .header("User-Agent", "VouyAndroidApp/2.3")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    if (obj.optBoolean("success", false)) {
                        val lat = obj.optDouble("latitude", Double.NaN)
                        val lon = obj.optDouble("longitude", Double.NaN)
                        if (!lat.isNaN() && !lon.isNaN()) {
                            val city = obj.optString("city").trim().ifBlank { obj.optString("region").trim() }
                            return@withContext ResolvedLocation(
                                latitude = lat,
                                longitude = lon,
                                cityName = city.ifBlank { "Vị trí hiện tại" },
                                sourceLabel = "Mạng Internet"
                            )
                        }
                    }
                }
            }
        }

        // Nguồn 2 dự phòng: get.geojs.io
        runCatching {
            val req = Request.Builder()
                .url("https://get.geojs.io/v1/ip/geo.json")
                .header("User-Agent", "VouyAndroidApp/2.3")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val lat = obj.optString("latitude").toDoubleOrNull()
                    val lon = obj.optString("longitude").toDoubleOrNull()
                    if (lat != null && lon != null) {
                        val city = obj.optString("city").trim().ifBlank { obj.optString("region").trim() }
                        return@withContext ResolvedLocation(
                            latitude = lat,
                            longitude = lon,
                            cityName = city.ifBlank { "Vị trí hiện tại" },
                            sourceLabel = "Mạng Internet"
                        )
                    }
                }
            }
        }
        null
    }

    private suspend fun reverseGeocodeVietnamese(context: Context, lat: Double, lon: Double): String = withContext(Dispatchers.IO) {
        // 1. Android Geocoder hệ thống (nhanh, chuẩn tên tiếng Việt)
        if (Geocoder.isPresent()) {
            val fromAndroid = runCatching {
                val geocoder = Geocoder(context, Locale("vi", "VN"))
                val addr: Address? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    withTimeoutOrNull(3_000L) {
                        suspendCancellableCoroutine { cont ->
                            geocoder.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                                override fun onGeocode(addresses: MutableList<Address>) {
                                    if (cont.isActive) cont.resume(addresses.firstOrNull())
                                }

                                override fun onError(errorMessage: String?) {
                                    if (cont.isActive) cont.resume(null)
                                }
                            })
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
                }
                formatVietnameseAddress(addr)
            }.getOrNull().orEmpty()
            if (fromAndroid.isNotBlank()) return@withContext fromAndroid
        }

        // 2. Dự phòng BigDataCloud (nhanh, không chặn rate-limit)
        val fromBdc = runCatching {
            val url = "https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=$lat&longitude=$lon&localityLanguage=vi"
            val req = Request.Builder().url(url).header("User-Agent", "VouyAndroidApp/2.3").build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    val locality = obj.optString("locality").trim()
                    val city = obj.optString("city").trim()
                    val province = obj.optString("principalSubdivision").trim()
                    when {
                        city.isNotBlank() && province.isNotBlank() && !city.equals(province, ignoreCase = true) -> "$city, $province"
                        city.isNotBlank() -> city
                        locality.isNotBlank() && province.isNotBlank() && !locality.equals(province, ignoreCase = true) -> "$locality, $province"
                        province.isNotBlank() -> province
                        locality.isNotBlank() -> locality
                        else -> ""
                    }
                } else ""
            }
        }.getOrDefault("")
        if (fromBdc.isNotBlank()) return@withContext fromBdc

        // 3. Dự phòng Nominatim (có User-Agent hợp lệ)
        val fromNom = runCatching {
            val url = "https://nominatim.openstreetmap.org/reverse?lat=$lat&lon=$lon&format=json&accept-language=vi"
            val req = Request.Builder().url(url).header("User-Agent", "VouyAndroidApp/2.3 (https://vouy.io.vn)").build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val addr = JSONObject(resp.body?.string().orEmpty()).optJSONObject("address")
                    addr?.optString("city")?.trim()?.takeIf { it.isNotBlank() }
                        ?: addr?.optString("town")?.trim()?.takeIf { it.isNotBlank() }
                        ?: addr?.optString("county")?.trim()?.takeIf { it.isNotBlank() }
                        ?: addr?.optString("state")?.trim()?.takeIf { it.isNotBlank() }
                        ?: ""
                } else ""
            }
        }.getOrDefault("")

        fromNom.ifBlank { "Vị trí hiện tại" }
    }

    private fun formatVietnameseAddress(addr: Address?): String {
        if (addr == null) return ""
        val district = addr.subAdminArea?.trim().orEmpty()
        val locality = addr.locality?.trim().orEmpty()
        val province = addr.adminArea?.trim().orEmpty()
        val primary = district.ifBlank { locality }
        return when {
            primary.isNotBlank() && province.isNotBlank() && !primary.equals(province, ignoreCase = true) -> "$primary, $province"
            province.isNotBlank() -> province
            primary.isNotBlank() -> primary
            else -> ""
        }
    }

    private fun providerLabel(provider: String?): String = when (provider) {
        LocationManager.GPS_PROVIDER -> "GPS"
        LocationManager.NETWORK_PROVIDER -> "Mạng di động / Wi-Fi"
        LocationManager.FUSED_PROVIDER -> "GPS & Mạng"
        else -> "Thiết bị"
    }
}
