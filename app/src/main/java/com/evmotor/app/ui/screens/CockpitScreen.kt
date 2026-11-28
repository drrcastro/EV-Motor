package com.evmotor.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.evmotor.app.audio.SoundPackDescriptor
import com.evmotor.app.audio.SoundPackSource
import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import com.evmotor.app.model.ExhaustMode
import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.obd.ObdConnectionState
import com.evmotor.app.sensors.SensorFusionSnapshot
import com.evmotor.app.ui.theme.EvColors
import com.evmotor.app.viewmodel.DataSourceMode
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun CockpitScreen(
    engineState: EngineState,
    selectedProfile: EngineProfile,
    soundPacks: List<SoundPackDescriptor>,
    selectedPack: SoundPackDescriptor?,
    isLoadingPack: Boolean,
    importMessage: String?,
    dataSourceMode: DataSourceMode,
    obdState: ObdConnectionState,
    canHz: Int,
    isAudioRunning: Boolean,
    masterVolume: Float,
    loudnessBoostEnabled: Boolean,
    exhaustMode: ExhaustMode,
    sensorSnapshot: SensorFusionSnapshot,
    maxAccelG: Float,
    hasLocationPermission: Boolean,
    hybridObdAccelEnabled: Boolean,
    simThrottle: Float,
    simBrake: Float,
    simShifter: ShifterPosition,
    onSelectDataSource: (DataSourceMode) -> Unit,
    onRequestLocationPermission: () -> Unit,
    onCalibrateSensors: () -> Unit,
    onInvertSensorAxis: () -> Unit,
    onMaxAccelGChange: (Float) -> Unit,
    onSelectSoundPack: (SoundPackDescriptor) -> Unit,
    onImportSoundPackClick: () -> Unit,
    onDeleteSoundPack: (SoundPackDescriptor) -> Unit,
    onDismissImportMessage: () -> Unit,
    onToggleAudio: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onLoudnessBoostChange: (Boolean) -> Unit,
    onExhaustModeChange: (ExhaustMode) -> Unit,
    onToggleManualMode: (Boolean) -> Unit,
    onShiftUp: () -> Unit,
    onShiftDown: () -> Unit,
    onSimThrottleChange: (Float) -> Unit,
    onSimBrakeChange: (Float) -> Unit,
    onSimShifterChange: (ShifterPosition) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Source selector + status badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DataSourceMode.entries.forEach { mode ->
                    val selected = mode == dataSourceMode
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectDataSource(mode) },
                        label = {
                            Text(
                                text = mode.label,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = EvColors.SecondaryCyan.copy(alpha = 0.2f),
                            selectedLabelColor = EvColors.SecondaryCyan
                        )
                    )
                }
            }

            ObdMiniBadge(
                dataSourceMode = dataSourceMode,
                obdState = obdState,
                canHz = canHz,
                hasGpsFix = sensorSnapshot.hasGpsFix,
                hybridObdAccelEnabled = hybridObdAccelEnabled
            )
        }

        // Main Tachometer Card
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                TachometerGauge(
                    rpm = engineState.rpm,
                    redlineRpm = selectedProfile.redlineRpm,
                    maxRpm = selectedProfile.maxRpm,
                    gear = engineState.gear,
                    shifter = engineState.shifter,
                    speedKmh = engineState.speedKmh,
                    isShiftCut = engineState.isShiftCut,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                TelemetryBar(
                    label = "Acelerador",
                    valueText = "${engineState.throttlePercent.roundToInt()}%",
                    progress = engineState.throttlePercent / 100f,
                    color = EvColors.PrimaryOrange
                )
                Spacer(modifier = Modifier.height(6.dp))
                TelemetryBar(
                    label = "Travão",
                    valueText = "${engineState.brakePercent.roundToInt()}%",
                    progress = engineState.brakePercent / 100f,
                    color = EvColors.Redline
                )
                if (selectedProfile.hasTurbo) {
                    Spacer(modifier = Modifier.height(6.dp))
                    TelemetryBar(
                        label = "Turbo Boost",
                        valueText = "%.2f bar".format(engineState.turboBoost * 1.45f),
                        progress = engineState.turboBoost,
                        color = EvColors.SecondaryCyan
                    )
                }
            }
        }

        // Engine Start/Stop + Volume + Transmission controls
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = onToggleAudio,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isAudioRunning) EvColors.Redline else EvColors.PrimaryOrange
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                    ) {
                        Icon(
                            imageVector = if (isAudioRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isAudioRunning) "DESLIGAR SOM" else "LIGAR MOTOR",
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Manual",
                            style = MaterialTheme.typography.bodyMedium,
                            color = EvColors.TextMuted
                        )
                        Switch(
                            checked = engineState.manualMode,
                            onCheckedChange = onToggleManualMode,
                            colors = SwitchDefaults.colors(checkedTrackColor = EvColors.PrimaryOrange)
                        )
                    }
                }

                if (engineState.manualMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onShiftDown,
                            modifier = Modifier.weight(1f),
                            border = BorderStroke(1.dp, EvColors.SecondaryCyan)
                        ) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = EvColors.SecondaryCyan)
                            Spacer(Modifier.width(4.dp))
                            Text("Reduzir (-)", color = EvColors.SecondaryCyan)
                        }
                        OutlinedButton(
                            onClick = onShiftUp,
                            modifier = Modifier.weight(1f),
                            border = BorderStroke(1.dp, EvColors.PrimaryOrange)
                        ) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = null, tint = EvColors.PrimaryOrange)
                            Spacer(Modifier.width(4.dp))
                            Text("Subir (+)", color = EvColors.PrimaryOrange)
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Volume",
                        tint = EvColors.TextMuted
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Slider(
                        value = masterVolume,
                        onValueChange = onVolumeChange,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = EvColors.PrimaryOrange,
                            activeTrackColor = EvColors.PrimaryOrange
                        )
                    )
                    Text(
                        text = "${(masterVolume * 100).roundToInt()}%",
                        fontFamily = FontFamily.Monospace,
                        color = EvColors.TextPrimary,
                        modifier = Modifier.width(42.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (loudnessBoostEnabled) {
                            EvColors.PrimaryOrange.copy(alpha = 0.22f)
                        } else {
                            EvColors.SurfaceVariant
                        },
                        border = BorderStroke(
                            1.dp,
                            if (loudnessBoostEnabled) EvColors.PrimaryOrange else EvColors.Border
                        ),
                        modifier = Modifier.clickable { onLoudnessBoostChange(!loudnessBoostEnabled) }
                    ) {
                        Text(
                            text = "+6dB",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = if (loudnessBoostEnabled) EvColors.PrimaryOrange else EvColors.TextMuted,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }

                // Exhaust Mode selector: Normal / Sport / Race
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Escape:",
                        style = MaterialTheme.typography.bodySmall,
                        color = EvColors.TextMuted
                    )
                    ExhaustMode.entries.forEach { mode ->
                        val active = mode == exhaustMode
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) EvColors.PrimaryOrange.copy(alpha = 0.2f) else EvColors.SurfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (active) EvColors.PrimaryOrange else EvColors.Border
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onExhaustModeChange(mode) }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(vertical = 6.dp)
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) EvColors.PrimaryOrange else EvColors.TextMuted
                                )
                            }
                        }
                    }
                }
            }
        }

        // Sound Packs (Multi-Sample WAV + Import .zip)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Sound Packs (Multi-Sample)",
                    style = MaterialTheme.typography.titleSmall,
                    color = EvColors.TextMuted
                )
                if (isLoadingPack) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = EvColors.SecondaryCyan
                    )
                }
            }

            OutlinedButton(
                onClick = onImportSoundPackClick,
                border = BorderStroke(1.dp, EvColors.SecondaryCyan),
                shape = RoundedCornerShape(10.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.FileUpload,
                    contentDescription = null,
                    tint = EvColors.SecondaryCyan,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Importar .zip",
                    style = MaterialTheme.typography.labelMedium,
                    color = EvColors.SecondaryCyan
                )
            }
        }

        if (!importMessage.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = EvColors.SurfaceVariant,
                border = BorderStroke(1.dp, EvColors.SecondaryCyan.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = importMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = EvColors.TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismissImportMessage,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Fechar",
                            tint = EvColors.TextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            soundPacks.forEach { pack ->
                val isSelected = pack.id == selectedPack?.id
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) EvColors.PrimaryOrange.copy(alpha = 0.16f) else EvColors.Surface,
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) EvColors.PrimaryOrange else EvColors.Border
                    ),
                    modifier = Modifier
                        .width(195.dp)
                        .clickable { onSelectSoundPack(pack) }
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (pack.sourceType == SoundPackSource.SYNTH_FALLBACK) {
                                    EvColors.SurfaceVariant
                                } else {
                                    EvColors.SecondaryCyan.copy(alpha = 0.16f)
                                }
                            ) {
                                Text(
                                    text = pack.badgeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (pack.sourceType == SoundPackSource.SYNTH_FALLBACK) {
                                        EvColors.TextMuted
                                    } else {
                                        EvColors.SecondaryCyan
                                    },
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }

                            if (pack.sourceType == SoundPackSource.USER_IMPORTED) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Remover",
                                    tint = EvColors.TextMuted,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { onDeleteSoundPack(pack) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = pack.name,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (isSelected) EvColors.PrimaryOrange else EvColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = pack.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = EvColors.TextMuted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Built-in Simulator Controls or Phone Sensor Controls
        when (dataSourceMode) {
            DataSourceMode.SIMULATOR -> {
                SimulatorControlsCard(
                    throttle = simThrottle,
                    brake = simBrake,
                    shifter = simShifter,
                    onThrottleChange = onSimThrottleChange,
                    onBrakeChange = onSimBrakeChange,
                    onShifterChange = onSimShifterChange
                )
            }

            DataSourceMode.SENSORS_GPS -> {
                SensorControlsCard(
                    snapshot = sensorSnapshot,
                    maxAccelG = maxAccelG,
                    hasLocationPermission = hasLocationPermission,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onCalibrate = onCalibrateSensors,
                    onInvertAxis = onInvertSensorAxis,
                    onMaxAccelGChange = onMaxAccelGChange
                )
            }

            DataSourceMode.OBD2_LEAF -> Unit
        }
    }
}

