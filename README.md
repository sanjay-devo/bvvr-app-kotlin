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

## 1.0.1 (2026-12-13)

- Details page: note auto-saves while typing (Save Note kept), pencil icon to rename, three-dot menu (Rename, Share, Delete with confirmation), −10s / +10s buttons, swipe left/right for next/previous recording.
- Home screen widget: Start/Stop recording without opening the app, live HH:MM:SS timer, Recording / Not Recording status. Uses the same foreground microphone service.
- Storage unchanged from 1.0.0.
- Release: `release/1.0.1/BVVR-1.0.1.apk` (signed with the same key as 1.0.0, SHA-1 18:7F:86:19:A8:B5:41:C2:50:6C:BD:66:56:B6:AE:E1:8F:33:BD:1D).

## 1.0.2 (2026-12-13)

- Background playback: audio keeps playing on Home, app switch and screen lock via a mediaPlayback foreground service with MediaSession and notification controls (−10s, Play/Pause, +10s, Close). Pauses when headphones are unplugged.
- Details page: header shows the recording file name; date line and pencil icon removed; replay_10 / forward_10 icons; Save Note button removed (note autosaves); three-dot menu with icons (Rename, Share, Delete in red); duplicate Share/Delete buttons removed. Recording Information unchanged.
- New 1x1 "BVVR Quick Record" widget: app-icon sized, Play icon when idle, Pause icon while recording; tap to start, tap again to stop and save. Full-size widget unchanged.
- Release: `release/1.0.2/BVVR-1.0.2.apk` (same signing key as 1.0.0).

## 1.0.3 (2026-12-13)

- Floating bottom navigation (Audio, Video, Profile): rounded white container with nothing drawn beneath it; selected tab shows a filled pill with its label, others show the icon only.
- Audio tab: the existing recorder, unchanged.
- Video tab and Video Settings: Coming Soon (no video recording).
- Profile: Audio Settings, Video Settings, and an Appearance card with a Dark theme switch. Default Light, manual only, saved locally, applied immediately to every screen.
- Audio Settings: Auto start and Auto stop, each with its own switch and time picker; Repeat on All days / Weekdays / Custom with Mon–Sun day chips; shows the next scheduled run; saved locally and re-armed after reboot, app update and time-zone change.
- Auto start never records silently: recording always shows its notification. When Android does not allow the microphone to start in the background (Android 11+ while the app is not open), BVVR posts a "Scheduled recording" notification with a Start Recording button instead.
- New permissions: SCHEDULE_EXACT_ALARM (on-time schedules; Android 14+ asks via "Alarms & reminders") and RECEIVE_BOOT_COMPLETED (re-arm after reboot).
- Release: `release/1.0.3/BVVR-1.0.3.apk` (same signing key as 1.0.0).
