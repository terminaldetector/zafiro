package com.niki914.zafiro.repo

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.niki914.zafiro.api.util.runCatchingCancellable
import com.niki914.zafiro.app.BuildConfig
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request

internal enum class UpdateStep { Checking, Current, Available, Loading, Ready, Offline, Failed, Invalid, InstallError }

internal data class UpdateState(
    val manual: Boolean,
    val step: UpdateStep,
    val release: ZephyrRelease? = null,
    val progress: Int = 0,
    val apk: File? = null,
)

// One transfer across rotation and navigation. Never retain the Activity or auto-launch the installer.
internal object UpdateCheckHolder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val state = MutableStateFlow<UpdateState?>(null)
    val result = state.asStateFlow()
    private val writer = Mutex()
    private var job: Job? = null
    private var activeCall: Call? = null
    private var started = false
    private val client by lazy {
        SharedHttp.client.newBuilder().followSslRedirects(false)
            .readTimeout(45, TimeUnit.SECONDS).callTimeout(20, TimeUnit.MINUTES).build()
    }

    private fun call(url: String): Call {
        val request = Request.Builder().url(url).header("User-Agent", "Zephyr-Android/${BuildConfig.VERSION_NAME}")
            .header("Accept", if (url == RELEASE_FEED) "application/vnd.github+json" else "application/octet-stream")
            .build()
        return client.newCall(request).also { activeCall = it }
    }

    fun check(manual: Boolean) {
        scope.launch {
            if (!manual && started) return@launch
            started = true
            if (job?.isActive == true) {
                if (manual) state.update { it?.copy(manual = true) }
                return@launch
            }
            state.value = UpdateState(manual, UpdateStep.Checking)
            val request = call(RELEASE_FEED)
            request.timeout().timeout(20, TimeUnit.SECONDS)
            job = scope.launch {
                val check = runCatchingCancellable {
                    withContext(Dispatchers.IO) {
                        request.execute().use { response ->
                            if (!response.isSuccessful) throw IOException("Release feed unavailable")
                            newestRelease(response.body?.string() ?: throw IOException(), BuildConfig.VERSION_NAME)
                        }
                    }
                }
                val release = check.getOrNull()
                val showManual = state.value?.manual == true
                val step = when {
                    check.isFailure -> UpdateStep.Offline
                    release == null -> UpdateStep.Current
                    else -> UpdateStep.Available
                }
                state.value = if (showManual || (release != null && release.version !=
                        runCatchingCancellable { XRepo.lastNotifiedUpdateVersion() }.getOrNull())) {
                    UpdateState(state.value?.manual == true, step, release)
                } else null
            }
        }
    }

    fun dismiss() {
        val old = state.value ?: return
        state.value = null
        job?.cancel()
        activeCall?.cancel()
        if (!old.manual && old.step == UpdateStep.Available && old.release != null) {
            scope.launch(Dispatchers.IO) {
                runCatchingCancellable { XRepo.setLastNotifiedUpdateVersion(old.release.version) }
            }
        }
    }

    fun download(context: Context) {
        val app = context.applicationContext
        val current = state.value ?: return
        val release = current.release ?: return
        if (job?.isActive == true) return
        state.value = current.copy(step = UpdateStep.Loading, progress = 0)
        val request = call(release.url)
        job = scope.launch {
            val result = runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    writer.withLock {
                        fetch(app, release, request) { percent ->
                            coroutineContext.ensureActive()
                            state.update { if (it?.release == release) it.copy(progress = percent) else it }
                        }
                    }
                }
            }
            val step = when {
                result.isSuccess -> UpdateStep.Ready
                result.exceptionOrNull() is InvalidUpdate -> UpdateStep.Invalid
                else -> UpdateStep.Failed
            }
            state.update { it?.copy(step = step, apk = result.getOrNull()) }
        }
    }

    fun installFailed() {
        state.update { it?.copy(step = UpdateStep.InstallError) }
    }

    private fun fetch(app: Context, release: ZephyrRelease, request: Call, progress: (Int) -> Unit): File {
        val directory = File(app.cacheDir, "zephyr-updates")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("No cache")
        val apk = File(directory, "${release.sha256}.apk")
        directory.listFiles()?.filter { it != apk && it.isFile }?.forEach { it.delete() }
        if (apk.exists()) {
            try {
                apk.inputStream().use { verifyTransfer(it, null, release, progress) }
                verifyPackage(app, apk, release.version)
                return apk
            } catch (_: IOException) {
                apk.delete()
            }
        }
        val part = File(directory, "incoming.part")
        try {
            request.execute().use { response ->
                val url = response.request.url
                if (response.code != 200 || !url.isHttps ||
                    url.host !in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")) {
                    throw IOException("Download unavailable")
                }
                val body = response.body ?: throw IOException()
                if (body.contentLength() >= 0 && body.contentLength() != release.size) throw InvalidUpdate()
                part.outputStream().use { verifyTransfer(body.byteStream(), it, release, progress) }
            }
            if (!part.renameTo(apk)) throw IOException("Cannot save APK")
            try {
                verifyPackage(app, apk, release.version)
            } catch (error: Exception) {
                apk.delete()
                throw error
            }
            return apk
        } finally {
            part.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(context: Context, file: File, expected: String) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val incoming = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: throw InvalidUpdate()
        if (!isUpgrade(installed.identity(), incoming.identity(), expected)) throw InvalidUpdate()
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): ApkIdentity {
        val signers = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val digest = signers?.singleOrNull()?.let { signer ->
            MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
        }
        return ApkIdentity(packageName, versionName,
            if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong(), digest)
    }
}