@Composable
private fun ObdMiniBadge(
    dataSourceMode: DataSourceMode,
    obdState: ObdConnectionState,
    canHz: Int,
    hasGpsFix: Boolean,
    hybridObdAccelEnabled: Boolean
) {
    val (dotColor, text) = when {
        dataSourceMode == DataSourceMode.SIMULATOR -> EvColors.SecondaryCyan to "SIM 100 Hz"
        dataSourceMode == DataSourceMode.SENSORS_GPS ->
            if (hasGpsFix) EvColors.GreenOk to "GPS + G" else EvColors.AmberWarn to "Acel. G"
        obdState == ObdConnectionState.CONNECTED ->
            EvColors.GreenOk to if (hybridObdAccelEnabled) "CAN+G ${canHz}Hz" else "CAN ${canHz} Hz"
        obdState == ObdConnectionState.CONNECTING || obdState == ObdConnectionState.INITIALIZING ->
            EvColors.AmberWarn to "A ligar..."
        obdState == ObdConnectionState.ERROR -> EvColors.Redline to "Erro OBD"
        else -> EvColors.TextMuted to "Desligado"
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = EvColors.SurfaceVariant,
        border = BorderStroke(1.dp, EvColors.Border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = EvColors.TextPrimary
            )
        }
    }
}

