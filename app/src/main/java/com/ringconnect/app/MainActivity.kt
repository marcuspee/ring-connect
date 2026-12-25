package com.ringconnect.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.health.connect.client.PermissionController
import com.ringconnect.app.health.HealthConnect
import com.ringconnect.app.ui.*

class MainActivity : ComponentActivity() {
    private val model by viewModels<MainViewModel>()
    private var afterPermission: (() -> Unit)? = null

    private val bluetooth = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) afterPermission?.invoke()
        else model.say("Ring Connect needs this permission to find and sync your ring.")
        afterPermission = null
    }
    private val health = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        model.healthPermissionResult()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by model.state.collectAsState()
            App(state, remember {
                Actions(
                    scan = { withBluetooth(model::startScan) },
                    pair = { found -> withBluetooth { model.pair(found) } },
                    sync = { withBluetooth(model::sync) },
                    measure = { type -> withBluetooth { model.measure(type) } },
                    stop = model::stop,
                    showDate = model::showDate,
                    showTrend = model::showTrend,
                    forget = model::forget,
                    deleteData = { model.deleteData() },
                    setAutoSync = model::setAutoSync,
                    testClock = { format -> withBluetooth { model.testClock(format) } },
                    checkClock = { end -> withBluetooth { model.checkClock(end) } },
                    setHealth = { on -> if (on) health.launch(HealthConnect.permissions) else model.disableHealth() },
                    shareCsv = { model.shareCsv(this) },
                    shareLog = { model.shareLog(this) },
                    dismissMessage = model::dismissMessage,
                )
            })
        }
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
    }

    private fun withBluetooth(action: () -> Unit) {
        val needed = if (Build.VERSION.SDK_INT >= 31)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) action()
        else {
            afterPermission = action
            bluetooth.launch(needed)
        }
    }
}
