package com.evmotor.app.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.evmotor.app.model.VehicleTelemetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

enum class ObdConnectionState {
    DISCONNECTED,
    CONNECTING,
    INITIALIZING,
    CONNECTED,
    ERROR
}

enum class ObdReadMode(val title: String, val description: String) {
    PASSIVE_FILTERED(
        title = "Passivo Rápido (0x180 + 0x284)",
        description = "Máxima fluidez no iCar Pro 2S: escuta só Pedal e Velocidade com filtro por hardware."
    ),
    CYCLIC_ATCRA(
        title = "Alternado Completo (+ Travão/Alavanca)",
        description = "Captura Pedal, Velocidade, Travão (0x292) e Alavanca (0x421) sem encher o buffer."
    ),
    RAW_SNIFFER(
        title = "Sniffer Livre (Diagnóstico)",
        description = "Escuta todo o barramento CAR-CAN para validar IDs no ecrã CAN Debug."
    )
}

data class PairedBtDevice(
    val name: String,
    val address: String,
    val isLikelyObd: Boolean
)

/**
 * Bluetooth Classic SPP client for ELM327 / Vgate iCar Pro 2S ("Android-Vlink")
 * streaming Nissan Leaf ZE1 CAR-CAN frames (500 kbps, 11-bit).
 */