@Composable
private fun TachometerGauge(
    rpm: Float,
    redlineRpm: Float,
    maxRpm: Float,
    gear: Int,
    shifter: ShifterPosition,
    speedKmh: Float,
    isShiftCut: Boolean,
    modifier: Modifier = Modifier
) {
    val safeMaxRpm = maxRpm.coerceAtLeast(redlineRpm + 200f)
    val rpmFraction = (rpm / safeMaxRpm).coerceIn(0f, 1f)
    val redlineFraction = (redlineRpm / safeMaxRpm).coerceIn(0f, 1f)
    val gearText = when (shifter) {
        ShifterPosition.PARK -> "P"
        ShifterPosition.REVERSE -> "R"
        ShifterPosition.NEUTRAL -> "N"
        ShifterPosition.DRIVE, ShifterPosition.ECO, ShifterPosition.UNKNOWN -> gear.toString()
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val diameter = size.minDimension * 0.92f
            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f + 12f)
            val arcSize = Size(diameter, diameter)
            val strokeWidth = 18.dp.toPx()

            val startAngle = 140f
            val totalSweep = 260f

            drawArc(
                color = EvColors.SurfaceVariant,
                startAngle = startAngle,
                sweepAngle = totalSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )

            val redlineSweep = totalSweep * (1f - redlineFraction)
            drawArc(
                color = EvColors.Redline.copy(alpha = 0.35f),
                startAngle = startAngle + totalSweep * redlineFraction,
                sweepAngle = redlineSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )

            val activeColor = when {
                rpm >= redlineRpm -> EvColors.Redline
                rpmFraction > 0.68f -> EvColors.PrimaryOrange
                else -> EvColors.SecondaryCyan
            }
            drawArc(
                brush = Brush.sweepGradient(
                    colors = listOf(EvColors.SecondaryCyan, EvColors.PrimaryOrange, activeColor)
                ),
                startAngle = startAngle,
                sweepAngle = totalSweep * rpmFraction,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )

            val radius = diameter / 2f
            val center = Offset(topLeft.x + radius, topLeft.y + radius)
            val ticks = (safeMaxRpm / 1000f).roundToInt().coerceIn(5, 10)
            for (i in 0..ticks) {
                val tickRpm = i * 1000f
                val tickFraction = (tickRpm / safeMaxRpm).coerceIn(0f, 1f)
                val angleDeg = startAngle + totalSweep * tickFraction
                val rad = Math.toRadians(angleDeg.toDouble())
                val inner = radius - strokeWidth * 0.85f
                val outer = radius + strokeWidth * 0.15f
                drawLine(
                    color = if (tickRpm >= redlineRpm) EvColors.Redline else EvColors.TextMuted.copy(alpha = 0.6f),
                    start = Offset(
                        center.x + (inner * cos(rad)).toFloat(),
                        center.y + (inner * sin(rad)).toFloat()
                    ),
                    end = Offset(
                        center.x + (outer * cos(rad)).toFloat(),
                        center.y + (outer * sin(rad)).toFloat()
                    ),
                    strokeWidth = 2.dp.toPx()
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = gearText,
                fontSize = 44.sp,
                fontWeight = FontWeight.Black,
                color = if (isShiftCut) EvColors.PrimaryOrange else EvColors.TextPrimary
            )
            Text(
                text = "${rpm.roundToInt()} RPM",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = if (rpm >= redlineRpm) EvColors.Redline else EvColors.SecondaryCyan
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "${speedKmh.roundToInt()} km/h",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                color = EvColors.TextMuted
            )
        }
    }
}

