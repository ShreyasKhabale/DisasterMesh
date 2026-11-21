package com.example.disastermesh

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp


class MainActivity : ComponentActivity() {

    private lateinit var client: ConnectionsClient

    private val connected =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val peerDirectory =
        java.util.concurrent.ConcurrentHashMap<String, PeerIdentity>()

    private val endpointToDeviceId =
        java.util.concurrent.ConcurrentHashMap<String, String>()

    private val serviceId = "com.example.disastermesh"
    private val maxHops = 5

    private val preferences by lazy {
        getSharedPreferences("disaster_mesh_storage", MODE_PRIVATE)
    }

    private val stateLock = Any()
    private val pendingMessages = LinkedHashMap<String, String>()
    private val seenMessageIds = LinkedHashSet<String>()

    private var pendingAction: (() -> Unit)? = null

    private var messageText by mutableStateOf("")
    private var displayName by mutableStateOf("Shreyas Khabale")
    private var connectedCount by mutableIntStateOf(0)
    private var pendingCount by mutableIntStateOf(0)

    private val logEntries = mutableStateListOf<String>()
    private val peerList = mutableStateListOf<PeerIdentity>()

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

    private val notificationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                log("Notification permission granted.")
            } else {
                log("Notifications disabled. Enable them in Android Settings.")
            }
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

    // ---------------- USER IDENTITY ----------------

    private fun getDisasterMeshDeviceId(): String {
        val existing = preferences.getString("device_id", null)

        if (!existing.isNullOrBlank()) return existing

        val generated = UUID.randomUUID().toString()

        preferences.edit()
            .putString("device_id", generated)
            .commit()

        return generated
    }

    private fun getLocalDisplayName(): String {
        return displayName.trim().ifBlank { "DisasterMesh User" }
    }

    private fun getEndpointName(): String {
        return "DisasterMesh - ${getLocalDisplayName()}"
    }

    private fun saveDisplayName(newName: String) {
        val cleanedName = newName.trim()

        if (cleanedName.isBlank()) {
            log("Display name cannot be empty.")
            return
        }

        if (cleanedName.length > 32) {
            log("Display name must be 32 characters or fewer.")
            return
        }

        displayName = cleanedName

        preferences.edit()
            .putString("display_name", cleanedName)
            .apply()

        log("Display name saved: $cleanedName")
        log("Restart advertising and discovery to update your nearby device name.")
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

        client = Nearby.getConnectionsClient(this)

        loadPersistentState()

        displayName = preferences.getString(
            "display_name",
            "Shreyas Khabale"
        ) ?: "Shreyas Khabale"

        getDisasterMeshDeviceId()

        isDarkTheme = preferences.getBoolean("dark_theme", true)
        refreshStatus()

        setContent {
            DisasterMeshTheme(darkTheme = isDarkTheme) {
                DisasterMeshScreen(
                    connectedCount = connectedCount,
                    darkTheme = isDarkTheme,
                    displayName = displayName,
                    peers = peerList.toList(),
                    onSaveDisplayName = { saveDisplayName(it) },
                    onThemeToggle = {
                        isDarkTheme = !isDarkTheme
                        preferences.edit()
                            .putBoolean("dark_theme", isDarkTheme)
                            .apply()
                    },
                    pendingCount = pendingCount,
                    messageText = messageText,
                    logs = logEntries.toList(),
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
                    onSendPrivateMessage = { recipientId, content ->
                        ensurePermissions {
                            sendPrivateMessage(recipientId, content)
                        }
                    },
                    onRetry = {
                        ensurePermissions { flushPendingMessages() }
                    },
                    onDisconnect = {
                        ensurePermissions {
                            client.stopAllEndpoints()
                            connected.clear()
                            endpointToDeviceId.clear()
                            peerDirectory.clear()
                            runOnUiThread { peerList.clear() }
                            refreshStatus()
                            log("All connections disconnected. Pending SOS messages remain saved.")
                        }
                    }
                )
            }
        }

        log("DisasterMesh ready.")
        log("Local identity: ${getLocalDisplayName()}")
        log("Device ID: ${getDisasterMeshDeviceId()}")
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
                    if (id.isNotBlank()) pendingMessages[id] = raw
                }

                val seenArray = JSONArray(
                    preferences.getString("seen_ids", "[]")
                )

                for (i in 0 until seenArray.length()) {
                    val id = seenArray.optString(i)
                    if (id.isNotBlank()) seenMessageIds.add(id)
                }
            } catch (e: Exception) {
                log("Storage recovery warning: ${e.message}")
            }
        }
    }

    private fun persistStateLocked() {
        val pendingArray = JSONArray()
        pendingMessages.values.forEach { pendingArray.put(it) }

        val seenArray = JSONArray()
        seenMessageIds.forEach { seenArray.put(it) }

        val saved = preferences.edit()
            .putString("pending_messages", pendingArray.toString())
            .putString("seen_ids", seenArray.toString())
            .commit()

        if (!saved) log("WARNING: Local storage could not be saved.")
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
            if (seenMessageIds.contains(id)) return false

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
            getEndpointName(),
            serviceId,
            connectionCallback,
            options
        ).addOnSuccessListener {
            log("Advertising started as ${getLocalDisplayName()}.")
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
                getEndpointName(),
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

                    log("Nearby connection established.")
                    sendPeerIdentity(endpointId)

                    log("Checking saved SOS queue...")
                    flushPendingMessages()
                } else {
                    log("Connection failed: ${result.status.statusCode}")
                }
            }

            override fun onDisconnected(endpointId: String) {
                connected.remove(endpointId)

                val removedDeviceId = endpointToDeviceId.remove(endpointId)
                if (removedDeviceId != null) {
                    peerDirectory.remove(removedDeviceId)
                }

                syncPeerList()
                refreshStatus()

                log("Device disconnected. Saved SOS messages are retained.")
            }
        }

    // ---------------- PEER IDENTITY EXCHANGE ----------------

    private fun sendPeerIdentity(endpointId: String) {
        val hello = PeerIdentity.createHello(
            deviceId = getDisasterMeshDeviceId(),
            displayName = getLocalDisplayName()
        )

        val payload = Payload.fromBytes(
            hello.toString().toByteArray(Charsets.UTF_8)
        )

        client.sendPayload(listOf(endpointId), payload)
            .addOnSuccessListener {
                log("Identity exchange sent to endpoint $endpointId.")
            }
            .addOnFailureListener {
                log("Identity exchange failed: ${it.message}")
            }
    }

    private fun receivePeerIdentity(
        packet: JSONObject,
        endpointId: String
    ) {
        val identity = PeerIdentity.fromHello(packet)

        if (identity == null) {
            log("Rejected invalid peer identity from $endpointId.")
            return
        }

        if (identity.deviceId == getDisasterMeshDeviceId()) {
            log("Rejected identity matching this device's ID.")
            return
        }

        val existingEndpoint =
            endpointToDeviceId.entries.firstOrNull {
                it.value == identity.deviceId && it.key != endpointId
            }?.key

        if (existingEndpoint != null) {
            log("Warning: same device ID announced by multiple endpoints.")
            return
        }

        peerDirectory[identity.deviceId] = identity
        endpointToDeviceId[endpointId] = identity.deviceId

        syncPeerList()

        log("================================")
        log("PEER IDENTITY RECEIVED")
        log("Name: ${identity.displayName}")
        log("Device ID: ${identity.deviceId}")
        log("Protocol: ${identity.protocolVersion}")
        log("================================")
    }

    private fun syncPeerList() {
        runOnUiThread {
            peerList.clear()
            peerList.addAll(
                peerDirectory.values.sortedBy {
                    it.displayName.lowercase(Locale.getDefault())
                }
            )
        }
    }

    // ---------------- PAYLOAD RECEIVING ----------------

    private val payloadCallback = object : PayloadCallback() {

        override fun onPayloadReceived(
            endpointId: String,
            payload: Payload
        ) {
            if (payload.type != Payload.Type.BYTES) return

            val raw = payload.asBytes()?.toString(Charsets.UTF_8) ?: return

            try {
                val envelope = JSONObject(raw)

                when (envelope.optString("type")) {
                    "HELLO" -> receivePeerIdentity(envelope, endpointId)
                    "SOS" -> receiveAndRelaySos(envelope, endpointId)
                    "ACK" -> receiveAcknowledgement(envelope)
                    "MESSAGE" -> receiveOrdinaryMessage(envelope)
                    "PRIVATE_MESSAGE" -> receivePrivateMessage(envelope, endpointId)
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
        val origin = getLocalDisplayName()

        val sos = JSONObject().apply {
            put("type", "SOS")
            put("id", id)
            put("origin", origin)
            put("originId", getDisasterMeshDeviceId())
            put("message", text)
            put("hopsRemaining", maxHops)
            put("path", JSONArray().put(origin))
            put("timestamp", System.currentTimeMillis())
        }

        markMessageSeen(id)
        savePendingMessage(sos)

        log("SOS CREATED by $origin: $text")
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

        NotificationHelper.showSos(
            context = this,
            sender = origin,
            message = message,
            messageId = id
        )

        savePendingMessage(sos)
        sendAcknowledgement(id, incomingEndpointId)

        if (hopsRemaining <= 0) {
            log("Hop limit reached. Message stored but not forwarded.")
            return
        }

        val path = sos.optJSONArray("path") ?: JSONArray()
        path.put(getLocalDisplayName())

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
            put("receiver", getLocalDisplayName())
            put("receiverId", getDisasterMeshDeviceId())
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
                sendSosToConnectedDevices(JSONObject(raw), null)
            } catch (e: Exception) {
                log("Could not restore pending SOS: ${e.message}")
            }
        }
    }

    // ---------------- PRIVATE MESSAGE RECEIVING ----------------

    private fun receivePrivateMessage(
        envelope: JSONObject,
        endpointId: String
    ) {
        val messageId = envelope.optString("id")
        val sender = envelope.optString("sender", "Unknown sender")
        val senderId = envelope.optString("senderId")
        val recipientId = envelope.optString("recipientId")
        val message = envelope.optString("message", "")
        val timestamp = envelope.optLong("timestamp", 0L)

        if (
            messageId.isBlank() ||
            senderId.isBlank() ||
            recipientId.isBlank() ||
            message.isBlank()
        ) {
            log("Rejected invalid private message.")
            return
        }

        if (recipientId != getDisasterMeshDeviceId()) {
            log("Rejected private message addressed to another device.")
            return
        }

        val connectedSenderId = endpointToDeviceId[endpointId]

        if (
            connectedSenderId == null ||
            connectedSenderId != senderId
        ) {
            log("Rejected private message: sender identity mismatch.")
            return
        }

        if (!markMessageSeen(messageId)) {
            log("Duplicate private message ignored: $messageId")
            return
        }

        NotificationHelper.showMessage(
            context = this,
            sender = sender,
            message = message,
            messageId = messageId
        )

        val time = if (timestamp > 0L) {
            SimpleDateFormat(
                "HH:mm:ss",
                Locale.getDefault()
            ).format(Date(timestamp))
        } else {
            "Unknown"
        }

        log("================================")
        log("PRIVATE MESSAGE RECEIVED")
        log("From: $sender")
        log("Sender ID: $senderId")
        log("Message: $message")
        log("Time: $time")
        log("================================")
    }

    // ---------------- PRIVATE MESSAGE ROUTING ----------------

    private fun sendPrivateMessage(
        recipientDeviceId: String,
        messageContent: String
    ) {
        val message = messageContent.trim()

        if (message.isBlank()) {
            log("Private message cannot be empty.")
            return
        }

        if (recipientDeviceId == getDisasterMeshDeviceId()) {
            log("Cannot send a private message to this device.")
            return
        }

        val endpointId = endpointToDeviceId.entries
            .firstOrNull { it.value == recipientDeviceId }
            ?.key

        if (endpointId == null || !connected.contains(endpointId)) {
            log("Selected recipient is not connected.")
            return
        }

        val recipient = peerDirectory[recipientDeviceId]

        if (recipient == null) {
            log("Recipient identity is not available.")
            return
        }

        val envelope = JSONObject().apply {
            put("type", "PRIVATE_MESSAGE")
            put("id", UUID.randomUUID().toString())
            put("sender", getLocalDisplayName())
            put("senderId", getDisasterMeshDeviceId())
            put("recipientId", recipientDeviceId)
            put("message", message)
            put("timestamp", System.currentTimeMillis())
        }

        val payload = Payload.fromBytes(
            envelope.toString().toByteArray(Charsets.UTF_8)
        )

        client.sendPayload(listOf(endpointId), payload)
            .addOnSuccessListener {
                log("PRIVATE MESSAGE sent to ${recipient.displayName}.")
            }
            .addOnFailureListener {
                log("Private message failed: ${it.message}")
            }
    }

    // ---------------- BROADCAST MESSAGES ----------------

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

        val envelope = JSONObject().apply {
            put("type", "MESSAGE")
            put("id", UUID.randomUUID().toString())
            put("sender", getLocalDisplayName())
            put("senderId", getDisasterMeshDeviceId())
            put("message", message)
            put("timestamp", System.currentTimeMillis())
        }

        val payload = Payload.fromBytes(
            envelope.toString().toByteArray(Charsets.UTF_8)
        )

        client.sendPayload(connected.toList(), payload)
            .addOnSuccessListener {
                log("BROADCAST sent by ${getLocalDisplayName()}: $message")
                messageText = ""
            }
            .addOnFailureListener {
                log("Broadcast send failed: ${it.message}")
            }
    }

    private fun receiveOrdinaryMessage(envelope: JSONObject) {
        val sender = envelope.optString("sender", "Unknown sender")
        val senderId = envelope.optString("senderId", "Unknown")
        val message = envelope.optString("message", "")
        val timestamp = envelope.optLong("timestamp", 0L)

        if (message.isBlank()) {
            log("Received an empty message.")
            return
        }

        val messageId = envelope.optString("id")

        if (messageId.isNotBlank() && !markMessageSeen(messageId)) {
            log("Duplicate ordinary message ignored: $messageId")
            return
        }

        NotificationHelper.showMessage(
            context = this,
            sender = sender,
            message = message,
            messageId = messageId.ifBlank {
                UUID.randomUUID().toString()
            }
        )

        log("================================")
        log("BROADCAST MESSAGE RECEIVED")
        log("From: $sender")
        log("Message: $message")

        if (timestamp > 0L) {
            val time = SimpleDateFormat(
                "HH:mm:ss",
                Locale.getDefault()
            ).format(Date(timestamp))

            log("Sent at: $time")
        }

        log("Sender ID: $senderId")
        log("================================")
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
// THEME
// ======================================================

private val DarkBackground = Color(0xFF171C24)
private val DarkSurface = Color(0xFF202834)
private val LightBackground = Color(0xFFE8EDF4)
private val LightSurface = Color(0xFFE8EDF4)

@Composable
fun DisasterMeshTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = Color(0xFF22D3EE),
            secondary = Color(0xFF34D399),
            background = DarkBackground,
            surface = DarkSurface,
            error = Color(0xFFFF5252),
            onPrimary = Color(0xFF07111D),
            onBackground = Color(0xFFEAF2FA),
            onSurface = Color(0xFFEAF2FA),
            onSurfaceVariant = Color(0xFF9BAABD),
            outline = Color(0xFF465365)
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF087F9C),
            secondary = Color(0xFF07845E),
            background = LightBackground,
            surface = LightSurface,
            error = Color(0xFFD92D3A),
            onPrimary = Color.White,
            onBackground = Color(0xFF1E2938),
            onSurface = Color(0xFF1E2938),
            onSurfaceVariant = Color(0xFF657386),
            outline = Color(0xFFB8C3D1)
        )
    }

    MaterialTheme(
        colorScheme = scheme,
        content = content
    )
}

