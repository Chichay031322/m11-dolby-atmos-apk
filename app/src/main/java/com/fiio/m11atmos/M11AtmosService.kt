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
import android.provider.Settings
import androidx.core.app.NotificationCompat

class M11AtmosService : Service() {

    companion object {
        const val CHANNEL_ID = "m11_360_cinema_channel"
        const val NOTIF_ID = 1101
        const val ACTION_UPDATE = "com.fiio.m11atmos.UPDATE"
        const val ACTION_SLIDER = "com.fiio.m11atmos.SLIDER"
        const val ACTION_STOP = "com.fiio.m11atmos.STOP"

        var isRunning = false
        var statusMessage = "Inactive"
        var currentMode = "Sony360"
        var tubeWarmthOn = true
        var customWidth = 650
        var customBass = 500
        var balanceProgress = 50
    }

    private var equalizer: Equalizer? = null
    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val keepAliveHandler = Handler(Looper.getMainLooper())
    private val keepAliveRunnable = object : Runnable {
        override fun run() {
            if (isRunning) {
                applyDspValues()
                keepAliveHandler.postDelayed(this, 2000L)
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
        startForeground(NOTIF_ID, buildNotification())

        intent?.let {
            if (it.hasExtra("MODE")) {
                currentMode = it.getStringExtra("MODE") ?: currentMode
            }
            if (it.hasExtra("TUBE_WARMTH")) {
                tubeWarmthOn = it.getBooleanExtra("TUBE_WARMTH", tubeWarmthOn)
            }
            if (it.hasExtra("VIRT")) {
                customWidth = it.getIntExtra("VIRT", 65) * 10
            }
            if (it.hasExtra("BASS")) {
                customBass = it.getIntExtra("BASS", 50) * 10
            }
            if (it.hasExtra("BALANCE")) {
                balanceProgress = it.getIntExtra("BALANCE", balanceProgress).coerceIn(0, 100)
            }
        }

        if (intent?.action == ACTION_STOP) {
            isRunning = false
            keepAliveHandler.removeCallbacks(keepAliveRunnable)
            releaseAll()
            if (wakeLock?.isHeld == true) {
                try {
                    wakeLock?.release()
                } catch (_: Throwable) {
                }
            }
            statusMessage = "360 Cinema DSP Bypassed"
            stopForeground(true)
            return START_NOT_STICKY
        }

        if (wakeLock?.isHeld == false) {
            try {
                wakeLock?.acquire()
            } catch (_: Throwable) {
            }
        }

        isRunning = true
        applyDspValues()
        keepAliveHandler.removeCallbacks(keepAliveRunnable)
        keepAliveHandler.postDelayed(keepAliveRunnable, 2000L)
        return START_STICKY
    }

    private fun applyDspValues() {
        val targetDb = when (currentMode) {
            "Sony360" -> floatArrayOf(2.5f, -3.0f, 0.5f, 3.0f, 3.8f)
            "DTSX" -> floatArrayOf(3.8f, -2.5f, 0.0f, 2.5f, 3.2f)
            "Tube" -> floatArrayOf(2.5f, 2.0f, 1.2f, -0.5f, -2.2f)
            "IMAX" -> floatArrayOf(5.0f, -1.5f, -0.5f, 2.0f, 2.5f)
            else -> floatArrayOf(2.5f, -3.0f, 0.5f, 3.0f, 3.8f)
        }.copyOf()

        if (tubeWarmthOn && currentMode != "Tube") {
            targetDb[0] += 0.8f
            targetDb[1] += 1.2f
            targetDb[2] += 0.5f
            targetDb[4] -= 0.8f
        }

        try {
            if (equalizer == null) equalizer = Equalizer(0, 0)
            val eq = equalizer!!
            if (!eq.enabled) eq.enabled = true
            val bands = eq.numberOfBands.toInt()
            val minMb = eq.bandLevelRange[0].toInt()
            val maxMb = eq.bandLevelRange[1].toInt()
            for (i in 0 until bands) {
                val db = targetDb[i.coerceAtMost(targetDb.size - 1)]
                val mb = (db * 100f).toInt().coerceIn(minMb, maxMb).toShort()
                eq.setBandLevel(i.toShort(), mb)
            }
        } catch (_: Throwable) {
            try {
                equalizer?.release()
            } catch (_: Throwable) {
            }
            equalizer = null
        }

        try {
            if (virtualizer == null) virtualizer = Virtualizer(0, 0)
            val virt = virtualizer!!
            if (!virt.enabled) virt.enabled = true
            if (virt.strengthSupported) {
                val w = ((customWidth / 1000f) * 750f).toInt().coerceIn(0, 750).toShort()
                virt.setStrength(w)
            }
        } catch (_: Throwable) {
            try {
                virtualizer?.release()
            } catch (_: Throwable) {
            }
            virtualizer = null
        }

        try {
            if (bassBoost == null) bassBoost = BassBoost(0, 0)
            val bass = bassBoost!!
            if (!bass.enabled) bass.enabled = true
            if (bass.strengthSupported) {
                val b = ((customBass / 1000f) * 550f).toInt().coerceIn(0, 550).toShort()
                bass.setStrength(b)
            }
        } catch (_: Throwable) {
            try {
                bassBoost?.release()
            } catch (_: Throwable) {
            }
            bassBoost = null
        }

        val balanceOffset = (balanceProgress - 50) / 50.0f
        try {
            Settings.System.putFloat(contentResolver, "master_balance", balanceOffset)
        } catch (_: Throwable) {
        }

        statusMessage = "${displayName(currentMode)} Active"
    }

    private fun displayName(mode: String): String = when (mode) {
        "Sony360" -> "Sony 360 Reality Audio"
        "DTSX" -> "DTS:X Ultra Cinema"
        "Tube" -> "Analog Tube Preamp"
        "IMAX" -> "IMAX Sub-Bass Slam"
        else -> mode
    }

    private fun releaseAll() {
        try {
            equalizer?.enabled = false
        } catch (_: Throwable) {
        }
        try {
            virtualizer?.enabled = false
        } catch (_: Throwable) {
        }
        try {
            bassBoost?.enabled = false
        } catch (_: Throwable) {
        }
        try {
            equalizer?.release()
        } catch (_: Throwable) {
        }
        try {
            virtualizer?.release()
        } catch (_: Throwable) {
        }
        try {
            bassBoost?.release()
        } catch (_: Throwable) {
        }
        equalizer = null
        virtualizer = null
        bassBoost = null
    }

    override fun onDestroy() {
        keepAliveHandler.removeCallbacks(keepAliveRunnable)
        releaseAll()
        if (wakeLock?.isHeld == true) {
            try {
                wakeLock?.release()
            } catch (_: Throwable) {
            }
        }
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
