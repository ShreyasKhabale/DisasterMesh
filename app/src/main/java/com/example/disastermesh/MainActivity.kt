package com.example.disastermesh

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class PendingConnection(
    val endpointId: String,
    val endpointName: String,
    val authDigits: String
)

class MainActivity : ComponentActivity() {

    private lateinit var client: ConnectionsClient

    private val connected = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val peerDirectory = java.util.concurrent.ConcurrentHashMap<String, PeerIdentity>()
    private val endpointToDeviceId = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val serviceId = "com.example.disastermesh"
    private val maxHops = 5

    private val preferences by lazy {
        getSharedPreferences("disaster_mesh_storage", MODE_PRIVATE)
    }

    private val stateLock = Any()
    private val pendingMessages = LinkedHashMap<String, String>()
    private val seenMessageIds = LinkedHashSet<String>()

    private var pendingAction: (() -> Unit)? = null

    private var displayName by mutableStateOf("DisasterMesh User")
    private var connectedCount by mutableIntStateOf(0)
    private var pendingCount by mutableIntStateOf(0)

    private val logEntries = mutableStateListOf<String>()
    private val peerList = mutableStateListOf<PeerIdentity>()
    private val chatMessages = mutableStateListOf<ChatMessage>()
    private val sosInboxItems = mutableStateListOf<SosInboxItem>()

    private var pendingConnection by mutableStateOf<PendingConnection?>(null)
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
        preferences.edit().putString("device_id", generated).apply()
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
        preferences.edit().putString("display_name", cleanedName).apply()
        log("Display name saved: $cleanedName")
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

        displayName = preferences.getString("display_name", "Shreyas Khabale") ?: "Shreyas Khabale"
        getDisasterMeshDeviceId()
        isDarkTheme = preferences.getBoolean("dark_theme", true)

        loadPersistentState()
        refreshStatus()

