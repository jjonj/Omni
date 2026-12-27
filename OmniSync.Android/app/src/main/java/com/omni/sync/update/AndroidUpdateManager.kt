package com.omni.sync.update

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.google.gson.Gson
import com.omni.sync.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class AndroidUpdateInfo(
    val versionCode: Long = 0,
    val versionName: String = "development",
    val sha256: String = "",
    val size: Long = 0,
    val builtAtUtc: String = "",
    val downloadPath: String = "/api/android-update/apk"
)

enum class AndroidUpdatePhase {
    IDLE,
    CHECKING,
    CURRENT,
    AVAILABLE,
    PERMISSION_REQUIRED,
    DOWNLOADING,
    INSTALLING,
    ERROR
}

data class AndroidUpdateState(
    val phase: AndroidUpdatePhase = AndroidUpdatePhase.IDLE,
    val message: String = "Check the hub for a new Android build.",
    val progressPercent: Int? = null,
    val update: AndroidUpdateInfo? = null
)

class AndroidUpdateManager(private val context: Context) {
    private data class PendingDeployment(
        val requestId: String,
        val baseUrl: String,
        val apiKey: String,
        val info: AndroidUpdateInfo,
        val onStatus: (String, String) -> Unit
    )

    private data class ActiveInstall(
        val sessionId: Int,
        val startedAtElapsedRealtime: Long
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson = Gson()
    private val _state = MutableStateFlow(AndroidUpdateState())
    val state: StateFlow<AndroidUpdateState> = _state.asStateFlow()
    @Volatile
    private var pendingDeployment: PendingDeployment? = null
    @Volatile
    private var activeInstall: ActiveInstall? = null

    @Synchronized
    fun deployLatest(
        requestId: String,
        hubUrl: String,
        apiKey: String,
        onStatus: (String, String) -> Unit
    ) {
        if (isBusyWithUpdate()) {
            onStatus("busy", "Android updater is already processing another request.")
            return
        }

        _state.value = AndroidUpdateState(
            phase = AndroidUpdatePhase.CHECKING,
            message = "Hub requested an Android deployment..."
        )
        scope.launch {
            val baseUrl = hubUrl.substringBefore("/signalrhub").trimEnd('/')
            Log.i(TAG, "[$requestId] Native deployment started; base URL=$baseUrl")
            onStatus("checking", "Checking the active Hub for the published APK.")
            try {
                val info = requestMetadata(baseUrl, apiKey)
                val installedSha256 = sha256(File(context.applicationInfo.sourceDir))
                val installedVersionCode = packageVersionCode(
                    context.packageManager.getPackageInfo(context.packageName, 0)
                )
                Log.i(
                    TAG,
                    "[$requestId] Metadata received: version=${info.versionCode}, " +
                        "size=${info.size}, hash=${info.sha256.take(12)}...; " +
                        "installedVersion=$installedVersionCode, " +
                        "installedHash=${installedSha256.take(12)}..."
                )

                when {
                    info.versionCode > 0 && info.versionCode < installedVersionCode -> {
                        _state.value = AndroidUpdateState(
                            phase = AndroidUpdatePhase.CURRENT,
                            message = "The hub build is older than the installed app."
                        )
                        onStatus("current", "The published APK is older than the installed app.")
                    }
                    info.sha256.equals(installedSha256, ignoreCase = true) -> {
                        _state.value = AndroidUpdateState(
                            phase = AndroidUpdatePhase.CURRENT,
                            message = "This device already has the latest hub build."
                        )
                        onStatus("current", "The device already has the published APK.")
                    }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        !context.packageManager.canRequestPackageInstalls() -> {
                        pendingDeployment = PendingDeployment(
                            requestId,
                            baseUrl,
                            apiKey,
                            info,
                            onStatus
                        )
                        _state.value = AndroidUpdateState(
                            phase = AndroidUpdatePhase.PERMISSION_REQUIRED,
                            message = "Allow OmniSync to install updates; deployment will resume automatically.",
                            update = info
                        )
                        Log.w(TAG, "[$requestId] Install permission is required; opening settings.")
                        onStatus(
                            "permission_required",
                            "Android opened the install-unknown-apps permission screen."
                        )
                        openInstallPermission()
                    }
                    else -> installDeployment(
                        PendingDeployment(requestId, baseUrl, apiKey, info, onStatus)
                    )
                }
            } catch (error: Exception) {
                val message = error.message ?: "The Android deployment failed."
                Log.e(TAG, "[$requestId] Native deployment failed: $message", error)
                _state.value = AndroidUpdateState(
                    phase = AndroidUpdatePhase.ERROR,
                    message = message
                )
                onStatus("error", message)
            }
        }
    }

    @Synchronized
    fun continuePendingDeploymentIfPermitted() {
        val deployment = pendingDeployment ?: return
        if (isBusyWithUpdate()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            Log.d(TAG, "[${deployment.requestId}] Still waiting for install permission.")
            return
        }

        pendingDeployment = null
        _state.value = AndroidUpdateState(phase = AndroidUpdatePhase.DOWNLOADING, update = deployment.info)
        Log.i(TAG, "[${deployment.requestId}] Install permission granted; resuming deployment.")
        deployment.onStatus("permission_granted", "Install permission granted; resuming deployment.")
        scope.launch {
            try {
                installDeployment(deployment)
            } catch (error: Exception) {
                val message = error.message ?: "The Android deployment failed."
                Log.e(TAG, "[${deployment.requestId}] Resumed deployment failed: $message", error)
                _state.value = AndroidUpdateState(
                    phase = AndroidUpdatePhase.ERROR,
                    message = message,
                    update = deployment.info
                )
                deployment.onStatus("error", message)
            }
        }
    }

    private suspend fun installDeployment(deployment: PendingDeployment) {
        Log.i(TAG, "[${deployment.requestId}] Downloading APK from ${deployment.baseUrl}.")
        deployment.onStatus("downloading", "Downloading the APK from the active Hub connection.")
        val apk = downloadCurrentBuild(deployment.baseUrl, deployment.apiKey, deployment.info) { message ->
            deployment.onStatus("downloading", message)
        }
        deployment.onStatus("validated", "APK hash, package, version, and signer are valid.")
        deployment.onStatus("foregrounding", "Bringing OmniSync to the foreground for unattended self-update.")
        bringAppToForegroundForInstall()
        Log.i(TAG, "[${deployment.requestId}] APK validated; committing PackageInstaller session.")
        commitInstall(apk, deployment.requestId)
        deployment.onStatus("installer_started", "Android PackageInstaller accepted the APK.")
    }

    @Synchronized
    fun checkForUpdate(hubUrl: String, apiKey: String) {
        if (isBusyWithUpdate()) return

        _state.value = AndroidUpdateState(
            phase = AndroidUpdatePhase.CHECKING,
            message = "Checking the hub for a new build..."
        )
        scope.launch {
            try {
                val baseUrl = hubUrl.substringBefore("/signalrhub").trimEnd('/')
                val info = requestMetadata(baseUrl, apiKey)
                val installedSha256 = sha256(File(context.applicationInfo.sourceDir))
                val installedVersionCode = packageVersionCode(
                    context.packageManager.getPackageInfo(context.packageName, 0)
                )
                _state.value = if (info.versionCode > 0 && info.versionCode < installedVersionCode) {
                    AndroidUpdateState(
                        phase = AndroidUpdatePhase.CURRENT,
                        message = "The hub build is older than the installed app."
                    )
                } else if (info.sha256.equals(installedSha256, ignoreCase = true)) {
                    AndroidUpdateState(
                        phase = AndroidUpdatePhase.CURRENT,
                        message = "This device already has the latest hub build."
                    )
                } else {
                    AndroidUpdateState(
                        phase = AndroidUpdatePhase.AVAILABLE,
                        message = "Build ${info.versionName} is ready (${formatSize(info.size)}).",
                        update = info
                    )
                }
            } catch (error: Exception) {
                _state.value = AndroidUpdateState(
                    phase = AndroidUpdatePhase.ERROR,
                    message = error.message ?: "Could not check for an Android update."
                )
            }
        }
    }

    @Synchronized
    fun installAvailableUpdate(hubUrl: String, apiKey: String) {
        if (isBusyWithUpdate()) return
        val info = _state.value.update ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            _state.value = AndroidUpdateState(
                phase = AndroidUpdatePhase.PERMISSION_REQUIRED,
                message = "Allow OmniSync to install updates, then tap Continue install.",
                update = info
            )
            openInstallPermission()
            return
        }

        pendingDeployment = null
        _state.value = AndroidUpdateState(phase = AndroidUpdatePhase.DOWNLOADING, update = info)
        scope.launch {
            try {
                val baseUrl = hubUrl.substringBefore("/signalrhub").trimEnd('/')
                val apk = downloadCurrentBuild(baseUrl, apiKey, info)
                commitInstall(apk)
            } catch (error: Exception) {
                _state.value = AndroidUpdateState(
                    phase = AndroidUpdatePhase.ERROR,
                    message = error.message ?: "The Android update failed.",
                    update = info
                )
            }
        }
    }

