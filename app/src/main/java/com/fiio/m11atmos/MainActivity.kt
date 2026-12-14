package com.fiio.m11atmos

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private val uiHandler = Handler(Looper.getMainLooper())
    private var pendingVirt: Int? = null
    private var pendingBass: Int? = null
    private var pendingBalance: Int? = null

    private val flushSlidersRunnable = Runnable {
        val virt = pendingVirt
        val bass = pendingBass
        val balance = pendingBalance
        pendingVirt = null
        pendingBass = null
        pendingBalance = null

        val intent = Intent(this, M11AtmosService::class.java).apply {
            action = M11AtmosService.ACTION_SLIDER
            virt?.let { putExtra("VIRT", it) }
            bass?.let { putExtra("BASS", it) }
            balance?.let { putExtra("BALANCE", it) }
        }
        sendServiceIntentSafe(intent, asForeground = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        fun addSliderRow(labelText: String, initial: Int, onChange: (Int) -> Unit) {
            val label = TextView(this).apply { text = "$labelText: $initial" }
            val seekBar = SeekBar(this).apply {
                max = 100
                progress = initial
            }
            bindSlider(seekBar) { value ->
                label.text = "$labelText: $value"
                onChange(value)
            }
            root.addView(label)
            root.addView(seekBar)
        }

        addSliderRow("Virtualizer", 65, ::onVirtSliderMoved)
        addSliderRow("Bass Slam", 50, ::onBassSliderMoved)
        addSliderRow("Left/Right Balance", 50, ::onBalanceSliderMoved)
        setContentView(root)
    }

    private fun bindSlider(seekBar: SeekBar?, onSliderChanged: (Int) -> Unit) {
        seekBar?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                onSliderChanged(progress)
                uiHandler.removeCallbacks(flushSlidersRunnable)
                uiHandler.postDelayed(flushSlidersRunnable, 65L)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                uiHandler.removeCallbacks(flushSlidersRunnable)
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                uiHandler.removeCallbacks(flushSlidersRunnable)
                uiHandler.post(flushSlidersRunnable)
            }
        })
    }

    private fun onVirtSliderMoved(progress: Int) {
        pendingVirt = progress.coerceIn(0, 100)
    }

    private fun onBassSliderMoved(progress: Int) {
        pendingBass = progress.coerceIn(0, 100)
    }

    private fun onBalanceSliderMoved(progress: Int) {
        pendingBalance = progress.coerceIn(0, 100)
    }

    private fun sendModeOrWarmthUpdate(mode: String? = null, tubeWarmth: Boolean? = null) {
        val intent = Intent(this, M11AtmosService::class.java).apply {
            action = M11AtmosService.ACTION_UPDATE
            mode?.let { putExtra("MODE", it) }
            tubeWarmth?.let { putExtra("TUBE_WARMTH", it) }
        }
        sendServiceIntentSafe(intent, asForeground = true)
    }

    private fun sendServiceIntentSafe(intent: Intent, asForeground: Boolean) {
        try {
            if (asForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Throwable) {
            try {
                startService(intent)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(flushSlidersRunnable)
        super.onDestroy()
    }
}
