package com.ringconnect.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import com.ringconnect.app.health.HealthPoint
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
                    setClock = { withBluetooth(model::setClock) },
                    setColor = model::setColor,
                    setHealth = { on -> if (on) askHealth(model.chosenHealth()) else model.disableHealth() },
                    setHealthPoint = { point, on -> if (model.setHealthPoint(point, on)) askHealth(setOf(point)) },
                    askHealthMissing = { askHealth(model.healthMissing()) },
                    openHealth = ::openHealth,
                    openIssues = {
                        if (!open(Intent(Intent.ACTION_VIEW, ISSUES_URL.toUri()))) model.say("No browser found. Go to ${ISSUES_URL.removePrefix("https://")}")
                    },
                    shareCsv = { model.shareCsv(this) },
                    shareLog = { readings -> model.shareLog(this, readings) },
                    dismissMessage = model::dismissMessage,
                )
            })
        }
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
    }

    private fun askHealth(points: Set<HealthPoint>) {
        if (points.isEmpty()) model.say("Choose at least one kind of data to send first.")
        else health.launch(points.map { it.permission }.toSet())
    }

    /** This app's own page in Health Connect where possible, otherwise Health Connect itself. */
    private fun openHealth() {
        val ownPage = Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
        if (Build.VERSION.SDK_INT >= 34 && open(ownPage)) return
        if (!open(HealthConnectClient.getHealthConnectManageDataIntent(this))) model.say("Health Connect couldn't be opened. Look for it in Android settings.")
    }

    private fun open(intent: Intent) = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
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
