# DisasterMesh

![DisasterMesh project banner](docs/assets/disastermesh-banner.svg)

**A nearby-peer Android SOS messaging prototype for disrupted-connectivity scenarios.**

DisasterMesh explores how nearby Android devices can exchange emergency messages and relay them across multiple peer connections without relying on a central application server.

> **Project status:** Experimental academic prototype. It is not a certified emergency-response system and must not be relied on as the sole way to request help.

## What is implemented

- **Nearby peer discovery:** advertises and discovers compatible devices through Google Nearby Connections using the `P2P_CLUSTER` strategy.
- **Connection approval:** asks users to accept or reject a connection and displays the Nearby Connections authentication digits for comparison.
- **SOS messaging:** creates a uniquely identified SOS envelope and sends it to connected peers.
- **Store-and-forward queue:** saves an SOS locally before attempting transmission, retains pending messages when no peer is connected, and retries the queue after a connection is established.
- **Multi-hop relay:** forwards received SOS messages to other connected peers while decrementing a hop counter (configured maximum: five hops).
- **Duplicate suppression:** tracks recently seen message IDs (up to 1,000 IDs) to reduce repeated relays.
- **Hop-by-hop acknowledgements:** sends an ACK to the peer that delivered an SOS. The sending peer removes its pending copy when it receives that ACK.
- **Ordinary messages:** sends a message directly to currently connected peers. Ordinary messages do not use the SOS queue or multi-hop relay path.
- **Dashboard:** shows connected-peer and pending-SOS counts, a capped activity log, and a saved dark/light theme.

## Architecture

The current implementation is intentionally small. UI, connection callbacks, message processing, persistence, and lifecycle handling are coordinated from MainActivity.kt.

```mermaid
flowchart TD
    UI["Jetpack Compose dashboard"] --> ACT["MainActivity"]
    ACT --> PERM["Runtime permission checks"]
    ACT --> STORE["SharedPreferences\nPending SOS + seen IDs + theme"]
    ACT --> NC["Google Nearby Connections\nP2P_CLUSTER"]
    NC <--> PEERS["Nearby DisasterMesh devices"]
    NC --> RX["Payload callbacks"]
    RX --> ACT
    ACT --> LOG["In-memory activity log"]
```

### SOS delivery flow

```mermaid
sequenceDiagram
    participant A as Device A
    participant B as Device B
    participant C as Device C
    A->>A: Create SOS and persist pending copy
    A->>B: Send SOS payload
    B->>B: Check message ID and persist copy
    B-->>A: ACK for next-hop receipt
    B->>C: Forward SOS (hop count - 1)
    C->>C: Deduplicate and persist copy
    C-->>B: ACK for next-hop receipt
```

The ACK is **hop-by-hop**, not proof that the SOS reached every device or a responder. Each receiving device stores its own pending copy before acknowledging the previous hop.

## Message envelope

An SOS is serialized as JSON. The current fields are:

| Field | Purpose |
|---|---|
| type | Message type (SOS) |
| id | UUID used for duplicate detection and acknowledgement matching |
| origin | Original device model identifier |
| message | User-entered emergency text |
| hopsRemaining | Remaining relay allowance |
| path | Device-model path recorded during forwarding |
| timestamp | Creation time in Unix milliseconds |

ACK payloads contain the message ID, acknowledging device model, and timestamp.

## Technology stack

- **Language:** Kotlin
- **Android UI:** Jetpack Compose, Material 3
- **Peer connectivity:** Google Play services — Nearby Connections
- **Local persistence:** Android SharedPreferences
- **Build:** Gradle Kotlin DSL

Selected project configuration: minSdk 26, compileSdk 37, targetSdk 37, Java source/target compatibility 11, Nearby Connections 19.3.0.

## Run locally

### Requirements

- Android Studio with Android SDK 37 installed.
- A compatible Android device or emulator running Android 8.0 (API 26) or later.
- Google Play services on the test device for Nearby Connections.
- Two or more physical Android devices are strongly recommended for meaningful peer-to-peer testing.

### Build on Windows (PowerShell)

```powershell
git clone https://github.com/ShreyasKhabale/DisasterMesh.git
cd DisasterMesh

# Open the project in Android Studio and allow Gradle sync.
# Then build a debug APK:
.\gradlew.bat :app:assembleDebug
```

The debug APK is written to:

```text
app/build/outputs/apk/debug/app-debug.apk
```

### Build on macOS / Linux

```bash
git clone https://github.com/ShreyasKhabale/DisasterMesh.git
cd DisasterMesh
chmod +x gradlew
./gradlew :app:assembleDebug
```

### Tests

```powershell
.\gradlew.bat test
.\gradlew.bat connectedAndroidTest
```

The current test files are the generated example unit and instrumentation tests. They do **not** provide comprehensive coverage of multi-device networking, relay, queue recovery, or failure handling. Test those behaviours manually on multiple devices before drawing reliability conclusions.

## Permissions and connectivity notes

The manifest declares Bluetooth, nearby Wi-Fi, legacy location, and network-related permissions. Runtime permission requirements vary by Android version:

- Android 12 (API 31) and later: Bluetooth advertise, connect, and scan permissions.
- Android 13 (API 33) and later: Nearby Wi-Fi devices permission.
- Older Android versions: location permissions used by the Nearby discovery flow.

The message exchange in this project is implemented with Nearby Connections and there is no application-level cloud relay or remote messaging backend in this repository. However, the manifest also declares INTERNET and network-state permissions. The project has **not** been independently audited to establish zero network traffic or a formal offline guarantee; the underlying Nearby and Google Play services behaviour depends on the Android device and system configuration.

## Current limitations and roadmap

The following items are not implemented in the current repository revision:

- GPS coordinates attached to SOS messages.
- Offline maps or map-based incident visualization.
- A foreground service for durable background networking.
- End-to-end delivery receipts or responder acknowledgement.
- A dedicated networking service/repository layer (the current implementation is concentrated in MainActivity.kt).
- Comprehensive automated multi-device and fault-injection tests.

Other practical constraints:

- A connection must be accepted by the user.
- Ordinary messages are direct sends only; they are not queued or relayed.
- The app stops advertising, discovery, and active endpoints when the activity is destroyed.
- A hop ACK confirms receipt by the adjacent peer only. It does not establish that an emergency responder has received or acted on the message.

## Repository layout

```text
.
├── app/
│   └── src/
│       ├── main/
│       │   ├── java/com/example/disastermesh/
│       │   │   └── MainActivity.kt
│       │   ├── keepRules/
│       │   └── res/
│       ├── test/
│       └── androidTest/
├── docs/assets/          # Project banner artwork
├── gradle/
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

## Visual assets and demo captures

The banner above is an original project illustration showing the intended nearby-peer SOS network concept. It is **not** a screenshot of the running Android application. No genuine in-app screenshots or recorded demo are currently included in this repository; those should be captured from a tested multi-device session before being presented as product evidence.

## License

No license file is currently included. Contact the repository owner before reusing or redistributing this project.
