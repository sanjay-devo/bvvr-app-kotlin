# BVVR – Background Voice & Audio Recorder

Lightweight native Android voice recorder (Kotlin). Records reliably in the background and with the screen locked, using a microphone-type foreground service. Local storage only: no login, no internet, no cloud.

- **Package:** `com.bvvr.icc`
- **Version:** 1.0.0 (versionCode 1)
- **minSdk 26 · targetSdk 35**
- **Release files:** [`release/1.0.0`](release/1.0.0) (signed APK + AAB)

## Features
- Start, pause, resume and stop with a live timer and status indicator
- Background / locked-screen recording through a foreground service (`foregroundServiceType="microphone"`) with an ongoing notification and a **Stop Recording** action
- Automatic save on stop, M4A (AAC, 44.1 kHz mono, 128 kbps)
- Default names `dd-MM-yyyy_hh.mm.ss-a` (e.g. `13-12-2026_05.16.59-PM.m4a`), never overwritten
- Rename (file and metadata together; original start/end times preserved)
- Recordings list (newest first) with independently expandable cards and inline play/pause
- Details page: date, start, end, duration, size, format, optional editable note, seekable player, Rename, Edit Note, Share, Delete (with confirmation)
- Permission onboarding on the Home screen: Microphone and (Android 13+) Notifications, with Open Settings when permanently denied
- Interruption handling: phone/VoIP calls and microphone silencing pause the recording; storage-full stops and saves; recordings interrupted by process death are recovered or cleaned up on next launch
- Monochrome light/dark theme following the system

## Storage
Audio: `Android/data/com.bvvr.icc/files/bvvr/recording/` (app-specific external storage; falls back to internal app storage if unavailable). No storage permission required.
Metadata: Room database (`bvvr.db`): id, filename, path, start, end, duration, size, note.

## Architecture
Kotlin · MVVM · Repository · Room · Coroutines/Flow · MediaRecorder · MediaPlayer · Foreground Service · ViewBinding

```
com.bvvr.icc
├── BvvrApp.kt               app scope, DB, recovery, notification channel
├── data/                    Room entity/DAO/DB, repository, storage helpers
├── recorder/                RecordingService (foreground), RecorderController/State
├── player/                  AudioPlayer (single app-wide MediaPlayer)
├── ui/                      MainActivity, RecordingsActivity, DetailsActivity, ViewModels, adapter
└── util/                    Formatting, file names, insets
```

## Permissions
`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS` (requested on Android 13+ only). Nothing else.

## Build
```bash
# keystore.properties (not committed):
# storeFile=/path/bvvr-release.jks
# storePassword=...
# keyAlias=bvvr
# keyPassword=...
./gradlew testReleaseUnitTest assembleRelease bundleRelease
```
The signing keystore and its passwords are never committed.

## Notes
Android does not allow recording to continue after a force-stop, when the system kills the app, or when the microphone is blocked by the OS privacy toggle.