// ======================================================
// DISASTERMESH 2.0 — EMERGENCY APPLICATION INTERFACE
// ======================================================

@Composable
fun DisasterMeshScreen(
    connectedCount: Int,
    darkTheme: Boolean,
    displayName: String,
    peers: List<PeerIdentity>,
    onSaveDisplayName: (String) -> Unit,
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
    onSendPrivateMessage: (String, String) -> Unit,
    onRetry: () -> Unit,
    onDisconnect: () -> Unit
) {
    val cyan = MaterialTheme.colorScheme.primary
    val green = MaterialTheme.colorScheme.secondary
    val red = MaterialTheme.colorScheme.error
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val textColor = MaterialTheme.colorScheme.onBackground

    var selectedTab by remember { mutableStateOf("HOME") }
    var nameDraft by remember(displayName) {
        mutableStateOf(displayName)
    }

    var selectedPeerId by remember {
        mutableStateOf("")
    }

    var privateMessageText by remember {
        mutableStateOf("")
    }

    var peerMenuExpanded by remember {
        mutableStateOf(false)
    }

    val selectedPeer = peers.firstOrNull {
        it.deviceId == selectedPeerId
    }

    val navigationItems = listOf(
        Triple("HOME", "⌂", "Home"),
        Triple("COMMUNICATIONS", "✉", "Messages"),
        Triple("NETWORK", "⌁", "Network"),
        Triple("OPERATIONS", "▤", "Operations")
    )

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = textColor
            ) {
                navigationItems.forEach { item ->
                    NavigationBarItem(
                        selected = selectedTab == item.first,
                        onClick = {
                            selectedTab = item.first
                        },
                        icon = {
                            Text(
                                text = item.second,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        label = {
                            Text(
                                item.third,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = cyan,
                            selectedTextColor = cyan,
                            indicatorColor = cyan.copy(alpha = 0.13f),
                            unselectedIconColor = muted,
                            unselectedTextColor = muted
                        )
                    )
                }
            }
        }
    ) { innerPadding ->

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 17.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {

            // APP HEADER

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "DISASTERMESH",
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.2.sp,
                        color = textColor
                    )

                    Text(
                        "CONNECT  •  COORDINATE  •  SURVIVE",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        color = cyan
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    TextButton(onClick = onThemeToggle) {
                        Text(
                            if (darkTheme) "☀ LIGHT" else "☾ DARK",
                            color = cyan,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // NETWORK STATUS STRIP

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (connectedCount > 0) {
                            green.copy(alpha = 0.12f)
                        } else {
                            muted.copy(alpha = 0.10f)
                        },
                        RoundedCornerShape(13.dp)
                    )
                    .border(
                        1.dp,
                        if (connectedCount > 0) {
                            green.copy(alpha = 0.35f)
                        } else {
                            muted.copy(alpha = 0.25f)
                        },
                        RoundedCornerShape(13.dp)
                    )
                    .padding(13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(
                            if (connectedCount > 0) green else muted,
                            CircleShape
                        )
                )

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (connectedCount > 0) {
                            "NEARBY NETWORK ACTIVE"
                        } else {
                            "NETWORK STANDBY"
                        },
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (connectedCount > 0) green else muted
                    )

                    Text(
                        "$connectedCount connected device(s)  •  $pendingCount pending SOS",
                        fontSize = 9.sp,
                        color = muted
                    )
                }

                Text(
                    if (connectedCount > 0) "ONLINE" else "OFFLINE",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (connectedCount > 0) green else muted
                )
            }

            // ==================================================
            // HOME
            // ==================================================

            if (selectedTab == "HOME") {

                SectionHeading(
                    "EMERGENCY DASHBOARD",
                    "Your local emergency communication overview"
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    StatusCard(
                        modifier = Modifier.weight(1f),
                        darkTheme = darkTheme,
                        title = "CONNECTED DEVICES",
                        value = connectedCount.toString(),
                        detail = "Direct connections",
                        valueColor = cyan
                    )

                    StatusCard(
                        modifier = Modifier.weight(1f),
                        darkTheme = darkTheme,
                        title = "PENDING SOS",
                        value = pendingCount.toString(),
                        detail = "Saved locally",
                        valueColor = if (pendingCount > 0) red else green
                    )
                }

                // SOS CARD

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(17.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    "EMERGENCY ASSISTANCE",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = textColor
                                )
                                Text(
                                    "Send an emergency alert to reachable peers",
                                    fontSize = 9.sp,
                                    color = muted
                                )
                            }

                            Text(
                                "SOS",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Black,
                                color = red
                            )
                        }

                        OutlinedTextField(
                            value = messageText,
                            onValueChange = onMessageChange,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text(
                                    "Describe the emergency...",
                                    color = muted
                                )
                            },
                            minLines = 2,
                            maxLines = 4,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = red,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                focusedContainerColor = MaterialTheme.colorScheme.background,
                                unfocusedContainerColor = MaterialTheme.colorScheme.background,
                                focusedTextColor = textColor,
                                unfocusedTextColor = textColor,
                                cursorColor = red
                            )
                        )

                        Button(
                            onClick = onSendSos,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(55.dp),
                            shape = RoundedCornerShape(13.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = red,
                                contentColor = Color.White
                            )
                        ) {
                            Text(
                                "SEND EMERGENCY SOS",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.7.sp
                            )
                        }

                        Text(
                            "SOS messages are stored locally and forwarded to connected peers. Delivery is not guaranteed.",
                            fontSize = 9.sp,
                            color = muted,
                            textAlign = TextAlign.Center,
                            lineHeight = 14.sp
                        )
                    }
                }

                SectionHeading(
                    "QUICK ACCESS",
                    "Open an essential DisasterMesh function"
                )

                DashboardAction(
                    title = "Communications",
                    description = "Private messages and network broadcasts",
                    symbol = "✉",
                    accent = cyan,
                    onClick = { selectedTab = "COMMUNICATIONS" }
                )

                DashboardAction(
                    title = "Network",
                    description = "Nearby devices and connection management",
                    symbol = "⌁",
                    accent = green,
                    onClick = { selectedTab = "NETWORK" }
                )

                DashboardAction(
                    title = "Operations",
                    description = "Network events and diagnostic information",
                    symbol = "▤",
                    accent = muted,
                    onClick = { selectedTab = "OPERATIONS" }
                )

                SectionHeading(
                    "LOCAL IDENTITY",
                    "Identity displayed to nearby devices"
                )

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier.padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            displayName,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = textColor
                        )

                        Text(
                            "Your device identity is used to distinguish connected peers.",
                            fontSize = 10.sp,
                            color = muted
                        )
                    }
                }
            }

            // ==================================================
            // COMMUNICATIONS
            // ==================================================

            if (selectedTab == "COMMUNICATIONS") {

                SectionHeading(
                    "COMMUNICATIONS",
                    "Coordinate with nearby people and connected devices"
                )

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            "DIRECT PRIVATE MESSAGE",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = textColor
                        )

                        Text(
                            "Select one identified connected device.",
                            fontSize = 10.sp,
                            color = muted
                        )

                        Box(modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    peerMenuExpanded = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    selectedPeer?.displayName
                                        ?: "Select recipient",
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Start,
                                    color = textColor
                                )
                                Text("▼", color = cyan)
                            }

                            DropdownMenu(
                                expanded = peerMenuExpanded,
                                onDismissRequest = {
                                    peerMenuExpanded = false
                                },
                                modifier = Modifier
                                    .fillMaxWidth(0.85f)
                                    .background(MaterialTheme.colorScheme.surface)
                            ) {
                                peers.forEach { peer ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    peer.displayName,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(
                                                    peer.deviceId.take(18) + "...",
                                                    fontSize = 9.sp,
                                                    color = muted
                                                )
                                            }
                                        },
                                        onClick = {
                                            selectedPeerId = peer.deviceId
                                            peerMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }

                        if (peers.isEmpty()) {
                            Text(
                                "No identified peers connected. Connect to another device first.",
                                fontSize = 10.sp,
                                color = muted
                            )
                        }

                        OutlinedTextField(
                            value = privateMessageText,
                            onValueChange = {
                                privateMessageText = it
                            },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text("Write a private message...", color = muted)
                            },
                            minLines = 3,
                            maxLines = 5,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = cyan,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                focusedContainerColor = MaterialTheme.colorScheme.background,
                                unfocusedContainerColor = MaterialTheme.colorScheme.background,
                                focusedTextColor = textColor,
                                unfocusedTextColor = textColor,
                                cursorColor = cyan
                            )
                        )

                        Button(
                            onClick = {
                                onSendPrivateMessage(
                                    selectedPeerId,
                                    privateMessageText
                                )
                                privateMessageText = ""
                            },
                            enabled = selectedPeer != null &&
                                    privateMessageText.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cyan,
                                contentColor = if (darkTheme) {
                                    Color(0xFF07111D)
                                } else {
                                    Color.White
                                }
                            )
                        ) {
                            Text(
                                "SEND PRIVATE MESSAGE",
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Text(
                            "Private messages currently work between directly connected devices. End-to-end encryption and multi-hop private routing are not implemented yet.",
                            fontSize = 9.sp,
                            color = muted,
                            lineHeight = 14.sp
                        )
                    }
                }

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(11.dp)
                    ) {
                        Text(
                            "NETWORK BROADCAST",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = textColor
                        )

                        Text(
                            "Send an announcement to all currently connected devices.",
                            fontSize = 10.sp,
                            color = muted
                        )

                        OutlinedTextField(
                            value = messageText,
                            onValueChange = onMessageChange,
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text("Write a network announcement...", color = muted)
                            },
                            minLines = 3,
                            maxLines = 5,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = cyan,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                focusedContainerColor = MaterialTheme.colorScheme.background,
                                unfocusedContainerColor = MaterialTheme.colorScheme.background,
                                focusedTextColor = textColor,
                                unfocusedTextColor = textColor,
                                cursorColor = cyan
                            )
                        )

                        Button(
                            onClick = onSendOrdinary,
                            enabled = connectedCount > 0 && messageText.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cyan,
                                contentColor = if (darkTheme) {
                                    Color(0xFF07111D)
                                } else {
                                    Color.White
                                }
                            )
                        ) {
                            Text(
                                "BROADCAST TO CONNECTED PEERS",
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                SectionHeading(
                    "COMMUNICATION STATUS",
                    "Current direct connections"
                )

                peers.forEach { peer ->
                    DashboardAction(
                        title = peer.displayName,
                        description = "Connected device • ${peer.deviceId.take(13)}...",
                        symbol = "●",
                        accent = green,
                        onClick = {
                            selectedPeerId = peer.deviceId
                        }
                    )
                }

                if (peers.isEmpty()) {
                    Text(
                        "No connected communication recipients.",
                        color = muted,
                        fontSize = 11.sp
                    )
                }
            }

            // ==================================================
            // NETWORK
            // ==================================================

            if (selectedTab == "NETWORK") {

                SectionHeading(
                    "NETWORK MANAGEMENT",
                    "Manage your local DisasterMesh network"
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    StatusCard(
                        modifier = Modifier.weight(1f),
                        darkTheme = darkTheme,
                        title = "CONNECTED",
                        value = connectedCount.toString(),
                        detail = "Direct peers",
                        valueColor = cyan
                    )

                    StatusCard(
                        modifier = Modifier.weight(1f),
                        darkTheme = darkTheme,
                        title = "PENDING SOS",
                        value = pendingCount.toString(),
                        detail = "Stored messages",
                        valueColor = if (pendingCount > 0) red else green
                    )
                }

                SectionHeading(
                    "NEARBY DEVICES",
                    "Identified connected DisasterMesh devices"
                )

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (peers.isEmpty()) {
                            Text(
                                "No identified devices available.",
                                color = muted,
                                fontSize = 12.sp
                            )
                        } else {
                            peers.forEach { peer ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            MaterialTheme.colorScheme.background,
                                            RoundedCornerShape(12.dp)
                                        )
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .background(green, CircleShape)
                                    )

                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            peer.displayName,
                                            color = textColor,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )

                                        Text(
                                            "Device ID: ${peer.deviceId.take(18)}...",
                                            color = muted,
                                            fontSize = 9.sp
                                        )

                                        Text(
                                            "Protocol version: ${peer.protocolVersion}",
                                            color = muted,
                                            fontSize = 9.sp
                                        )
                                    }

                                    Text(
                                        "CONNECTED",
                                        color = green,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                SectionHeading(
                    "CONNECTION CONTROLS",
                    "Discover and connect to nearby devices"
                )

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            NetworkActionButton(
                                text = "ADVERTISE",
                                modifier = Modifier.weight(1f),
                                onClick = onAdvertise,
                                color = cyan
                            )

                            NetworkActionButton(
                                text = "DISCOVER",
                                modifier = Modifier.weight(1f),
                                onClick = onDiscover,
                                color = green
                            )
                        }

                        OutlinedButton(
                            onClick = onStop,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("STOP ADVERTISING / DISCOVERY")
                        }

                        OutlinedButton(
                            onClick = onRetry,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "RETRY PENDING SOS MESSAGES",
                                color = cyan
                            )
                        }

                        OutlinedButton(
                            onClick = onDisconnect,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "DISCONNECT ALL DEVICES",
                                color = red
                            )
                        }
                    }
                }

                SectionHeading(
                    "LOCAL DEVICE IDENTITY",
                    "Your identity on this network"
                )

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "DISPLAY NAME",
                            color = muted,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )

                        OutlinedTextField(
                            value = nameDraft,
                            onValueChange = {
                                if (it.length <= 32) nameDraft = it
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )

                        Button(
                            onClick = {
                                onSaveDisplayName(nameDraft)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("SAVE IDENTITY")
                        }

                        Text(
                            "Current name: $displayName",
                            fontSize = 10.sp,
                            color = green
                        )
                    }
                }

                Text(
                    "The current implementation uses Nearby Connections. The displayed devices are direct connections; multi-hop mesh routing is a separate development stage.",
                    fontSize = 10.sp,
                    color = muted,
                    lineHeight = 15.sp
                )
            }

            // ==================================================
            // OPERATIONS
            // ==================================================

            if (selectedTab == "OPERATIONS") {

                SectionHeading(
                    "OPERATIONS CENTER",
                    "Local network events and system diagnostics"
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    StatusCard(
                        modifier = Modifier.weight(1f),
                        darkTheme = darkTheme,
                        title = "NETWORK PEERS",
                        value = connectedCount.toString(),
                        detail = "Direct connections",
                        valueColor = cyan
                    )

                    StatusCard(
                        modifier = Modifier.weight(1f),
                        darkTheme = darkTheme,
                        title = "PENDING SOS",
                        value = pendingCount.toString(),
                        detail = "Stored locally",
                        valueColor = if (pendingCount > 0) red else green
                    )
                }

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(15.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "PENDING EMERGENCY MESSAGES",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = textColor
                        )

                        Text(
                            "$pendingCount SOS message(s) currently stored on this device.",
                            fontSize = 10.sp,
                            color = muted
                        )

                        Button(
                            onClick = onRetry,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = connectedCount > 0 && pendingCount > 0
                        ) {
                            Text("RETRY PENDING SOS")
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            "ACTIVITY MONITOR",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.sp,
                            color = textColor
                        )

                        Text(
                            "Recent network and message events",
                            fontSize = 10.sp,
                            color = muted
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Text(
                            "${logs.size} EVENTS",
                            modifier = Modifier.padding(
                                horizontal = 10.dp,
                                vertical = 6.dp
                            ),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = cyan
                        )
                    }
                }

                NeuCard(
                    modifier = Modifier.fillMaxWidth(),
                    darkTheme = darkTheme
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(13.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        if (logs.isEmpty()) {
                            Text(
                                "Waiting for network activity...",
                                color = muted,
                                fontSize = 12.sp
                            )
                        } else {
                            logs.takeLast(40).forEachIndexed { index, entry ->
                                val isEmergency =
                                    entry.contains("SOS", ignoreCase = true)

                                Text(
                                    entry,
                                    fontSize = 10.sp,
                                    color = if (isEmergency) red else muted,
                                    lineHeight = 15.sp
                                )

                                if (index < logs.takeLast(40).lastIndex) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outline.copy(
                                            alpha = 0.25f
                                        ),
                                        thickness = 0.5.dp
                                    )
                                }
                            }
                        }
                    }
                }

                Text(
                    "Diagnostic information is retained separately from user-facing communications.",
                    fontSize = 10.sp,
                    color = muted,
                    lineHeight = 15.sp
                )
            }

            // FOOTER

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    "DISASTERMESH  •  EMERGENCY NETWORK",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = muted
                )

                Text(
                    "Prototype software. Not yet validated for real emergency or battlefield deployment.",
                    fontSize = 9.sp,
                    color = muted,
                    textAlign = TextAlign.Center,
                    lineHeight = 14.sp
                )
            }
        }
    }
}

