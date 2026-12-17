package com.netcompss.walight.service

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.netcompss.walight.WaLightApplication
import com.netcompss.walight.call.WaCallAudioEngine
import com.netcompss.walight.model.WaCallDirection
import com.netcompss.walight.model.WaCallPhase
import com.netcompss.walight.model.WaCallState
import com.netcompss.walight.web.WaWebController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps a voice call alive, manages ringing vibration,
 * and drives the full-duplex WaCallAudioEngine when audio is active.
 */
class WaCallService : Service() {

    companion object {
        private const val TAG = "WaCallService"
        const val ACTION_SYNC = "com.netcompss.walight.action.CALL_SYNC"
        const val ACTION_ANSWER = "com.netcompss.walight.action.CALL_ANSWER"
        const val ACTION_REJECT = "com.netcompss.walight.action.CALL_REJECT"
        const val ACTION_HANGUP = "com.netcompss.walight.action.CALL_HANGUP"
        const val ACTION_TOGGLE_SPEAKER = "com.netcompss.walight.action.CALL_TOGGLE_SPEAKER"
        const val EXTRA_SPEAKER_ENABLED = "extra_speaker_enabled"

        fun sync(context: Context) {
            val intent = Intent(context, WaCallService::class.java).apply {
                action = ACTION_SYNC
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (t: Throwable) {
                Log.w(TAG, "startForegroundService failed: ${t.message}")
            }
        }

        fun setSpeaker(context: Context, enabled: Boolean) {
            val intent = Intent(context, WaCallService::class.java).apply {
                action = ACTION_TOGGLE_SPEAKER
                putExtra(EXTRA_SPEAKER_ENABLED, enabled)
            }
            runCatching { context.startService(intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, WaCallService::class.java)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: WaWebController
    private lateinit var audioEngine: WaCallAudioEngine
    private var wakeLock: PowerManager.WakeLock? = null
    private var isVibrating = false
    private var isForegroundWithMic = false

    override fun onCreate() {
        super.onCreate()
        WaNotificationHelper.ensureChannels(this)
        controller = (application as WaLightApplication).waController
        audioEngine = WaCallAudioEngine(this)

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WaLight::VoiceCall").apply {
            setReferenceCounted(false)
            acquire(30 * 60 * 1000L) // safety cap 30 min per call
        }

        promoteToForeground(controller.callState.value)

        scope.launch {
            controller.callState.collect { state ->
                onCallStateChanged(state)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ANSWER -> {
                controller.answerCall()
            }
            ACTION_REJECT -> {
                controller.rejectCall()
            }
            ACTION_HANGUP -> {
                controller.hangupCall()
            }
            ACTION_TOGGLE_SPEAKER -> {
                val enabled = intent.getBooleanExtra(EXTRA_SPEAKER_ENABLED, true)
                audioEngine.setSpeakerEnabled(enabled)
                controller.setSpeakerState(enabled)
            }
            else -> {
                onCallStateChanged(controller.callState.value)
            }
        }
        return START_NOT_STICKY
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun promoteToForeground(state: WaCallState) {
        val notification = WaNotificationHelper.buildCallNotification(this, state)
        val wantMic = hasRecordAudioPermission() && (
            state.phase == WaCallPhase.CALLING ||
                state.phase == WaCallPhase.CONNECTING ||
                state.phase == WaCallPhase.ACTIVE
            )
        val fgsType = if (wantMic) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        try {
            startForeground(WaNotificationHelper.CALL_NOTIFICATION_ID, notification, fgsType)
            isForegroundWithMic = wantMic
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground failed (type=$fgsType): ${t.message}")
            if (wantMic) {
                runCatching {
                    startForeground(
                        WaNotificationHelper.CALL_NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                }
                isForegroundWithMic = false
            }
        }
    }

    private fun onCallStateChanged(state: WaCallState) {
        audioEngine.setMuted(state.isMuted)

        when (state.phase) {
            WaCallPhase.RINGING -> {
                audioEngine.stop()
                if (state.direction == WaCallDirection.INCOMING) {
                    startRingingVibration()
                }
                promoteToForeground(state)
            }
            WaCallPhase.CALLING -> {
                stopRingingVibration()
                promoteToForeground(state)
            }
            WaCallPhase.CONNECTING, WaCallPhase.ACTIVE -> {
                stopRingingVibration()
                if (!isForegroundWithMic && hasRecordAudioPermission()) {
                    promoteToForeground(state)
                } else {
                    promoteToForeground(state)
                }
                if (hasRecordAudioPermission() && !audioEngine.isRunning()) {
                    audioEngine.start(state.audioPort, state.sampleRate, state.frameSamples)
                }
            }
            WaCallPhase.ENDED, WaCallPhase.IDLE -> {
                stopRingingVibration()
                audioEngine.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun startRingingVibration() {
        if (isVibrating) return
        val vibrator = getVibrator() ?: return
        if (!vibrator.hasVibrator()) return
        isVibrating = true
        val pattern = longArrayOf(0, 600, 900)
        runCatching {
            vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0))
        }
    }

    private fun stopRingingVibration() {
        if (!isVibrating) return
        isVibrating = false
        runCatching { getVibrator()?.cancel() }
    }

    override fun onDestroy() {
        stopRingingVibration()
        audioEngine.stop()
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
