package com.example.disastermesh

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MessagingScreen(
    peers: List<PeerIdentity>,
    messages: List<ChatMessage>,
    sosItems: List<SosInboxItem>,
    logs: List<String>,
    connectedCount: Int,
    pendingCount: Int,
    darkTheme: Boolean,
    displayName: String,
    deviceId: String,
    onSaveDisplayName: (String) -> Unit,
    onClearLogs: () -> Unit,
    onPrivateSend: (String, String) -> Unit,
    onBroadcastSend: (String) -> Unit,
    onSosSend: (String) -> Unit,
    onAdvertise: () -> Unit,
    onDiscover: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onDisconnect: () -> Unit,
    onThemeToggle: () -> Unit
) {
    var selectedTab by remember { mutableStateOf("Chats") }
    var selectedPeerId by remember { mutableStateOf<String?>(null) }

    val selectedPeer = peers.firstOrNull { it.deviceId == selectedPeerId }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // HEADER
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 15.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "DISASTERMESH",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.2.sp,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        "DECENTRALIZED COMMUNICATION",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                TextButton(onClick = onThemeToggle) {
                    Text(
                        if (darkTheme) "☀ LIGHT" else "☾ DARK",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // NETWORK STATUS
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SmallStatusCard(
                    modifier = Modifier.weight(1f),
                    title = "CONNECTED",
                    value = connectedCount.toString()
                )

                SmallStatusCard(
                    modifier = Modifier.weight(1f),
                    title = "PENDING SOS",
                    value = pendingCount.toString()
                )
            }

            // NAVIGATION
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf("Chats", "SOS", "Network", "Activity").forEach { tab ->
                    val active = selectedTab == tab

                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                selectedTab = tab
                                selectedPeerId = null
                            },
                        shape = RoundedCornerShape(11.dp),
                        color = if (active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        border = if (active) null else {
                            androidx.compose.foundation.BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
                            )
                        }
                    ) {
                        Text(
                            text = tab,
                            modifier = Modifier.padding(horizontal = 3.dp, vertical = 12.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (active) {
                                if (darkTheme) Color(0xFF07111D) else Color.White
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
            )

            // MAIN CONTENT
            when (selectedTab) {
                "Chats" -> {
                    if (selectedPeer == null && selectedPeerId != "broadcast") {
                        ChatListScreen(
                            peers = peers,
                            messages = messages,
                            onSelectPeer = { selectedPeerId = it },
                            onBroadcast = { selectedPeerId = "broadcast" }
                        )
                    } else if (selectedPeerId == "broadcast") {
                        BroadcastChatScreen(
                            messages = messages,
                            onBack = { selectedPeerId = null },
                            onSend = onBroadcastSend
                        )
                    } else if (selectedPeer != null) {
                        PrivateConversationScreen(
                            peer = selectedPeer,
                            messages = messages.filter {
                                it.conversationId == selectedPeer.deviceId
                            },
                            onBack = { selectedPeerId = null },
                            onSend = { text ->
                                onPrivateSend(selectedPeer.deviceId, text)
                            }
                        )
                    }
                }

                "SOS" -> {
                    SosInboxScreen(
                        items = sosItems,
                        onSend = onSosSend
                    )
                }

                "Network" -> {
                    NetworkScreen(
                        displayName = displayName,
                        deviceId = deviceId,
                        connectedCount = connectedCount,
                        peers = peers,
                        onSaveDisplayName = onSaveDisplayName,
                        onAdvertise = onAdvertise,
                        onDiscover = onDiscover,
                        onStop = onStop,
                        onRetry = onRetry,
                        onDisconnect = onDisconnect
                    )
                }

                "Activity" -> {
                    ActivityScreen(
                        logs = logs,
                        onClearLogs = onClearLogs
                    )
                }
            }
        }
    }
}

@Composable
private fun SmallStatusCard(
    modifier: Modifier = Modifier,
    title: String,
    value: String
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                title,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                value,
                fontSize = 25.sp,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun ChatListScreen(
    peers: List<PeerIdentity>,
    messages: List<ChatMessage>,
    onSelectPeer: (String) -> Unit,
    onBroadcast: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Text(
            "YOUR CONVERSATIONS",
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.sp,
            color = MaterialTheme.colorScheme.onBackground
        )

        Text(
            "Private conversations with nearby connected devices",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 15.dp)
        )

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onBroadcast() },
            shape = RoundedCornerShape(15.dp),
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            )
        ) {
            Row(
                modifier = Modifier.padding(15.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text("◎", fontSize = 24.sp, color = MaterialTheme.colorScheme.primary)
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                ) {
                    Text(
                        "Network Broadcast",
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "Send an announcement to connected peers",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Text("›", fontSize = 25.sp, color = MaterialTheme.colorScheme.primary)
            }
        }

        Spacer(Modifier.height(18.dp))

        Text(
            "CONNECTED DEVICES",
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(8.dp))

        if (peers.isEmpty()) {
            EmptyState(
                title = "No identified peers",
                description = "Connect to another DisasterMesh device. Once identity exchange completes, it will appear here."
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                items(peers, key = { it.deviceId }) { peer ->
                    val latest = messages
                        .filter { it.conversationId == peer.deviceId }
                        .maxByOrNull { it.timestamp }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectPeer(peer.deviceId) },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(43.dp)
                                    .background(
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                        CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    peer.displayName.take(1).uppercase(),
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 18.sp
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 12.dp)
                            ) {
                                Text(
                                    peer.displayName,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    latest?.message ?: "Start a private conversation",
                                    maxLines = 1,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Text("›", fontSize = 25.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivateConversationScreen(
    peer: PeerIdentity,
    messages: List<ChatMessage>,
    onBack: () -> Unit,
    onSend: (String) -> Unit
) {
    var draft by remember(peer.deviceId) { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        ConversationHeader(
            title = peer.displayName,
            subtitle = "Private conversation • ${peer.deviceId.take(8)}...",
            onBack = onBack
        )

        MessageList(
            messages = messages,
            modifier = Modifier.weight(1f)
        )

        MessageComposer(
            value = draft,
            onValueChange = { draft = it },
            hint = "Write a private message...",
            onSend = {
                val text = draft.trim()
                if (text.isNotEmpty()) {
                    onSend(text)
                    draft = ""
                }
            }
        )
    }
}

@Composable
private fun BroadcastChatScreen(
    messages: List<ChatMessage>,
    onBack: () -> Unit,
    onSend: (String) -> Unit
) {
    var draft by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        ConversationHeader(
            title = "Network Broadcast",
            subtitle = "Announcements to connected peers",
            onBack = onBack
        )

        MessageList(
            messages = messages.filter { it.broadcast },
            modifier = Modifier.weight(1f)
        )

        MessageComposer(
            value = draft,
            onValueChange = { draft = it },
            hint = "Write a network announcement...",
            onSend = {
                val text = draft.trim()
                if (text.isNotEmpty()) {
                    onSend(text)
                    draft = ""
                }
            }
        )
    }
}

@Composable
private fun ConversationHeader(
    title: String,
    subtitle: String,
    onBack: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onBack) {
            Text("‹ BACK", color = MaterialTheme.colorScheme.primary)
        }

        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                subtitle,
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
}

@Composable
private fun MessageList(
    messages: List<ChatMessage>,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    if (messages.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "No messages yet.\nStart the conversation.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    } else {
        LazyColumn(
            state = listState,
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            items(messages.sortedBy { it.timestamp }, key = { it.id }) { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (item.outgoing) {
                        Arrangement.End
                    } else {
                        Arrangement.Start
                    }
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 290.dp)
                            .background(
                                color = if (item.outgoing) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                                shape = RoundedCornerShape(16.dp)
                            )
                            .padding(horizontal = 13.dp, vertical = 9.dp)
                    ) {
                        if (!item.outgoing) {
                            Text(
                                item.senderName,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        Text(
                            item.message,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )

                        Text(
                            formatMessageTime(item.timestamp),
                            modifier = Modifier.align(Alignment.End),
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageComposer(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    onSend: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 5.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text(hint, fontSize = 12.sp) },
                maxLines = 4,
                shape = RoundedCornerShape(18.dp),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences
                )
            )

            Spacer(Modifier.width(8.dp))

            Button(
                onClick = onSend,
                shape = CircleShape,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(48.dp)
            ) {
                Text("➤", fontSize = 19.sp)
            }
        }
    }
}

@Composable
private fun SosInboxScreen(
    items: List<SosInboxItem>,
    onSend: (String) -> Unit
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(15.dp)
    ) {
        Text(
            "EMERGENCY INBOX",
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 1.sp,
            color = MaterialTheme.colorScheme.error
        )

        Text(
            "Emergency alerts received and created on this device",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
        )

        MessageComposer(
            value = draft,
            onValueChange = { draft = it },
            hint = "Describe your emergency...",
            onSend = {
                val text = draft.trim()
                if (text.isNotEmpty()) {
                    onSend(text)
                    draft = ""
                }
            }
        )

        Spacer(Modifier.height(14.dp))

        if (items.isEmpty()) {
            EmptyState(
                title = "No SOS alerts",
                description = "Emergency messages will appear here when created or received."
            )
        } else {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(items.sortedByDescending { it.timestamp }, key = { it.id }) { sos ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(15.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "SOS • ${sos.origin}",
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    formatMessageTime(sos.timestamp),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Text(
                                sos.message,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium
                            )

                            // LOCATION CARD
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.background.copy(alpha = 0.6f)
                            ) {
                                Column(modifier = Modifier.padding(9.dp)) {
                                    if (sos.location != null) {
                                        Text(
                                            "📍 SENDER GPS LOCATION",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            "Lat: ${String.format(Locale.US, "%.5f", sos.location.latitude)}°, Long: ${String.format(Locale.US, "%.5f", sos.location.longitude)}°",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            "Accuracy: ±${sos.location.accuracy.toInt()}m  •  Fix time: ${formatMessageTime(sos.location.locationTimestamp)}",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        Text(
                                            "Location unavailable for this SOS.",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            Text(
                                "Relay path: ${sos.path}",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkScreen(
    displayName: String,
    deviceId: String,
    connectedCount: Int,
    peers: List<PeerIdentity>,
    onSaveDisplayName: (String) -> Unit,
    onAdvertise: () -> Unit,
    onDiscover: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onDisconnect: () -> Unit
) {
    var nameDraft by remember(displayName) { mutableStateOf(displayName) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                "NETWORK CONTROLS",
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "$connectedCount connected device(s)",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }

        // DEVICE IDENTITY CARD
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "LOCAL DEVICE IDENTITY",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Text(
                        "Device ID: $deviceId",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = nameDraft,
                            onValueChange = { nameDraft = it },
                            label = { Text("Display Name", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )

                        Button(
                            onClick = { onSaveDisplayName(nameDraft) },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("SAVE", fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // NETWORK ACTIONS
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NetworkButton("START ADVERTISING", onAdvertise)
                NetworkButton("DISCOVER NEARBY DEVICES", onDiscover)
                NetworkButton("STOP ADVERTISING / DISCOVERY", onStop)
                NetworkButton("RETRY PENDING SOS", onRetry)
                NetworkButton(
                    "DISCONNECT ALL DEVICES",
                    onDisconnect,
                    MaterialTheme.colorScheme.error
                )
            }
        }

        // IDENTIFIED PEERS
        item {
            Text(
                "IDENTIFIED PEERS",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (peers.isEmpty()) {
            item {
                Text(
                    "No peer identities currently available.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(peers, key = { it.deviceId }) { peer ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Text(
                        peer.displayName,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "Device ID: ${peer.deviceId}",
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
            }
        }
    }
}

@Composable
private fun NetworkButton(
    text: String,
    onClick: () -> Unit,
    color: Color = MaterialTheme.colorScheme.primary
) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color)
    ) {
        Text(
            text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun ActivityScreen(
    logs: List<String>,
    onClearLogs: () -> Unit
) {
    val listState = rememberLazyListState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(15.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    "ACTIVITY MONITOR",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onBackground
                )

                Text(
                    "Technical network and application events",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            if (logs.isNotEmpty()) {
                TextButton(onClick = onClearLogs) {
                    Text("CLEAR", fontSize = 10.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (logs.isEmpty()) {
            EmptyState(
                title = "No activity",
                description = "Network events will appear here."
            )
        } else {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(logs.takeLast(200)) { entry ->
                    Text(
                        entry,
                        fontSize = 10.sp,
                        lineHeight = 15.sp,
                        color = if (entry.contains("SOS", ignoreCase = true)) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                }
            }
        }
    }
}

@Composable
private fun EmptyState(
    title: String,
    description: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(25.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                title,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                description,
                modifier = Modifier.padding(top = 6.dp),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun formatMessageTime(timestamp: Long): String {
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
}
