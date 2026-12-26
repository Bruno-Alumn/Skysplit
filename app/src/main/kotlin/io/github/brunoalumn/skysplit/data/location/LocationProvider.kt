package io.github.brunoalumn.skysplit.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import io.github.brunoalumn.skysplit.core.model.City
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Battery-efficient native Android [LocationManager] provider (zero Play Services dependency):
 * - Fast-path: reuses a cached fix (< 15 min old, <= 5 km accuracy) with ZERO radio wakeup.
 * - Slow-path: single one-shot [LocationManagerCompat.getCurrentLocation] (network/coarse first,
 *   8s timeout, auto-cancelled) — never continuous polling.
 * - Reverse-geocodes place names via Android [Geocoder] (API 33+ async callback + API 24–32 IO fallback).
 * - Provides a timezone-based default city when location permission is denied and no city is saved.
 */
class LocationProvider(
    private val context: Context,
) {
    fun hasLocationPermission(): Boolean {
        return hasFineLocationPermission() || hasCoarseLocationPermission()
    }

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    private fun hasCoarseLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    /**
     * Resolves the device's current city using the fast cached-fix path first, falling back to a
     * single bounded one-shot fix. Returns null if permission is missing or no fix is obtainable.
     */
    suspend fun resolveCurrentCity(nowMillis: Long = System.currentTimeMillis()): City? {
        if (!hasLocationPermission()) return null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null

        val location = findFreshLastKnownLocation(manager, nowMillis)
            ?: requestOneShotLocation(manager)
            ?: findRecentLastKnownLocation(manager, nowMillis)
            ?: return null

        return reverseGeocode(location.latitude, location.longitude)
    }

    @SuppressLint("MissingPermission")
    private fun findFreshLastKnownLocation(manager: LocationManager, nowMillis: Long): Location? {
        val candidates = ArrayList<Location>(4)
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
            if (hasFineLocationPermission()) {
                add(LocationManager.GPS_PROVIDER)
            }
        }
        for (provider in providers) {
            val loc = runCatching { manager.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (!isValidCoordinateFix(loc.latitude, loc.longitude, loc.time, if (loc.hasAccuracy()) loc.accuracy else null)) {
                continue
            }
            val ageMillis = nowMillis - loc.time
            val accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else Float.MAX_VALUE
            if (isFreshFixAge(ageMillis) && accuracyMeters.isFinite() && accuracyMeters in 0f..FAST_PATH_MAX_ACCURACY_METERS) {
                candidates.add(loc)
            }
        }
        return candidates.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private fun findRecentLastKnownLocation(manager: LocationManager, nowMillis: Long): Location? {
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
            if (hasFineLocationPermission()) {
                add(LocationManager.GPS_PROVIDER)
            }
        }
        return providers.mapNotNull { provider ->
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
        }.filter { loc ->
            val age = nowMillis - loc.time
            isValidCoordinateFix(loc.latitude, loc.longitude, loc.time, if (loc.hasAccuracy()) loc.accuracy else null) &&
                isFallbackFixAge(age)
        }.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestOneShotLocation(manager: LocationManager): Location? {
        val orderedProviders = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (runCatching { manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)) {
                    add(LocationManager.FUSED_PROVIDER)
                }
            }
            if (runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.NETWORK_PROVIDER)
            }
            if (hasFineLocationPermission() &&
                runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
            ) {
                add(LocationManager.GPS_PROVIDER)
            }
        }
        if (orderedProviders.isEmpty()) return null
        val executor = ContextCompat.getMainExecutor(context)

        // Bound the entire provider fallback chain within ONE_SHOT_TIMEOUT_MILLIS.
        return withTimeoutOrNull(ONE_SHOT_TIMEOUT_MILLIS) {
            val deadlineMillis = System.currentTimeMillis() + ONE_SHOT_TIMEOUT_MILLIS
            for ((index, provider) in orderedProviders.withIndex()) {
                val remaining = deadlineMillis - System.currentTimeMillis()
                if (remaining <= 250L) break
                val perProviderBudget = if (index < orderedProviders.lastIndex) {
                    minOf(remaining, PER_PROVIDER_TIMEOUT_MILLIS)
                } else {
                    remaining
                }
                val fix = withTimeoutOrNull(perProviderBudget) {
                    requestSingleProviderFix(manager, provider, executor)
                }
                if (fix != null &&
                    isValidCoordinateFix(fix.latitude, fix.longitude, fix.time, if (fix.hasAccuracy()) fix.accuracy else null)
                ) {
                    return@withTimeoutOrNull fix
                }
            }
            null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleProviderFix(
        manager: LocationManager,
        provider: String,
        executor: java.util.concurrent.Executor,
    ): Location? = suspendCancellableCoroutine { cont ->
        val signal = CancellationSignal()
        val completed = AtomicBoolean(false)
        cont.invokeOnCancellation {
            completed.set(true)
            signal.cancel()
        }
        try {
            LocationManagerCompat.getCurrentLocation(
                manager,
                provider,
                signal,
                executor,
            ) { location ->
                if (completed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(location)
                }
            }
        } catch (_: SecurityException) {
            if (completed.compareAndSet(false, true) && cont.isActive) cont.resume(null)
        } catch (_: Exception) {
            if (completed.compareAndSet(false, true) && cont.isActive) cont.resume(null)
        }
    }

    private suspend fun reverseGeocode(latitude: Double, longitude: Double): City {
        val safeLat = if (latitude.isFinite()) latitude.coerceIn(-90.0, 90.0).let { if (it == 0.0) 0.0 else it } else 0.0
        val safeLon = if (longitude.isFinite()) longitude.coerceIn(-180.0, 180.0).let { if (it == 0.0) 0.0 else it } else 0.0
        val timeZoneId = TimeZone.getDefault().id.ifBlank { "UTC" }
        val address = if (Geocoder.isPresent()) {
            lookupAddress(safeLat, safeLon)
        } else {
            null
        }

        val name = address?.let { addr ->
            addr.locality?.let(::sanitizePlacePart)?.takeIf { it.isNotEmpty() }
                ?: addr.subAdminArea?.let(::sanitizePlacePart)?.takeIf { it.isNotEmpty() }
                ?: addr.adminArea?.let(::sanitizePlacePart)?.takeIf { it.isNotEmpty() }
                ?: addr.featureName?.let(::sanitizePlacePart)?.takeIf { it.isNotEmpty() && it.any(Char::isLetter) }
        } ?: formatFallbackCoords(safeLat, safeLon)

        val region = sanitizePlacePart(address?.adminArea.orEmpty())
        val country = sanitizePlacePart(address?.countryName.orEmpty())
        val countryCode = address?.countryCode.orEmpty().trim().uppercase(Locale.ROOT)

        return City(
            id = CURRENT_LOCATION_ID,
            name = name,
            region = region,
            country = country,
            countryCode = countryCode,
            latitude = safeLat,
            longitude = safeLon,
            timeZoneId = timeZoneId,
            isCurrentLocation = true,
        )
    }

    private fun sanitizePlacePart(raw: String): String {
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                if (!Character.isISOControl(ch) && ch != '\u200B' && ch != '\uFEFF') {
                    append(ch)
                }
            }
        }.trim()
        return if (cleaned.isEmpty()) "" else Normalizer.normalize(cleaned, Normalizer.Form.NFC)
    }

    private suspend fun lookupAddress(latitude: Double, longitude: Double): Address? {
        val geocoder = Geocoder(context, Locale.getDefault())
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            withTimeoutOrNull(GEOCODER_TIMEOUT_MILLIS) {
                suspendCancellableCoroutine { cont ->
                    val completed = AtomicBoolean(false)
                    cont.invokeOnCancellation { completed.set(true) }
                    try {
                        geocoder.getFromLocation(
                            latitude,
                            longitude,
                            1,
                            object : Geocoder.GeocodeListener {
                                override fun onGeocode(addresses: MutableList<Address>) {
                                    if (completed.compareAndSet(false, true) && cont.isActive) {
                                        cont.resume(addresses.firstOrNull())
                                    }
                                }

                                override fun onError(errorMessage: String?) {
                                    if (completed.compareAndSet(false, true) && cont.isActive) {
                                        cont.resume(null)
                                    }
                                }
                            },
                        )
                    } catch (_: Exception) {
                        if (completed.compareAndSet(false, true) && cont.isActive) cont.resume(null)
                    }
                }
            }
        } else {
            withTimeoutOrNull(GEOCODER_TIMEOUT_MILLIS) {
                withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    runCatching { geocoder.getFromLocation(latitude, longitude, 1)?.firstOrNull() }.getOrNull()
                }
            }
        }
    }

    companion object {
        const val CURRENT_LOCATION_ID: String = "current_location"
        const val FAST_PATH_MAX_AGE_MILLIS: Long = 15L * 60_000L
        const val FAST_PATH_MAX_ACCURACY_METERS: Float = 5_000f
        const val FALLBACK_MAX_AGE_MILLIS: Long = 24L * 3_600_000L
        const val FORWARD_CLOCK_SKEW_TOLERANCE_MILLIS: Long = 5L * 60_000L
        private const val ONE_SHOT_TIMEOUT_MILLIS: Long = 8_000L
        private const val PER_PROVIDER_TIMEOUT_MILLIS: Long = 4_000L
        private const val GEOCODER_TIMEOUT_MILLIS: Long = 4_000L

        internal fun isFreshFixAge(ageMillis: Long): Boolean =
            ageMillis in -FORWARD_CLOCK_SKEW_TOLERANCE_MILLIS..FAST_PATH_MAX_AGE_MILLIS

        internal fun isFallbackFixAge(ageMillis: Long): Boolean =
            ageMillis in -FORWARD_CLOCK_SKEW_TOLERANCE_MILLIS..FALLBACK_MAX_AGE_MILLIS

        /**
         * Validates that a reported location fix has finite geographic coordinates, a real
         * timestamp, finite non-negative accuracy (when present), and is not an uninitialized
         * `(0.0, 0.0)` Null-Island default.
         */
        internal fun isValidCoordinateFix(
            latitude: Double,
            longitude: Double,
            timeMillis: Long,
            accuracyMeters: Float?,
        ): Boolean {
            if (!latitude.isFinite() || !longitude.isFinite()) return false
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
            if (timeMillis <= 0L) return false
            if (accuracyMeters != null && (!accuracyMeters.isFinite() || accuracyMeters < 0f)) {
                return false
            }
            if (abs(latitude) < 1e-6 && abs(longitude) < 1e-6 && (accuracyMeters == null || accuracyMeters <= 0f)) {
                return false
            }
            return true
        }

        internal fun formatFallbackCoords(latitude: Double, longitude: Double): String {
            if (!latitude.isFinite() || !longitude.isFinite()) return "0.00°N, 0.00°E"
            val clampedLat = latitude.coerceIn(-90.0, 90.0)
            val clampedLon = longitude.coerceIn(-180.0, 180.0)
            val safeLat = if (abs(clampedLat) < 0.005) 0.0 else clampedLat
            val safeLon = if (abs(clampedLon) < 0.005) 0.0 else clampedLon
            val latDir = if (safeLat >= 0.0) "N" else "S"
            val lonDir = if (safeLon >= 0.0) "E" else "W"
            return String.format(Locale.US, "%.2f°%s, %.2f°%s", abs(safeLat), latDir, abs(safeLon), lonDir)
        }

        /**
         * Returns a sensible default city matched to the device's IANA timezone when location
         * permission is denied and the user has not saved any city yet.
         */
        fun defaultCityForTimeZone(timeZoneId: String = TimeZone.getDefault().id): City {
            val tz = timeZoneId.trim()
            return TIMEZONE_DEFAULTS[tz]
                ?: TIMEZONE_DEFAULTS.entries.firstOrNull { it.key.equals(tz, ignoreCase = true) }?.value
                ?: when {
                    tz.startsWith("America/", ignoreCase = true) -> TIMEZONE_DEFAULTS.getValue("America/New_York")
                    tz.startsWith("Asia/", ignoreCase = true) -> TIMEZONE_DEFAULTS.getValue("Asia/Tokyo")
                    tz.startsWith("Australia/", ignoreCase = true) -> TIMEZONE_DEFAULTS.getValue("Australia/Sydney")
                    tz.startsWith("Pacific/", ignoreCase = true) -> TIMEZONE_DEFAULTS.getValue("Pacific/Auckland")
                    else -> TIMEZONE_DEFAULTS.getValue("Europe/Madrid")
                }
        }

        private val TIMEZONE_DEFAULTS: Map<String, City> = mapOf(
            "Europe/Madrid" to City("tz:madrid", "Madrid", "Madrid", "Spain", "ES", 40.4168, -3.7038, "Europe/Madrid"),
            "Atlantic/Canary" to City("tz:las_palmas", "Las Palmas", "Canary Islands", "Spain", "ES", 28.1235, -15.4363, "Atlantic/Canary"),
            "Europe/London" to City("tz:london", "London", "England", "United Kingdom", "GB", 51.5074, -0.1278, "Europe/London"),
            "Europe/Paris" to City("tz:paris", "Paris", "Île-de-France", "France", "FR", 48.8566, 2.3522, "Europe/Paris"),
            "Europe/Berlin" to City("tz:berlin", "Berlin", "Berlin", "Germany", "DE", 52.5200, 13.4050, "Europe/Berlin"),
            "Europe/Rome" to City("tz:rome", "Rome", "Lazio", "Italy", "IT", 41.9028, 12.4964, "Europe/Rome"),
            "Europe/Amsterdam" to City("tz:amsterdam", "Amsterdam", "North Holland", "Netherlands", "NL", 52.3676, 4.9041, "Europe/Amsterdam"),
            "Europe/Brussels" to City("tz:brussels", "Brussels", "Brussels", "Belgium", "BE", 50.8503, 4.3517, "Europe/Brussels"),
            "Europe/Lisbon" to City("tz:lisbon", "Lisbon", "Lisbon", "Portugal", "PT", 38.7223, -9.1393, "Europe/Lisbon"),
            "Europe/Zurich" to City("tz:zurich", "Zurich", "Zurich", "Switzerland", "CH", 47.3769, 8.5417, "Europe/Zurich"),
            "Europe/Vienna" to City("tz:vienna", "Vienna", "Vienna", "Austria", "AT", 48.2082, 16.3738, "Europe/Vienna"),
            "Europe/Stockholm" to City("tz:stockholm", "Stockholm", "Stockholm", "Sweden", "SE", 59.3293, 18.0686, "Europe/Stockholm"),
            "Europe/Oslo" to City("tz:oslo", "Oslo", "Oslo", "Norway", "NO", 59.9139, 10.7522, "Europe/Oslo"),
            "Europe/Copenhagen" to City("tz:copenhagen", "Copenhagen", "Capital Region", "Denmark", "DK", 55.6761, 12.5683, "Europe/Copenhagen"),
            "Europe/Helsinki" to City("tz:helsinki", "Helsinki", "Uusimaa", "Finland", "FI", 60.1699, 24.9384, "Europe/Helsinki"),
            "Europe/Warsaw" to City("tz:warsaw", "Warsaw", "Masovia", "Poland", "PL", 52.2297, 21.0122, "Europe/Warsaw"),
            "Europe/Prague" to City("tz:prague", "Prague", "Prague", "Czechia", "CZ", 50.0755, 14.4378, "Europe/Prague"),
            "Europe/Dublin" to City("tz:dublin", "Dublin", "Leinster", "Ireland", "IE", 53.3498, -6.2603, "Europe/Dublin"),
            "Europe/Athens" to City("tz:athens", "Athens", "Attica", "Greece", "GR", 37.9838, 23.7275, "Europe/Athens"),
            "America/New_York" to City("tz:new_york", "New York", "New York", "United States", "US", 40.7128, -74.0060, "America/New_York"),
            "America/Chicago" to City("tz:chicago", "Chicago", "Illinois", "United States", "US", 41.8781, -87.6298, "America/Chicago"),
            "America/Denver" to City("tz:denver", "Denver", "Colorado", "United States", "US", 39.7392, -104.9903, "America/Denver"),
            "America/Los_Angeles" to City("tz:los_angeles", "Los Angeles", "California", "United States", "US", 34.0522, -118.2437, "America/Los_Angeles"),
            "America/Toronto" to City("tz:toronto", "Toronto", "Ontario", "Canada", "CA", 43.6532, -79.3832, "America/Toronto"),
            "America/Vancouver" to City("tz:vancouver", "Vancouver", "British Columbia", "Canada", "CA", 49.2827, -123.1207, "America/Vancouver"),
            "America/Mexico_City" to City("tz:mexico_city", "Mexico City", "CDMX", "Mexico", "MX", 19.4326, -99.1332, "America/Mexico_City"),
            "America/Sao_Paulo" to City("tz:sao_paulo", "São Paulo", "São Paulo", "Brazil", "BR", -23.5505, -46.6333, "America/Sao_Paulo"),
            "America/Argentina/Buenos_Aires" to City("tz:buenos_aires", "Buenos Aires", "Buenos Aires", "Argentina", "AR", -34.6037, -58.3816, "America/Argentina/Buenos_Aires"),
            "Asia/Tokyo" to City("tz:tokyo", "Tokyo", "Tokyo", "Japan", "JP", 35.6762, 139.6503, "Asia/Tokyo"),
            "Asia/Seoul" to City("tz:seoul", "Seoul", "Seoul", "South Korea", "KR", 37.5665, 126.9780, "Asia/Seoul"),
            "Asia/Shanghai" to City("tz:shanghai", "Shanghai", "Shanghai", "China", "CN", 31.2304, 121.4737, "Asia/Shanghai"),
            "Asia/Singapore" to City("tz:singapore", "Singapore", "", "Singapore", "SG", 1.3521, 103.8198, "Asia/Singapore"),
            "Asia/Kolkata" to City("tz:mumbai", "Mumbai", "Maharashtra", "India", "IN", 19.0760, 72.8777, "Asia/Kolkata"),
            "Asia/Dubai" to City("tz:dubai", "Dubai", "Dubai", "United Arab Emirates", "AE", 25.2048, 55.2708, "Asia/Dubai"),
            "Australia/Sydney" to City("tz:sydney", "Sydney", "New South Wales", "Australia", "AU", -33.8688, 151.2093, "Australia/Sydney"),
            "Pacific/Auckland" to City("tz:auckland", "Auckland", "Auckland", "New Zealand", "NZ", -36.8485, 174.7633, "Pacific/Auckland"),
        )
    }
}