        setContent {
            DisasterMeshTheme(darkTheme = isDarkTheme) {
                Box {
                    MessagingScreen(
                        peers = peerList.toList(),
                        messages = chatMessages.toList(),
                        sosItems = sosInboxItems.toList(),
                        logs = logEntries.toList(),
                        connectedCount = connectedCount,
                        pendingCount = pendingCount,
                        darkTheme = isDarkTheme,
                        displayName = displayName,
                        deviceId = getDisasterMeshDeviceId(),
                        onSaveDisplayName = { saveDisplayName(it) },
                        onClearLogs = { logEntries.clear() },
                        onPrivateSend = { recipientId, text ->
                            ensurePermissions { sendPrivateMessage(recipientId, text) }
                        },
                        onBroadcastSend = { text ->
                            ensurePermissions { sendOrdinaryMessage(text) }
                        },
                        onSosSend = { text ->
                            ensurePermissions { sendSos(text) }
                        },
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
                                log("All connections disconnected.")
                            }
                        },
                        onThemeToggle = {
                            isDarkTheme = !isDarkTheme
                            preferences.edit().putBoolean("dark_theme", isDarkTheme).apply()
                        }
                    )

                    // Verification Connection Dialog
                    pendingConnection?.let { conn ->
                        AlertDialog(
                            onDismissRequest = {
                                client.rejectConnection(conn.endpointId)
                                pendingConnection = null
                            },
                            title = { Text("Connect to ${conn.endpointName}?") },
                            text = {
                                Text(
                                    "Compare this verification code on both phones:\n\n${conn.authDigits}"
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    client.acceptConnection(conn.endpointId, payloadCallback)
                                        .addOnFailureListener { log("Accept failed: ${it.message}") }
                                    pendingConnection = null
                                }) {
                                    Text("Accept")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = {
                                    client.rejectConnection(conn.endpointId)
                                    log("Connection rejected.")
                                    pendingConnection = null
                                }) {
                                    Text("Reject")
                                }
                            }
                        )
                    }
                }
            }
        }

        log("DisasterMesh ready.")
        log("Local identity: ${getLocalDisplayName()}")
        log("Device ID: ${getDisasterMeshDeviceId()}")
        log("Restored ${loadPendingCount()} pending SOS message(s).")
        log("Restored ${chatMessages.size} chat message(s).")
    }

    // ---------------- PERSISTENT STORAGE ----------------

    private fun loadPersistentState() {
        synchronized(stateLock) {
            pendingMessages.clear()
            seenMessageIds.clear()

            try {
                val pendingArray = JSONArray(preferences.getString("pending_messages", "[]"))
                for (i in 0 until pendingArray.length()) {
                    val raw = pendingArray.optString(i)
                    val message = JSONObject(raw)
                    val id = message.optString("id")
                    if (id.isNotBlank()) pendingMessages[id] = raw
                }

                val seenArray = JSONArray(preferences.getString("seen_ids", "[]"))
                for (i in 0 until seenArray.length()) {
                    val id = seenArray.optString(i)
                    if (id.isNotBlank()) seenMessageIds.add(id)
                }

                val chatArray = JSONArray(preferences.getString("chat_messages", "[]"))
                val loadedChats = mutableListOf<ChatMessage>()
                for (i in 0 until chatArray.length()) {
                    val obj = chatArray.optJSONObject(i) ?: continue
                    loadedChats.add(
                        ChatMessage(
                            id = obj.optString("id"),
                            conversationId = obj.optString("conversationId"),
                            senderId = obj.optString("senderId"),
                            senderName = obj.optString("senderName"),
                            recipientId = obj.optString("recipientId"),
                            message = obj.optString("message"),
                            timestamp = obj.optLong("timestamp"),
                            outgoing = obj.optBoolean("outgoing"),
                            broadcast = obj.optBoolean("broadcast", false)
                        )
                    )
                }

                val sosArray = JSONArray(preferences.getString("sos_inbox_items", "[]"))
                val loadedSos = mutableListOf<SosInboxItem>()
                for (i in 0 until sosArray.length()) {
                    val obj = sosArray.optJSONObject(i) ?: continue
                    loadedSos.add(
                        SosInboxItem(
                            id = obj.optString("id"),
                            origin = obj.optString("origin"),
                            originId = obj.optString("originId"),
                            message = obj.optString("message"),
                            timestamp = obj.optLong("timestamp"),
                            hopsRemaining = obj.optInt("hopsRemaining"),
                            path = obj.optString("path")
                        )
                    )
                }

                runOnUiThread {
                    chatMessages.clear()
                    chatMessages.addAll(loadedChats)

                    sosInboxItems.clear()
                    sosInboxItems.addAll(loadedSos)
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

        preferences.edit()
            .putString("pending_messages", pendingArray.toString())
            .putString("seen_ids", seenArray.toString())
            .apply()
    }

    private fun persistChatMessages() {
        synchronized(stateLock) {
            val array = JSONArray()
            chatMessages.forEach { msg ->
                val obj = JSONObject().apply {
                    put("id", msg.id)
                    put("conversationId", msg.conversationId)
                    put("senderId", msg.senderId)
                    put("senderName", msg.senderName)
                    put("recipientId", msg.recipientId)
                    put("message", msg.message)
                    put("timestamp", msg.timestamp)
                    put("outgoing", msg.outgoing)
                    put("broadcast", msg.broadcast)
                }
                array.put(obj)
            }
            preferences.edit().putString("chat_messages", array.toString()).apply()
        }
    }

    private fun persistSosItems() {
        synchronized(stateLock) {
            val array = JSONArray()
            sosInboxItems.forEach { sos ->
                val obj = JSONObject().apply {
                    put("id", sos.id)
                    put("origin", sos.origin)
                    put("originId", sos.originId)
                    put("message", sos.message)
                    put("timestamp", sos.timestamp)
                    put("hopsRemaining", sos.hopsRemaining)
                    put("path", sos.path)
                }
                array.put(obj)
            }
            preferences.edit().putString("sos_inbox_items", array.toString()).apply()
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

    private val connectionCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(
            endpointId: String,
            info: ConnectionInfo
        ) {
            runOnUiThread {
                pendingConnection = PendingConnection(
                    endpointId = endpointId,
                    endpointName = info.endpointName,
                    authDigits = info.authenticationDigits
                )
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
            log("Device disconnected.")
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

    private fun receivePeerIdentity(packet: JSONObject, endpointId: String) {
        val identity = PeerIdentity.fromHello(packet) ?: return
        if (identity.deviceId == getDisasterMeshDeviceId()) return

        peerDirectory[identity.deviceId] = identity
        endpointToDeviceId[endpointId] = identity.deviceId
        syncPeerList()

        log("PEER IDENTITY RECEIVED: ${identity.displayName} (${identity.deviceId})")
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
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (connected.add(endpointId)) {
                refreshStatus()
            }
            if (payload.type != Payload.Type.BYTES) return
            val raw = payload.asBytes()?.toString(Charsets.UTF_8) ?: return

            try {
                val envelope = JSONObject(raw)
                when (envelope.optString("type")) {
                    "HELLO" -> receivePeerIdentity(envelope, endpointId)
                    "SOS" -> receiveAndRelaySos(envelope, endpointId)
                    "ACK" -> receiveAcknowledgement(envelope)
                    "MESSAGE" -> receiveOrdinaryMessage(envelope)
                    "PRIVATE_MESSAGE" -> receivePrivateMessage(envelope)
                    else -> log("RECEIVED from $endpointId: $raw")
                }
            } catch (_: Exception) {
                log("RECEIVED from $endpointId: $raw")
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status == PayloadTransferUpdate.Status.SUCCESS) {
                log("Payload transfer completed.")
            }
        }
    }

    // ---------------- SOS CREATION ----------------

    private fun sendSos(text: String) {
        val content = text.trim()
        if (content.isEmpty()) {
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
            put("message", content)
            put("hopsRemaining", maxHops)
            put("path", JSONArray().put(origin))
            put("timestamp", System.currentTimeMillis())
        }

        markMessageSeen(id)
        savePendingMessage(sos)

        val sosItem = SosInboxItem(
            id = id,
            origin = origin,
            originId = getDisasterMeshDeviceId(),
            message = content,
            timestamp = System.currentTimeMillis(),
            hopsRemaining = maxHops,
            path = origin
        )

        runOnUiThread {
            if (sosInboxItems.none { it.id == id }) {
                sosInboxItems.add(sosItem)
                persistSosItems()
            }
        }

        log("SOS CREATED: $content")
        flushPendingMessages()
    }

    // ---------------- SOS RECEIVING AND FORWARDING ----------------

    private fun receiveAndRelaySos(sos: JSONObject, incomingEndpointId: String) {
        val id = sos.optString("id")
        if (id.isBlank()) return

        if (!markMessageSeen(id)) {
            sendAcknowledgement(id, incomingEndpointId)
            return
        }

        val origin = sos.optString("origin", "Unknown")
        val message = sos.optString("message", "Emergency")
        val hopsRemaining = sos.optInt("hopsRemaining", 0)

        log("SOS RECEIVED from $origin: $message")

        NotificationHelper.showSos(
            context = this,
            sender = origin,
            message = message,
            messageId = id
        )

        savePendingMessage(sos)
        sendAcknowledgement(id, incomingEndpointId)

        val pathArray = sos.optJSONArray("path") ?: JSONArray()
        val pathString = pathArray.toString()

        val sosItem = SosInboxItem(
            id = id,
            origin = origin,
            originId = sos.optString("originId", "unknown"),
            message = message,
            timestamp = sos.optLong("timestamp", System.currentTimeMillis()),
            hopsRemaining = hopsRemaining,
            path = pathString
        )

        runOnUiThread {
            if (sosInboxItems.none { it.id == id }) {
                sosInboxItems.add(sosItem)
                persistSosItems()
            }
        }

        if (hopsRemaining <= 0) return

        pathArray.put(getLocalDisplayName())
        sos.put("path", pathArray)
        sos.put("hopsRemaining", hopsRemaining - 1)
        savePendingMessage(sos)

        sendSosToConnectedDevices(sos, incomingEndpointId)
    }

    // ---------------- ACKNOWLEDGEMENTS ----------------

    private fun sendAcknowledgement(messageId: String, endpointId: String) {
        val ack = JSONObject().apply {
            put("type", "ACK")
            put("id", messageId)
            put("receiver", getLocalDisplayName())
            put("receiverId", getDisasterMeshDeviceId())
            put("timestamp", System.currentTimeMillis())
        }

        val payload = Payload.fromBytes(ack.toString().toByteArray(Charsets.UTF_8))
        client.sendPayload(listOf(endpointId), payload)
    }

    private fun receiveAcknowledgement(ack: JSONObject) {
        val id = ack.optString("id")
        if (id.isBlank()) return
        val receiver = ack.optString("receiver", "Unknown")
        log("ACK RECEIVED from $receiver for message $id")
        removePendingMessage(id)
    }

    // ---------------- STORE AND FORWARD ----------------

    private fun sendSosToConnectedDevices(sos: JSONObject, excludedEndpointId: String?) {
        val recipients = connected.filter { it != excludedEndpointId }
        if (recipients.isEmpty()) return

        val payload = Payload.fromBytes(sos.toString().toByteArray(Charsets.UTF_8))
        client.sendPayload(recipients, payload)
    }

    private fun flushPendingMessages() {
        val recipients = connected.toList()
        if (recipients.isEmpty()) return

        val pending = getPendingSnapshot()
        if (pending.isEmpty()) return

        log("Retrying ${pending.size} pending SOS message(s)...")
        for (raw in pending) {
            try {
                sendSosToConnectedDevices(JSONObject(raw), null)
            } catch (e: Exception) {
                log("Could not restore pending SOS: ${e.message}")
            }
        }
    }

    // ---------------- PRIVATE MESSAGING ----------------

    private fun receivePrivateMessage(envelope: JSONObject) {
        val messageId = envelope.optString("id")
        val sender = envelope.optString("sender", "Unknown sender")
        val senderId = envelope.optString("senderId")
        val recipientId = envelope.optString("recipientId")
        val message = envelope.optString("message", "")
        val timestamp = envelope.optLong("timestamp", System.currentTimeMillis())

        if (messageId.isBlank() || senderId.isBlank() || recipientId.isBlank() || message.isBlank()) return
        if (recipientId != getDisasterMeshDeviceId()) return

        if (!markMessageSeen(messageId)) return

        NotificationHelper.showMessage(
            context = this,
            sender = sender,
            message = message,
            messageId = messageId
        )

        val chatMsg = ChatMessage(
            id = messageId,
            conversationId = senderId,
            senderId = senderId,
            senderName = sender,
            recipientId = recipientId,
            message = message,
            timestamp = timestamp,
            outgoing = false,
            broadcast = false
        )

        runOnUiThread {
            if (chatMessages.none { it.id == messageId }) {
                chatMessages.add(chatMsg)
                persistChatMessages()
            }
        }

        log("PRIVATE MESSAGE from $sender: $message")
    }

    private fun sendPrivateMessage(recipientDeviceId: String, messageContent: String) {
        val message = messageContent.trim()
        if (message.isBlank()) return
        if (recipientDeviceId == getDisasterMeshDeviceId()) return

        val endpointId = endpointToDeviceId.entries.firstOrNull { it.value == recipientDeviceId }?.key
        if (endpointId == null || !connected.contains(endpointId)) {
            log("Selected recipient is not connected.")
            return
        }

        val recipient = peerDirectory[recipientDeviceId] ?: return
        val msgId = UUID.randomUUID().toString()
        val timestamp = System.currentTimeMillis()

        val envelope = JSONObject().apply {
            put("type", "PRIVATE_MESSAGE")
            put("id", msgId)
            put("sender", getLocalDisplayName())
            put("senderId", getDisasterMeshDeviceId())
            put("recipientId", recipientDeviceId)
            put("message", message)
            put("timestamp", timestamp)
        }

        val payload = Payload.fromBytes(envelope.toString().toByteArray(Charsets.UTF_8))
        client.sendPayload(listOf(endpointId), payload)
            .addOnSuccessListener {
                val chatMsg = ChatMessage(
                    id = msgId,
                    conversationId = recipientDeviceId,
                    senderId = getDisasterMeshDeviceId(),
                    senderName = getLocalDisplayName(),
                    recipientId = recipientDeviceId,
                    message = message,
                    timestamp = timestamp,
                    outgoing = true,
                    broadcast = false
                )

                runOnUiThread {
                    chatMessages.add(chatMsg)
                    persistChatMessages()
                }
                log("PRIVATE MESSAGE sent to ${recipient.displayName}.")
            }
            .addOnFailureListener {
                log("Private message failed: ${it.message}")
            }
    }

    // ---------------- BROADCAST MESSAGES ----------------

    private fun sendOrdinaryMessage(text: String) {
        val message = text.trim()
        if (message.isEmpty()) return
        if (connected.isEmpty()) {
            log("No connected devices.")
            return
        }

        val msgId = UUID.randomUUID().toString()
        val timestamp = System.currentTimeMillis()

        val envelope = JSONObject().apply {
            put("type", "MESSAGE")
            put("id", msgId)
            put("sender", getLocalDisplayName())
            put("senderId", getDisasterMeshDeviceId())
            put("message", message)
            put("timestamp", timestamp)
        }

        val payload = Payload.fromBytes(envelope.toString().toByteArray(Charsets.UTF_8))
        client.sendPayload(connected.toList(), payload)
            .addOnSuccessListener {
                val chatMsg = ChatMessage(
                    id = msgId,
                    conversationId = "broadcast",
                    senderId = getDisasterMeshDeviceId(),
                    senderName = getLocalDisplayName(),
                    recipientId = "broadcast",
                    message = message,
                    timestamp = timestamp,
                    outgoing = true,
                    broadcast = true
                )

                runOnUiThread {
                    chatMessages.add(chatMsg)
                    persistChatMessages()
                }
                log("BROADCAST sent: $message")
            }
            .addOnFailureListener {
                log("Broadcast send failed: ${it.message}")
            }
    }

    private fun receiveOrdinaryMessage(envelope: JSONObject) {
        val sender = envelope.optString("sender", "Unknown sender")
        val senderId = envelope.optString("senderId", "Unknown")
        val message = envelope.optString("message", "")
        val timestamp = envelope.optLong("timestamp", System.currentTimeMillis())
        if (message.isBlank()) return

        val messageId = envelope.optString("id").ifBlank { UUID.randomUUID().toString() }
        if (!markMessageSeen(messageId)) return

        NotificationHelper.showMessage(
            context = this,
            sender = sender,
            message = message,
            messageId = messageId
        )

        val chatMsg = ChatMessage(
            id = messageId,
            conversationId = "broadcast",
            senderId = senderId,
            senderName = sender,
            recipientId = "broadcast",
            message = message,
            timestamp = timestamp,
            outgoing = false,
            broadcast = true
        )

        runOnUiThread {
            if (chatMessages.none { it.id == messageId }) {
                chatMessages.add(chatMsg)
                persistChatMessages()
            }
        }

        log("BROADCAST MESSAGE from $sender: $message")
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
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            logEntries.add("[$time] $message")
            while (logEntries.size > 200) {
                logEntries.removeAt(0)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
    }
}
