package com.example.disastermesh

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.runtime.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap

class DisasterMeshService : Service() {

    private lateinit var client: ConnectionsClient

    val connected: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val peerDirectory = ConcurrentHashMap<String, PeerIdentity>()
    val endpointToDeviceId = ConcurrentHashMap<String, String>()

    private val serviceId = "com.example.disastermesh"
    private val maxHops = 5

    private val preferences by lazy {
        getSharedPreferences("disaster_mesh_storage", MODE_PRIVATE)
    }

    private val stateLock = Any()
    private val pendingMessages = LinkedHashMap<String, String>()
    private val seenMessageIds = LinkedHashSet<String>()

    private val mainHandler = Handler(Looper.getMainLooper())

    var displayName by mutableStateOf("DisasterMesh User")
        private set

    var connectedCount by mutableIntStateOf(0)
        private set

    var pendingCount by mutableIntStateOf(0)
        private set

    val logEntries = mutableStateListOf<String>()
    val peerList = mutableStateListOf<PeerIdentity>()
    val chatMessages = mutableStateListOf<ChatMessage>()
    val sosInboxItems = mutableStateListOf<SosInboxItem>()

    var pendingConnection by mutableStateOf<PendingConnection?>(null)
        private set

    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        fun getService(): DisasterMeshService = this@DisasterMeshService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)

        val notification = NotificationHelper.createServiceNotification(this)
        startForeground(1001, notification)

        client = Nearby.getConnectionsClient(this)

        displayName = preferences.getString("display_name", "Shreyas Khabale") ?: "Shreyas Khabale"
        getDisasterMeshDeviceId()

        loadPersistentState()
        refreshStatus()

        log("DisasterMesh foreground service started.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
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

    fun saveDisplayName(newName: String) {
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
                    val locObj = obj.optJSONObject("location")
                    val location = if (locObj != null && locObj.has("latitude") && locObj.has("longitude")) {
                        SosLocation(
                            latitude = locObj.optDouble("latitude"),
                            longitude = locObj.optDouble("longitude"),
                            accuracy = locObj.optDouble("accuracy", 0.0).toFloat(),
                            locationTimestamp = locObj.optLong("locationTimestamp", System.currentTimeMillis())
                        )
                    } else null

                    loadedSos.add(
                        SosInboxItem(
                            id = obj.optString("id"),
                            origin = obj.optString("origin"),
                            originId = obj.optString("originId"),
                            message = obj.optString("message"),
                            timestamp = obj.optLong("timestamp"),
                            hopsRemaining = obj.optInt("hopsRemaining"),
                            path = obj.optString("path"),
                            location = location
                        )
                    )
                }

                chatMessages.clear()
                chatMessages.addAll(loadedChats)

                sosInboxItems.clear()
                sosInboxItems.addAll(loadedSos)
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
                    sos.location?.let { loc ->
                        val locObj = JSONObject().apply {
                            put("latitude", loc.latitude)
                            put("longitude", loc.longitude)
                            put("accuracy", loc.accuracy.toDouble())
                            put("locationTimestamp", loc.locationTimestamp)
                        }
                        put("location", locObj)
                    }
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

    fun startAdvertising() {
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

    fun startDiscovery() {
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

    fun stopDiscoveryAndAdvertising() {
        client.stopDiscovery()
        client.stopAdvertising()
        log("Discovery and advertising stopped.")
    }

    fun disconnectAll() {
        client.stopAllEndpoints()
        connected.clear()
        endpointToDeviceId.clear()
        peerDirectory.clear()
        peerList.clear()
        refreshStatus()
        log("All connections disconnected.")
    }

    private val endpointCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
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
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            mainHandler.post {
                pendingConnection = PendingConnection(
                    endpointId = endpointId,
                    endpointName = info.endpointName,
                    authDigits = info.authenticationDigits
                )
            }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            mainHandler.post {
                if (pendingConnection?.endpointId == endpointId) {
                    pendingConnection = null
                }
            }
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
            mainHandler.post {
                if (pendingConnection?.endpointId == endpointId) {
                    pendingConnection = null
                }
            }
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

    fun acceptConnection(endpointId: String) {
        mainHandler.post {
            if (pendingConnection?.endpointId == endpointId) {
                pendingConnection = null
            }
        }
        client.acceptConnection(endpointId, payloadCallback)
            .addOnFailureListener { log("Accept failed: ${it.message}") }
    }

    fun rejectConnection(endpointId: String) {
        mainHandler.post {
            if (pendingConnection?.endpointId == endpointId) {
                pendingConnection = null
            }
        }
        client.rejectConnection(endpointId)
        log("Connection rejected.")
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
        peerList.clear()
        peerList.addAll(
            peerDirectory.values.sortedBy {
                it.displayName.lowercase(Locale.getDefault())
            }
        )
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

    fun sendSos(text: String) {
        val content = text.trim()
        if (content.isEmpty()) {
            log("Enter an emergency message first.")
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            log("Acquiring GPS location for emergency SOS...")
            val location = LocationHelper.getCurrentLocation(this@DisasterMeshService)
            if (location != null) {
                log("GPS location acquired: ${location.latitude}, ${location.longitude} (±${location.accuracy.toInt()}m)")
            } else {
                log("GPS location unavailable. Dispatching SOS without coordinates.")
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

                if (location != null) {
                    val locObj = JSONObject().apply {
                        put("latitude", location.latitude)
                        put("longitude", location.longitude)
                        put("accuracy", location.accuracy.toDouble())
                        put("locationTimestamp", location.locationTimestamp)
                    }
                    put("location", locObj)
                }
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
                path = origin,
                location = location
            )

            withContext(Dispatchers.Main) {
                if (sosInboxItems.none { it.id == id }) {
                    sosInboxItems.add(sosItem)
                    persistSosItems()
                }
            }

            log("SOS CREATED: $content")
            flushPendingMessages()
        }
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

        val locObj = sos.optJSONObject("location")
        val location = if (locObj != null && locObj.has("latitude") && locObj.has("longitude")) {
            SosLocation(
                latitude = locObj.optDouble("latitude"),
                longitude = locObj.optDouble("longitude"),
                accuracy = locObj.optDouble("accuracy", 0.0).toFloat(),
                locationTimestamp = locObj.optLong("locationTimestamp", System.currentTimeMillis())
            )
        } else null

        val locString = if (location != null) {
            " [Lat: ${String.format(Locale.US, "%.4f", location.latitude)}, Long: ${String.format(Locale.US, "%.4f", location.longitude)}]"
        } else ""

        log("SOS RECEIVED from $origin: $message$locString")

        val notificationText = if (location != null) {
            "$message$locString"
        } else message

        NotificationHelper.showSos(
            context = this,
            sender = origin,
            message = notificationText,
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
            path = pathString,
            location = location
        )

        mainHandler.post {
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

    fun flushPendingMessages() {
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

        mainHandler.post {
            if (chatMessages.none { it.id == messageId }) {
                chatMessages.add(chatMsg)
                persistChatMessages()
            }
        }

        log("PRIVATE MESSAGE from $sender: $message")
    }

    fun sendPrivateMessage(recipientDeviceId: String, messageContent: String) {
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

                mainHandler.post {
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

    fun sendOrdinaryMessage(text: String) {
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

                mainHandler.post {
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

        mainHandler.post {
            if (chatMessages.none { it.id == messageId }) {
                chatMessages.add(chatMsg)
                persistChatMessages()
            }
        }

        log("BROADCAST MESSAGE from $sender: $message")
    }

    // ---------------- STATUS AND LOGGING ----------------

    private fun refreshStatus() {
        mainHandler.post {
            connectedCount = connected.size
            pendingCount = loadPendingCount()
        }
    }

    private fun log(message: String) {
        mainHandler.post {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            logEntries.add("[$time] $message")
            while (logEntries.size > 200) {
                logEntries.removeAt(0)
            }
        }
    }
}
