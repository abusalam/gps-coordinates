# GPS Coordinates

A lightweight, privacy-first Android utility built with Jetpack Compose and Material 3 for viewing live GNSS/GPS coordinates, saving and organizing waypoints offline, measuring distances, and importing locations shared from Google Maps.

- **Package:** `com.github.abusalam.gps_coordinates`
- **Current Version:** `1.4` (`versionCode = 5`)
- **Min SDK:** 24 (Android 7.0) | **Target SDK:** 36 | **Compile SDK:** 37

---

## Features

- **Live GPS & GNSS Sky View**
  - Displays real-time latitude/longitude (Decimal Degrees and DMS), altitude, accuracy, speed, bearing, and satellite count via Fused Location Provider.
  - Animated compass-driven GNSS/satellite view showing constellation positions (`GPS`, `GLONASS`, `GALILEO`, `BEIDOU`).
- **Offline Waypoint Management**
  - Save, label, tag, pin, edit, search, copy, share, and delete waypoints stored locally with Room (SQLite).
  - Proximity detection warns when saving a waypoint very close to an existing one, with an option to **Overwrite** or **Save New**.
- **Tools**
  - Measure distance between two waypoints (saved or custom coordinates).
- **Google Maps Share Integration**
  - Receives `ACTION_SEND` (`text/plain`), `geo:` URIs, and `ACTION_VIEW` links (`maps.app.goo.gl`, `goo.gl/maps`, `maps.google.com`, `google.com/maps`).
  - Parses embedded coordinates offline; for shortened/remote links, checks active validated internet connectivity via `ConnectivityManager` and resolves links with a DNS-over-HTTPS (DoH) fallback and WebView fallback when JS rendering is required.
- **On-Device Backup & Auto-Restore**
  - Manual and automatic JSON backup to app storage (and best-effort export to `Documents/GPSCoordinates` on Android 10+).
  - Automatically restores waypoints when a device backup exists and the local database is empty.
- **Adaptive Dark Edge-to-Edge UI**
  - Dark-themed Material 3 interface designed for high contrast and edge-to-edge rendering.

---

## Tech Stack

- **Language:** Kotlin (`2.2.10`)
- **UI:** Jetpack Compose, Material 3, Adaptive Navigation 3
- **Architecture:** MVVM (`AndroidViewModel`, Kotlin Coroutines & `StateFlow`)
- **Persistence:** Room (`2.7.0`), SharedPreferences, JSON Backup/Restore
- **Location & Sensors:** Google Play Services Location (`21.3.0`), `GnssStatus`, Rotation Vector / Compass sensor
- **Networking:** OkHttp (`4.10.0`), Moshi `JsonReader` (used for resolving shared Google Maps links and DoH fallback)
- **Build & Optimization:** AGP `9.5.3`, KSP, R8 full-mode shrinking/optimization/obfuscation (`optimization { enable = true }`)

---

## Project Structure

```text
app/src/main/java/com/github/abusalam/gps_coordinates/
├── MainActivity.kt              # Edge-to-edge activity, navigation, share intent entry point
├── Navigation.kt                # Serializable Navigation 3 routes
├── LocationViewModel.kt         # Live GPS/GNSS, compass, Room state, backup, shared link handling
├── LocationScreen.kt            # Live GPS readout & compass-animated GNSS satellite view
├── ListScreen.kt                # Saved waypoints list, search, pin, copy/share/delete
├── ToolsScreen.kt               # Distance measurement between waypoints
├── SettingsScreen.kt            # Backup/restore controls, proximity threshold, app version
├── SharedLocationDialog.kt      # Shared location confirmation, offline state & WebView resolver
├── WaypointDetailDialog.kt      # Waypoint detail viewer and actions
├── data/
│   ├── Coordinate.kt            # Room entity, DAO, and AppDatabase
│   ├── BackupManager.kt         # JSON backup, export, and auto-restore logic
│   ├── GoogleMapsLinkParser.kt  # Coordinate extraction, redirect resolution & DoH fallback
│   └── NetworkUtils.kt          # Active/validated internet connectivity checks
└── ui/theme/                    # Color, typography, and Material 3 dark theme
```

---

## Permissions

| Permission | Purpose |
| --- | --- |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | Fetch live GPS coordinates and GNSS satellite status. |
| `INTERNET` | Resolve shortened Google Maps links shared into the app. |
| `ACCESS_NETWORK_STATE` | Verify an active, validated internet connection before resolving shortened links. |

---

## Getting Started

### Prerequisites

- Android Studio (with AGP 9.x / Kotlin 2.2 support)
- JDK 21 (configured via `org.gradle.java.home` in `gradle.properties` or `JAVA_HOME`)
- Android SDK 37

### Build & Test Commands

```bash
# Run unit tests
./gradlew :app:testDebugUnitTest

# Build debug APK
./gradlew :app:assembleDebug

# Build release App Bundle (R8 enabled with embedded proguard.map)
./gradlew :app:bundleRelease

# Analyze R8 configuration
./gradlew :app:analyzeReleaseR8Config
```

---

## Privacy

All saved waypoints are stored locally on the device. The app does not collect, transmit, or store personal location data on any developer-controlled servers. Network requests are only performed when the user explicitly shares a shortened/remote Google Maps link into the app to resolve its coordinates.

See the full [Privacy Policy](docs/index.md).

---

## Developer & Contact

- **Developer:** A S P Alam
- **Email:** abusalamparvezalam@gmail.com
- **Repository:** https://github.com/abusalam/gps_coordinates
