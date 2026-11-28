package com.evmotor.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.evmotor.app.model.VehicleTelemetry
import com.evmotor.app.obd.CanFrame
import com.evmotor.app.obd.LeafCanParser
import com.evmotor.app.obd.ObdReadMode
import com.evmotor.app.ui.theme.EvColors
import kotlin.math.roundToInt

@Composable
fun CanDebugScreen(
    telemetry: VehicleTelemetry,
    latestFramesById: Map<Int, CanFrame>,
    debugLogs: List<String>,
    readMode: ObdReadMode,
    logPaused: Boolean,
    onToggleSniffer: () -> Unit,
    onTogglePause: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Decoded Leaf ZE1 Summary Card
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Sinais Descodificados (Leaf ZE1 UDS / CAR-CAN)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                SignalRow(
                    idHex = "0x79A / 0x180",
                    label = "Pedal / Potência Motor",
                    value = "${telemetry.throttlePercent.roundToInt()}%",
                    rawBytes = latestFramesById[LeafCanParser.CAN_ID_VCM_RESPONSE]?.hexBytes()
                        ?: latestFramesById[LeafCanParser.CAN_ID_THROTTLE]?.hexBytes() ?: "—"
                )
                SignalRow(
                    idHex = "0x79A / 0x284",
                    label = "Velocidade do Veículo",
                    value = "%.1f km/h".format(telemetry.speedKmh),
                    rawBytes = latestFramesById[LeafCanParser.CAN_ID_VCM_RESPONSE]?.hexBytes()
                        ?: latestFramesById[LeafCanParser.CAN_ID_SPEED]?.hexBytes() ?: "—"
                )
                SignalRow(
                    idHex = "0x79A / 0x292",
                    label = "Travão / Regeneração",
                    value = "${telemetry.brakePercent.roundToInt()}%",
                    rawBytes = latestFramesById[LeafCanParser.CAN_ID_BRAKE]?.hexBytes() ?: "—"
                )
                SignalRow(
                    idHex = "0x79A / 0x421",
                    label = "Alavanca",
                    value = telemetry.shifter.label,
                    rawBytes = latestFramesById[LeafCanParser.CAN_ID_SHIFTER]?.hexBytes() ?: "—"
                )
            }
        }

        // Controls row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val snifferActive = readMode == ObdReadMode.RAW_SNIFFER
            OutlinedButton(
                onClick = onToggleSniffer,
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (snifferActive) EvColors.PrimaryOrange.copy(alpha = 0.2f) else EvColors.Surface
                ),
                border = BorderStroke(1.dp, if (snifferActive) EvColors.PrimaryOrange else EvColors.Border),
                modifier = Modifier.weight(1.2f)
            ) {
                Text(
                    text = if (snifferActive) "Voltar UDS" else "Sniffer Livre",
                    color = if (snifferActive) EvColors.PrimaryOrange else EvColors.TextPrimary
                )
            }

            OutlinedButton(
                onClick = onTogglePause,
                border = BorderStroke(1.dp, EvColors.Border),
                modifier = Modifier.weight(1f)
            ) {
                Text(if (logPaused) "Retomar" else "Pausar", color = EvColors.SecondaryCyan)
            }

            OutlinedButton(
                onClick = onClearLogs,
                border = BorderStroke(1.dp, EvColors.Border),
                modifier = Modifier.weight(0.9f)
            ) {
                Text("Limpar", color = EvColors.TextMuted)
            }
        }

        // Live Log Console
        Card(
            colors = CardDefaults.cardColors(containerColor = EvColors.Surface),
            border = BorderStroke(1.dp, EvColors.Border),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (debugLogs.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Sem frames CAN ainda.\nLiga ao Vgate iCar Pro 2S no separador OBD2.",
                        style = MaterialTheme.typography.bodySmall,
                        color = EvColors.TextMuted
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    reverseLayout = true
                ) {
                    items(debugLogs.asReversed()) { line ->
                        Text(
                            text = line,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = EvColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalRow(
    idHex: String,
    label: String,
    value: String,
    rawBytes: String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "$idHex • $label",
                style = MaterialTheme.typography.bodySmall,
                color = EvColors.TextMuted
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = EvColors.SecondaryCyan
            )
        }
        Text(
            text = rawBytes,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = EvColors.TextPrimary.copy(alpha = 0.78f)
        )
    }
}
