package com.example.vitruvianredux.cleanui

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewModelScope
import com.example.vitruvianredux.data.preferences.PreferencesManager
import androidx.compose.foundation.border
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.NavController
import com.example.vitruvianredux.presentation.screen.ActiveWorkoutScreen
import com.example.vitruvianredux.presentation.screen.AnalyticsScreen
import com.example.vitruvianredux.presentation.screen.BaselineAssessmentScreen
import com.example.vitruvianredux.presentation.screen.ConnectionLogsScreen
import com.example.vitruvianredux.presentation.screen.HeartRateSensorDialog
import com.example.vitruvianredux.presentation.screen.JustLiftScreen
import com.example.vitruvianredux.presentation.screen.ProtocolTesterScreen
import com.example.vitruvianredux.presentation.viewmodel.MainViewModel
import com.example.vitruvianredux.ui.theme.ThemeMode
import com.example.vitruvianredux.ui.theme.VitruvianTheme
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import nl.nielsnotsmurf.cleanui.data.CleanUiStore
import nl.nielsnotsmurf.cleanui.data.get
import nl.nielsnotsmurf.cleanui.ui.CleanApp
import nl.nielsnotsmurf.cleanui.ui.ClassicScreen

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CleanUiEntryPoint {
    fun preferencesManager(): PreferencesManager
}

/**
 * Hosts the Clean UI inside the app. MainActivity shows this instead of the classic
 * EnhancedMainScreen when the Clean UI is switched on.
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun CleanUiHost(viewModel: MainViewModel) {
    val context = LocalContext.current
    val bridge = remember(viewModel) { createBridge(context, viewModel) }

    // Same permissions the classic screen asks for (Android 12+ doesn't need location).
    val permissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }
    }
    val permissionState = rememberMultiplePermissionsState(permissions)
    var skipBluetooth by rememberSaveable { mutableStateOf(false) }

    if (!permissionState.allPermissionsGranted && !skipBluetooth) {
        BluetoothPermissionPrompt(
            onAllow = { permissionState.launchMultiplePermissionRequest() },
            onContinueOffline = { skipBluetooth = true }
        )
        return
    }

    CleanApp(
        gateway = bridge,
        // Lifting and Just Lift reuse the classic, hardware-tested screens for now.
        activeWorkoutContent = { nav ->
            VitruvianTheme(themeMode = ThemeMode.DARK) {
                ActiveWorkoutScreen(
                    navController = nav,
                    viewModel = viewModel,
                    exerciseRepository = viewModel.exerciseRepository
                )
            }
        },
        justLiftContent = { nav ->
            VitruvianTheme(themeMode = ThemeMode.DARK) {
                JustLiftScreen(navController = nav, viewModel = viewModel, themeMode = ThemeMode.DARK)
            }
        },
        // Every other classic feature stays reachable inside the Clean layout until its clean version lands.
        classicContent = { screen, nav ->
            VitruvianTheme(themeMode = ThemeMode.DARK) {
                ClassicScreenContent(screen, nav, viewModel)
            }
        },
        heartRateContent = { lifterId, onDismiss ->
            val profiles by viewModel.profiles.collectAsState()
            profiles.firstOrNull { it.id == lifterId }?.let { profile ->
                VitruvianTheme(themeMode = ThemeMode.DARK) {
                    HeartRateSensorDialog(
                        viewModel = viewModel,
                        profile = profile,
                        otherProfiles = profiles.filter { it.id != lifterId },
                        onDismiss = {
                            viewModel.stopHeartRateScan()
                            onDismiss()
                        }
                    )
                }
            }
        }
    )
}

@Composable
private fun ClassicScreenContent(screen: ClassicScreen, nav: NavController, viewModel: MainViewModel) {
    when (screen) {
        ClassicScreen.ANALYTICS -> AnalyticsScreen(viewModel = viewModel, themeMode = ThemeMode.DARK)
        ClassicScreen.ASSESSMENT -> BaselineAssessmentScreen(navController = nav, viewModel = viewModel)
        ClassicScreen.CONNECTION_LOGS -> ConnectionLogsScreen(onNavigateBack = { nav.popBackStack() }, mainViewModel = viewModel)
        ClassicScreen.PROTOCOL_TESTER -> ProtocolTesterScreen(onNavigateBack = { nav.popBackStack() })
    }
}

private fun createBridge(context: Context, viewModel: MainViewModel): CleanUiBridge {
    val entryPoint = EntryPointAccessors.fromApplication(context.applicationContext, CleanUiEntryPoint::class.java)
    return CleanUiBridge(
        vm = viewModel,
        preferencesManager = entryPoint.preferencesManager(),
        store = CleanUiStore.get(context),
        scope = viewModel.viewModelScope
    )
}

@Composable
private fun BluetoothPermissionPrompt(
    onAllow: () -> Unit,
    onContinueOffline: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0C1017)).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
    ) {
        Text("Connect your trainer", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color(0xFFF3F6FA))
        Text(
            "Trainer+ needs Bluetooth access to find and control your machine. Nothing leaves your phone.",
            fontSize = 16.sp,
            color = Color(0xFF94A3B8)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFFFF453A))
                .clickable(onClick = onAllow),
            contentAlignment = Alignment.Center
        ) {
            Text("Allow Bluetooth", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF151B26))
                .border(1.5.dp, Color(0xFF263042), RoundedCornerShape(16.dp))
                .clickable(onClick = onContinueOffline),
            contentAlignment = Alignment.Center
        ) {
            Text("Continue without trainer", color = Color(0xFFF3F6FA), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
    }
}
