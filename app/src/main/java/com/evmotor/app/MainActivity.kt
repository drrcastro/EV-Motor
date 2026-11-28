package com.evmotor.app

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.evmotor.app.obd.ObdReadMode
import com.evmotor.app.ui.screens.CanDebugScreen
import com.evmotor.app.ui.screens.CockpitScreen
import com.evmotor.app.ui.screens.ObdScreen
import com.evmotor.app.ui.theme.EvColors
import com.evmotor.app.ui.theme.EvMotorTheme
import com.evmotor.app.viewmodel.EvMotorViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        setContent {
            EvMotorTheme {
                EvMotorApp(
                    onKeepScreenOnChanged = { keepOn ->
                        if (keepOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EvMotorApp(
    onKeepScreenOnChanged: (Boolean) -> Unit,
    vm: EvMotorViewModel = viewModel()
) {
    val context = LocalContext.current
    val requiredBtPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            arrayOf(Manifest.permission.BLUETOOTH)
        }
    }

    var hasBtPermission by remember {
        mutableStateOf(
            requiredBtPermissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasBtPermission = results.values.all { it }
        if (hasBtPermission) {
            vm.refreshPairedDevices()
        }
    }

    val requiredLocationPermissions = remember {
        arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
    }

    var hasLocationPermission by remember {
        mutableStateOf(
            requiredLocationPermissions.any {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasLocationPermission = results.values.any { it }
        if (hasLocationPermission) {
            vm.onLocationPermissionGranted()
        }
    }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val displayName = queryDisplayName(context, uri)
            vm.importSoundPackZip(uri, displayName)
        }
    }

    val dataSourceMode by vm.dataSourceMode.collectAsState()
    val soundPacks by vm.soundPacks.collectAsState()
    val selectedPack by vm.selectedPack.collectAsState()
    val isLoadingPack by vm.isLoadingPack.collectAsState()
    val importMessage by vm.importMessage.collectAsState()
    val selectedProfile by vm.selectedProfile.collectAsState()
    val engineState by vm.engineState.collectAsState()
    val isAudioRunning by vm.isAudioRunning.collectAsState()
    val masterVolume by vm.masterVolume.collectAsState()
    val loudnessBoostEnabled by vm.loudnessBoostEnabled.collectAsState()
    val exhaustMode by vm.exhaustMode.collectAsState()
    val sensorSnapshot by vm.sensorSnapshot.collectAsState()
    val maxAccelG by vm.maxAccelG.collectAsState()
    val hybridObdAccelEnabled by vm.hybridObdAccelEnabled.collectAsState()
    val speedScale by vm.speedScale.collectAsState()
    val obdReadMode by vm.obdReadMode.collectAsState()
    val pairedDevices by vm.pairedDevices.collectAsState()
    val obdState by vm.obdConnectionState.collectAsState()
    val connectedDeviceName by vm.connectedDeviceName.collectAsState()
    val obdError by vm.obdErrorMessage.collectAsState()
    val canHz by vm.canHz.collectAsState()
    val rawTelemetry by vm.rawObdTelemetry.collectAsState()
    val latestFramesById by vm.latestFramesById.collectAsState()
    val debugLogs by vm.debugLogs.collectAsState()
    val simThrottle by vm.simThrottle.collectAsState()
    val simBrake by vm.simBrake.collectAsState()
    val simShifter by vm.simShifter.collectAsState()
    val logPaused by vm.logPaused.collectAsState()

    DisposableEffect(isAudioRunning) {
        onKeepScreenOnChanged(isAudioRunning)
        onDispose { onKeepScreenOnChanged(false) }
    }

    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        containerColor = EvColors.Background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "EV MOTOR • LEAF ZE1",
                        fontWeight = FontWeight.Black,
                        color = EvColors.TextPrimary
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = EvColors.Background
                )
            )
        },
        bottomBar = {
            NavigationBar(containerColor = EvColors.Surface) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Speed, contentDescription = null) },
                    label = { Text("Cockpit") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = EvColors.PrimaryOrange,
                        selectedTextColor = EvColors.PrimaryOrange,
                        indicatorColor = EvColors.PrimaryOrange.copy(alpha = 0.16f)
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        if (hasBtPermission) vm.refreshPairedDevices()
                    },
                    icon = { Icon(Icons.Default.Bluetooth, contentDescription = null) },
                    label = { Text("OBD2") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = EvColors.SecondaryCyan,
                        selectedTextColor = EvColors.SecondaryCyan,
                        indicatorColor = EvColors.SecondaryCyan.copy(alpha = 0.16f)
                    )
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                    label = { Text("CAN Debug") },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = EvColors.SecondaryCyan,
                        selectedTextColor = EvColors.SecondaryCyan,
                        indicatorColor = EvColors.SecondaryCyan.copy(alpha = 0.16f)
                    )
                )
            }
        }
    ) { innerPadding ->
        when (selectedTab) {
            0 -> CockpitScreen(
                engineState = engineState,
                selectedProfile = selectedProfile,
                soundPacks = soundPacks,
                selectedPack = selectedPack,
                isLoadingPack = isLoadingPack,
                importMessage = importMessage,
                dataSourceMode = dataSourceMode,
                obdState = obdState,
                canHz = canHz,
                isAudioRunning = isAudioRunning,
                masterVolume = masterVolume,
                loudnessBoostEnabled = loudnessBoostEnabled,
                exhaustMode = exhaustMode,
                sensorSnapshot = sensorSnapshot,
                maxAccelG = maxAccelG,
                hasLocationPermission = hasLocationPermission,
                hybridObdAccelEnabled = hybridObdAccelEnabled,
                simThrottle = simThrottle,
                simBrake = simBrake,
                simShifter = simShifter,
                onSelectDataSource = { mode ->
                    vm.setDataSourceMode(mode)
                    if (mode == com.evmotor.app.viewmodel.DataSourceMode.SENSORS_GPS && !hasLocationPermission) {
                        locationPermissionLauncher.launch(requiredLocationPermissions)
                    }
                },
                onRequestLocationPermission = {
                    locationPermissionLauncher.launch(requiredLocationPermissions)
                },
                onCalibrateSensors = vm::startSensorCalibration,
                onInvertSensorAxis = vm::toggleSensorInvertAxis,
                onMaxAccelGChange = vm::setMaxAccelG,
                onSelectSoundPack = vm::selectSoundPack,
                onImportSoundPackClick = {
                    zipPickerLauncher.launch(
                        arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                    )
                },
                onDeleteSoundPack = vm::deleteUserPack,
                onDismissImportMessage = vm::dismissImportMessage,
                onToggleAudio = vm::toggleAudio,
                onVolumeChange = vm::setMasterVolume,
                onLoudnessBoostChange = vm::setLoudnessBoost,
                onExhaustModeChange = vm::setExhaustMode,
                onToggleManualMode = vm::setManualMode,
                onShiftUp = vm::shiftUp,
                onShiftDown = vm::shiftDown,
                onSimThrottleChange = vm::setSimThrottle,
                onSimBrakeChange = vm::setSimBrake,
                onSimShifterChange = vm::setSimShifter,
                modifier = Modifier.padding(innerPadding)
            )

            1 -> ObdScreen(
                hasBluetoothPermission = hasBtPermission,
                isBluetoothEnabled = vm.isBluetoothEnabled(),
                connectionState = obdState,
                connectedDeviceName = connectedDeviceName,
                errorMessage = obdError,
                canHz = canHz,
                pairedDevices = pairedDevices,
                readMode = obdReadMode,
                speedScale = speedScale,
                hybridAccelEnabled = hybridObdAccelEnabled,
                onRequestPermissions = { permissionLauncher.launch(requiredBtPermissions) },
                onRefreshDevices = vm::refreshPairedDevices,
                onConnectDevice = vm::connectObdDevice,
                onDisconnect = vm::disconnectObd,
                onReadModeChange = vm::setObdReadMode,
                onSpeedScaleChange = vm::setSpeedScale,
                onHybridAccelChange = vm::setHybridObdAccelEnabled,
                onDisableDeepSleep = vm::disableVgateDeepSleep,
                modifier = Modifier.padding(innerPadding)
            )

            else -> CanDebugScreen(
                telemetry = rawTelemetry,
                latestFramesById = latestFramesById,
                debugLogs = debugLogs,
                readMode = obdReadMode,
                logPaused = logPaused,
                onToggleSniffer = {
                    val next = if (obdReadMode == ObdReadMode.RAW_SNIFFER) {
                        ObdReadMode.LEAF_ZE1_UDS
                    } else {
                        ObdReadMode.RAW_SNIFFER
                    }
                    vm.setObdReadMode(next)
                },
                onTogglePause = vm::toggleLogPaused,
                onClearLogs = vm::clearLogs,
                modifier = Modifier.padding(innerPadding)
            )
        }
    }
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
    return uri.lastPathSegment
}
