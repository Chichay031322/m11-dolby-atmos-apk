package com.fiio.m11atmos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Equalizer
import android.media.audiofx.PresetReverb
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
        var customWidth = 1000 // 0..1000
        var customBass = 800   // 0..1000
    }

    private var equalizer: Equalizer? = null
    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null
    private var presetReverb: PresetReverb? = null
    private var envReverb: EnvironmentalReverb? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            if (isRunning) {
                ensureEffectsActive()
                watchdogHandler.postDelayed(this, 1500L)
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
        watchdogHandler.postDelayed(watchdogRunnable, 1500L)
        return START_STICKY
    }

    private fun ensureEffectsActive() {
        try {
            if (equalizer == null || equalizer?.enabled == false || virtualizer == null || virtualizer?.enabled == false) {
                releaseAll()
                applyCinemaProfile()
            }
        } catch (_: Exception) {
            releaseAll()
            applyCinemaProfile()
        }
    }

    private fun applyCinemaProfile() {
        // 5-Band Hardware-Modeled Cinema & Spatial Curves (in dB)
        val targetDb = when (currentMode) {
            // Sony 360 Reality Audio: Out-of-head spherical separation + 3.6kHz vocal focus + 14kHz air
            "Sony360" -> floatArrayOf(5.5f, -2.2f, 1.5f, 4.8f, 6.2f)
            // DTS:X Ultra Cinema: Wide Haas soundstage + deep theater rumble + crisp height imaging
            "DTSX" -> floatArrayOf(7.0f, -1.5f, 0.5f, 4.0f, 5.5f)
            // Analog Vacuum Tube Preamp: Lush 2nd-order harmonic warmth, liquid mids, silky treble
            "Tube" -> floatArrayOf(5.0f, 3.8f, 2.2f, 0.5f, -1.5f)
            // IMAX Sub-Bass & Tactile Slam: Maximum low-end rumble without vocal mud
            "IMAX" -> floatArrayOf(8.5f, 3.5f, -1.0f, 3.0f, 4.5f)
            else -> floatArrayOf(5.5f, -2.2f, 1.5f, 4.8f, 6.2f)
        }

        if (tubeWarmthOn && currentMode != "Tube") {
            targetDb[0] += 1.2f
            targetDb[1] += 2.2f
            targetDb[2] += 1.0f
            targetDb[4] -= 0.5f
        }

        try {
            if (equalizer == null) {
                equalizer = Equalizer(Int.MAX_VALUE, 0)
            }
            val eq = equalizer!!
            eq.enabled = true
            val numBands = eq.numberOfBands.toInt()
            val minMb = eq.bandLevelRange[0].toInt()
            val maxMb = eq.bandLevelRange[1].toInt()

            for (i in 0 until numBands) {
                val db = targetDb[i.coerceAtMost(targetDb.size - 1)]
                val mb = (db * 100f).toInt().coerceIn(minMb, maxMb).toShort()
                eq.setBandLevel(i.toShort(), mb)
            }
            statusMessage = "${displayName(currentMode)} Locked Active"
        } catch (e: Exception) {
            statusMessage = "EQ Error: ${e.message}"
        }

        try {
            if (virtualizer == null) {
                virtualizer = Virtualizer(Int.MAX_VALUE, 0)
            }
            virtualizer?.enabled = true
            if (virtualizer?.strengthSupported == true) {
                virtualizer?.setStrength(customWidth.coerceIn(0, 1000).toShort())
            }
        } catch (_: Exception) {}

        try {
            if (bassBoost == null) {
                bassBoost = BassBoost(Int.MAX_VALUE, 0)
            }
            bassBoost?.enabled = true
            if (bassBoost?.strengthSupported == true) {
                bassBoost?.setStrength(customBass.coerceIn(0, 1000).toShort())
            }
        } catch (_: Exception) {}

        // Spatial Hall Reflections (Cleaner than raw metallic reverb)
        try {
            if (presetReverb == null) {
                presetReverb = PresetReverb(Int.MAX_VALUE, 0)
            }
            val enableHall = customWidth > 250 && currentMode != "Tube"
            presetReverb?.preset = when (currentMode) {
                "Sony360" -> PresetReverb.PRESET_LARGEHALL
                "DTSX" -> PresetReverb.PRESET_PLATE
                "IMAX" -> PresetReverb.PRESET_LARGEROOM
                else -> PresetReverb.PRESET_NONE
            }
            presetReverb?.enabled = enableHall
        } catch (_: Exception) {}

        try {
            if (envReverb == null) {
                envReverb = EnvironmentalReverb(Int.MAX_VALUE, 0)
            }
            envReverb?.apply {
                roomLevel = if (currentMode == "Sony360") (-1200).toShort() else (-1600).toShort()
                roomHFLevel = (-400).toShort()
                decayTime = if (currentMode == "Sony360") 260 else 190
                decayHFRatio = 680.toShort()
                reflectionsLevel = (-750).toShort()
                reflectionsDelay = 20
                reverbLevel = (-1500).toShort()
                reverbDelay = 32
                diffusion = 850.toShort()
                density = 900.toShort()
                enabled = customWidth > 400 && (currentMode == "Sony360" || currentMode == "DTSX")
            }
        } catch (_: Exception) {}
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
        try { presetReverb?.release() } catch (_: Exception) {}
        try { envReverb?.release() } catch (_: Exception) {}
        equalizer = null
        virtualizer = null
        bassBoost = null
        presetReverb = null
        envReverb = null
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
            .setContentTitle("${displayName(currentMode)} • Locked")
            .setContentText("Self-Healing 3D Spatial Engine active on FiiO M11")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }
}