@Composable
private fun TelemetryBar(
    label: String,
    valueText: String,
    progress: Float,
    color: Color
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = label, style = MaterialTheme.typography.bodySmall, color = EvColors.TextMuted)
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = EvColors.TextPrimary
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = color,
            trackColor = EvColors.SurfaceVariant
        )
    }
}

@Composable
private fun SensorControlsCard(
    snapshot: SensorFusionSnapshot,
    maxAccelG: Float,
    hasLocationPermission: Boolean,
    onRequestLocationPermission: () -> Unit,
    onCalibrate: () -> Unit,
    onInvertAxis: () -> Unit,
    onMaxAccelGChange: (Float) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
        border = BorderStroke(1.dp, EvColors.Border),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Sensores do Telemóvel (GPS + G)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = when {
                        snapshot.isCalibrating -> EvColors.AmberWarn.copy(alpha = 0.2f)
                        snapshot.isCalibrated -> EvColors.GreenOk.copy(alpha = 0.2f)
                        else -> EvColors.SurfaceVariant
                    }
                ) {
                    Text(
                        text = when {
                            snapshot.isCalibrating -> "Acelera a direito..."
                            snapshot.isCalibrated -> "Calibrado"
                            else -> "Padrão (Suporte)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            snapshot.isCalibrating -> EvColors.AmberWarn
                            snapshot.isCalibrated -> EvColors.GreenOk
                            else -> EvColors.TextMuted
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (!hasLocationPermission) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = EvColors.AmberWarn.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, EvColors.AmberWarn),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Autoriza o GPS para corrigir a velocidade.",
                            style = MaterialTheme.typography.bodySmall,
                            color = EvColors.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onRequestLocationPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = EvColors.AmberWarn)
                        ) {
                            Text("Autorizar", color = EvColors.Background, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (snapshot.hasGpsFix) {
                        "GPS: %.0f km/h (±%.0fm)".format(snapshot.gpsSpeedKmh, snapshot.gpsAccuracyM)
                    } else {
                        "GPS: à procura de sinal..."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = EvColors.TextMuted
                )
                Text(
                    text = "Força G: %+.2f g".format(snapshot.forwardAccelG),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = if (snapshot.forwardAccelG >= 0f) EvColors.SecondaryCyan else EvColors.Redline
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onCalibrate,
                    border = BorderStroke(1.dp, EvColors.SecondaryCyan),
                    modifier = Modifier.weight(1.3f)
                ) {
                    Text(
                        text = if (snapshot.isCalibrating) "A calibrar..." else "Calibrar Frente",
                        color = EvColors.SecondaryCyan,
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedButton(
                    onClick = onInvertAxis,
                    border = BorderStroke(1.dp, EvColors.Border),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (snapshot.axisInverted) "Eixo: Invertido" else "Inverter (±)",
                        color = EvColors.TextPrimary
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Fundo %.2fg".format(maxAccelG),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(86.dp)
                )
                Slider(
                    value = maxAccelG,
                    onValueChange = onMaxAccelGChange,
                    valueRange = 0.22f..0.65f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = EvColors.SecondaryCyan,
                        activeTrackColor = EvColors.SecondaryCyan
                    )
                )
            }

            Text(
                text = "Fixa o telemóvel num suporte firme. Toca em 'Calibrar Frente' e faz um arranque curto a direito para alinhar ao teu suporte.",
                style = MaterialTheme.typography.bodySmall,
                color = EvColors.TextMuted
            )
        }
    }
}

