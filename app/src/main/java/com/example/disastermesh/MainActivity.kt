package com.example.disastermesh

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*

class MainActivity : ComponentActivity() {

    private var disasterMeshService by mutableStateOf<DisasterMeshService?>(null)
    private var bound by mutableStateOf(false)

    private var pendingAction: (() -> Unit)? = null
    private var isDarkTheme by mutableStateOf(true)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as DisasterMeshService.LocalBinder
            disasterMeshService = binder.getService()
            bound = true
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            disasterMeshService = null
            bound = false
        }
    }

    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { result ->
            if (result.values.all { it }) {
                pendingAction?.invoke()
            }
            pendingAction = null
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { _ -> }

    private fun requiredPermissions(): Array<String> {
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT <= 32) {
            permissions += Manifest.permission.ACCESS_COARSE_LOCATION
            if (Build.VERSION.SDK_INT >= 29) {
                permissions += Manifest.permission.ACCESS_FINE_LOCATION
            }
        }

        if (Build.VERSION.SDK_INT >= 31) {
            permissions += Manifest.permission.BLUETOOTH_ADVERTISE
            permissions += Manifest.permission.BLUETOOTH_CONNECT
            permissions += Manifest.permission.BLUETOOTH_SCAN
        }

        if (Build.VERSION.SDK_INT >= 33) {
            permissions += Manifest.permission.NEARBY_WIFI_DEVICES
        }

        return permissions.toTypedArray()
    }

    private fun ensurePermissions(action: () -> Unit) {
        val missing = requiredPermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        NotificationHelper.createChannels(this)

        if (
            Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(
                Manifest.permission.POST_NOTIFICATIONS
            )
        }

        // Start and bind DisasterMesh Foreground Service
        val serviceIntent = Intent(this, DisasterMeshService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        bindService(serviceIntent, serviceConnection, BIND_AUTO_CREATE)

        val preferences = getSharedPreferences("disaster_mesh_storage", MODE_PRIVATE)
        isDarkTheme = preferences.getBoolean("dark_theme", true)

        setContent {
            DisasterMeshTheme(darkTheme = isDarkTheme) {
                Box {
                    val service = disasterMeshService

                    MessagingScreen(
                        peers = service?.peerList?.toList() ?: emptyList(),
                        messages = service?.chatMessages?.toList() ?: emptyList(),
                        sosItems = service?.sosInboxItems?.toList() ?: emptyList(),
                        logs = service?.logEntries?.toList() ?: emptyList(),
                        connectedCount = service?.connectedCount ?: 0,
                        pendingCount = service?.pendingCount ?: 0,
                        darkTheme = isDarkTheme,
                        displayName = service?.displayName ?: "DisasterMesh User",
                        deviceId = preferences.getString("device_id", "") ?: "",
                        onSaveDisplayName = { name ->
                            service?.saveDisplayName(name)
                        },
                        onClearLogs = {
                            service?.logEntries?.clear()
                        },
                        onPrivateSend = { recipientId, text ->
                            ensurePermissions { service?.sendPrivateMessage(recipientId, text) }
                        },
                        onBroadcastSend = { text ->
                            ensurePermissions { service?.sendOrdinaryMessage(text) }
                        },
                        onSosSend = { text ->
                            ensurePermissions { service?.sendSos(text) }
                        },
                        onAdvertise = {
                            ensurePermissions { service?.startAdvertising() }
                        },
                        onDiscover = {
                            ensurePermissions { service?.startDiscovery() }
                        },
                        onStop = {
                            ensurePermissions { service?.stopDiscoveryAndAdvertising() }
                        },
                        onRetry = {
                            ensurePermissions { service?.flushPendingMessages() }
                        },
                        onDisconnect = {
                            ensurePermissions { service?.disconnectAll() }
                        },
                        onThemeToggle = {
                            isDarkTheme = !isDarkTheme
                            preferences.edit().putBoolean("dark_theme", isDarkTheme).apply()
                        }
                    )

                    // Verification Connection Dialog
                    service?.pendingConnection?.let { conn ->
                        AlertDialog(
                            onDismissRequest = {
                                service.rejectConnection(conn.endpointId)
                            },
                            title = { Text("Connect to ${conn.endpointName}?") },
                            text = {
                                Text(
                                    "Compare this verification code on both phones:\n\n${conn.authDigits}"
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    service.acceptConnection(conn.endpointId)
                                }) {
                                    Text("Accept")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = {
                                    service.rejectConnection(conn.endpointId)
                                }) {
                                    Text("Reject")
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        if (bound) {
            unbindService(serviceConnection)
            bound = false
        }
        super.onDestroy()
    }
}