// ======================================================
// REUSABLE UI COMPONENTS
// ======================================================

@Composable
private fun SectionHeading(
    title: String,
    subtitle: String
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            title,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.2.sp,
            color = MaterialTheme.colorScheme.onBackground
        )

        Text(
            subtitle,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DashboardAction(
    title: String,
    description: String,
    symbol: String,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                RoundedCornerShape(15.dp)
            ),
        shape = RoundedCornerShape(15.dp),
        color = MaterialTheme.colorScheme.surface,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.padding(15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(43.dp)
                    .background(
                        accent.copy(alpha = 0.13f),
                        RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    symbol,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Text(
                    description,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                "›",
                fontSize = 23.sp,
                color = accent
            )
        }
    }
}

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
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                title,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                letterSpacing = 0.6.sp
            )

            Text(
                value,
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold,
                color = valueColor
            )

            Text(
                detail,
                fontSize = 9.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun NetworkActionButton(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    color: Color
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(46.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = Color(0xFF07111D)
        )
    ) {
        Text(
            text,
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.4.sp
        )
    }
}

@Composable
fun NeuCard(
    modifier: Modifier = Modifier,
    darkTheme: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(18.dp)

    Card(
        modifier = modifier
            .shadow(
                elevation = 7.dp,
                shape = shape,
                ambientColor = NeuShadow(darkTheme),
                spotColor = NeuShadow(darkTheme)
            )
            .border(
                width = 1.dp,
                color = NeuHighlight(darkTheme),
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

private fun NeuShadow(darkTheme: Boolean): Color {
    return if (darkTheme) {
        Color(0xFF0D1118)
    } else {
        Color(0xFFBEC8D5)
    }
}

private fun NeuHighlight(darkTheme: Boolean): Color {
    return if (darkTheme) {
        Color(0xFF303B4A)
    } else {
        Color.White
    }
}