package dev.welles.musicmanager.feature.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import dev.welles.musicmanager.core.api.ApiException
import dev.welles.musicmanager.core.api.AppRelease
import dev.welles.musicmanager.core.api.MusicManagerApi
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Where the self-update stands. */
sealed interface UpdateState {
    data object Idle : UpdateState

    /** The server brings a newer app than this one. */
    data class Available(val release: AppRelease) : UpdateState

    data class Downloading(val release: AppRelease, val progress: Float) : UpdateState

    /** Handed to Android; it restarts the app when done. */
    data class Installing(val release: AppRelease) : UpdateState

    /**
     * Android wants the user to confirm (the first update, or when it does not allow updating without asking). Shown
     * at once when the app is in front; otherwise the banner offers it, as an app in the background may not open it.
     */
    data class NeedsConfirmation(val release: AppRelease, val confirm: Intent) : UpdateState

    data class Failed(val message: String) : UpdateState
}

/**
 * The app updates itself from the server: the image brings along the APK of its own commit (`/api/v1/app/apk`), and
 * a newer `versionCode` than this app's is offered. The APK is installed with [PackageInstaller]; once this app
 * installed itself, Android may update it without asking (UPDATE_PACKAGES_WITHOUT_USER_ACTION), otherwise it asks.
 */
class Updater(
    private val context: Context,
    /** Lives as long as the app: a download goes on when the screen that started it is left. */
    private val scope: CoroutineScope,
    private val api: MusicManagerApi,
    private val httpClient: OkHttpClient,
    private val currentVersionCode: Int,
    /** Debug builds have their own package and version 1: they never update to the release. */
    private val enabled: Boolean,
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)
    private val _dismissed = MutableStateFlow(prefs.getInt(KEY_DISMISSED, 0))

    /** The version whose offer was put off with "Später": the library hides the offer until a newer one comes. */
    val dismissed: StateFlow<Int> = _dismissed.asStateFlow()

    fun dismiss(release: AppRelease) {
        prefs.edit().putInt(KEY_DISMISSED, release.versionCode).apply()
        _dismissed.value = release.versionCode
    }

    /** What [release] brings over this app, newest first. */
    fun changesSinceInstalled(release: AppRelease) = release.changes.filter { it.versionCode > currentVersionCode }

    private val apkFile get() = File(context.cacheDir, "update/music-manager.apk")

    /** Asks the server for its app version; quietly stays idle when it cannot be reached. */
    suspend fun check() {
        if (!enabled || busy) return
        val release = try {
            api.info().app
        } catch (_: ApiException) {
            return
        }
        _state.value = if (release != null && release.versionCode > currentVersionCode) UpdateState.Available(release) else UpdateState.Idle
    }

    /** Android must allow this app to install apps (once, in the system settings). */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** The system page where the user allows this app to install apps. */
    fun installPermissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private val busy get() = _state.value.let { it is UpdateState.Downloading || it is UpdateState.Installing || it is UpdateState.NeedsConfirmation }

    /** Downloads and installs [release] in the background; does nothing while an update is already under way. */
    fun downloadAndInstall(release: AppRelease) {
        synchronized(this) {
            if (busy) return
            _state.value = UpdateState.Downloading(release, 0f)
        }
        scope.launch {
            try {
                download(release)
                _state.value = UpdateState.Installing(release)
                install()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // IOException from the download, SecurityException or IllegalStateException from the installer.
                apkFile.delete()
                _state.value = UpdateState.Failed(e.message ?: "Update fehlgeschlagen")
            }
        }
    }

    private suspend fun download(release: AppRelease) = withContext(Dispatchers.IO) {
        apkFile.parentFile!!.mkdirs()
        val request = Request.Builder().url(api.apkUrl()).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Download fehlgeschlagen (${response.code})")
            val total = response.body.contentLength().takeIf { it > 0 } ?: release.size
            response.body.byteStream().use { input ->
                apkFile.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (total > 0) _state.value = UpdateState.Downloading(release, (done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        }
    }

    private suspend fun install() = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            setSize(apkFile.length())
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("music-manager.apk", 0, apkFile.length()).use { out ->
                apkFile.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java)
            val pending = PendingIntent.getBroadcast(context, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pending.intentSender)
        }
    }

    /** Android asks for a confirmation: kept for the banner, in case it cannot be shown right away. */
    internal fun onConfirmationNeeded(confirm: Intent) {
        val release = (_state.value as? UpdateState.Installing)?.release ?: (_state.value as? UpdateState.NeedsConfirmation)?.release ?: return
        _state.value = UpdateState.NeedsConfirmation(release, confirm)
    }

    /** Opens Android's confirmation of the install (from the banner, with the app in front). */
    fun confirm(state: UpdateState.NeedsConfirmation) {
        _state.value = UpdateState.Installing(state.release)
        context.startActivity(Intent(state.confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal fun onResult(status: Int, message: String?) {
        // Waiting for the user's confirmation; the result comes later.
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) return
        apkFile.delete()
        // On success Android restarts the app with the new version; there is nothing more to show.
        if (status != PackageInstaller.STATUS_SUCCESS) _state.value = UpdateState.Failed(message ?: "Installation abgebrochen")
    }

    companion object {
        private const val KEY_DISMISSED = "dismissed_version"

        /** Set by the app, so the receiver reaches the one updater. */
        @Volatile
        internal var instance: Updater? = null

        fun register(updater: Updater) {
            instance = updater
        }
    }
}

/** Gets Android's answer to the install: a confirmation to show (first update), or the result. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
            Updater.instance?.onConfirmationNeeded(confirm)
            // Android may refuse it while the app is in the background; the banner then offers it.
            runCatching { context.startActivity(Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        Updater.instance?.onResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
