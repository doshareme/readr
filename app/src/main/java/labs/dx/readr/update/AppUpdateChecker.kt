package labs.dx.readr.update

import android.app.Activity
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Checks Google Play for a newer Readr with the Play In-App Updates API.
 *
 * - Updates published with in-app update priority 4–5, or waiting [ImmediateAfterDays] days or
 *   more, use the full-screen (immediate) flow.
 * - Other updates download in the background (flexible flow); when the download finishes,
 *   [updateReady] turns true so the UI can offer a restart, which calls [completeUpdate].
 *
 * Only works for builds installed from Google Play (including internal testing tracks);
 * elsewhere the check fails quietly.
 */
class AppUpdateChecker(private val activity: ComponentActivity) : DefaultLifecycleObserver {
    private val manager: AppUpdateManager = AppUpdateManagerFactory.create(activity)
    private val launcher: ActivityResultLauncher<IntentSenderRequest> =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) {
                Log.i(Tag, "Update flow ended without updating (result ${result.resultCode})")
            }
        }

    private val _updateReady = MutableStateFlow(false)

    /** True once a flexible update has downloaded and needs a restart to install. */
    val updateReady: StateFlow<Boolean> = _updateReady.asStateFlow()

    /** Offer an optional update once per app session, so declining isn't asked again on every resume. */
    private var offeredFlexibleUpdate = false

    private val installListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED) _updateReady.value = true
    }

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        manager.registerListener(installListener)
    }

    override fun onResume(owner: LifecycleOwner) {
        manager.appUpdateInfo
            .addOnSuccessListener(::handle)
            .addOnFailureListener { Log.i(Tag, "Update check unavailable: ${it.message}") }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        manager.unregisterListener(installListener)
    }

    /** Installs a downloaded flexible update; the app restarts. */
    fun completeUpdate() {
        manager.completeUpdate()
    }

    private fun handle(info: AppUpdateInfo) {
        if (info.installStatus() == InstallStatus.DOWNLOADED) {
            _updateReady.value = true
            return
        }
        when (info.updateAvailability()) {
            // An immediate update was interrupted: resume it.
            UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS -> start(info, AppUpdateType.IMMEDIATE)
            UpdateAvailability.UPDATE_AVAILABLE -> {
                val urgent = info.updatePriority() >= UrgentPriority ||
                    (info.clientVersionStalenessDays() ?: 0) >= ImmediateAfterDays
                when {
                    urgent && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> start(info, AppUpdateType.IMMEDIATE)
                    !offeredFlexibleUpdate && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> {
                        offeredFlexibleUpdate = true
                        start(info, AppUpdateType.FLEXIBLE)
                    }
                }
            }
            else -> Unit
        }
    }

    private fun start(info: AppUpdateInfo, type: Int) {
        runCatching {
            manager.startUpdateFlowForResult(info, launcher, AppUpdateOptions.newBuilder(type).build())
        }.onFailure { Log.w(Tag, "Unable to start update flow", it) }
    }

    private companion object {
        const val Tag = "AppUpdateChecker"
        const val UrgentPriority = 4
        const val ImmediateAfterDays = 14
    }
}