@Composable
private fun SimulatorControlsCard(
    throttle: Float,
    brake: Float,
    shifter: ShifterPosition,
    onThrottleChange: (Float) -> Unit,
    onBrakeChange: (Float) -> Unit,
    onShifterChange: (ShifterPosition) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
        border = BorderStroke(1.dp, EvColors.Border),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Simulador de Pedais (Teste em Casa)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ShifterPosition.PARK,
                        ShifterPosition.REVERSE,
                        ShifterPosition.NEUTRAL,
                        ShifterPosition.DRIVE
                    ).forEach { pos ->
                        val active = shifter == pos
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) EvColors.SecondaryCyan.copy(alpha = 0.22f) else EvColors.SurfaceVariant,
                            border = BorderStroke(1.dp, if (active) EvColors.SecondaryCyan else EvColors.Border),
                            modifier = Modifier.clickable { onShifterChange(pos) }
                        ) {
                            Text(
                                text = pos.label,
                                fontWeight = FontWeight.Bold,
                                color = if (active) EvColors.SecondaryCyan else EvColors.TextMuted,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = EvColors.Redline.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, EvColors.Redline),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    onBrakeChange(90f)
                                    tryAwaitRelease()
                                    onBrakeChange(0f)
                                }
                            )
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("SEGURAR TRAVÃO", fontWeight = FontWeight.Bold, color = EvColors.Redline)
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = EvColors.PrimaryOrange.copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, EvColors.PrimaryOrange),
                    modifier = Modifier
                        .weight(1.3f)
                        .height(46.dp)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    onThrottleChange(100f)
                                    tryAwaitRelease()
                                    onThrottleChange(0f)
                                }
                            )
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("ACELERAR A FUNDO", fontWeight = FontWeight.Bold, color = EvColors.PrimaryOrange)
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Pedal ${throttle.roundToInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(86.dp)
                )
                Slider(
                    value = throttle,
                    onValueChange = onThrottleChange,
                    valueRange = 0f..100f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = EvColors.PrimaryOrange,
                        activeTrackColor = EvColors.PrimaryOrange
                    )
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Travão ${brake.roundToInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.width(86.dp)
                )
                Slider(
                    value = brake,
                    onValueChange = onBrakeChange,
                    valueRange = 0f..100f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = EvColors.Redline,
                        activeTrackColor = EvColors.Redline
                    )
                )
            }
        }
    }
}
