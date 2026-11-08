package com.example.disastermesh

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.border

class MainActivity : ComponentActivity() {

    private lateinit var client: ConnectionsClient

    private val connected =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val serviceId = "com.example.disastermesh"
    private val maxHops = 5

    private val preferences by lazy {
        getSharedPreferences("disaster_mesh_storage", MODE_PRIVATE)
    }

    private val stateLock = Any()
    private val pendingMessages = LinkedHashMap<String, String>()
    private val seenMessageIds = LinkedHashSet<String>()

    private var pendingAction: (() -> Unit)? = null

    // Compose UI state
    private var messageText by mutableStateOf("")
    private var connectedCount by mutableIntStateOf(0)
    private var pendingCount by mutableIntStateOf(0)
    private val logEntries = mutableStateListOf<String>()

    private var isDarkTheme by mutableStateOf(true)

    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { result ->

            if (result.values.all { it }) {
                log("Permissions granted.")
                pendingAction?.invoke()
            } else {
                log("Permissions denied. Enable them in Settings.")
            }

            pendingAction = null
        }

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

        client = Nearby.getConnectionsClient(this)

        loadPersistentState()

// Restore the user's saved theme. Dark mode is the default.
        isDarkTheme = preferences.getBoolean("dark_theme", true)

        refreshStatus()

        setContent {
            DisasterMeshTheme(darkTheme = isDarkTheme) {
                DisasterMeshScreen(
                    connectedCount = connectedCount,
                    darkTheme = isDarkTheme,

                    onThemeToggle = {
                        isDarkTheme = !isDarkTheme
                        preferences.edit()
                            .putBoolean("dark_theme", isDarkTheme)
                            .apply()
                    },

                    pendingCount = pendingCount,
                    messageText = messageText,
                    logs = logEntries,
                    onMessageChange = { messageText = it },

                    onAdvertise = {
                        ensurePermissions { startAdvertising() }
                    },

                    onDiscover = {
                        ensurePermissions { startDiscovery() }
                    },

                    onStop = {
                        ensurePermissions {
                            client.stopDiscovery()
                            client.stopAdvertising()
                            log("Discovery and advertising stopped.")
                        }
                    },

                    onSendSos = {
                        ensurePermissions { sendSos() }
                    },

                    onSendOrdinary = {
                        ensurePermissions { sendOrdinaryMessage() }
                    },

                    onRetry = {
                        ensurePermissions { flushPendingMessages() }
                    },

                    onDisconnect = {
                        ensurePermissions {
                            client.stopAllEndpoints()
                            connected.clear()
                            refreshStatus()
                            log("All connections disconnected. Pending SOS messages remain saved.")
                        }
                    }
                )
            }
        }