class ObdBluetoothManager(
    context: Context,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext
    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val _connectionState = MutableStateFlow(ObdConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ObdConnectionState> = _connectionState.asStateFlow()

    private val _connectedDeviceName = MutableStateFlow<String?>(null)
    val connectedDeviceName: StateFlow<String?> = _connectedDeviceName.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _telemetry = MutableStateFlow(VehicleTelemetry())
    val telemetry: StateFlow<VehicleTelemetry> = _telemetry.asStateFlow()

    private val _canHz = MutableStateFlow(0)
    val canHz: StateFlow<Int> = _canHz.asStateFlow()

    private val _latestFramesById = MutableStateFlow<Map<Int, CanFrame>>(emptyMap())
    val latestFramesById: StateFlow<Map<Int, CanFrame>> = _latestFramesById.asStateFlow()

    private val _debugLogs = MutableStateFlow<List<String>>(emptyList())
    val debugLogs: StateFlow<List<String>> = _debugLogs.asStateFlow()

    @Volatile
    var speedScale: Float = LeafCanParser.DEFAULT_SPEED_SCALE

    @Volatile
    var readMode: ObdReadMode = ObdReadMode.PASSIVE_FILTERED
        set(value) {
            if (field != value) {
                field = value
                modeChanged = true
            }
        }

    @Volatile
    var logPaused: Boolean = false

    @Volatile
    private var modeChanged: Boolean = false

    @Volatile
    private var pendingDeepSleepDisable: Boolean = false

    private var connectionJob: Job? = null
    private var activeSocket: BluetoothSocket? = null

    private val logRing = ArrayDeque<String>(MAX_LOG_LINES)
    private val framesMap = LinkedHashMap<Int, CanFrame>(16)

    fun isBluetoothAvailable(): Boolean = bluetoothAdapter != null

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<PairedBtDevice> {
        val adapter = bluetoothAdapter ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty().map { device ->
                val safeName = device.name?.ifBlank { device.address } ?: device.address
                val upper = safeName.uppercase()
                val likely = upper.contains("VLINK") ||
                    upper.contains("VGATE") ||
                    upper.contains("ICAR") ||
                    upper.contains("OBD") ||
                    upper.contains("ELM") ||
                    upper.contains("KONNWEI") ||
                    upper.contains("VLINKER")
                PairedBtDevice(
                    name = safeName,
                    address = device.address,
                    isLikelyObd = likely
                )
            }.sortedWith(compareByDescending<PairedBtDevice> { it.isLikelyObd }.thenBy { it.name })
        } catch (se: SecurityException) {
            appendLog("Permissão Bluetooth em falta: ${se.message}")
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String, displayName: String) {
        disconnect()
        _errorMessage.value = null
        _connectedDeviceName.value = displayName
        _connectionState.value = ObdConnectionState.CONNECTING
        appendLog("A ligar a $displayName ($address)...")

        connectionJob = scope.launch(Dispatchers.IO) {
            var socket: BluetoothSocket? = null
            try {
                val adapter = bluetoothAdapter
                    ?: throw IOException("Adaptador Bluetooth indisponível neste dispositivo.")
                if (!adapter.isEnabled) {
                    throw IOException("O Bluetooth está desligado.")
                }

                try {
                    adapter.cancelDiscovery()
                } catch (_: SecurityException) {
                    // Safe to ignore if scan permission was not granted
                }

                val device: BluetoothDevice = adapter.getRemoteDevice(address)
                socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                activeSocket = socket
                socket.connect()

                _connectionState.value = ObdConnectionState.INITIALIZING
                appendLog("Ligação SPP estabelecida. A inicializar ELM327 / iCar Pro 2S...")

                val input = BufferedInputStream(socket.inputStream, 4096)
                val output = socket.outputStream

                initializeElm327(input, output)

                _connectionState.value = ObdConnectionState.CONNECTED
                appendLog("Pronto! A ler barramento CAR-CAN do Nissan Leaf ZE1 (500 kbps).")

                runStreamingLoop(input, output)
            } catch (_: CancellationException) {
                appendLog("Ligação OBD2 terminada.")
            } catch (se: SecurityException) {
                val msg = "Permissão Bluetooth recusada: ${se.message}"
                _errorMessage.value = msg
                _connectionState.value = ObdConnectionState.ERROR
                appendLog("ERRO: $msg")
            } catch (e: Exception) {
                if (isActive) {
                    val msg = e.message ?: "Falha na ligação OBD2"
                    _errorMessage.value = msg
                    _connectionState.value = ObdConnectionState.ERROR
                    appendLog("ERRO: $msg")
                }
            } finally {
                closeSocketQuietly(socket)
                activeSocket = null
                _canHz.value = 0
                if (_connectionState.value != ObdConnectionState.ERROR) {
                    _connectionState.value = ObdConnectionState.DISCONNECTED
                }
            }
        }
    }

    fun disconnect() {
        connectionJob?.cancel()
        connectionJob = null
        closeSocketQuietly(activeSocket)
        activeSocket = null
        _canHz.value = 0
        _connectionState.value = ObdConnectionState.DISCONNECTED
    }

    fun requestDisableDeepSleep() {
        if (_connectionState.value == ObdConnectionState.CONNECTED) {
            pendingDeepSleepDisable = true
            appendLog("Agendado comando ATPP para desativar deep sleep do iCar Pro 2S...")
        } else {
            appendLog("Liga primeiro ao iCar Pro 2S para enviar ATPP 0E SV 7A.")
        }
    }

    fun clearLogs() {
        synchronized(logRing) {
            logRing.clear()
            _debugLogs.value = emptyList()
        }
    }

    private suspend fun initializeElm327(input: InputStream, output: OutputStream) {
        sendCommand(output, input, "ATZ", timeoutMs = 1800)
        sendCommand(output, input, "ATE0", timeoutMs = 800)
        sendCommand(output, input, "ATL0", timeoutMs = 800)
        sendCommand(output, input, "ATS0", timeoutMs = 800)
        sendCommand(output, input, "ATH1", timeoutMs = 800)
        sendCommand(output, input, "ATSP6", timeoutMs = 800)
        sendCommand(output, input, "ATCAF0", timeoutMs = 800)
    }

    private suspend fun runStreamingLoop(input: InputStream, output: OutputStream) {
        var frameCounter = 0
        var lastHzTickMs = System.currentTimeMillis()
        var lastMapPublishMs = 0L

        fun recordFrame(line: String, now: Long) {
            val frame = LeafCanParser.parseRawLine(line, now)
            if (frame != null) {
                frameCounter++
                _telemetry.value = LeafCanParser.applyFrame(_telemetry.value, frame, speedScale)
                synchronized(framesMap) {
                    framesMap[frame.id] = frame
                    if (now - lastMapPublishMs >= 100L) {
                        _latestFramesById.value = framesMap.toMap()
                        lastMapPublishMs = now
                    }
                }
            }
            if (!logPaused && line.isNotBlank()) {
                appendLog(line)
            }
            if (now - lastHzTickMs >= 1000L) {
                _canHz.value = frameCounter
                frameCounter = 0
                lastHzTickMs = now
            }
        }

        while (scope.isActive && _connectionState.value == ObdConnectionState.CONNECTED) {
            if (pendingDeepSleepDisable) {
                pendingDeepSleepDisable = false
                stopMonitor(output, input)
                appendLog(">> A configurar iCar Pro 2S sem deep sleep...")
                sendCommand(output, input, "ATPP 0E SV 7A", timeoutMs = 1000)
                sendCommand(output, input, "ATPP 0E ON", timeoutMs = 1000)
                sendCommand(output, input, "ATZ", timeoutMs = 1800)
                initializeElm327(input, output)
            }

            modeChanged = false
            when (readMode) {
                ObdReadMode.PASSIVE_FILTERED -> {
                    // Passes 0x180 & 0x284 (and narrow family) via hardware mask
                    sendCommand(output, input, "ATCF 080", timeoutMs = 600)
                    sendCommand(output, input, "ATCM 4FB", timeoutMs = 600)
                    writeLine(output, "ATMA")

                    readMonitorStream(input) { line, now ->
                        if (line.contains("BUFFER FULL", ignoreCase = true) ||
                            line.contains("STOPPED", ignoreCase = true) ||
                            line == ">"
                        ) {
                            appendLog("Reiniciar stream CAN ($line)...")
                            return@readMonitorStream false
                        }
                        recordFrame(line, now)
                        !modeChanged && !pendingDeepSleepDisable
                    }
                    stopMonitor(output, input)
                }

                ObdReadMode.RAW_SNIFFER -> {
                    sendCommand(output, input, "ATCF 000", timeoutMs = 600)
                    sendCommand(output, input, "ATCM 000", timeoutMs = 600)
                    writeLine(output, "ATMA")

                    readMonitorStream(input) { line, now ->
                        if (line.contains("BUFFER FULL", ignoreCase = true) ||
                            line.contains("STOPPED", ignoreCase = true) ||
                            line == ">"
                        ) {
                            appendLog("Buffer cheio no sniffer, a retomar...")
                            return@readMonitorStream false
                        }
                        recordFrame(line, now)
                        !modeChanged && !pendingDeepSleepDisable
                    }
                    stopMonitor(output, input)
                }

                ObdReadMode.CYCLIC_ATCRA -> {
                    var cycle = 0
                    while (scope.isActive && !modeChanged && !pendingDeepSleepDisable) {
                        val targetId = when {
                            cycle % 10 == 4 -> "292" // Brake pressure
                            cycle % 10 == 9 -> "421" // Shifter position
                            cycle % 2 == 0 -> "180"  // Throttle pedal
                            else -> "284"            // Vehicle speed
                        }
                        cycle++
                        sendCommand(output, input, "ATCRA $targetId", timeoutMs = 400, quiet = true)
                        val lines = sendMonitorSingleFrame(output, input, timeoutMs = 120)
                        val now = System.currentTimeMillis()
                        for (line in lines) {
                            recordFrame(line, now)
                        }
                        delay(4)
                    }
                    sendCommand(output, input, "ATAR", timeoutMs = 400, quiet = true)
                }
            }
        }
    }

    private suspend fun readMonitorStream(
        input: InputStream,
        onLine: (String, Long) -> Boolean
    ) {
        val sb = StringBuilder(64)
        while (scope.isActive) {
            val available = input.available()
            if (available > 0) {
                val b = input.read()
                if (b < 0) throw IOException("Ligação Bluetooth fechada pelo adaptador.")
                val ch = b.toChar()
                if (ch == '\r' || ch == '\n') {
                    if (sb.isNotEmpty()) {
                        val line = sb.toString().trim()
                        sb.setLength(0)
                        if (!onLine(line, System.currentTimeMillis())) return
                    }
                } else if (ch == '>') {
                    if (sb.isNotEmpty()) {
                        val line = sb.toString().trim()
                        sb.setLength(0)
                        if (!onLine(line, System.currentTimeMillis())) return
                    }
                    if (!onLine(">", System.currentTimeMillis())) return
                } else {
                    sb.append(ch)
                }
            } else {
                if (modeChanged || pendingDeepSleepDisable) return
                delay(2)
            }
        }
    }

    private suspend fun sendMonitorSingleFrame(
        output: OutputStream,
        input: InputStream,
        timeoutMs: Long
    ): List<String> {
        drainInput(input)
        writeLine(output, "ATMA")
        val deadline = System.currentTimeMillis() + timeoutMs
        val sb = StringBuilder(64)
        val result = ArrayList<String>(2)
        var gotFrame = false

        while (System.currentTimeMillis() < deadline && scope.isActive) {
            if (input.available() > 0) {
                val b = input.read()
                if (b < 0) throw IOException("Ligação Bluetooth fechada.")
                val ch = b.toChar()
                if (ch == '\r' || ch == '\n') {
                    if (sb.isNotEmpty()) {
                        val line = sb.toString().trim()
                        sb.setLength(0)
                        if (line.isNotEmpty() && line != "ATMA") {
                            result.add(line)
                            gotFrame = true
                            break
                        }
                    }
                } else if (ch == '>') {
                    break
                } else {
                    sb.append(ch)
                }
            } else {
                delay(2)
            }
        }

        // Stop monitor immediately with CR so ELM327 returns prompt
        output.write('\r'.code)
        output.flush()
        waitForPrompt(input, timeoutMs = 150)
        if (!gotFrame && sb.isNotEmpty()) {
            result.add(sb.toString().trim())
        }
        return result
    }

    private suspend fun stopMonitor(output: OutputStream, input: InputStream) {
        try {
            output.write('\r'.code)
            output.flush()
            waitForPrompt(input, timeoutMs = 350)
        } catch (_: IOException) {
            // Socket closing
        }
    }

    private suspend fun sendCommand(
        output: OutputStream,
        input: InputStream,
        cmd: String,
        timeoutMs: Long,
        quiet: Boolean = false
    ): String {
        drainInput(input)
        if (!quiet) appendLog("> $cmd")
        writeLine(output, cmd)
        val response = waitForPrompt(input, timeoutMs)
        if (!quiet && response.isNotBlank()) {
            appendLog("< ${response.replace('\r', ' ').trim()}")
        }
        return response
    }

    private suspend fun waitForPrompt(input: InputStream, timeoutMs: Long): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        val sb = StringBuilder(64)
        while (System.currentTimeMillis() < deadline && scope.isActive) {
            if (input.available() > 0) {
                val b = input.read()
                if (b < 0) throw IOException("Ligação Bluetooth perdida.")
                val ch = b.toChar()
                if (ch == '>') {
                    return sb.toString().trim()
                }
                sb.append(ch)
            } else {
                delay(4)
            }
        }
        return sb.toString().trim()
    }

    private fun drainInput(input: InputStream) {
        while (input.available() > 0) {
            if (input.read() < 0) break
        }
    }

    private fun writeLine(output: OutputStream, cmd: String) {
        output.write((cmd + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    private fun closeSocketQuietly(socket: BluetoothSocket?) {
        try {
            socket?.close()
        } catch (_: IOException) {
            // Ignore close errors
        }
    }

    private fun appendLog(line: String) {
        synchronized(logRing) {
            if (logRing.size >= MAX_LOG_LINES) {
                logRing.removeFirst()
            }
            logRing.addLast(line)
            _debugLogs.value = logRing.toList()
        }
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val MAX_LOG_LINES = 100
    }
}
