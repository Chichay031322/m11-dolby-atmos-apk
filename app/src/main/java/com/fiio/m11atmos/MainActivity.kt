package com.fiio.m11atmos

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var masterSwitch: Switch
    private lateinit var tubeSwitch: Switch
    private lateinit var widthSlider: SeekBar
    private lateinit var bassSlider: SeekBar
    private lateinit var balanceSlider: SeekBar
    private lateinit var widthLabel: TextView
    private lateinit var bassLabel: TextView
    private lateinit var balanceLabel: TextView

    private val modeButtons = mutableMapOf<String, Button>()
    private var lastToggleTime = 0L
    private val sliderHandler = Handler(Looper.getMainLooper())
    private val sliderRunnable = Runnable {
        if (masterSwitch.isChecked) {
            sendServiceIntent(M11AtmosService.ACTION_SLIDER)
        }
    }

    private fun canToggle(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastToggleTime < 450L) return false
        lastToggleTime = now
        return true
    }

    private fun scheduleSliderUpdate() {
        sliderHandler.removeCallbacks(sliderRunnable)
        sliderHandler.postDelayed(sliderRunnable, 250L)
    }

    private fun formatBalanceText(progress: Int): String = when {
        progress == 50 -> "L / R Channel Balance: Center (0)"
        progress < 50 -> "L / R Channel Balance: Left ${50 - progress}%"
        else -> "L / R Channel Balance: Right ${progress - 50}%"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0F17"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(42, 42, 42, 60)
        }

        val header = TextView(this).apply {
            text = "360 Cinema & Tube DSP"
            textSize = 25f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }

        val subHeader = TextView(this).apply {
            text = "Sony 360 • DTS:X Ultra • Tube Preamp • FiiO M11"
            textSize = 13f
            setTextColor(Color.parseColor("#7CA8FF"))
            setPadding(0, 4, 0, 20)
        }

        statusView = TextView(this).apply {
            text = "Status: ${M11AtmosService.statusMessage}"
            textSize = 13f
            setTextColor(Color.parseColor("#5CE1E6"))
            setPadding(0, 0, 0, 24)
        }

        root.addView(header)
        root.addView(subHeader)
        root.addView(statusView)

        val masterCard = makeCard().apply {
            masterSwitch = Switch(this@MainActivity).apply {
                text = "360 Spatial Cinema Engine"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                isChecked = M11AtmosService.isRunning
                setOnCheckedChangeListener { _, checked ->
                    if (!canToggle()) {
                        isChecked = !checked
                        return@setOnCheckedChangeListener
                    }
                    if (checked) startCinemaDsp() else stopCinemaDsp()
                }
            }
            addView(masterSwitch)
        }
        root.addView(masterCard)

        val modesTitle = TextView(this).apply {
            text = "DSP ENGINE"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#8B9BB4"))
            setPadding(8, 28, 0, 12)
        }
        root.addView(modesTitle)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(makeModeButton("Sony360", "Sony 360 RA\nOut-of-Head Stage", 650, 500))
        row1.addView(makeModeButton("DTSX", "DTS:X Ultra\nIMAX Theater", 700, 550))
        row2.addView(makeModeButton("Tube", "Tube Preamp\nWarm & Liquid", 350, 450))
        row2.addView(makeModeButton("IMAX", "IMAX Sub-Bass\nTactile Slam", 600, 750))
        root.addView(row1)
        root.addView(row2)
        highlightSelectedMode()

        val tuneCard = makeCard().apply {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 28 }
            layoutParams = lp

            tubeSwitch = Switch(this@MainActivity).apply {
                text = "2nd-Order Tube Harmonic Warmth"
                textSize = 15f
                setTextColor(Color.WHITE)
                isChecked = M11AtmosService.tubeWarmthOn
                setPadding(0, 0, 0, 24)
                setOnCheckedChangeListener { _, checked ->
                    M11AtmosService.tubeWarmthOn = checked
                    if (masterSwitch.isChecked) startCinemaDsp()
                }
            }
            addView(tubeSwitch)

            widthLabel = TextView(this@MainActivity).apply {
                text = "360 Spherical Stage Width: ${M11AtmosService.customWidth / 10}%"
                setTextColor(Color.parseColor("#D6E0F0"))
            }
            widthSlider = SeekBar(this@MainActivity).apply {
                max = 1000
                progress = M11AtmosService.customWidth
                setPadding(0, 8, 0, 24)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        M11AtmosService.customWidth = p
                        widthLabel.text = "360 Spherical Stage Width: ${p / 10}%"
                        if (fromUser && masterSwitch.isChecked) scheduleSliderUpdate()
                    }

                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        if (masterSwitch.isChecked) {
                            sliderHandler.removeCallbacks(sliderRunnable)
                            sliderRunnable.run()
                        }
                    }
                })
            }
            addView(widthLabel)
            addView(widthSlider)

            bassLabel = TextView(this@MainActivity).apply {
                text = "Sub-Bass Cinema Slam: ${M11AtmosService.customBass / 10}%"
                setTextColor(Color.parseColor("#D6E0F0"))
            }
            bassSlider = SeekBar(this@MainActivity).apply {
                max = 1000
                progress = M11AtmosService.customBass
                setPadding(0, 8, 0, 24)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        M11AtmosService.customBass = p
                        bassLabel.text = "Sub-Bass Cinema Slam: ${p / 10}%"
                        if (fromUser && masterSwitch.isChecked) scheduleSliderUpdate()
                    }

                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        if (masterSwitch.isChecked) {
                            sliderHandler.removeCallbacks(sliderRunnable)
                            sliderRunnable.run()
                        }
                    }
                })
            }
            addView(bassLabel)
            addView(bassSlider)

            balanceLabel = TextView(this@MainActivity).apply {
                text = formatBalanceText(M11AtmosService.balanceProgress)
                setTextColor(Color.parseColor("#D6E0F0"))
            }
            balanceSlider = SeekBar(this@MainActivity).apply {
                max = 100
                progress = M11AtmosService.balanceProgress
                setPadding(0, 8, 0, 8)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        M11AtmosService.balanceProgress = p
                        balanceLabel.text = formatBalanceText(p)
                        if (fromUser && masterSwitch.isChecked) scheduleSliderUpdate()
                    }

                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        if (masterSwitch.isChecked) {
                            sliderHandler.removeCallbacks(sliderRunnable)
                            sliderRunnable.run()
                        }
                    }
                })
            }
            addView(balanceLabel)
            addView(balanceSlider)
        }
        root.addView(tuneCard)

        val tip = TextView(this).apply {
            text = "M11 Tip: Set Battery Optimization to 'Don't optimize' and lock this app in Recents so Android 7.0 never pauses the WakeLock."
            textSize = 12f
            setTextColor(Color.parseColor("#7D8CA3"))
            setPadding(8, 24, 8, 0)
        }
        root.addView(tip)

        scroll.addView(root)
        setContentView(scroll)
    }

    override fun onDestroy() {
        sliderHandler.removeCallbacks(sliderRunnable)
        super.onDestroy()
    }

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 32, 36, 32)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#161D2B"))
                cornerRadius = 36f
            }
        }
    }

    private fun makeModeButton(
        modeKey: String,
        labelText: String,
        defaultWidth: Int,
        defaultBass: Int
    ): Button {
        val btn = Button(this).apply {
            text = labelText
            textSize = 13f
            isAllCaps = false
            gravity = Gravity.CENTER
            setPadding(16, 28, 16, 28)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(10, 10, 10, 10)
            }
            layoutParams = lp
            setOnClickListener {
                if (!canToggle()) return@setOnClickListener
                M11AtmosService.currentMode = modeKey
                M11AtmosService.customWidth = defaultWidth
                M11AtmosService.customBass = defaultBass
                widthSlider.progress = defaultWidth
                bassSlider.progress = defaultBass
                highlightSelectedMode()
                if (!masterSwitch.isChecked) masterSwitch.isChecked = true else startCinemaDsp()
            }
        }
        modeButtons[modeKey] = btn
        return btn
    }

    private fun highlightSelectedMode() {
        for ((mode, btn) in modeButtons) {
            val active = mode == M11AtmosService.currentMode
            btn.background = GradientDrawable().apply {
                setColor(Color.parseColor(if (active) "#1E62D0" else "#161D2B"))
                cornerRadius = 32f
            }
            btn.setTextColor(Color.WHITE)
        }
    }

    private fun sendServiceIntent(intentAction: String) {
        val intent = Intent(this, M11AtmosService::class.java).apply {
            action = intentAction
            putExtra("MODE", M11AtmosService.currentMode)
            putExtra("TUBE_WARMTH", M11AtmosService.tubeWarmthOn)
            putExtra("VIRT", (M11AtmosService.customWidth / 10).coerceIn(0, 100))
            putExtra("BASS", (M11AtmosService.customBass / 10).coerceIn(0, 100))
            putExtra("BALANCE", M11AtmosService.balanceProgress)
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun startCinemaDsp() {
        sliderHandler.removeCallbacks(sliderRunnable)
        sendServiceIntent(M11AtmosService.ACTION_UPDATE)
        statusView.postDelayed({
            statusView.text = "Status: ${M11AtmosService.statusMessage}"
        }, 250)
    }

    private fun stopCinemaDsp() {
        sliderHandler.removeCallbacks(sliderRunnable)
        val intent = Intent(this, M11AtmosService::class.java).apply {
            action = M11AtmosService.ACTION_STOP
        }
        ContextCompat.startForegroundService(this, intent)
        statusView.text = "Status: 360 Cinema DSP Bypassed"
    }
}
