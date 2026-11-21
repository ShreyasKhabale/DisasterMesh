
package com.example.disastermesh

import org.json.JSONObject

/**
 * Represents the identity of a connected DisasterMesh device.
 *
 * Device ID is the stable identifier.
 * Display name is only a user-facing label.
 */
data class PeerIdentity(
    val deviceId: String,
    val displayName: String,
    val protocolVersion: Int = 1,
    val connectedAt: Long = System.currentTimeMillis()
) {

    companion object {

        const val PROTOCOL_VERSION = 1

        /**
         * Creates a HELLO packet for identity exchange.
         */
        fun createHello(
            deviceId: String,
            displayName: String
        ): JSONObject {
            return JSONObject().apply {
                put("type", "HELLO")
                put("deviceId", deviceId)
                put("displayName", displayName)
                put("protocolVersion", PROTOCOL_VERSION)
                put("timestamp", System.currentTimeMillis())
            }
        }

        /**
         * Parses and validates a received HELLO packet.
         */
        fun fromHello(packet: JSONObject): PeerIdentity? {
            if (packet.optString("type") != "HELLO") {
                return null
            }

            val deviceId = packet.optString("deviceId").trim()
            val displayName = packet.optString("displayName").trim()

            if (deviceId.isBlank() || displayName.isBlank()) {
                return null
            }

            if (deviceId.length > 128 || displayName.length > 32) {
                return null
            }

            return PeerIdentity(
                deviceId = deviceId,
                displayName = displayName,
                protocolVersion = packet.optInt(
                    "protocolVersion",
                    1
                )
            )
        }
    }
}
