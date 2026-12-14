package com.fiio.m11atmos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class M11AtmosService : Service() {

    companion object {
        const val CHANNEL_ID = "m11_360_cinema_channel"
        const val NOTIF_ID = 1101
        const val ACTION_UPDATE = "com.fiio.m11atmos.UPDATE"
        const val ACTION_SLIDER = "com.fiio.m11atmos.SLIDER"
        const val ACTION_STOP = "com.fiio.m11atmos.STOP"

        @Volatile var isRunning = false
        @Volatile var statusMessage = "Inactive"
        @Volatile var currentMode = "Sony360"
        @Volatile var tubeWarmthOn = true
        @Volatile var customWidth = 650     // 0..1000
        @Volatile var customBass = 500      // 0..1000
        @Volatile var balanceProgress = 50  // 0 = Left, 50 = Center, 100 = Right
    }

    private var equalizer: Equalizer? = null
    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isApplying = false
    private var pendingDspApply = false

    private val sliderDebounceRunnable = Runnable {
        flushDspUpdate()
    }

    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            if (isRunning) {
                scheduleDspUpdate(delayMs = 0L)
                mainHandler.postDelayed(this, 3000L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "M11CinemaDSP::DspWakeLock")
            wakeLock?.setReferenceCounted(false)
        } catch (_: Throwable) {
            wakeLock = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())

        val action = intent?.action
        if (action == ACTION_STOP) {
            stopServiceCleanly()
            return START_NOT_STICKY
        }

        intent?.let {
            if (it.hasExtra("MODE")) {
                currentMode = it.getStringExtra("MODE") ?: currentMode
            }
            if (it.hasExtra("TUBE_WARMTH")) {
                tubeWarmthOn = it.getBooleanExtra("TUBE_WARMTH", tubeWarmthOn)
            }
            if (it.hasExtra("VIRT")) {
                customWidth = (it.getIntExtra("VIRT", 65) * 10).coerceIn(0, 1000)
            }
            if (it.hasExtra("BASS")) {
                customBass = (it.getIntExtra("BASS", 50) * 10).coerceIn(0, 1000)
            }
            if (it.hasExtra("BALANCE")) {
                balanceProgress = it.getIntExtra("BALANCE", balanceProgress).coerceIn(0, 100)
            }
        }

        acquireWakeLockSafe()
        isRunning = true

        val debounceDelay = if (action == ACTION_SLIDER) 65L else 0L
        scheduleDspUpdate(debounceDelay)

        mainHandler.removeCallbacks(keepAliveRunnable)
        mainHandler.postDelayed(keepAliveRunnable, 3000L)
        return START_STICKY
    }

    private fun scheduleDspUpdate(delayMs: Long) {
        mainHandler.removeCallbacks(sliderDebounceRunnable)
        if (delayMs <= 0L) {
            flushDspUpdate()
        } else {
            mainHandler.postDelayed(sliderDebounceRunnable, delayMs)
        }
    }

    private fun flushDspUpdate() {
        if (!isRunning) return
        if (isApplying) {
            pendingDspApply = true
            return
        }
        isApplying = true
        try {
            applyDspValues()
        } catch (_: Throwable) {
            // Prevent any audio HAL/effect exception from crashing the service or UI
        } finally {
            isApplying = false
            if (pendingDspApply) {
                pendingDspApply = false
                mainHandler.post { flushDspUpdate() }
            }
        }
    }

    private fun applyDspValues() {
        val modeSnapshot = currentMode
        val warmthSnapshot = tubeWarmthOn
        val widthSnapshot = customWidth.coerceIn(0, 1000)
        val bassSnapshot = customBass.coerceIn(0, 1000)
        val balanceSnapshot = balanceProgress.coerceIn(0, 100)

        val bassRatio = bassSnapshot / 1000f
        val widthRatio = widthSnapshot / 1000f

        // Deep sub-bass slam with controlled upper-bass/low-mid to avoid muddiness
        val subSlamDb = 2.0f + (bassRatio * 6.5f)
        val upperBassCutDb = -2.5f - (bassRatio * 2.0f)

        val targetDb = when (modeSnapshot) {
            "Sony360" -> floatArrayOf(subSlamDb, upperBassCutDb, 0.5f, 3.2f, 4.0f)
            "DTSX" -> floatArrayOf(subSlamDb + 0.8f, upperBassCutDb, 0.0f, 2.8f, 3.4f)
            "Tube" -> floatArrayOf(subSlamDb + 0.5f, -1.5f, 1.2f, -0.5f, -2.0f)
            "IMAX" -> floatArrayOf(subSlamDb + 1.5f, upperBassCutDb - 0.5f, -0.5f, 2.2f, 2.8f)
            else -> floatArrayOf(subSlamDb, upperBassCutDb, 0.5f, 3.2f, 4.0f)
        }.copyOf()

        if (warmthSnapshot && modeSnapshot != "Tube") {
            targetDb[0] += 0.6f
            targetDb[1] = (targetDb[1] - 0.5f).coerceAtMost(-1.0f)
            targetDb[2] += 0.4f
            targetDb[4] -= 0.6f
        }

        updateEqualizer(targetDb)
        updateVirtualizer(widthRatio, bassRatio)
        updateBassBoost(bassRatio)
        updateChannelBalance(balanceSnapshot)

        statusMessage = "${displayName(modeSnapshot)} Active"
    }

    private fun updateEqualizer(targetDb: FloatArray) {
        try {
            val eq = equalizer ?: Equalizer(0, 0).also { equalizer = it }
            if (!eq.enabled) eq.enabled = true
            val bands = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange ?: return
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()
            for (i in 0 until bands) {
                val db = targetDb[i.coerceAtMost(targetDb.lastIndex)]
                val mb = (db * 100f).toInt().coerceIn(minMb, maxMb).toShort()
                eq.setBandLevel(i.toShort(), mb)
            }
        } catch (_: Throwable) {
            safeReleaseEqualizer()
        }
    }

    private fun updateVirtualizer(widthRatio: Float, bassRatio: Float) {
        try {
            val virt = virtualizer ?: Virtualizer(0, 0).also { virtualizer = it }
            if (!virt.enabled) virt.enabled = true
            if (virt.strengthSupported) {
                val combinedSpatial = (widthRatio + (bassRatio * 0.25f)).coerceIn(0f, 1f)
                val w = (combinedSpatial * 1000f).toInt().coerceIn(0, 1000).toShort()
                virt.setStrength(w)
            }
        } catch (_: Throwable) {
            safeReleaseVirtualizer()
        }
    }

    private fun updateBassBoost(bassRatio: Float) {
        try {
            val bass = bassBoost ?: BassBoost(0, 0).also { bassBoost = it }
            if (!bass.enabled) bass.enabled = true
            if (bass.strengthSupported) {
                val b = (bassRatio * 1000f).toInt().coerceIn(0, 1000).toShort()
                bass.setStrength(b)
            }
        } catch (_: Throwable) {
            safeReleaseBassBoost()
        }
    }

    private fun updateChannelBalance(progress: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return

        val normalized = ((progress - 50) / 50f).coerceIn(-1f, 1f)
        val leftDb = if (normalized > 0f) (-normalized * 48f) else 0f
        val rightDb = if (normalized < 0f) (normalized * 48f) else 0f

        try {
            val dp = dynamicsProcessing ?: run {
                val config = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    2,
                    true, 3,
                    true, 3,
                    false, 0,
                    true
                ).build()
                DynamicsProcessing(0, 0, config).also { dynamicsProcessing = it }
            }
            if (!dp.enabled) dp.enabled = true
            dp.setInputGainAllChannelsTo(0f)
            dp.setInputGainbyChannel(0, leftDb)
            dp.setInputGainbyChannel(1, rightDb)
        } catch (_: Throwable) {
            safeReleaseDynamicsProcessing()
        }
    }

    private fun stopServiceCleanly() {
        isRunning = false
        pendingDspApply = false
        mainHandler.removeCallbacks(sliderDebounceRunnable)
        mainHandler.removeCallbacks(keepAliveRunnable)
        releaseAll()
        releaseWakeLockSafe()
        statusMessage = "360 Cinema DSP Bypassed"
        stopForeground(true)
        stopSelf()
    }

    private fun acquireWakeLockSafe() {
        try {
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire()
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseWakeLockSafe() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Throwable) {
        }
    }

    private fun safeReleaseEqualizer() {
        try { equalizer?.enabled = false } catch (_: Throwable) {}
        try { equalizer?.release() } catch (_: Throwable) {}
        equalizer = null
    }

    private fun safeReleaseVirtualizer() {
        try { virtualizer?.enabled = false } catch (_: Throwable) {}
        try { virtualizer?.release() } catch (_: Throwable) {}
        virtualizer = null
    }

    private fun safeReleaseBassBoost() {
        try { bassBoost?.enabled = false } catch (_: Throwable) {}
        try { bassBoost?.release() } catch (_: Throwable) {}
        bassBoost = null
    }

    private fun safeReleaseDynamicsProcessing() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dynamicsProcessing?.enabled = false
                dynamicsProcessing?.release()
            }
        } catch (_: Throwable) {
        }
        dynamicsProcessing = null
    }

    private fun releaseAll() {
        safeReleaseEqualizer()
        safeReleaseVirtualizer()
        safeReleaseBassBoost()
        safeReleaseDynamicsProcessing()
    }

    private fun displayName(mode: String): String = when (mode) {
        "Sony360" -> "Sony 360 Reality Audio"
        "DTSX" -> "DTS:X Ultra Cinema"
        "Tube" -> "Analog Tube Preamp"
        "IMAX" -> "IMAX Sub-Bass Slam"
        else -> mode
    }

    override fun onDestroy() {
        isRunning = false
        pendingDspApply = false
        mainHandler.removeCallbacks(sliderDebounceRunnable)
        mainHandler.removeCallbacks(keepAliveRunnable)
        releaseAll()
        releaseWakeLockSafe()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "M11 360 Cinema DSP Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("${displayName(currentMode)} • Clean DSP")
            .setContentText("Bit-safe 360 Spatial Engine active on FiiO M11")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }
}
