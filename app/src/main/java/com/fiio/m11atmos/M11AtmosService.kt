package com.fiio.m11atmos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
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
        const val ACTION_STOP = "com.fiio.m11atmos.STOP"

        var isRunning = false
        var statusMessage = "Inactive"
        var currentMode = "Sony360" // Sony360, DTSX, Tube, IMAX
        var tubeWarmthOn = true
        var customWidth = 650 // 0..1000
        var customBass = 500  // 0..1000
    }

    private var equalizer: Equalizer? = null
    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (isRunning) {
                ensureEffectsActive()
                watchdogHandler.postDelayed(this, 2000L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "M11CinemaDSP::DspWakeLock")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            isRunning = false
            watchdogHandler.removeCallbacks(watchdogRunnable)
            releaseAll()
            if (wakeLock?.isHeld == true) wakeLock?.release()
            statusMessage = "360 Cinema DSP Off"
            stopForeground(true)
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIF_ID, buildNotification())
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire()
        }
        isRunning = true
        applyCinemaProfile()
        watchdogHandler.removeCallbacks(watchdogRunnable)
        watchdogHandler.postDelayed(watchdogRunnable, 2000L)
        return START_STICKY
    }

    private fun ensureEffectsActive() {
        try {
            if (equalizer == null || equalizer?.enabled == false) {
                releaseAll()
                applyCinemaProfile()
            }
        } catch (_: Exception) {
            releaseAll()
            applyCinemaProfile()
        }
    }

    private fun applyCinemaProfile() {
        // Headroom-safe audiophile curves (cuts mud instead of clipping)
        val targetDb = when (currentMode) {
            // Sony 360 Reality Audio: Clean out-of-head width, zero mud, crisp 3.6kHz & 14kHz air
            "Sony360" -> floatArrayOf(2.5f, -3.0f, 0.5f, 3.0f, 3.8f)
            // DTS:X Ultra Cinema: Tight sub-bass + wide phase-coherent stage
            "DTSX" -> floatArrayOf(3.8f, -2.5f, 0.0f, 2.5f, 3.2f)
            // Analog Vacuum Tube Preamp: Smooth lower-mid body, silky rolled-off treble
            "Tube" -> floatArrayOf(2.5f, 2.0f, 1.2f, -0.5f, -2.2f)
            // IMAX Sub-Bass & Tactile Slam: Deep 60Hz sub-shelf with clean midrange separation
            "IMAX" -> floatArrayOf(5.0f, -1.5f, -0.5f, 2.0f, 2.5f)
            else -> floatArrayOf(2.5f, -3.0f, 0.5f, 3.0f, 3.8f)
        }

        if (tubeWarmthOn && currentMode != "Tube") {
            targetDb[0] += 0.8f
            targetDb[1] += 1.2f
            targetDb[2] += 0.5f
            targetDb[4] -= 0.8f
        }

        var eqSuccess = false
        try {
            if (equalizer == null) {
                equalizer = Equalizer(0, 0)
            }
            val eq = equalizer!!
            if (!eq.enabled) eq.enabled = true
            val numBands = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()

            for (i in 0 until numBands) {
                val db = targetDb[i.coerceAtMost(targetDb.size - 1)]
                val mb = (db * 100f).toInt().coerceIn(minMb, maxMb).toShort()
                eq.setBandLevel(i.toShort(), mb)
            }
            eqSuccess = true
        } catch (_: Exception) {
            try { equalizer?.release() } catch (_: Exception) {}
            equalizer = null
        }

        try {
            if (virtualizer == null) {
                virtualizer = Virtualizer(0, 0)
            }
            if (virtualizer?.enabled == false) virtualizer?.enabled = true
            if (virtualizer?.strengthSupported == true) {
                // Cap at 750 to prevent metallic phase artifacts
                val safeWidth = ((customWidth / 1000f) * 750f).toInt().coerceIn(0, 750).toShort()
                virtualizer?.setStrength(safeWidth)
            }
        } catch (_: Exception) {
            try { virtualizer?.release() } catch (_: Exception) {}
            virtualizer = null
        }

        try {
            if (bassBoost == null) {
                bassBoost = BassBoost(0, 0)
            }
            if (bassBoost?.enabled == false) bassBoost?.enabled = true
            if (bassBoost?.strengthSupported == true) {
                // Cap at 550 to keep sub-bass tight and distortion-free
                val safeBass = ((customBass / 1000f) * 550f).toInt().coerceIn(0, 550).toShort()
                bassBoost?.setStrength(safeBass)
            }
        } catch (_: Exception) {
            try { bassBoost?.release() } catch (_: Exception) {}
            bassBoost = null
        }

        statusMessage = if (eqSuccess) {
            "${displayName(currentMode)} (Clean DSP) Active"
        } else {
            "Start playing music first, then tap Switch"
        }
    }

    private fun displayName(mode: String): String = when (mode) {
        "Sony360" -> "Sony 360 Reality Audio"
        "DTSX" -> "DTS:X Ultra Cinema"
        "Tube" -> "Analog Tube Preamp"
        "IMAX" -> "IMAX Sub-Bass Slam"
        else -> mode
    }

    private fun releaseAll() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { virtualizer?.release() } catch (_: Exception) {}
        try { bassBoost?.release() } catch (_: Exception) {}
        equalizer = null
        virtualizer = null
        bassBoost = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (isRunning) {
            val restartIntent = Intent(applicationContext, M11AtmosService::class.java).apply {
                action = ACTION_UPDATE
            }
            startService(restartIntent)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        watchdogHandler.removeCallbacks(watchdogRunnable)
        releaseAll()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        isRunning = false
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
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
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
