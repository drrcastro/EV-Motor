package com.evmotor.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.evmotor.app.obd.LeafCanParser
import com.evmotor.app.obd.ObdConnectionState
import com.evmotor.app.obd.ObdReadMode
import com.evmotor.app.obd.PairedBtDevice
import com.evmotor.app.ui.theme.EvColors
import kotlin.math.abs

@Composable
fun ObdScreen(
    hasBluetoothPermission: Boolean,
    isBluetoothEnabled: Boolean,
    connectionState: ObdConnectionState,
    connectedDeviceName: String?,
    errorMessage: String?,
    canHz: Int,
    pairedDevices: List<PairedBtDevice>,
    readMode: ObdReadMode,
    speedScale: Float,
    hybridAccelEnabled: Boolean,
    onRequestPermissions: () -> Unit,
    onRefreshDevices: () -> Unit,
    onConnectDevice: (PairedBtDevice) -> Unit,
    onDisconnect: () -> Unit,
    onReadModeChange: (ObdReadMode) -> Unit,
    onSpeedScaleChange: (Float) -> Unit,
    onHybridAccelChange: (Boolean) -> Unit,
    onDisableDeepSleep: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Permission banner if needed
        if (!hasBluetoothPermission) {
            Card(
                colors = CardDefaults.cardColors(containerColor = EvColors.AmberWarn.copy(alpha = 0.14f)),
                border = BorderStroke(1.dp, EvColors.AmberWarn),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Permissão Bluetooth necessária",
                        fontWeight = FontWeight.Bold,
                        color = EvColors.AmberWarn
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Autoriza o acesso ao Bluetooth para listar e ligar ao Vgate iCar Pro 2S (Android-Vlink).",
                        style = MaterialTheme.typography.bodySmall,
                        color = EvColors.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onRequestPermissions,
                        colors = ButtonDefaults.buttonColors(containerColor = EvColors.AmberWarn)
                    ) {
                        Text("Conceder Permissão", color = EvColors.Background, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Connection Status Card
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Bluetooth, contentDescription = null, tint = EvColors.SecondaryCyan)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = connectedDeviceName ?: "Vgate iCar Pro 2S • Leaf ZE1",
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when (connectionState) {
                                    ObdConnectionState.DISCONNECTED -> "Desligado"
                                    ObdConnectionState.CONNECTING -> "A estabelecer ligação SPP..."
                                    ObdConnectionState.INITIALIZING -> "A configurar ELM327 (500 kbps)..."
                                    ObdConnectionState.CONNECTED -> "Ligado • $canHz frames/s"
                                    ObdConnectionState.ERROR -> "Erro de ligação"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = when (connectionState) {
                                    ObdConnectionState.CONNECTED -> EvColors.GreenOk
                                    ObdConnectionState.ERROR -> EvColors.Redline
                                    else -> EvColors.TextMuted
                                }
                            )
                        }
                    }

                    if (connectionState != ObdConnectionState.DISCONNECTED) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            border = BorderStroke(1.dp, EvColors.Redline)
                        ) {
                            Text("Desligar", color = EvColors.Redline)
                        }
                    }
                }

                if (!isBluetoothEnabled) {
                    Text(
                        text = "O Bluetooth do telemóvel está desligado.",
                        style = MaterialTheme.typography.bodySmall,
                        color = EvColors.AmberWarn
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = EvColors.Redline
                    )
                }
            }
        }

        // Paired Bluetooth Devices
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Dispositivos Emparelhados",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = onRefreshDevices) {
                        Icon(Icons.Default.Refresh, contentDescription = "Atualizar lista", tint = EvColors.SecondaryCyan)
                    }
                }

                if (pairedDevices.isEmpty()) {
                    Text(
                        text = "Nenhum dispositivo encontrado. Emparelha primeiro o 'Android-Vlink' (PIN 1234) nas definições Bluetooth do Android.",
                        style = MaterialTheme.typography.bodySmall,
                        color = EvColors.TextMuted
                    )
                } else {
                    pairedDevices.forEach { device ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = EvColors.SurfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (device.isLikelyObd) EvColors.SecondaryCyan.copy(alpha = 0.5f) else EvColors.Border
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = hasBluetoothPermission) { onConnectDevice(device) }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(text = device.name, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = device.address,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = EvColors.TextMuted
                                    )
                                }
                                if (device.isLikelyObd) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = EvColors.SecondaryCyan.copy(alpha = 0.16f)
                                    ) {
                                        Text(
                                            text = "OBD2",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = EvColors.SecondaryCyan,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // CAN Reading Mode
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Modo de Leitura CAR-CAN (Leaf ZE1)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                listOf(
                    ObdReadMode.LEAF_ZE1_UDS,
                    ObdReadMode.PASSIVE_FILTERED,
                    ObdReadMode.CYCLIC_ATCRA
                ).forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onReadModeChange(mode) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = readMode == mode,
                            onClick = { onReadModeChange(mode) },
                            colors = RadioButtonDefaults.colors(selectedColor = EvColors.PrimaryOrange)
                        )
                        Column {
                            Text(text = mode.title, fontWeight = FontWeight.Medium)
                            Text(
                                text = mode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = EvColors.TextMuted
                            )
                        }
                    }
                }
            }
        }

        // Hybrid OBD2 + Accelerometer Fusion
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Fusão Híbrida (OBD2 + Acelerómetro)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "Usa o acelerómetro a 100 Hz para eliminar atrasos de adaptadores OBD2 lentos e detetar travagem por força G no modo rápido.",
                        style = MaterialTheme.typography.bodySmall,
                        color = EvColors.TextMuted
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = hybridAccelEnabled,
                    onCheckedChange = onHybridAccelChange,
                    colors = SwitchDefaults.colors(checkedTrackColor = EvColors.SecondaryCyan)
                )
            }
        }

        // Calibration & iCar Pro 2S EV Wake-Up Fix
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Calibração & iCar Pro 2S",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Escala de velocidade do frame 0x284 (ajusta se o velocímetro diferir do painel do Leaf):",
                    style = MaterialTheme.typography.bodySmall,
                    color = EvColors.TextMuted
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val isDefaultScale = abs(speedScale - LeafCanParser.DEFAULT_SPEED_SCALE) < 0.0002f
                    OutlinedButton(
                        onClick = { onSpeedScaleChange(LeafCanParser.DEFAULT_SPEED_SCALE) },
                        border = BorderStroke(1.dp, if (isDefaultScale) EvColors.SecondaryCyan else EvColors.Border),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "0.010 (DBC Padrão)",
                            color = if (isDefaultScale) EvColors.SecondaryCyan else EvColors.TextMuted
                        )
                    }
                    OutlinedButton(
                        onClick = { onSpeedScaleChange(LeafCanParser.ALT_SPEED_SCALE_92) },
                        border = BorderStroke(1.dp, if (!isDefaultScale) EvColors.SecondaryCyan else EvColors.Border),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = "1/92 (0.01087)",
                            color = if (!isDefaultScale) EvColors.SecondaryCyan else EvColors.TextMuted
                        )
                    }
                }

                OutlinedButton(
                    onClick = onDisableDeepSleep,
                    enabled = connectionState == ObdConnectionState.CONNECTED,
                    border = BorderStroke(1.dp, EvColors.PrimaryOrange),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Desativar Deep Sleep do iCar Pro 2S (ATPP 0E)",
                        color = if (connectionState == ObdConnectionState.CONNECTED) EvColors.PrimaryOrange else EvColors.TextMuted
                    )
                }
            }
        }

        // AUX vs BT Latency Note
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.SurfaceVariant),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "Dica de Áudio: Cabo AUX vs Bluetooth",
                    style = MaterialTheme.typography.labelLarge,
                    color = EvColors.SecondaryCyan,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Para resposta imediata ao toque no pedal (< 30 ms), liga o telemóvel ao rádio do Leaf por cabo AUX (ou USB-C → jack 3.5 mm). O áudio Bluetooth A2DP do carro introduz normalmente 200–450 ms de atraso.",
                    style = MaterialTheme.typography.bodySmall,
                    color = EvColors.TextMuted
                )
            }
        }
    }
}
