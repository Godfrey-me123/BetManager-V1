package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.BetManagerViewModel
import com.example.ui.screens.BetManagerRoot
import com.example.ui.theme.BetManagerTheme

class MainActivity : ComponentActivity() {

    companion object {
        const val ACTION_EXIT_APP = "com.example.action.EXIT_APP"
        const val EXTRA_FULL_SCREEN = "extra_full_screen"
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val EXTRA_NOTIFICATION_HISTORY_ID = "extra_notification_history_id"
        const val EXTRA_GAME_ID = "extra_game_id"

        const val TAB_LIVE_MONITOR = 0
        const val TAB_STRATEGY = 1
        const val TAB_HOURLY_ANALYSIS = 2
    }

    private val requestedTabState = mutableIntStateOf(-1)
    private var explicitExitRequested: Boolean = false

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    private fun handleExitIntent(incoming: Intent?): Boolean {
        if (incoming?.action == ACTION_EXIT_APP) {
            explicitExitRequested = true
            com.example.diagnostics.AppDiagnostics.setIntentionalExit(applicationContext, true)
            com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(
                applicationContext,
                "MainActivity.handleExitIntent",
                "ACTION_EXIT_APP",
                commitSync = true
            )
            finishAllAndRemoveTask()
            return true
        }
        return false
    }

    private fun captureDeepLinkExtras(incoming: Intent?) {
        val openTab = incoming?.getIntExtra(EXTRA_OPEN_TAB, -1) ?: -1
        if (openTab >= 0) {
            requestedTabState.intValue = openTab
        }
    }

    fun finishFromExit() {
        runOnUiThread {
            explicitExitRequested = true
            com.example.diagnostics.AppDiagnostics.setIntentionalExit(applicationContext, true)
            com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(
                applicationContext,
                "MainActivity.finishFromExit",
                "explicit exit requested",
                commitSync = true
            )
            finishAllAndRemoveTask()
        }
    }

    private fun finishAllAndRemoveTask() {
        runCatching { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        runCatching { finishAffinity() }
        runCatching { finishAndRemoveTask() }.onFailure { finish() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (handleExitIntent(intent)) return
        captureDeepLinkExtras(intent)
    }

    override fun onStart() {
        super.onStart()
        com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(applicationContext, "MainActivity.onStart")
    }

    override fun onResume() {
        super.onResume()
        if (handleExitIntent(intent)) return
        com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(applicationContext, "MainActivity.onResume")
        com.example.service.ScreenEarnerAccessibilityService.registerMainActivity(this)
        if (!explicitExitRequested && (
                com.example.service.ScreenEarnerAccessibilityService.exited ||
                    getSharedPreferences("betmanager_state", MODE_PRIVATE)
                        .getBoolean("app_intentionally_exited", false)
                )
        ) {
            com.example.service.ScreenEarnerAccessibilityService.onAppLaunched(applicationContext)
        }
    }

    override fun onPause() {
        com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(applicationContext, "MainActivity.onPause")
        super.onPause()
    }

    override fun onStop() {
        com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(
            applicationContext,
            "MainActivity.onStop",
            "isFinishing=$isFinishing isChangingConfigurations=$isChangingConfigurations",
            commitSync = isFinishing
        )
        super.onStop()
    }

    override fun onDestroy() {
        com.example.service.ScreenEarnerAccessibilityService.unregisterMainActivity(this)
        com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(
            applicationContext,
            "MainActivity.onDestroy",
            "isFinishing=$isFinishing isChangingConfigurations=$isChangingConfigurations explicitExit=$explicitExitRequested",
            commitSync = true
        )
        com.example.service.ScreenEarnerAccessibilityService.recordLifecycleDiagnostic(
            applicationContext,
            "MainActivity.onDestroy",
            "isFinishing=$isFinishing isChangingConfigurations=$isChangingConfigurations explicitExit=$explicitExitRequested"
        )
        if (explicitExitRequested && isFinishing && !isChangingConfigurations) {
            com.example.service.ScreenEarnerAccessibilityService.performFullExit(applicationContext, relaunchExit = false)
        }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (handleExitIntent(intent)) return
        captureDeepLinkExtras(intent)

        com.example.diagnostics.AppDiagnostics.setProcessRecreated(applicationContext, savedInstanceState != null)
        com.example.diagnostics.AppDiagnostics.setIntentionalExit(applicationContext, false)
        com.example.diagnostics.AppDiagnostics.recordLifecycleEvent(
            applicationContext,
            "MainActivity.onCreate",
            "recreated=${savedInstanceState != null} action=${intent?.action.orEmpty()}"
        )

        com.example.service.ScreenEarnerAccessibilityService.registerMainActivity(this)
        com.example.service.ScreenEarnerAccessibilityService.onAppLaunched(applicationContext)

        enableEdgeToEdge()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            BetManagerTheme {
                val vm: BetManagerViewModel = viewModel()
                val keepScreenAwake by vm.keepScreenAwake.collectAsStateWithLifecycle()
                val requestedTab = requestedTabState.intValue
                LaunchedEffect(keepScreenAwake) {
                    if (keepScreenAwake) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
                BetManagerRoot(
                    viewModel = vm,
                    requestedTab = requestedTab,
                    onRequestedTabConsumed = { requestedTabState.intValue = -1 },
                    onSwitchToOverlay = { moveTaskToBack(true) },
                    onExitActivity = {
                        explicitExitRequested = true
                        com.example.diagnostics.AppDiagnostics.setIntentionalExit(applicationContext, true)
                        com.example.service.ScreenEarnerAccessibilityService.performFullExit(applicationContext, relaunchExit = false)
                        finishAllAndRemoveTask()
                    }
                )
            }
        }
    }
}