    fun openInstallPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun handleInstallStatus(status: Int, message: String?) {
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            activeInstall = null
        }
        _state.value = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> AndroidUpdateState(
                phase = AndroidUpdatePhase.INSTALLING,
                message = "Approve the Android system update prompt."
            )
            PackageInstaller.STATUS_SUCCESS -> AndroidUpdateState(
                phase = AndroidUpdatePhase.CURRENT,
                message = "Android update installed."
            )
            else -> AndroidUpdateState(
                phase = AndroidUpdatePhase.ERROR,
                message = message ?: "Android rejected the update (status $status)."
            )
        }
    }

    private fun requestMetadata(baseUrl: String, apiKey: String): AndroidUpdateInfo {
        Log.d(TAG, "Requesting Android update metadata from $baseUrl.")
        val connection = openConnection("$baseUrl/api/android-update", apiKey)
        try {
            ensureSuccess(connection, "check for updates")
            return connection.inputStream.bufferedReader().use { reader ->
                gson.fromJson(reader, AndroidUpdateInfo::class.java)
            }
        } finally {
            connection.disconnect()
        }
    }

    /** The PC published another build while this one was downloading. */
    private class BuildChangedException(message: String) : IllegalStateException(message)

    /** Downloads and validates the hub's build. When a newer one replaces it meanwhile, that one is
     * fetched instead, so the user never has to check again by hand. */
    private suspend fun downloadCurrentBuild(
        baseUrl: String,
        apiKey: String,
        info: AndroidUpdateInfo,
        onRetry: (String) -> Unit = {}
    ): File {
        var current = info
        var attempt = 1
        while (true) {
            try {
                val apk = downloadApk(baseUrl, apiKey, current, onRetry)
                validateApk(apk, current)
                return apk
            } catch (error: BuildChangedException) {
                if (attempt >= MAX_BUILD_CHANGES) throw error
                val message = "The PC published a newer build; getting that one instead."
                Log.w(TAG, message, error)
                _state.value = AndroidUpdateState(
                    phase = AndroidUpdatePhase.DOWNLOADING, message = message, update = current)
                onRetry(message)
                // Give a build that is still being written time to finish.
                delay(attempt * 5_000L)
                attempt++
                current = runCatching { requestMetadata(baseUrl, apiKey) }.getOrDefault(current)
            }
        }
    }

    private suspend fun downloadApk(
        baseUrl: String,
        apiKey: String,
        info: AndroidUpdateInfo,
        onRetry: (String) -> Unit = {}
    ): File {
        require(info.size > 0 && info.sha256.matches(Regex("[a-fA-F0-9]{64}"))) {
            "Invalid APK metadata. Check for updates again."
        }
        val updateDirectory = File(context.cacheDir, "apk-updates").apply { mkdirs() }
        // A partial download belongs to exactly one published hash. Never append a different build.
        val temporaryApk = File(updateDirectory, "${info.sha256.lowercase()}.apk.part")
        val finalApk = File(updateDirectory, "omnisync-update.apk")
        updateDirectory.listFiles()?.filter { it.name.endsWith(".apk.part") && it != temporaryApk }
            ?.forEach { it.delete() }
        if (temporaryApk.length() > info.size) temporaryApk.delete()

        fun progress(message: String) {
            _state.value = AndroidUpdateState(
                phase = AndroidUpdatePhase.DOWNLOADING,
                message = message,
                progressPercent = ((temporaryApk.length() * 100) / info.size).toInt().coerceIn(0, 100),
                update = info
            )
        }

        var failures = 0
        var restartedAfterMismatch = false
        while (true) {
            val offset = temporaryApk.length()
            progress(if (offset > 0) "Resuming Android update..." else "Downloading Android update...")
            if (offset < info.size) {
                try {
                    downloadRemaining(baseUrl, apiKey, info, temporaryApk, offset) {
                        progress("Downloading Android update...")
                    }
                } catch (error: IOException) {
                    failures++
                    if (failures > MAX_DOWNLOAD_RETRIES) {
                        throw IOException("Update interrupted. Progress saved; check for updates and install again to resume.", error)
                    }
                    val waitSeconds = 1 shl (failures - 1)
                    val message = "Download interrupted at ${formatSize(temporaryApk.length())}; retrying in ${waitSeconds}s ($failures/$MAX_DOWNLOAD_RETRIES)."
                    Log.w(TAG, message, error)
                    progress(message)
                    onRetry(message)
                    delay(waitSeconds * 1000L)
                    continue
                }
            }

            // A new build may have replaced the server file during an interrupted transfer.
            // Verify before reuse/finalization; retry from scratch once if a partial was stale.
            if (!sha256(temporaryApk).equals(info.sha256, ignoreCase = true)) {
                temporaryApk.delete()
                if (offset > 0 && !restartedAfterMismatch) {
                    restartedAfterMismatch = true
                    Log.w(TAG, "Resumed APK hash mismatch; restarting once.")
                    continue
                }
                throw BuildChangedException("APK changed or is corrupt. Check for updates again.")
            }
            if (finalApk.exists()) finalApk.delete()
            if (!temporaryApk.renameTo(finalApk)) {
                throw IllegalStateException("Could not finalize the downloaded APK.")
            }
            Log.i(TAG, "Downloaded ${finalApk.length()} bytes.")
            return finalApk
        }
    }

    private fun downloadRemaining(
        baseUrl: String,
        apiKey: String,
        info: AndroidUpdateInfo,
        file: File,
        offset: Long,
        onProgress: () -> Unit
    ) {
        val connection = openConnection("$baseUrl${info.downloadPath}", apiKey)
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
        try {
            val status = connection.responseCode
            if (status == 408 || status == 429 || status in 500..599) {
                throw IOException("Temporary HTTP $status while downloading APK.")
            }
            if (status == 416) {
                file.delete()
                throw BuildChangedException("APK size changed. Check for updates again.")
            }
            val append = when (status) {
                HttpURLConnection.HTTP_PARTIAL -> {
                    val expected = "bytes $offset-${info.size - 1}/${info.size}"
                    if (connection.getHeaderField("Content-Range") != expected) {
                        file.delete()
                        throw BuildChangedException("APK range changed. Check for updates again.")
                    }
                    true
                }
                HttpURLConnection.HTTP_OK -> false // A server ignoring Range must replace, not append.
                else -> throw IllegalStateException("Could not download the update: HTTP $status.")
            }
            val start = if (append) offset else 0L
            val contentLength = connection.contentLengthLong
            if (contentLength >= 0 && contentLength != info.size - start) {
                file.delete()
                throw BuildChangedException("APK size changed. Check for updates again.")
            }
            FileOutputStream(file, append).use { output ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var downloaded = start
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count.toLong() > info.size - downloaded) {
                            throw BuildChangedException("APK exceeded its advertised size. Check for updates again.")
                        }
                        output.write(buffer, 0, count)
                        downloaded += count
                        onProgress()
                    }
                    if (downloaded != info.size) throw IOException("Incomplete APK transfer.")
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun validateApk(apk: File, info: AndroidUpdateInfo) {
        if (!sha256(apk).equals(info.sha256, ignoreCase = true)) {
            apk.delete()
            throw SecurityException("The downloaded APK hash does not match the hub metadata.")
        }

        val packageManager = context.packageManager
        val signingFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archiveInfo = packageManager.getPackageArchiveInfo(
            apk.absolutePath,
            signingFlags
        ) ?: throw SecurityException("The downloaded file is not a readable APK.")
        if (archiveInfo.packageName != context.packageName) {
            throw SecurityException("The downloaded APK belongs to a different application.")
        }
        if (info.versionCode > 0 && packageVersionCode(archiveInfo) != info.versionCode) {
            // The hash above already proves this is the published file; only its label is off.
            Log.w(TAG, "Hub labels this APK ${info.versionCode}, but it is ${packageVersionCode(archiveInfo)}.")
        }

        val installedInfo = packageManager.getPackageInfo(
            context.packageName,
            signingFlags
        )
        if (signerDigests(archiveInfo).intersect(signerDigests(installedInfo)).isEmpty()) {
            throw SecurityException("The downloaded APK is not signed by the installed app signer.")
        }
        Log.i(TAG, "APK validation completed successfully.")
    }

    private fun isBusyWithUpdate(): Boolean {
        val phase = _state.value.phase
        if (phase == AndroidUpdatePhase.CHECKING || phase == AndroidUpdatePhase.DOWNLOADING) {
            return true
        }
        if (phase != AndroidUpdatePhase.INSTALLING) return false

        val install = activeInstall
        if (install == null) {
            _state.value = AndroidUpdateState()
            return false
        }

        val installer = context.packageManager.packageInstaller
        val sessionInfo = runCatching { installer.getSessionInfo(install.sessionId) }.getOrNull()
        if (sessionInfo == null) {
            Log.w(TAG, "Install session ${install.sessionId} disappeared; clearing stale updater state.")
            activeInstall = null
            _state.value = AndroidUpdateState()
            return false
        }

        val ageMs = SystemClock.elapsedRealtime() - install.startedAtElapsedRealtime
        if (ageMs >= STALE_INSTALL_TIMEOUT_MS) {
            Log.w(
                TAG,
                "Install session ${install.sessionId} is stale after ${ageMs}ms " +
                    "(active=${sessionInfo.isActive}); abandoning it so deployment can retry."
            )
            runCatching { installer.abandonSession(install.sessionId) }
                .onFailure { Log.w(TAG, "Could not abandon stale install session ${install.sessionId}.", it) }
            activeInstall = null
            _state.value = AndroidUpdateState(
                phase = AndroidUpdatePhase.ERROR,
                message = "Previous Android install session timed out; retrying is allowed."
            )
            return false
        }

        return true
    }

    private suspend fun bringAppToForegroundForInstall() {
        if (isAppInForeground()) return

        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val movedExistingTask = runCatching {
            activityManager.appTasks.firstOrNull()?.let { task ->
                task.moveToFront()
                true
            } ?: false
        }.onFailure {
            Log.w(TAG, "Could not bring the existing OmniSync task to the foreground.", it)
        }.getOrDefault(false)

        if (!movedExistingTask) {
            runCatching {
                context.startActivity(
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                )
            }.onFailure {
                Log.w(TAG, "Could not launch OmniSync before self-update.", it)
            }
        }

        repeat(20) {
            if (isAppInForeground()) {
                Log.i(TAG, "OmniSync is foreground before PackageInstaller commit.")
                return
            }
            delay(100)
        }
        Log.w(TAG, "OmniSync did not reach foreground before PackageInstaller commit; continuing anyway.")
    }

    private fun isAppInForeground(): Boolean {
        val processInfo = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(processInfo)
        return processInfo.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun commitInstall(apk: File, deploymentRequestId: String? = null) {
        _state.value = AndroidUpdateState(
            phase = AndroidUpdatePhase.INSTALLING,
            message = "Handing the update to Android..."
        )
        val installer = context.packageManager.packageInstaller
        val parameters = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(parameters)
        activeInstall = ActiveInstall(sessionId, SystemClock.elapsedRealtime())
        try {
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val callbackIntent = Intent(context, AndroidUpdateReceiver::class.java).apply {
                    action = AndroidUpdateReceiver.ACTION_INSTALL_STATUS
                    deploymentRequestId?.let {
                        putExtra(AndroidUpdateReceiver.EXTRA_DEPLOYMENT_REQUEST_ID, it)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val callback = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
                Log.i(TAG, "Committing PackageInstaller session $sessionId.")
                session.commit(callback.intentSender)
            }
        } catch (error: Exception) {
            activeInstall = null
            runCatching { installer.abandonSession(sessionId) }
            throw error
        } finally {
            apk.delete()
        }
    }

    private fun openConnection(url: String, apiKey: String): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 60_000
            setRequestProperty("X-Omni-Api-Key", apiKey)
        }
    }

    private fun ensureSuccess(connection: HttpURLConnection, action: String) {
        if (connection.responseCode in 200..299) return
        val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }
        throw IllegalStateException(
            "Could not $action: HTTP ${connection.responseCode}" +
                if (detail.isNullOrBlank()) "." else " - $detail"
        )
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun signerDigests(packageInfo: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = packageInfo.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            packageInfo.signatures
        }
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun packageVersionCode(packageInfo: PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            packageInfo.versionCode.toLong()
        }
    }

    private fun formatSize(bytes: Long): String {
        return if (bytes >= 1024 * 1024) {
            "%.1f MB".format(bytes.toDouble() / (1024 * 1024))
        } else {
            "%.0f KB".format(bytes.toDouble() / 1024)
        }
    }

    companion object {
        private const val TAG = "AndroidUpdateManager"
        private const val STALE_INSTALL_TIMEOUT_MS = 120_000L
        private const val MAX_DOWNLOAD_RETRIES = 5
        private const val MAX_BUILD_CHANGES = 6
    }
}
