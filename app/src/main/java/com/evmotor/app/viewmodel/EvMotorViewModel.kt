package com.evmotor.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.evmotor.app.audio.EngineAudioPlayer
import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import com.evmotor.app.model.ShifterPosition
import com.evmotor.app.model.VehicleTelemetry
import com.evmotor.app.obd.CanFrame
import com.evmotor.app.obd.LeafCanParser
import com.evmotor.app.obd.ObdBluetoothManager
import com.evmotor.app.obd.ObdConnectionState
import com.evmotor.app.obd.ObdReadMode
import com.evmotor.app.obd.PairedBtDevice
import com.evmotor.app.physics.VirtualCarSimulator
import com.evmotor.app.physics.VirtualEnginePhysics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class DataSourceMode(val label: String) {
    SIMULATOR("Simulador"),
    OBD2_LEAF("OBD2 Leaf ZE1")
}

class EvMotorViewModel(application: Application) : AndroidViewModel(application) {
    private val physics = VirtualEnginePhysics(EngineProfile.V8_MUSCLE)
    private val simulator = VirtualCarSimulator()
    private val audioPlayer = EngineAudioPlayer()
    private val obdManager = ObdBluetoothManager(application, viewModelScope)

    private val _dataSourceMode = MutableStateFlow(DataSourceMode.SIMULATOR)
    val dataSourceMode: StateFlow<DataSourceMode> = _dataSourceMode.asStateFlow()

    private val _selectedProfile = MutableStateFlow(EngineProfile.V8_MUSCLE)
    val selectedProfile: StateFlow<EngineProfile> = _selectedProfile.asStateFlow()

    private val _engineState = MutableStateFlow(EngineState(rpm = EngineProfile.V8_MUSCLE.idleRpm))
    val engineState: StateFlow<EngineState> = _engineState.asStateFlow()

    private val _isAudioRunning = MutableStateFlow(false)
    val isAudioRunning: StateFlow<Boolean> = _isAudioRunning.asStateFlow()

    private val _masterVolume = MutableStateFlow(0.85f)
    val masterVolume: StateFlow<Float> = _masterVolume.asStateFlow()

    private val _speedScale = MutableStateFlow(LeafCanParser.DEFAULT_SPEED_SCALE)
    val speedScale: StateFlow<Float> = _speedScale.asStateFlow()

    private val _obdReadMode = MutableStateFlow(ObdReadMode.PASSIVE_FILTERED)
    val obdReadMode: StateFlow<ObdReadMode> = _obdReadMode.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<PairedBtDevice>>(emptyList())
    val pairedDevices: StateFlow<List<PairedBtDevice>> = _pairedDevices.asStateFlow()

    private val _simThrottle = MutableStateFlow(0f)
    val simThrottle: StateFlow<Float> = _simThrottle.asStateFlow()

    private val _simBrake = MutableStateFlow(0f)
    val simBrake: StateFlow<Float> = _simBrake.asStateFlow()

    private val _simShifter = MutableStateFlow(ShifterPosition.DRIVE)
    val simShifter: StateFlow<ShifterPosition> = _simShifter.asStateFlow()

    private val _logPaused = MutableStateFlow(false)
    val logPaused: StateFlow<Boolean> = _logPaused.asStateFlow()

    val obdConnectionState: StateFlow<ObdConnectionState> = obdManager.connectionState
    val connectedDeviceName: StateFlow<String?> = obdManager.connectedDeviceName
    val obdErrorMessage: StateFlow<String?> = obdManager.errorMessage
    val canHz: StateFlow<Int> = obdManager.canHz
    val rawObdTelemetry: StateFlow<VehicleTelemetry> = obdManager.telemetry
    val latestFramesById: StateFlow<Map<Int, CanFrame>> = obdManager.latestFramesById
    val debugLogs: StateFlow<List<String>> = obdManager.debugLogs

    init {
        audioPlayer.setProfile(_selectedProfile.value)
        audioPlayer.setVolume(_masterVolume.value)
        refreshPairedDevices()
        startPhysicsLoop()
    }

    private fun startPhysicsLoop() {
        viewModelScope.launch {
            var lastTimeNs = System.nanoTime()
            while (isActive) {
                val nowNs = System.nanoTime()
                val dtSec = ((nowNs - lastTimeNs) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.05f)
                lastTimeNs = nowNs

                val telemetry = when (_dataSourceMode.value) {
                    DataSourceMode.SIMULATOR -> simulator.step(dtSec, System.currentTimeMillis())
                    DataSourceMode.OBD2_LEAF -> obdManager.telemetry.value
                }

                val nextState = physics.step(telemetry, dtSec)
                _engineState.value = nextState
                audioPlayer.updateState(nextState)

                delay(10L) // ~100 Hz physics update
            }
        }
    }

    fun setDataSourceMode(mode: DataSourceMode) {
        _dataSourceMode.value = mode
        physics.reset()
        if (mode == DataSourceMode.SIMULATOR) {
            simulator.reset()
            _simThrottle.value = 0f
            _simBrake.value = 0f
            _simShifter.value = ShifterPosition.DRIVE
        }
    }

    fun selectProfile(profile: EngineProfile) {
        _selectedProfile.value = profile
        physics.setProfile(profile)
        audioPlayer.setProfile(profile)
    }

    fun toggleAudio() {
        if (audioPlayer.isPlaying) {
            audioPlayer.stop()
            _isAudioRunning.value = false
        } else {
            audioPlayer.setProfile(_selectedProfile.value)
            audioPlayer.setVolume(_masterVolume.value)
            audioPlayer.start()
            _isAudioRunning.value = true
        }
    }

    fun setMasterVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _masterVolume.value = clamped
        audioPlayer.setVolume(clamped)
    }

    fun setManualMode(enabled: Boolean) {
        physics.setManualMode(enabled)
    }

    fun shiftUp() {
        physics.shiftUp()
    }

    fun shiftDown() {
        physics.shiftDown()
    }

    fun setSimThrottle(percent: Float) {
        val clamped = percent.coerceIn(0f, 100f)
        _simThrottle.value = clamped
        simulator.throttleInput = clamped
    }

    fun setSimBrake(percent: Float) {
        val clamped = percent.coerceIn(0f, 100f)
        _simBrake.value = clamped
        simulator.brakeInput = clamped
    }

    fun setSimShifter(shifter: ShifterPosition) {
        _simShifter.value = shifter
        simulator.shifter = shifter
    }

    fun refreshPairedDevices() {
        _pairedDevices.value = obdManager.getPairedDevices()
    }

    fun isBluetoothEnabled(): Boolean = obdManager.isBluetoothEnabled()

    fun connectObdDevice(device: PairedBtDevice) {
        _dataSourceMode.value = DataSourceMode.OBD2_LEAF
        obdManager.connect(device.address, device.name)
    }

    fun disconnectObd() {
        obdManager.disconnect()
    }

    fun setObdReadMode(mode: ObdReadMode) {
        _obdReadMode.value = mode
        obdManager.readMode = mode
    }

    fun setSpeedScale(scale: Float) {
        _speedScale.value = scale
        obdManager.speedScale = scale
    }

    fun disableVgateDeepSleep() {
        obdManager.requestDisableDeepSleep()
    }

    fun toggleLogPaused() {
        val next = !_logPaused.value
        _logPaused.value = next
        obdManager.logPaused = next
    }

    fun clearLogs() {
        obdManager.clearLogs()
    }

    override fun onCleared() {
        audioPlayer.stop()
        obdManager.disconnect()
        super.onCleared()
    }
}
