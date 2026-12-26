package io.github.brunoalumn.skysplit.data.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import io.github.brunoalumn.skysplit.BuildConfig
import io.github.brunoalumn.skysplit.core.model.UpdateState
import io.github.brunoalumn.skysplit.core.updater.ReleaseAsset
import io.github.brunoalumn.skysplit.core.updater.ReleaseCheck
import io.github.brunoalumn.skysplit.data.network.HostAllowlist
import io.github.brunoalumn.skysplit.data.network.HttpRetryPolicy
import io.github.brunoalumn.skysplit.data.network.HttpStatusException
import io.github.brunoalumn.skysplit.data.network.RedirectSecurityException
import io.github.brunoalumn.skysplit.data.network.RetryAfterParser
import io.github.brunoalumn.skysplit.data.network.SecretRedactor
import io.github.brunoalumn.skysplit.data.network.SkysplitHttp
import io.github.brunoalumn.skysplit.data.network.ValidatedHttp
import io.github.brunoalumn.skysplit.data.store.AppStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * GitHub Releases 1-button OTA updater:
 * - Queries `/repos/Bruno-Alumn/Skysplit/releases/latest` (24h auto-check throttle unless manual).
 * - Selects best ABI-matched APK via [ReleaseCheck.selectBestApk].
 * - Streams APK to `cacheDir/updates/` with live byte progress.
 * - Verifies SHA-256 digest and `PackageManager.getPackageArchiveInfo` (`packageName` & `versionCode`)
 *   before launching Android's package installer via [FileProvider].
 */
