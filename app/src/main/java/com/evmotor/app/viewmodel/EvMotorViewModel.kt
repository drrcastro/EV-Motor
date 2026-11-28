package com.evmotor.app.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.evmotor.app.audio.EngineAudioPlayer
import com.evmotor.app.audio.SoundPackDescriptor
import com.evmotor.app.audio.SoundPackRepository
import com.evmotor.app.audio.SoundPackSource
import com.evmotor.app.model.EngineProfile
import com.evmotor.app.model.EngineState
import com.evmotor.app.model.ExhaustMode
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
import com.evmotor.app.sensors.PhoneSensorManager
import com.evmotor.app.sensors.SensorFusionSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DataSourceMode(val label: String) {
    SIMULATOR("Simulador"),
    SENSORS_GPS("Sensores"),
    OBD2_LEAF("OBD2 Leaf")
}

class EvMotorViewModel(application: Application) : AndroidViewModel(application) {
    private val physics = VirtualEnginePhysics(EngineProfile.V8_MUSCLE)
    private val simulator = VirtualCarSimulator()
    private val audioPlayer = EngineAudioPlayer()
    private val soundPackRepo = SoundPackRepository(application)
    private val obdManager = ObdBluetoothManager(application, viewModelScope)
    private val phoneSensorManager = PhoneSensorManager(application)

    private val _dataSourceMode = MutableStateFlow(DataSourceMode.SIMULATOR)
    val dataSourceMode: StateFlow<DataSourceMode> = _dataSourceMode.asStateFlow()

    private val _soundPacks = MutableStateFlow<List<SoundPackDescriptor>>(emptyList())
    val soundPacks: StateFlow<List<SoundPackDescriptor>> = _soundPacks.asStateFlow()

    private val _selectedPack = MutableStateFlow<SoundPackDescriptor?>(null)
    val selectedPack: StateFlow<SoundPackDescriptor?> = _selectedPack.asStateFlow()

    private val _isLoadingPack = MutableStateFlow(false)
    val isLoadingPack: StateFlow<Boolean> = _isLoadingPack.asStateFlow()

    private val _importMessage = MutableStateFlow<String?>(null)
    val importMessage: StateFlow<String?> = _importMessage.asStateFlow()

    private val _selectedProfile = MutableStateFlow(EngineProfile.V8_MUSCLE)
    val selectedProfile: StateFlow<EngineProfile> = _selectedProfile.asStateFlow()

    private val _engineState = MutableStateFlow(EngineState(rpm = EngineProfile.V8_MUSCLE.idleRpm))
    val engineState: StateFlow<EngineState> = _engineState.asStateFlow()

    private val _isAudioRunning = MutableStateFlow(false)
    val isAudioRunning: StateFlow<Boolean> = _isAudioRunning.asStateFlow()

    private val _masterVolume = MutableStateFlow(1.0f)
    val masterVolume: StateFlow<Float> = _masterVolume.asStateFlow()

    private val _loudnessBoostEnabled = MutableStateFlow(true)
    val loudnessBoostEnabled: StateFlow<Boolean> = _loudnessBoostEnabled.asStateFlow()

    private val _exhaustMode = MutableStateFlow(ExhaustMode.SPORT)
    val exhaustMode: StateFlow<ExhaustMode> = _exhaustMode.asStateFlow()

    private val _speedScale = MutableStateFlow(LeafCanParser.DEFAULT_SPEED_SCALE)
    val speedScale: StateFlow<Float> = _speedScale.asStateFlow()

    private val _obdReadMode = MutableStateFlow(ObdReadMode.LEAF_ZE1_UDS)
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

    private val _hybridObdAccelEnabled = MutableStateFlow(true)
    val hybridObdAccelEnabled: StateFlow<Boolean> = _hybridObdAccelEnabled.asStateFlow()

    private val _maxAccelG = MutableStateFlow(0.38f)
    val maxAccelG: StateFlow<Float> = _maxAccelG.asStateFlow()

    val sensorSnapshot: StateFlow<SensorFusionSnapshot> = phoneSensorManager.snapshot

    val obdConnectionState: StateFlow<ObdConnectionState> = obdManager.connectionState
    val connectedDeviceName: StateFlow<String?> = obdManager.connectedDeviceName
    val obdErrorMessage: StateFlow<String?> = obdManager.errorMessage
    val canHz: StateFlow<Int> = obdManager.canHz
    val rawObdTelemetry: StateFlow<VehicleTelemetry> = obdManager.telemetry
    val latestFramesById: StateFlow<Map<Int, CanFrame>> = obdManager.latestFramesById
    val debugLogs: StateFlow<List<String>> = obdManager.debugLogs

    private var packLoadJob: Job? = null

    init {
        audioPlayer.setVolume(_masterVolume.value)
        audioPlayer.setLoudnessBoost(_loudnessBoostEnabled.value)
        refreshPairedDevices()
        initSoundPacks()
        startPhysicsLoop()
    }

    private fun initSoundPacks() {
        val available = soundPackRepo.listPacks()
        _soundPacks.value = available
        val initial = available.firstOrNull { it.id == "gt_sport_pro" } ?: available.firstOrNull()
        if (initial != null) {
            selectSoundPack(initial)
        }
    }

