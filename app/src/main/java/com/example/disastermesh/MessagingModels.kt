package com.example.disastermesh

data class ChatMessage(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val senderName: String,
    val recipientId: String,
    val message: String,
    val timestamp: Long,
    val outgoing: Boolean,
    val broadcast: Boolean = false
)

data class SosInboxItem(
    val id: String,
    val origin: String,
    val originId: String,
    val message: String,
    val timestamp: Long,
    val hopsRemaining: Int,
    val path: String
)

data class PendingConnection(
    val endpointId: String,
    val endpointName: String,
    val authDigits: String
)