class AppUpdater(
    private val context: Context,
    private val appStore: AppStore,
    private val httpClient: OkHttpClient = SkysplitHttp.client,
    private val currentVersionName: String = BuildConfig.VERSION_NAME,
    private val currentVersionCode: Long = BuildConfig.VERSION_CODE.toLong(),
    private val supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
    private val retryPolicy: HttpRetryPolicy = HttpRetryPolicy.DEFAULT,
) {
    private val safeHttpClient: OkHttpClient = ValidatedHttp.noRedirectClient(httpClient)
    private val rateLimitedUntilMillis = AtomicLong(0L)
    private val _updateState = MutableStateFlow(UpdateState())
    val updateState: StateFlow<UpdateState> = _updateState.asStateFlow()

    private var selectedAsset: ReleaseAsset? = null

    suspend fun checkForUpdates(
        manual: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (_updateState.value.isChecking || _updateState.value.isDownloading) return

        val persisted = appStore.readSettings()
        if (!manual && !ReleaseCheck.isCheckDue(persisted.lastUpdateCheckMillis, nowMillis, AUTO_CHECK_INTERVAL_MILLIS)) {
            _updateState.update { it.copy(lastCheckedMillis = persisted.lastUpdateCheckMillis) }
            return
        }
        if (nowMillis < rateLimitedUntilMillis.get()) {
            if (manual) {
                _updateState.update { it.copy(errorMessage = "GitHub update check rate limited. Try again shortly.") }
            }
            return
        }

        _updateState.update {
            it.copy(
                isChecking = true,
                errorMessage = null,
            )
        }

        try {
            val body = withContext(Dispatchers.IO) {
                retryPolicy.execute {
                    ValidatedHttp.getString(
                        client = safeHttpClient,
                        url = LATEST_RELEASE_URL,
                        allowlist = HostAllowlist.GITHUB_API,
                        redirectAllowlist = HostAllowlist.GITHUB_API,
                        headers = mapOf("Accept" to "application/vnd.github+json"),
                        maxBytes = MAX_RELEASE_METADATA_BYTES,
                    )
                }
            }
            val parsed = ReleaseCheck.parseLatestRelease(body)
                ?: throw IOException("Could not parse release metadata")

            appStore.updateSettings { it.copy(lastUpdateCheckMillis = nowMillis) }

            if (!ReleaseCheck.isNewer(currentVersionName, parsed.version)) {
                selectedAsset = null
                _updateState.update {
                    it.copy(
                        isChecking = false,
                        availableVersion = null,
                        releaseNotes = null,
                        downloadUrl = null,
                        readyApkPath = null,
                        errorMessage = null,
                        lastCheckedMillis = nowMillis,
                    )
                }
                return
            }

            val bestApk = ReleaseCheck.selectBestApk(parsed, supportedAbis)
            if (bestApk == null || !isAllowedDownloadUrl(bestApk.downloadUrl)) {
                selectedAsset = null
                _updateState.update {
                    it.copy(
                        isChecking = false,
                        availableVersion = parsed.version,
                        releaseNotes = parsed.releaseNotes,
                        downloadUrl = null,
                        readyApkPath = null,
                        errorMessage = if (bestApk == null) {
                            "No compatible APK found for this device"
                        } else {
                            "Update download host is not trusted"
                        },
                        lastCheckedMillis = nowMillis,
                    )
                }
                return
            }

            selectedAsset = bestApk
            _updateState.update {
                it.copy(
                    isChecking = false,
                    availableVersion = parsed.version,
                    releaseNotes = parsed.releaseNotes,
                    downloadUrl = bestApk.downloadUrl,
                    readyApkPath = null,
                    errorMessage = null,
                    lastCheckedMillis = nowMillis,
                )
            }
        } catch (ce: CancellationException) {
            _updateState.update { it.copy(isChecking = false) }
            throw ce
        } catch (e: HttpStatusException) {
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(e.retryAfterHeader, nowMillis)
            }
            _updateState.update {
                it.copy(
                    isChecking = false,
                    errorMessage = if (manual) {
                        when (e.code) {
                            429 -> "GitHub update check rate limited. Try again shortly."
                            in 500..599 -> "GitHub Releases temporarily unavailable (HTTP ${e.code})"
                            else -> "Update check failed (HTTP ${e.code})"
                        }
                    } else {
                        null
                    },
                )
            }
        } catch (_: RedirectSecurityException) {
            _updateState.update {
                it.copy(
                    isChecking = false,
                    errorMessage = if (manual) "Blocked untrusted update redirect" else null,
                )
            }
        } catch (e: Exception) {
            _updateState.update {
                it.copy(
                    isChecking = false,
                    errorMessage = if (manual) {
                        SecretRedactor.sanitizeErrorMessage(e.message, fallback = "Update check failed")
                    } else {
                        null
                    },
                )
            }
        }
    }

    suspend fun downloadUpdate() {
        val current = _updateState.value
        val downloadUrl = current.downloadUrl ?: return
        if (current.isDownloading) return
        if (!isAllowedDownloadUrl(downloadUrl)) {
            _updateState.update { it.copy(errorMessage = "Update download host is not trusted") }
            return
        }

        val asset = selectedAsset
        val updatesDir = File(context.cacheDir, "updates")
        val targetFile = File(updatesDir, sanitizedApkName(asset?.name, current.availableVersion))
        val tempFile = File(updatesDir, "${targetFile.name}.part")

        _updateState.update {
            it.copy(
                isDownloading = true,
                downloadProgress = 0f,
                readyApkPath = null,
                errorMessage = null,
            )
        }

        try {
            val verifiedFile = withContext(Dispatchers.IO) {
                if (!updatesDir.exists()) updatesDir.mkdirs()
                cleanStaleUpdates(updatesDir, keepName = null)

                val actualSha256 = retryPolicy.execute {
                    tempFile.delete()
                    ValidatedHttp.executeValidatedStream(
                        client = safeHttpClient,
                        url = downloadUrl,
                        allowlist = HostAllowlist.GITHUB_RELEASE_DOWNLOAD,
                        redirectAllowlist = HostAllowlist.GITHUB_RELEASE_DOWNLOAD,
                    ) { response ->
                        val body = response.body
                        val totalBytes = body.contentLength().takeIf { it > 0L } ?: (asset?.sizeBytes ?: -1L)
                        val digest = MessageDigest.getInstance("SHA-256")
                        var downloaded = 0L
                        var lastReportedProgress = -1f

                        body.byteStream().use { input ->
                            FileOutputStream(tempFile).use { output ->
                                val buffer = ByteArray(16 * 1024)
                                while (true) {
                                    ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    downloaded += read
                                    if (downloaded > MAX_APK_BYTES) {
                                        throw IOException("Downloaded APK exceeds maximum allowed size")
                                    }
                                    output.write(buffer, 0, read)
                                    digest.update(buffer, 0, read)
                                    if (totalBytes > 0L) {
                                        val progress = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                        if (lastReportedProgress < 0f || abs(progress - lastReportedProgress) >= 0.02f || progress >= 1f) {
                                            lastReportedProgress = progress
                                            _updateState.update { it.copy(downloadProgress = progress) }
                                        }
                                    }
                                }
                                output.flush()
                            }
                        }
                        bytesToHex(digest.digest())
                    }
                }

                // 1. Verify SHA-256 digest if published in release metadata.
                val expectedSha256 = ReleaseCheck.extractSha256(asset?.digest)
                if (expectedSha256 != null && !actualSha256.equals(expectedSha256, ignoreCase = true)) {
                    tempFile.delete()
                    throw IOException("APK checksum verification failed")
                }

                if (!tempFile.renameTo(targetFile)) {
                    targetFile.delete()
                    if (!tempFile.renameTo(targetFile)) {
                        tempFile.delete()
                        throw IOException("Could not save downloaded APK")
                    }
                }

                // 2. Verify APK archive packageName and versionCode before installing.
                val archiveInfo = readPackageArchiveInfo(targetFile)
                val verificationError = validateApkArchive(
                    archivePackageName = archiveInfo?.packageName,
                    archiveVersionCode = archiveInfo?.let { PackageInfoCompat.getLongVersionCode(it) },
                    expectedPackageName = context.packageName,
                    currentVersionCode = currentVersionCode,
                )
                if (verificationError != null) {
                    targetFile.delete()
                    throw IOException(verificationError)
                }

                targetFile
            }

            _updateState.update {
                it.copy(
                    isDownloading = false,
                    downloadProgress = 1f,
                    readyApkPath = verifiedFile.absolutePath,
                    errorMessage = null,
                )
            }
            installReadyUpdate()
        } catch (ce: CancellationException) {
            tempFile.delete()
            _updateState.update { it.copy(isDownloading = false, downloadProgress = 0f) }
            throw ce
        } catch (_: RedirectSecurityException) {
            tempFile.delete()
            _updateState.update {
                it.copy(
                    isDownloading = false,
                    downloadProgress = 0f,
                    readyApkPath = null,
                    errorMessage = "Blocked untrusted download redirect",
                )
            }
        } catch (e: HttpStatusException) {
            tempFile.delete()
            if (e.code == 429 || (e.code == 503 && !e.retryAfterHeader.isNullOrBlank())) {
                recordRateLimit(e.retryAfterHeader, System.currentTimeMillis())
            }
            _updateState.update {
                it.copy(
                    isDownloading = false,
                    downloadProgress = 0f,
                    readyApkPath = null,
                    errorMessage = "Download failed (HTTP ${e.code})",
                )
            }
        } catch (e: Exception) {
            tempFile.delete()
            _updateState.update {
                it.copy(
                    isDownloading = false,
                    downloadProgress = 0f,
                    readyApkPath = null,
                    errorMessage = SecretRedactor.sanitizeErrorMessage(e.message, fallback = "Download failed"),
                )
            }
        }
    }

    private fun recordRateLimit(retryAfterHeader: String?, nowMillis: Long) {
        val delay = RetryAfterParser.resolveCooldownMillis(
            header = retryAfterHeader,
            nowMillis = nowMillis,
            defaultMillis = DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS,
            minMillis = MIN_RATE_LIMIT_COOLDOWN_MILLIS,
            maxMillis = MAX_RATE_LIMIT_COOLDOWN_MILLIS,
        )
        val until = nowMillis + delay
        while (true) {
            val prev = rateLimitedUntilMillis.get()
            if (until <= prev) break
            if (rateLimitedUntilMillis.compareAndSet(prev, until)) break
        }
    }

    fun installReadyUpdate() {
        val path = _updateState.value.readyApkPath ?: return
        val file = File(path)
        if (!file.isFile) {
            _updateState.update {
                it.copy(
                    readyApkPath = null,
                    errorMessage = "Downloaded APK no longer exists",
                )
            }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            _updateState.update {
                it.copy(
                    errorMessage = SecretRedactor.sanitizeErrorMessage(
                        e.message,
                        fallback = "Could not open package installer",
                    ),
                )
            }
        }
    }

    private fun readPackageArchiveInfo(file: File): PackageInfo? {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(file.absolutePath, 0)
        }
    }

    private fun cleanStaleUpdates(dir: File, keepName: String?) {
        val files = dir.listFiles() ?: return
        for (file in files) {
            if (file.isFile && file.name != keepName) {
                file.delete()
            }
        }
    }

    companion object {
        const val AUTO_CHECK_INTERVAL_MILLIS: Long = 24L * 3_600_000L
        const val LATEST_RELEASE_URL: String =
            "https://api.github.com/repos/${BuildConfig.GITHUB_ORG}/${BuildConfig.GITHUB_REPO}/releases/latest"
        private const val APK_MIME_TYPE: String = "application/vnd.android.package-archive"
        private const val MAX_APK_BYTES: Long = 150L * 1024L * 1024L
        private const val MAX_RELEASE_METADATA_BYTES: Long = 2L * 1024L * 1024L
        private const val DEFAULT_RATE_LIMIT_COOLDOWN_MILLIS: Long = 60_000L
        private const val MIN_RATE_LIMIT_COOLDOWN_MILLIS: Long = 15_000L
        private const val MAX_RATE_LIMIT_COOLDOWN_MILLIS: Long = 10L * 60_000L

        internal fun isAllowedDownloadUrl(url: String): Boolean =
            runCatching { ValidatedHttp.validateUrl(url, HostAllowlist.GITHUB_RELEASE_DOWNLOAD) }.isSuccess

        internal fun validateApkArchive(
            archivePackageName: String?,
            archiveVersionCode: Long?,
            expectedPackageName: String,
            currentVersionCode: Long,
        ): String? {
            if (archivePackageName.isNullOrBlank() || archiveVersionCode == null) {
                return "Invalid APK package archive"
            }
            if (archivePackageName != expectedPackageName) {
                return "APK package mismatch ($archivePackageName)"
            }
            if (archiveVersionCode <= currentVersionCode) {
                return "APK version is not newer than installed build"
            }
            return null
        }

        internal fun sanitizedApkName(assetName: String?, version: String?): String {
            val base = assetName?.substringAfterLast('/')?.takeIf { it.endsWith(".apk", ignoreCase = true) }
                ?: "skysplit-${version ?: "update"}.apk"
            return buildString(base.length) {
                for (ch in base) {
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == '_') {
                        append(ch)
                    } else {
                        append('_')
                    }
                }
            }
        }

        internal fun bytesToHex(bytes: ByteArray): String {
            val digits = "0123456789abcdef"
            val chars = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val b = bytes[i].toInt() and 0xFF
                chars[i * 2] = digits[b ushr 4]
                chars[i * 2 + 1] = digits[b and 0x0F]
            }
            return String(chars)
        }
    }
}
