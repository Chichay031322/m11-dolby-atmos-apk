package com.fiio.m11atmos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlin.math.abs
import kotlin.math.roundToInt

class M11AtmosService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): M11AtmosService = this@M11AtmosService
    }

    private val binder = LocalBinder()
    private val dspLock = Any()

    // Core Android AudioEffects attached to global output mix (session 0)
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var equalizer: Equalizer? = null
    private var virtualizer: Virtualizer? = null
    private var presetReverb: PresetReverb? = null

    // Persistent DSP State (Thread-safe volatile fields)
    @Volatile var masterEnabled: Boolean = true
    @Volatile var sony360Enabled: Boolean = true
    @Volatile var sony360Level: Float = 0.75f          // 0.0f .. 1.0f (Out-of-head width & spatial air)

    @Volatile var dtsxTubeEnabled: Boolean = true
    @Volatile var dtsxTubeDrive: Float = 0.60f         // 0.0f .. 1.0f (Warm tube harmonic body)

    @Volatile var imaxSubEnabled: Boolean = true
    @Volatile var imaxSubSlam: Float = 0.70f           // 0.0f .. 1.0f (Sub-bass slam + out-of-head width)

    @Volatile var channelBalance: Float = 0.0f         // -1.0f (Full Left) .. 0.0f (Center) .. +1.0f (Full Right)

    companion object {
        private const val CHANNEL_ID = "m11_atmos_dsp_channel"
        private const val NOTIFICATION_ID = 1101
        private const val GLOBAL_SESSION_ID = 0
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        initAudioEngines()
        applyAllDspParameters()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        applyAllDspParameters()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        releaseAudioEngines()
        super.onDestroy()
    }

    private fun initAudioEngines() {
        synchronized(dspLock) {
            releaseAudioEngines()

            // 1. DynamicsProcessing (API 28+): Handles per-channel L/R balance + 10-band precision EQ + soft limiter
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    val config = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        2,      // Stereo: Channel 0 = Left, Channel 1 = Right
                        true,   // preEqInUse
                        10,     // preEqBandCount
                        true,   // mbcInUse (Multi-band compressor for tactile slam & tube warmth)
                        4,      // mbcBandCount
                        true,   // postEqInUse
                        10,     // postEqBandCount
                        true    // limiterInUse (Prevents clipping when sub-bass slam is pushed)
                    ).build()

                    dynamicsProcessing = DynamicsProcessing(0, GLOBAL_SESSION_ID, config).apply {
                        enabled = true
                    }
                }
            }

            // 2. Equalizer fallback / secondary harmonic shaper
            runCatching {
                equalizer = Equalizer(0, GLOBAL_SESSION_ID).apply {
                    enabled = true
                }
            }

            // 3. Virtualizer: Sony 360 RA Out-of-Head Stage engine
            runCatching {
                virtualizer = Virtualizer(0, GLOBAL_SESSION_ID).apply {
                    enabled = true
                }
            }

            // 4. PresetReverb: Subtle small-room early reflection for out-of-head projection
            runCatching {
                presetReverb = PresetReverb(0, GLOBAL_SESSION_ID).apply {
                    preset = PresetReverb.PRESET_SMALLROOM
                    enabled = false
                }
            }
        }
    }

    private fun releaseAudioEngines() {
        synchronized(dspLock) {
            runCatching { dynamicsProcessing?.release() }
            runCatching { equalizer?.release() }
            runCatching { virtualizer?.release() }
            runCatching { presetReverb?.release() }
            dynamicsProcessing = null
            equalizer = null
            virtualizer = null
            presetReverb = null
        }
    }

    /**
     * Crash-proof unified DSP update. Safe to call rapidly from sliders and toggles.
     */
    fun applyAllDspParameters() {
        synchronized(dspLock) {
            // Re-init silently if system killed an effect handle during sample-rate switch
            if (dynamicsProcessing == null && equalizer == null && virtualizer == null) {
                initAudioEngines()
            }

            val isMasterOn = masterEnabled
            val sonyAmt = if (isMasterOn && sony360Enabled) sony360Level.coerceIn(0f, 1f) else 0f
            val tubeAmt = if (isMasterOn && dtsxTubeEnabled) dtsxTubeDrive.coerceIn(0f, 1f) else 0f
            val imaxAmt = if (isMasterOn && imaxSubEnabled) imaxSubSlam.coerceIn(0f, 1f) else 0f
            val bal = if (isMasterOn) channelBalance.coerceIn(-1f, 1f) else 0f

            // --- A. SONY 360 RA OUT-OF-HEAD STAGE ---
            runCatching {
                virtualizer?.let { virt ->
                    virt.enabled = sonyAmt > 0.01f
                    if (virt.strengthSupported && sonyAmt > 0.01f) {
                        // Scale up to 1000 (100% stage width)
                        val strength = (sonyAmt * 1000f).roundToInt().coerceIn(0, 1000).toShort()
                        virt.setStrength(strength)
                    }
                }
            }

            // Subtle out-of-head room reflection only when Sony 360 RA is pushed > 35%
            runCatching {
                presetReverb?.let { rev ->
                    if (sonyAmt > 0.35f) {
                        rev.preset = PresetReverb.PRESET_SMALLROOM
                        rev.enabled = true
                    } else {
                        rev.enabled = false
                    }
                }
            }

            // --- B. COMBINED 10-BAND TUNING CURVE (IMAX SUB + DTS:X TUBE + SONY 360 AIR) ---
            // Frequencies (Hz): 31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k
            val targetGainsDb = FloatArray(10) { 0f }

            // 1. IMAX Sub-Bass Tactile: Deep 31Hz slam, tight 62Hz punch, clean 250Hz de-mud cut
            if (imaxAmt > 0.01f) {
                targetGainsDb[0] += imaxAmt * 7.5f    // 31 Hz: Deep tactile sub-bass slam
                targetGainsDb[1] += imaxAmt * 4.2f    // 62 Hz: Fast mid-bass impact
                targetGainsDb[2] -= imaxAmt * 1.2f    // 125 Hz: Prevent bass bloat
                targetGainsDb[3] -= imaxAmt * 2.2f    // 250 Hz: Keep vocals crystal clean & wide
            }

            // 2. DTS:X Ultra Tube Preamp: Lush warm low-mids + smooth analog top-end
            if (tubeAmt > 0.01f) {
                targetGainsDb[2] += tubeAmt * 2.8f    // 125 Hz: Warm second-order harmonic body
                targetGainsDb[4] += tubeAmt * 1.8f    // 500 Hz: Rich analog midrange warmth
                targetGainsDb[5] += tubeAmt * 1.5f    // 1 kHz: Forward intimate vocals
                targetGainsDb[7] -= tubeAmt * 1.0f    // 4 kHz: Tame digital harshness/sibilance
            }

            // 3. Sony 360 RA Out-of-Head Stage: Spatial pinna cues (2kHz-4kHz) + holographic air (8kHz-16kHz)
            if (sonyAmt > 0.01f) {
                targetGainsDb[6] += sonyAmt * 2.2f    // 2 kHz: Out-of-head lateral separation
                targetGainsDb[7] += sonyAmt * 2.6f    // 4 kHz: 3D spatial localization
                targetGainsDb[8] += sonyAmt * 3.0f    // 8 kHz: Crisp height & room cues
                targetGainsDb[9] += sonyAmt * 3.8f    // 16 kHz: Open holographic air
            }

            // --- C. APPLY TO DYNAMICS PROCESSING (PER-CHANNEL L/R BALANCE + EQ + LIMITER) ---
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    dynamicsProcessing?.let { dp ->
                        dp.enabled = isMasterOn

                        // True Left / Right Balance via per-channel inputGain (in dB)
                        // bal = -1.0 -> Left = 0 dB, Right = -24 dB
                        // bal = +1.0 -> Left = -24 dB, Right = 0 dB
                        // bal =  0.0 -> Left = 0 dB, Right = 0 dB
                        val attenuationDb = -24.0f * abs(bal)
                        val leftGainDb = if (bal > 0.005f) attenuationDb else 0.0f
                        val rightGainDb = if (bal < -0.005f) attenuationDb else 0.0f

                        // Also add subtle L/R phase/gain micro-spread when IMAX Sub + Sony 360 are both active
                        // so bass feels out-of-head rather than locked dead-center
                        val bandFrequencies = floatArrayOf(
                            31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f
                        )

                        for (ch in 0..1) {
                            val chGain = if (ch == 0) leftGainDb else rightGainDb
                            dp.setInputGainbyChannel(ch, chGain)

                            // Configure Pre-EQ (10 bands)
                            val preEq = dp.getPreEqByChannel(ch)
                            preEq.isEnabled = isMasterOn
                            for (b in 0 until 10) {
                                val band = preEq.getBand(b)
                                band.isEnabled = true
                                band.cutoffFrequency = bandFrequencies[b]
                                // Slight asymmetric sub-harmonic width (+0.4dB/-0.4dB at 62Hz) for out-of-head bass
                                val subWideOffset = if (b == 1 && imaxAmt > 0.1f) {
                                    if (ch == 0) 0.45f * imaxAmt else -0.45f * imaxAmt
                                } else 0f
                                band.gain = (targetGainsDb[b] + subWideOffset).coerceIn(-12f, 12f)
                                preEq.setBand(b, band)
                            }
                            dp.setPreEqByChannel(ch, preEq)

                            // Configure Multi-Band Compressor (4 bands) for tactile sub-bass punch & tube saturation
                            val mbc = dp.getMbcByChannel(ch)
                            mbc.isEnabled = isMasterOn && (imaxAmt > 0.05f || tubeAmt > 0.05f)
                            val mbcCutoffs = floatArrayOf(90f, 450f, 3500f, 20000f)
                            for (m in 0 until 4) {
                                val mBand = mbc.getBand(m)
                                mBand.isEnabled = true
                                mBand.cutoffFrequency = mbcCutoffs[m]
                                when (m) {
                                    0 -> { // Sub-bass band: Fast punchy ratio for IMAX tactile slam
                                        mBand.attackTime = 8f
                                        mBand.releaseTime = 65f
                                        mBand.ratio = 1.0f + (imaxAmt * 1.6f)
                                        mBand.threshold = -14f
                                        mBand.kneeWidth = 6f
                                        mBand.postGain = imaxAmt * 1.8f
                                    }
                                    1 -> { // Lower-mid band: Tube harmonic warmth
                                        mBand.attackTime = 15f
                                        mBand.releaseTime = 110f
                                        mBand.ratio = 1.0f + (tubeAmt * 1.4f)
                                        mBand.threshold = -16f
                                        mBand.kneeWidth = 10f
                                        mBand.postGain = tubeAmt * 1.2f
                                    }
                                    else -> {
                                        mBand.attackTime = 12f
                                        mBand.releaseTime = 90f
                                        mBand.ratio = 1.15f
                                        mBand.threshold = -10f
                                        mBand.kneeWidth = 8f
                                        mBand.postGain = 0f
                                    }
                                }
                                mbc.setBand(m, mBand)
                            }
                            dp.setMbcByChannel(ch, mbc)

                            // Configure Limiter so heavy bass + high volume never distorts or clips
                            val limiter = dp.getLimiterByChannel(ch)
                            limiter.isEnabled = true
                            limiter.attackTime = 2f
                            limiter.releaseTime = 60f
                            limiter.ratio = 10f
                            limiter.threshold = -0.8f
                            limiter.postGain = 0f
                            dp.setLimiterByChannel(ch, limiter)
                        }
                    }
                }
            }

            // --- D. SYNC STANDARD EQUALIZER AS BACKUP (IF DYNAMICS PROCESSING IS BYPASSED BY AN APP) ---
            runCatching {
                equalizer?.let { eq ->
                    // Only boost via standard Equalizer if DynamicsProcessing isn't active to avoid double-boosting
                    val dpActive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && (dynamicsProcessing?.enabled == true)
                    eq.enabled = isMasterOn && !dpActive
                    if (eq.enabled) {
                        val numBands = eq.numberOfBands.toInt()
                        val minLevel = eq.bandLevelRange[0]
                        val maxLevel = eq.bandLevelRange[1]
                        for (i in 0 until numBands) {
                            val mappedIdx = ((i.toFloat() / numBands) * 10).toInt().coerceIn(0, 9)
                            val millibels = (targetGainsDb[mappedIdx] * 100f).roundToInt()
                                .coerceIn(minLevel.toInt(), maxLevel.toInt())
                            eq.setBandLevel(i.toShort(), millibels.toShort())
                        }
                    }
                }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "FiiO M11 Spatial & Tube DSP",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Runs Sony 360 RA, DTS:X Tube Preamp, and IMAX Sub-Bass engines"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("M11 Spatial & Tube DSP Active")
            .setContentText("Sony 360 RA • DTS:X Tube • IMAX Sub-Bass")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }
}
