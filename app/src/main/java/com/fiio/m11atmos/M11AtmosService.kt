package com.fiio.m11atmos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioManager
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
        const val ACTION_SLIDER = "com.fiio.m11atmos.SLIDER"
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
    private var audioManager: AudioManager? = null
    private var wasMusicPlaying = false

    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (isRunning) {
                val playingNow = audioManager?.isMusicActive == true
                if ((playingNow && !wasMusicPlaying) || equalizer == null) {
                    applyCinemaProfile(forceRebuild = true)
                } else if (playingNow) {
                    applyCinemaProfile(forceRebuild = false)
                }
                wasMusicPlaying = playingNow
                watchdogHandler.postDelayed(this, 1500L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "M11CinemaDSP::DspWakeLock")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())

        when (intent?.action) {
            ACTION_STOP -> {
                isRunning = false
                wasMusicPlaying = false
                watchdogHandler.removeCallbacks(watchdogRunnable)
                bypassAllSafely()
                if (wakeLock?.isHeld == true) {
                    try { wakeLock?.release() } catch (_: Exception) {}
                }
                statusMessage = "360 Cinema DSP Bypassed"
                stopForeground(true)
                return START_NOT_STICKY
            }

            ACTION_SLIDER -> {
                if (isRunning) {
                    // Live slider adjustment: update strength in-place without destroying effects
                    applyCinemaProfile(forceRebuild = false)
                }
                return START_STICKY
            }

            else -> {
                if (wakeLock?.isHeld == false) {
                    try { wakeLock?.acquire() } catch (_: Exception) {}
                }
                isRunning = true
                wasMusicPlaying = audioManager?.isMusicActive == true
                // Explicit ON / Mode switch: rebuild handles cleanly on Session 0
                applyCinemaProfile(forceRebuild = true)
                watchdogHandler.removeCallbacks(watchdogRunnable)
                watchdogHandler.postDelayed(watchdogRunnable, 1500L)
                return START_STICKY
            }
        }
    }

    private fun bypassAllSafely() {
        try { equalizer?.enabled = false } catch (_: Exception) {}
        try { virtualizer?.enabled = false } catch (_: Exception) {}
        try { bassBoost?.enabled = false } catch (_: Exception) {}
        releaseAll()
    }

    private fun applyCinemaProfile(forceRebuild: Boolean) {
        if (forceRebuild) {
            releaseAll()
        }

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

        var eqSuccess = false
        try {
            val eq = equalizer ?: Equalizer(Int.MAX_VALUE, 0).also { equalizer = it }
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
            val virt = virtualizer ?: Virtualizer(Int.MAX_VALUE, 0).also { virtualizer = it }
            if (!virt.enabled) virt.enabled = true
            if (virt.strengthSupported) {
                val safeWidth = ((customWidth / 1000f) * 750f).toInt().coerceIn(0, 750).toShort()
                virt.setStrength(safeWidth)
            }
        } catch (_: Exception) {
            try { virtualizer?.release() } catch (_: Exception) {}
            virtualizer = null
        }

        try {
            val bass = bassBoost ?: BassBoost(Int.MAX_VALUE, 0).also { bassBoost = it }
            if (!bass.enabled) bass.enabled = true
            if (bass.strengthSupported) {
                val safeBass = ((customBass / 1000f) * 550f).toInt().coerceIn(0, 550).toShort()
                bass.setStrength(safeBass)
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
        if (wakeLock?.isHeld == true) {
            try { wakeLock?.release() } catch (_: Exception) {}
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
            getSystemService(NotificationManager.class).createNotificationChannel(ch)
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