        log("DisasterMesh ready.")
        log("Restored ${loadPendingCount()} pending SOS message(s).")
        log("Restored ${getSeenCount()} previously seen message ID(s).")
        log("Persistent local storage enabled.")
    }

    // ---------------- PERSISTENT STORAGE ----------------

    private fun loadPersistentState() {
        synchronized(stateLock) {
            pendingMessages.clear()
            seenMessageIds.clear()

            try {
                val pendingArray = JSONArray(
                    preferences.getString("pending_messages", "[]")
                )

                for (i in 0 until pendingArray.length()) {
                    val raw = pendingArray.optString(i)
                    val message = JSONObject(raw)
                    val id = message.optString("id")

                    if (id.isNotBlank()) {
                        pendingMessages[id] = raw
                    }
                }

                val seenArray = JSONArray(
                    preferences.getString("seen_ids", "[]")
                )

                for (i in 0 until seenArray.length()) {
                    val id = seenArray.optString(i)

                    if (id.isNotBlank()) {
                        seenMessageIds.add(id)
                    }
                }

            } catch (e: Exception) {
                log("Storage recovery warning: ${e.message}")
            }
        }
    }

    private fun persistStateLocked() {
        val pendingArray = JSONArray()

        pendingMessages.values.forEach {
            pendingArray.put(it)
        }

        val seenArray = JSONArray()

        seenMessageIds.forEach {
            seenArray.put(it)
        }

        val saved = preferences.edit()
            .putString("pending_messages", pendingArray.toString())
            .putString("seen_ids", seenArray.toString())
            .commit()

        if (!saved) {
            log("WARNING: Local storage could not be saved.")
        }
    }

    private fun savePendingMessage(sos: JSONObject) {
        val id = sos.optString("id")
        if (id.isBlank()) return

        synchronized(stateLock) {
            pendingMessages[id] = sos.toString()
            persistStateLocked()
        }

        refreshStatus()
    }

    private fun removePendingMessage(id: String) {
        synchronized(stateLock) {
            if (pendingMessages.remove(id) != null) {
                persistStateLocked()
            }
        }

        refreshStatus()
    }

    private fun markMessageSeen(id: String): Boolean {
        synchronized(stateLock) {
            if (seenMessageIds.contains(id)) {
                return false
            }

            seenMessageIds.add(id)

            while (seenMessageIds.size > 1000) {
                val oldest = seenMessageIds.iterator()

                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                }
            }

            persistStateLocked()
            return true
        }
    }

    private fun getPendingSnapshot(): List<String> {
        synchronized(stateLock) {
            return pendingMessages.values.toList()
        }
    }

    private fun loadPendingCount(): Int {
        synchronized(stateLock) {
            return pendingMessages.size
        }
    }

    private fun getSeenCount(): Int {
        synchronized(stateLock) {
            return seenMessageIds.size
        }
    }

    // ---------------- NEARBY CONNECTIONS ----------------

    private fun startAdvertising() {
        val options = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .build()

        client.startAdvertising(
            "Disaster-${Build.MODEL}",
            serviceId,
            connectionCallback,
            options
        ).addOnSuccessListener {
            log("Advertising started.")
        }.addOnFailureListener {
            log("Advertising failed: ${it.message}")
        }
    }

    private fun startDiscovery() {
        val options = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_CLUSTER)
            .build()

        client.startDiscovery(
            serviceId,
            endpointCallback,
            options
        ).addOnSuccessListener {
            log("Searching for nearby DisasterMesh phones...")
        }.addOnFailureListener {
            log("Discovery failed: ${it.message}")
        }
    }

    private val endpointCallback = object : EndpointDiscoveryCallback() {

        override fun onEndpointFound(
            endpointId: String,
            info: DiscoveredEndpointInfo
        ) {
            log("Found ${info.endpointName}. Requesting connection...")

            client.requestConnection(
                "Disaster-${Build.MODEL}",
                endpointId,
                connectionCallback
            ).addOnFailureListener {
                log("Connection request failed: ${it.message}")
            }
        }

        override fun onEndpointLost(endpointId: String) {
            log("Nearby device no longer discoverable.")
        }
    }

    private val connectionCallback =
        object : ConnectionLifecycleCallback() {

            override fun onConnectionInitiated(
                endpointId: String,
                info: ConnectionInfo
            ) {
                runOnUiThread {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Connect to ${info.endpointName}?")
                        .setMessage(
                            "Compare this verification code on both phones:\n\n" +
                                    info.authenticationDigits
                        )
                        .setPositiveButton("Accept") { _, _ ->
                            client.acceptConnection(
                                endpointId,
                                payloadCallback
                            ).addOnFailureListener {
                                log("Accept failed: ${it.message}")
                            }
                        }
                        .setNegativeButton("Reject") { _, _ ->
                            client.rejectConnection(endpointId)
                            log("Connection rejected.")
                        }
                        .setCancelable(false)
                        .show()
                }
            }

            override fun onConnectionResult(
                endpointId: String,
                result: ConnectionResolution
            ) {
                if (result.status.isSuccess) {
                    connected.add(endpointId)
                    refreshStatus()

                    log("Device connected.")
                    log("Checking saved SOS queue...")

                    flushPendingMessages()
                } else {
                    log("Connection failed: ${result.status.statusCode}")
                }
            }

            override fun onDisconnected(endpointId: String) {
                connected.remove(endpointId)
                refreshStatus()
                log("Device disconnected. Saved SOS messages are retained.")
            }
        }

    // ---------------- PAYLOAD RECEIVING ----------------

    private val payloadCallback = object : PayloadCallback() {

        override fun onPayloadReceived(
            endpointId: String,
            payload: Payload
        ) {
            if (payload.type != Payload.Type.BYTES) return

            val raw = payload.asBytes()?.toString(Charsets.UTF_8)
                ?: return

            try {
                val envelope = JSONObject(raw)

                when (envelope.optString("type")) {
                    "SOS" -> receiveAndRelaySos(envelope, endpointId)
                    "ACK" -> receiveAcknowledgement(envelope)
                    else -> log("RECEIVED from $endpointId: $raw")
                }

            } catch (_: Exception) {
                log("RECEIVED from $endpointId: $raw")
            }
        }

        override fun onPayloadTransferUpdate(
            endpointId: String,
            update: PayloadTransferUpdate
        ) {
            if (update.status == PayloadTransferUpdate.Status.SUCCESS) {
                log("Payload transfer completed.")
            }
        }
    }

    // ---------------- SOS CREATION ----------------

    private fun sendSos() {
        val text = messageText.trim()

        if (text.isEmpty()) {
            log("Enter an emergency message first.")
            return
        }

        val id = UUID.randomUUID().toString()
        val origin = Build.MODEL
        val path = JSONArray().put(origin)

        val sos = JSONObject().apply {
            put("type", "SOS")
            put("id", id)
            put("origin", origin)
            put("message", text)
            put("hopsRemaining", maxHops)
            put("path", path)
            put("timestamp", System.currentTimeMillis())
        }

        markMessageSeen(id)

        // Save before attempting network transmission.
        savePendingMessage(sos)

        log("SOS CREATED: $text")
        log("Message ID: $id")
        log("SOS saved locally.")

        messageText = ""

        flushPendingMessages()
    }

    // ---------------- SOS RECEIVING AND FORWARDING ----------------

    private fun receiveAndRelaySos(
        sos: JSONObject,
        incomingEndpointId: String
    ) {
        val id = sos.optString("id")

        if (id.isBlank()) {
            log("Rejected SOS: missing message ID.")
            return
        }

        if (!markMessageSeen(id)) {
            log("Duplicate SOS ignored: $id")
            sendAcknowledgement(id, incomingEndpointId)
            return
        }

        val origin = sos.optString("origin", "Unknown")
        val message = sos.optString("message", "Emergency")
        val hopsRemaining = sos.optInt("hopsRemaining", 0)

        log("================================")
        log("SOS RECEIVED")
        log("Original sender: $origin")
        log("Message: $message")
        log("================================")

        // Persist before acknowledging receipt.
        savePendingMessage(sos)

        sendAcknowledgement(id, incomingEndpointId)

        if (hopsRemaining <= 0) {
            log("Hop limit reached. Message stored but not forwarded.")
            return
        }

        val path = sos.optJSONArray("path") ?: JSONArray()
        path.put(Build.MODEL)

        sos.put("path", path)
        sos.put("hopsRemaining", hopsRemaining - 1)

        savePendingMessage(sos)

        log("Relay path: $path")
        log("Remaining hops: ${hopsRemaining - 1}")

        sendSosToConnectedDevices(sos, incomingEndpointId)
    }

    // ---------------- ACKNOWLEDGEMENTS ----------------

    private fun sendAcknowledgement(
        messageId: String,
        endpointId: String
    ) {
        val ack = JSONObject().apply {
            put("type", "ACK")
            put("id", messageId)
            put("receiver", Build.MODEL)
            put("timestamp", System.currentTimeMillis())
        }

        val payload = Payload.fromBytes(
            ack.toString().toByteArray(Charsets.UTF_8)
        )

        client.sendPayload(listOf(endpointId), payload)
            .addOnFailureListener {
                log("ACK send failed: ${it.message}")
            }
    }

    private fun receiveAcknowledgement(ack: JSONObject) {
        val id = ack.optString("id")

        if (id.isBlank()) return

        val receiver = ack.optString("receiver", "Unknown")

        log("ACK RECEIVED from $receiver for message $id")

        removePendingMessage(id)

        log("Next-hop delivery confirmed. Pending copy cleared.")
    }

    // ---------------- STORE AND FORWARD ----------------

    private fun sendSosToConnectedDevices(
        sos: JSONObject,
        excludedEndpointId: String?
    ) {
        val recipients = connected.filter {
            it != excludedEndpointId
        }

        if (recipients.isEmpty()) {
            log("No forwarding route available. SOS remains saved.")
            return
        }

        val payload = Payload.fromBytes(
            sos.toString().toByteArray(Charsets.UTF_8)
        )

        client.sendPayload(recipients, payload)
            .addOnSuccessListener {
                log("SOS transmission submitted to ${recipients.size} device(s).")
                log("Waiting for delivery acknowledgement.")
            }
            .addOnFailureListener {
                log("SOS transmission failed: ${it.message}")
                log("Message remains in local storage.")
            }
    }

    private fun flushPendingMessages() {
        val recipients = connected.toList()

        if (recipients.isEmpty()) {
            log("No connected devices. Pending SOS messages remain saved.")
            return
        }

        val pending = getPendingSnapshot()

        if (pending.isEmpty()) {
            log("No pending SOS messages.")
            return
        }

        log("Retrying ${pending.size} pending SOS message(s)...")

        for (raw in pending) {
            try {
                val sos = JSONObject(raw)
                sendSosToConnectedDevices(sos, null)
            } catch (e: Exception) {
                log("Could not restore pending SOS: ${e.message}")
            }
        }
    }

    // ---------------- ORDINARY MESSAGES ----------------

    private fun sendOrdinaryMessage() {
        val message = messageText.trim()

        if (message.isEmpty()) {
            log("Enter a message first.")
            return
        }

        if (connected.isEmpty()) {
            log("No connected devices.")
            return
        }

        val payload = Payload.fromBytes(
            message.toByteArray(Charsets.UTF_8)
        )

        client.sendPayload(connected.toList(), payload)
            .addOnSuccessListener {
                log("SENT: $message")
                messageText = ""
            }
            .addOnFailureListener {
                log("Send failed: ${it.message}")
            }
    }

    // ---------------- STATUS AND LOGGING ----------------

    private fun refreshStatus() {
        runOnUiThread {
            connectedCount = connected.size
            pendingCount = loadPendingCount()
        }
    }

    private fun log(message: String) {
        runOnUiThread {
            val time = SimpleDateFormat(
                "HH:mm:ss",
                Locale.getDefault()
            ).format(Date())

            logEntries.add("[$time] $message")

            // Keep the latest 150 entries.
            while (logEntries.size > 150) {
                logEntries.removeAt(0)
            }
        }
    }

    override fun onDestroy() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
        super.onDestroy()
    }
}