    fun selectSoundPack(pack: SoundPackDescriptor) {
        _selectedPack.value = pack
        _selectedProfile.value = pack.engineProfile
        physics.setProfile(pack.engineProfile)
        audioPlayer.setProfile(pack.engineProfile)

        packLoadJob?.cancel()
        if (pack.sourceType == SoundPackSource.SYNTH_FALLBACK) {
            audioPlayer.setSoundBank(null)
            _isLoadingPack.value = false
            return
        }

        _isLoadingPack.value = true
        packLoadJob = viewModelScope.launch {
            val loadedBank = withContext(Dispatchers.IO) {
                soundPackRepo.loadBank(pack)
            }
            if (_selectedPack.value?.id == pack.id) {
                audioPlayer.setSoundBank(loadedBank)
                _isLoadingPack.value = false
            }
        }
    }

    fun importSoundPackZip(uri: Uri, displayNameHint: String?) {
        _isLoadingPack.value = true
        _importMessage.value = null
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                soundPackRepo.importZip(uri, displayNameHint)
            }
            result.onSuccess { imported ->
                val updatedList = soundPackRepo.listPacks()
                _soundPacks.value = updatedList
                val match = updatedList.firstOrNull { it.id == imported.id } ?: imported
                selectSoundPack(match)
                _importMessage.value = "Sound Pack '${imported.name}' importado (${imported.totalWavCount} WAVs)!"
            }.onFailure { err ->
                _isLoadingPack.value = false
                _importMessage.value = "Erro ao importar ZIP: ${err.message}"
            }
        }
    }

    fun deleteUserPack(pack: SoundPackDescriptor) {
        if (pack.sourceType != SoundPackSource.USER_IMPORTED) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                soundPackRepo.deleteUserPack(pack.id)
            }
            val updatedList = soundPackRepo.listPacks()
            _soundPacks.value = updatedList
            if (_selectedPack.value?.id == pack.id) {
                updatedList.firstOrNull()?.let(::selectSoundPack)
            }
            _importMessage.value = "Sound Pack '${pack.name}' removido."
        }
    }

    fun dismissImportMessage() {
        _importMessage.value = null
    }

    private fun startPhysicsLoop() {
        viewModelScope.launch {
            var lastTimeNs = System.nanoTime()
            while (isActive) {
                val nowNs = System.nanoTime()
                val dtSec = ((nowNs - lastTimeNs) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.05f)
                lastTimeNs = nowNs

                val nowMs = System.currentTimeMillis()
                val telemetry = when (_dataSourceMode.value) {
                    DataSourceMode.SIMULATOR -> simulator.step(dtSec, nowMs)
                    DataSourceMode.SENSORS_GPS -> phoneSensorManager.step(dtSec, nowMs).telemetry
                    DataSourceMode.OBD2_LEAF -> {
                        val obd = obdManager.telemetry.value
                        if (_hybridObdAccelEnabled.value) {
                            val ageMs = if (obd.timestampMs > 0L) (nowMs - obd.timestampMs).coerceAtLeast(0L) else 999L
                            phoneSensorManager.fuseWithObd(obd, ageMs, dtSec, nowMs)
                        } else {
                            obd
                        }
                    }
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
        updateSensorRegistration()
    }

    private fun updateSensorRegistration() {
        when (_dataSourceMode.value) {
            DataSourceMode.SIMULATOR -> phoneSensorManager.stop()
            DataSourceMode.SENSORS_GPS -> phoneSensorManager.start(needGps = true)
            DataSourceMode.OBD2_LEAF -> {
                if (_hybridObdAccelEnabled.value) {
                    phoneSensorManager.start(needGps = false)
                } else {
                    phoneSensorManager.stop()
                }
            }
        }
    }

    fun onLocationPermissionGranted() {
        if (_dataSourceMode.value == DataSourceMode.SENSORS_GPS) {
            phoneSensorManager.start(needGps = true)
        }
    }

    fun startSensorCalibration() {
        phoneSensorManager.startCalibration()
    }

    fun toggleSensorInvertAxis() {
        phoneSensorManager.toggleInvertAxis()
    }

    fun setMaxAccelG(g: Float) {
        val clamped = g.coerceIn(0.22f, 0.65f)
        _maxAccelG.value = clamped
        phoneSensorManager.setMaxAccelG(clamped)
    }

    fun setHybridObdAccelEnabled(enabled: Boolean) {
        _hybridObdAccelEnabled.value = enabled
        updateSensorRegistration()
    }

    fun toggleAudio() {
        if (audioPlayer.isPlaying) {
            audioPlayer.stop()
            _isAudioRunning.value = false
        } else {
            audioPlayer.setProfile(_selectedProfile.value)
            audioPlayer.setVolume(_masterVolume.value)
            audioPlayer.setLoudnessBoost(_loudnessBoostEnabled.value)
            physics.triggerEngineStart()
            audioPlayer.start()
            _isAudioRunning.value = true
        }
    }

    fun setLoudnessBoost(enabled: Boolean) {
        _loudnessBoostEnabled.value = enabled
        audioPlayer.setLoudnessBoost(enabled)
    }

    fun setExhaustMode(mode: ExhaustMode) {
        _exhaustMode.value = mode
        physics.setExhaustMode(mode)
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
        setDataSourceMode(DataSourceMode.OBD2_LEAF)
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
        phoneSensorManager.stop()
        obdManager.disconnect()
        super.onCleared()
    }
}
