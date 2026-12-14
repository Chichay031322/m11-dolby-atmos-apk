package com.fiio.m11atmos

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private var dspService: M11AtmosService? = null
    private var isBound by mutableStateOf(false)

    // Reactive UI State synced directly with M11AtmosService
    private var masterOn by mutableStateOf(true)
    private var sony360On by mutableStateOf(true)
    private var sony360Amount by mutableFloatStateOf(0.75f)

    private var dtsxTubeOn by mutableStateOf(true)
    private var dtsxTubeAmount by mutableFloatStateOf(0.60f)

    private var imaxSubOn by mutableStateOf(true)
    private var imaxSubAmount by mutableFloatStateOf(0.70f)

    private var balanceValue by mutableFloatStateOf(0.0f)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as? M11AtmosService.LocalBinder)?.getService() ?: return
            dspService = service
            isBound = true

            masterOn = service.masterEnabled
            sony360On = service.sony360Enabled
            sony360Amount = service.sony360Level
            dtsxTubeOn = service.dtsxTubeEnabled
            dtsxTubeAmount = service.dtsxTubeDrive
            imaxSubOn = service.imaxSubEnabled
            imaxSubAmount = service.imaxSubSlam
            balanceValue = service.channelBalance
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            dspService = null
            isBound = false
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val serviceIntent = Intent(this, M11AtmosService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF0E1117),
                    surface = Color(0xFF161B22),
                    primary = Color(0xFF38BDF8),
                    secondary = Color(0xFFF59E0B),
                    tertiary = Color(0xFF10B981)
                )
            ) {
                M11DspScreen()
            }
        }
    }

    override fun onDestroy() {
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        super.onDestroy()
    }

    private fun pushUpdateToService() {
        dspService?.apply {
            masterEnabled = masterOn
            sony360Enabled = sony360On
            sony360Level = sony360Amount
            dtsxTubeEnabled = dtsxTubeOn
            dtsxTubeDrive = dtsxTubeAmount
            imaxSubEnabled = imaxSubOn
            imaxSubSlam = imaxSubAmount
            channelBalance = balanceValue
            applyAllDspParameters()
        }
    }

    @Composable
    private fun M11DspScreen() {
        val scrollState = rememberScrollState()

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "FiiO M11 Spatial DSP",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = if (isBound) "Engine Connected • Zero-Clip Limiter Active" else "Connecting DSP...",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Switch(
                        checked = masterOn,
                        onCheckedChange = {
                            masterOn = it
                            pushUpdateToService()
                        }
                    )
                }

                DspEngineCard(
                    title = "Sony 360 RA Out-of-Head Stage",
                    subtitle = "3D holographic soundstage, pinna separation & airy height",
                    accentColor = Color(0xFF38BDF8),
                    enabled = sony360On && masterOn,
                    onToggle = {
                        sony360On = it
                        pushUpdateToService()
                    },
                    value = sony360Amount,
                    valueLabel = "${(sony360Amount * 100).roundToInt()}% Stage Width",
                    onValueChange = {
                        sony360Amount = it
                        pushUpdateToService()
                    }
                )

                DspEngineCard(
                    title = "DTS:X Ultra Tube Preamp",
                    subtitle = "Warm even-order harmonic richness & smooth vocal body",
                    accentColor = Color(0xFFF59E0B),
                    enabled = dtsxTubeOn && masterOn,
                    onToggle = {
                        dtsxTubeOn = it
                        pushUpdateToService()
                    },
                    value = dtsxTubeAmount,
                    valueLabel = "${(dtsxTubeAmount * 100).roundToInt()}% Tube Warmth",
                    onValueChange = {
                        dtsxTubeAmount = it
                        pushUpdateToService()
                    }
                )

                DspEngineCard(
                    title = "IMAX Sub-Bass Tactile",
                    subtitle = "Deep 31Hz sub slam, wide out-of-head bass & 250Hz de-mud",
                    accentColor = Color(0xFF10B981),
                    enabled = imaxSubOn && masterOn,
                    onToggle = {
                        imaxSubOn = it
                        pushUpdateToService()
                    },
                    value = imaxSubAmount,
                    valueLabel = "${(imaxSubAmount * 100).roundToInt()}% Tactile Slam",
                    onValueChange = {
                        imaxSubAmount = it
                        pushUpdateToService()
                    }
                )

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Left / Right Channel Balance",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                            TextButton(
                                onClick = {
                                    balanceValue = 0.0f
                                    pushUpdateToService()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("Center", fontSize = 12.sp, color = Color(0xFF38BDF8))
                            }
                        }

                        val balText = when {
                            balanceValue < -0.02f -> "Left ${(-balanceValue * 100).roundToInt()}%"
                            balanceValue > 0.02f -> "Right ${(balanceValue * 100).roundToInt()}%"
                            else -> "Center (0%)"
                        }

                        Text(
                            text = balText,
                            fontSize = 13.sp,
                            color = Color(0xFF94A3B8)
                        )

                        Slider(
                            value = balanceValue,
                            onValueChange = {
                                balanceValue = if (it in -0.04f..0.04f) 0.0f else it
                                pushUpdateToService()
                            },
                            valueRange = -1.0f..1.0f,
                            enabled = masterOn
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("L", fontSize = 12.sp, color = Color(0xFF64748B))
                            Text("C", fontSize = 12.sp, color = Color(0xFF64748B))
                            Text("R", fontSize = 12.sp, color = Color(0xFF64748B))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun DspEngineCard(
        title: String,
        subtitle: String,
        accentColor: Color,
        enabled: Boolean,
        onToggle: (Boolean) -> Unit,
        value: Float,
        valueLabel: String,
        onValueChange: (Float) -> Unit
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (enabled) accentColor else Color(0xFF94A3B8)
                        )
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = onToggle
                    )
                }

                Text(
                    text = valueLabel,
                    fontSize = 13.sp,
                    color = Color.White
                )

                Slider(
                    value = value,
                    onValueChange = onValueChange,
                    valueRange = 0.0f..1.0f,
                    enabled = enabled,
                    colors = SliderDefaults.colors(
                        thumbColor = accentColor,
                        activeTrackColor = accentColor
                    )
                )
            }
        }
    }
}