// ======================================================
// COMPOSE THEME
// ======================================================

@Composable
fun DisasterMeshTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = Color(0xFF22D3EE),
            secondary = Color(0xFF34D399),
            background = Color(0xFF20242B),
            surface = Color(0xFF252A33),
            error = Color(0xFFFF4545),
            onPrimary = Color(0xFF07111D),
            onBackground = Color(0xFFF1F5F9),
            onSurface = Color(0xFFF1F5F9)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF0891B2),
            secondary = Color(0xFF059669),
            background = Color(0xFFE8ECF2),
            surface = Color(0xFFE8ECF2),
            error = Color(0xFFDC2626),
            onPrimary = Color.White,
            onBackground = Color(0xFF263244),
            onSurface = Color(0xFF263244)
        )
    }

    MaterialTheme(
        colorScheme = scheme,
        content = content
    )
}

// ======================================================
// MAIN DASHBOARD
// ======================================================

@Composable
fun DisasterMeshScreen(
    connectedCount: Int,
    darkTheme: Boolean,
    onThemeToggle: () -> Unit,
    pendingCount: Int,
    messageText: String,
    logs: List<String>,
    onMessageChange: (String) -> Unit,
    onAdvertise: () -> Unit,
    onDiscover: () -> Unit,
    onStop: () -> Unit,
    onSendSos: () -> Unit,
    onSendOrdinary: () -> Unit,
    onRetry: () -> Unit,
    onDisconnect: () -> Unit
) {
    // Theme-aware colors
    val MeshBackground = MaterialTheme.colorScheme.background
    val MeshSurface = MaterialTheme.colorScheme.surface
    val MeshRed = MaterialTheme.colorScheme.error
    val MeshCyan = MaterialTheme.colorScheme.primary
    val MeshGreen = MaterialTheme.colorScheme.secondary
    val MeshText = MaterialTheme.colorScheme.onBackground
    val MeshMuted = MaterialTheme.colorScheme.onSurfaceVariant

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {

            // HEADER

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "DISASTERMESH",
                        fontSize = 25.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        letterSpacing = 1.5.sp
                    )

                    Text(
                        text = "OFFLINE EMERGENCY NETWORK",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        letterSpacing = 1.5.sp
                    )
                }

                OutlinedButton(
                    onClick = onThemeToggle,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Text(
                        text = if (darkTheme) "☀ Light" else "☾ Dark",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }

            Text(
                text = "Independent nearby communication",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // NETWORK STATUS

            Text(
                text = "NETWORK STATUS",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = MeshMuted,
                letterSpacing = 1.5.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatusCard(
                    modifier = Modifier.weight(1f),
                    darkTheme = darkTheme,
                    title = "CONNECTED PEERS",
                    value = connectedCount.toString(),
                    detail = "Nearby devices",
                    valueColor = MeshCyan
                )

                StatusCard(
                    modifier = Modifier.weight(1f),
                    darkTheme = darkTheme,
                    title = "PENDING SOS",
                    value = pendingCount.toString(),
                    detail = "Locally stored",
                    valueColor = if (pendingCount > 0) MeshRed else MeshGreen
                )
            }

            // SOS SECTION

            NeuCard(
                modifier = Modifier.fillMaxWidth(),
                darkTheme = darkTheme
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "EMERGENCY BROADCAST",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MeshMuted,
                        letterSpacing = 1.5.sp
                    )

                    Button(
                        onClick = onSendSos,
                        modifier = Modifier
                            .size(148.dp)
                            .shadow(
                                elevation = 12.dp,
                                shape = CircleShape,
                                ambientColor = if (darkTheme) {
                                    Color(0xFF171A20)
                                } else {
                                    Color(0xFFBEC7D2)
                                },
                                spotColor = if (darkTheme) {
                                    Color(0xFF171A20)
                                } else {
                                    Color(0xFFBEC7D2)
                                }
                            ),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MeshRed,
                            contentColor = Color.White
                        ),
                        elevation = ButtonDefaults.buttonElevation(
                            defaultElevation = 8.dp,
                            pressedElevation = 2.dp
                        )
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "SOS",
                                fontSize = 34.sp,
                                fontWeight = FontWeight.ExtraBold
                            )

                            Text(
                                text = "SEND ALERT",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                        }
                    }

                    Text(
                        text = "Your SOS is saved locally and forwarded to connected peers.",
                        fontSize = 12.sp,
                        color = MeshMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // MESSAGE INPUT

            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "EMERGENCY MESSAGE",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MeshMuted,
                    letterSpacing = 1.5.sp
                )

                OutlinedTextField(
                    value = messageText,
                    onValueChange = onMessageChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            text = "Describe your emergency...",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    minLines = 3,
                    maxLines = 5,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                        focusedTextColor = MaterialTheme.colorScheme.onSurface,
                        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                        cursorColor = MaterialTheme.colorScheme.primary,
                        focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )

                OutlinedButton(
                    onClick = onSendOrdinary,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MeshCyan
                    )
                ) {
                    Text("SEND ORDINARY MESSAGE")
                }
            }

            // NETWORK CONTROLS

            Text(
                text = "NETWORK CONTROLS",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = MeshMuted,
                letterSpacing = 1.5.sp
            )

            NeuCard(
                modifier = Modifier.fillMaxWidth(),
                darkTheme = darkTheme
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onAdvertise,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Advertise")
                        }

                        Button(
                            onClick = onDiscover,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("Discover")
                        }
                    }

                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Stop Advertising / Discovery")
                    }

                    OutlinedButton(
                        onClick = onRetry,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MeshCyan
                        )
                    ) {
                        Text("Retry Pending SOS Messages")
                    }

                    OutlinedButton(
                        onClick = onDisconnect,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MeshRed
                        )
                    ) {
                        Text("Disconnect All Phones")
                    }
                }
            }

            // ACTIVITY LOG

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ACTIVITY LOG",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MeshMuted,
                    letterSpacing = 1.5.sp
                )

                Text(
                    text = "${logs.size} EVENTS",
                    fontSize = 10.sp,
                    color = MeshCyan
                )
            }

            NeuCard(
                modifier = Modifier.fillMaxWidth(),
                darkTheme = darkTheme
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (logs.isEmpty()) {
                        Text(
                            text = "Waiting for network activity...",
                            color = MeshMuted,
                            fontSize = 12.sp
                        )
                    } else {
                        logs.takeLast(30).forEach { entry ->
                            Text(
                                text = entry,
                                fontSize = 11.sp,
                                color = if (
                                    entry.contains("SOS RECEIVED") ||
                                    entry.contains("SOS CREATED")
                                ) MeshGreen else MeshMuted,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            }

            // FOOTER / PROTOTYPE NOTICE

            Text(
                text = "DISASTERMESH • PROTOTYPE BUILD",
                modifier = Modifier.fillMaxWidth(),
                fontSize = 10.sp,
                color = MeshMuted,
                textAlign = TextAlign.Center,
                letterSpacing = 1.sp
            )

            Text(
                text = "Next-hop acknowledgements do not guarantee end-to-end delivery. Not validated for real emergencies.",
                modifier = Modifier.fillMaxWidth(),
                fontSize = 10.sp,
                color = MeshMuted,
                textAlign = TextAlign.Center,
                lineHeight = 15.sp
            )
        }
    }
}

// ======================================================
// REUSABLE STATUS CARD
// ======================================================

@Composable
fun StatusCard(
    modifier: Modifier = Modifier,
    darkTheme: Boolean,
    title: String,
    value: String,
    detail: String,
    valueColor: Color
) {
    NeuCard(
        modifier = modifier,
        darkTheme = darkTheme
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Text(
                text = title,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                letterSpacing = 1.sp
            )

            Text(
                text = value,
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold,
                color = valueColor
            )

            Text(
                text = detail,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
@Composable
fun NeuCard(
    modifier: Modifier = Modifier,
    darkTheme: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)

    val shadowColor = if (darkTheme) {
        Color(0xFF171A20)
    } else {
        Color(0xFFBEC7D2)
    }

    val highlightColor = if (darkTheme) {
        Color(0xFF343B47)
    } else {
        Color.White
    }

    Card(
        modifier = modifier
            .shadow(
                elevation = 9.dp,
                shape = shape,
                ambientColor = shadowColor,
                spotColor = shadowColor
            )
            .border(
                width = 1.dp,
                color = highlightColor,
                shape = shape
            ),
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = 0.dp
        ),
        content = content
    )
}
