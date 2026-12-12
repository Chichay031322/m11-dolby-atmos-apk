package com.fiio.m11atmos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class M11AtmosService : Service() {

    companion object {
        const val CHANNEL_ID = "m11_samsung_atmos_channel"
        const val NOTIF_ID = 1101
        const val ACTION_UPDATE = "com.fiio.m11atmos.UPDATE"
        const val ACTION_STOP = "com.fiio.m11atmos.STOP"

        var isRunning = false
        var statusMessage = "Inactive"
        var currentMode = "Movie" // Auto, Movie, Music, Voice
        var tubeWarmthOn = true
        var customWidth = 1000 // 0..1000
        var customBass = 750   // 0..1000
    }

    private var equalizer: Equalizer? = null
    private var virtualizer: Virtualizer? = null
    private var bassBoost: BassBoost? = null
    private var reverb: EnvironmentalReverb? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            releaseAll()
            isRunning = false
            statusMessage = "Dolby Atmos Off"
            stopForeground(true)
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIF_ID, buildNotification())
        isRunning = true
        applySamsungAtmosProfile()
        return START_STICKY
    }

    private fun applySamsungAtmosProfile() {
        // Samsung One UI Dolby Atmos 5-Band Curves (in dB)
        val targetDb = when (currentMode) {
            "Auto" -> floatArrayOf(4.0f, 2.0f, 0.0f, 2.0f, 3.5f)
            "Movie" -> floatArrayOf(6.5f, -1.5f, 1.0f, 3.8f, 5.0f) // Deep sub, scooped boxiness, dialogue + height air
            "Music" -> floatArrayOf(5.0f, 2.5f, 0.5f, 2.2f, 4.0f)  // Punchy bass, warm mids, crisp air
            "Voice" -> floatArrayOf(-3.0f, 1.5f, 4.0f, 4.5f, 1.0f) // Clean speech focus
            else -> floatArrayOf(4.0f, 2.0f, 0.0f, 2.0f, 3.5f)
        }

        if (tubeWarmthOn) {
            targetDb[0] += 1.5f
            targetDb[1] += 2.0f
            targetDb[2] += 1.0f
            targetDb[4] -= 0.5f
        }

        try {
            if (equalizer == null) {
                equalizer = Equalizer(100, 0).apply { enabled = true }
            }
            val eq = equalizer!!
            val numBands = eq.numberOfBands.toInt()
            val minMb = eq.bandLevelRange[0].toInt()
            val maxMb = eq.bandLevelRange[1].toInt()

            for (i in 0 until numBands) {
                val db = targetDb[i.coerceAtMost(targetDb.size - 1)]
                val mb = (db * 100f).toInt().coerceIn(minMb, maxMb).toShort()
                eq.setBandLevel(i.toShort(), mb)
            }
            statusMessage = "Samsung Atmos ($currentMode) Active on M11"
        } catch (e: Exception) {
            statusMessage = "EQ Warning: ${e.message}"
        }

        try {
            if (virtualizer == null) {
                virtualizer = Virtualizer(100, 0).apply { enabled = true }
            }
            if (virtualizer?.strengthSupported == true) {
                virtualizer?.setStrength(customWidth.coerceIn(0, 1000).toShort())
            }
        } catch (_: Exception) {}

        try {
            if (bassBoost == null) {
                bassBoost = BassBoost(100, 0).apply { enabled = true }
            }
            if (bassBoost?.strengthSupported == true) {
                bassBoost?.setStrength(customBass.coerceIn(0, 1000).toShort())
            }
        } catch (_: Exception) {}

        try {
            if (reverb == null) {
                reverb = EnvironmentalReverb(100, 0)
            }
            val useCinemaHall = (currentMode == "Movie" || currentMode == "Auto") && customWidth > 200
            reverb?.apply {
                roomLevel = if (currentMode == "Movie") (-1100).toShort() else (-1700).toShort()
                roomHFLevel = (-350).toShort()
                decayTime = if (currentMode == "Movie") 280 else 180
                decayHFRatio = 650.toShort()
                reflectionsLevel = if (currentMode == "Movie") (-650).toShort() else (-1200).toShort()
                reflectionsDelay = 22
                reverbLevel = (-1600).toShort()
                reverbDelay = 35
                diffusion = 800.toShort()
                density = 850.toShort()
                enabled = useCinemaHall
            }
        } catch (_: Exception) {}
    }

    private fun releaseAll() {
        try { equalizer?.release() } catch (_: Exception) {}
        try { virtualizer?.release() } catch (_: Exception) {}
        try { bassBoost?.release() } catch (_: Exception) {}
        try { reverb?.release() } catch (_: Exception) {}
        equalizer = null
        virtualizer = null
        bassBoost = null
        reverb = null
    }

    override fun onDestroy() {
        releaseAll()
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "M11 Dolby Atmos Service",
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
            .setContentTitle("Dolby Atmos • ${currentMode}")
            .setContentText("Samsung-style 3D Surround running on FiiO M11")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }
}
