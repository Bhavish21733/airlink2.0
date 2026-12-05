package com.airlink.transfer.remote.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import com.airlink.transfer.data.PersistentTelemetryStore
import com.airlink.transfer.remote.auth.FirebaseAuthRepository
import com.airlink.transfer.remote.firestore.DeviceRegistryRepository
import com.airlink.transfer.remote.model.ChildCallState
import com.airlink.transfer.remote.model.RemoteRole
import com.airlink.transfer.remote.security.ChildAuthorizationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sideload-only receiver triggered on phone state changes when owner explicitly opted in to Call Log sync.
 */
class CallStateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val appContext = context.applicationContext
        val remotePrefs = appContext.getSharedPreferences("airlink_remote_prefs", Context.MODE_PRIVATE)
        if (remotePrefs.getString("device_role", null) != RemoteRole.MANAGED.wireValue) return
        if (!CallSyncBridge.isOptedIn(appContext) || !CallSyncBridge.hasPermission(appContext)) return
        if (ChildAuthorizationStore(appContext).load().remoteAccessPaused) return

        val authRepo = FirebaseAuthRepository(appContext)
        if (!authRepo.isSignedIn()) return

        val rawState = intent.getStringExtra(TelephonyManager.EXTRA_STATE).orEmpty()
        @Suppress("DEPRECATION")
        val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty().trim()
        val mappedState = when (rawState) {
            TelephonyManager.EXTRA_STATE_RINGING -> "RINGING"
            TelephonyManager.EXTRA_STATE_OFFHOOK -> "IN_CALL"
            else -> "IDLE"
        }

        val previous = PersistentTelemetryStore.loadCallState(appContext)
        val numberToSave = if (mappedState == "IDLE") {
            ""
        } else {
            incomingNumber.ifBlank { previous.number }
        }
        val callState = ChildCallState(
            state = mappedState,
            number = numberToSave,
            name = "",
            updatedAtMs = System.currentTimeMillis()
        )
        PersistentTelemetryStore.saveCallState(appContext, callState)

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (mappedState == "IDLE") {
                    delay(1_400L)
                }
                val calls = CallSyncBridge.readAndCacheRecentCalls(appContext)
                RemoteSessionService.activeInstance?.pushCallsSnapshotToPeer(calls, callState)
                DeviceRegistryRepository(appContext, authRepo).syncChildTelemetryToCloud(
                    calls = calls,
                    callState = callState,
                    callLogSupported = true,
                    callLogGranted = true
                )
            } finally {
                pendingResult.finish()
            }
        }
    }
}
