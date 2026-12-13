# BVVR – Background Voice & Audio Recorder

Lightweight native Android voice recorder (Kotlin). Records reliably in the background and with the screen locked, using a microphone-type foreground service. Local storage only: no login, no internet, no cloud.

- **Package:** `com.bvvr.icc`
- **Version:** 1.0.4 (versionCode 5) — see the release notes below
- **minSdk 26 · targetSdk 35**
- **Release files:** [`release/1.0.4`](release/1.0.4) (latest signed APK); older releases in [`release/`](release)
- **Design system:** [`design.md`](design.md)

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
├── schedule/                Auto start/stop engine (audio + video), receivers
├── ui/                      MainActivity, RecordingsActivity, DetailsActivity, settings, ViewModels, adapter
├── video/                   VideoRecordingService (CameraX), CameraActivity, video list/details, thumbnails
└── util/                    Formatting, file names, insets
```

## Permissions
`RECORD_AUDIO`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (1.0.2), `POST_NOTIFICATIONS` (requested on Android 13+ only), `SCHEDULE_EXACT_ALARM` + `RECEIVE_BOOT_COMPLETED` (1.0.3 schedules), `CAMERA` + `FOREGROUND_SERVICE_CAMERA` (1.0.4 video). No internet permission.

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

## 1.0.4 (2026-12-13)

### Audio scheduling fixes
- Auto start / Auto stop rows now use microphone icons (mic / mic-off) instead of alarm-clock icons; video schedules use videocam / videocam-off.
- One scheduling engine for audio and video (`ScheduleKind`), each with its own stable alarm request codes (audio 40/41, video 50/51), `FLAG_UPDATE_CURRENT`, and cancel-before-set, so re-arming never duplicates alarms.
- Exact alarms (`setExactAndAllowWhileIdle`) when "Alarms & reminders" is allowed; otherwise inexact `setAndAllowWhileIdle` (Android may delay it). No permanent foreground service between alarms.
- Auto start: if Android allows the microphone to start (Android 8–10, or BVVR visible), the recording service starts directly. Otherwise — and whenever Android refuses (`ForegroundServiceStartNotAllowedException` / `SecurityException` on Android 14+) — a high-priority "Scheduled recording" notification with a **Start Recording** action is posted; tapping it is a user interaction, which Android allows to start the microphone.
- Auto stop stops any active audio recording at the configured time.
- Repeat All days / Weekdays / Custom in local device time; next occurrence computed per calendar day so DST and time-zone changes keep the wall-clock time (a time skipped by "spring forward" fires one hour later that day).
- Re-armed on `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIME_SET`, `TIMEZONE_CHANGED`, `SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` and every app start. `LOCKED_BOOT_COMPLETED` is intentionally not used: schedules live in credential-encrypted storage, which cannot be read before the first unlock; `BOOT_COMPLETED` follows right after unlock.
- Permissions are requested only when a schedule is switched on: microphone (and camera for video) for Auto start, notifications on Android 13+, and an "Alarms & reminders" prompt + **Open Settings** button (`ACTION_REQUEST_SCHEDULE_EXACT_ALARM`) when exact alarms are unavailable.
- Saved audio schedules from 1.0.3 are kept (same preferences file and keys).

### Video recording (new)
- **Video tab** (bottom navigation unchanged): status, live timer, **Open Camera**, Stop while recording, recent videos with thumbnails, View all.
- **Camera screen** laid out like the default Android camera app: full-bleed CameraX preview, quality selector at the top (SD 480p / HD 720p / FHD 1080p, `QualitySelector` with fallback to a lower supported quality), recording timer in place of the selector while recording, bottom bar with last-video thumbnail (opens video history) on the left, large round record button in the centre, front/back flip on the right. Video mode only.
- **Background recording:** recording lives in `VideoRecordingService`, a `LifecycleService` that binds CameraX (Preview + VideoCapture) to *its own* lifecycle, running as a foreground service of type `camera|microphone` with a persistent notification (elapsed time + Stop). The camera screen only attaches/detaches the preview surface, so Back, app switch, screen lock and swiping BVVR from Recents (`stopWithTask=false`, `onTaskRemoved` keeps recording) do not stop the recording. The service is only put in the foreground from a user tap. Camera errors/disconnects, low storage (file-size limit + periodic check), and service destruction stop and finalise the file; recordings left unfinished by process death are recovered or cleaned up on next launch. A force-stop ends everything (Android does not allow surviving it).
- **Videos list:** cached thumbnails (MediaMetadataRetriever frame), name, date, duration, size; expandable/collapsible cards with start, end, duration, size, resolution; tap opens details.
- **Video details:** Media3 ExoPlayer playback with seek bar, play/pause, 10 s rewind/forward; date, start, end, duration, size, format, resolution; note with autosave; three-dot menu Rename / Share (FileProvider) / Delete.
- **Storage:** `filesDir/videos/` (app-specific internal storage): not visible in the gallery or file managers, no MediaStore, no storage permission. Metadata in a new Room table `videos` added by an explicit migration 1 → 2 (schema exported; no destructive fallback, existing audio recordings are kept).
- **Video Settings:** Auto start / Auto stop with days (same engine as audio), default quality, default camera. Android 14+ blocks starting a camera foreground service from the background, so video Auto start always posts a notification whose **Start Video Recording** action opens the camera screen and starts recording there; Auto stop stops an active video recording.
- **Audio and video are independent** (separate services, state, storage and players). Both use the microphone, so only one recording runs at a time: starting the second shows a clear message ("Audio is recording. Stop it before recording video." and vice versa); a schedule that would start the second posts a notification saying it was skipped. Playback is blocked while either is recording.
- New permissions: `CAMERA`, `FOREGROUND_SERVICE_CAMERA` (camera is optional hardware: `android.hardware.camera.any` required=false). Still no internet, Firebase or cloud.
- Design follows [`design.md`](design.md) (monochrome, pill buttons, 16 dp cards with 1 dp border, ≥48 dp targets, light/dark, Material icons); the camera screen is always dark like a system camera.
- Release: `release/1.0.4/BVVR-1.0.4.apk` (same signing key as 1.0.0, SHA-1 18:7F:86:19:A8:B5:41:C2:50:6C:BD:66:56:B6:AE:E1:8F:33:BD:1D), checksum in `release/1.0.4/SHA256SUMS.txt`.

### Tested / Not tested (1.0.4)
**Tested (build machine, no device):**
- Release build compiles (Kotlin, Room/KSP, R8 minify + resource shrinking) and is signed with the release key (`apksigner verify` OK).
- JVM unit tests: next-trigger computation (all days, weekdays, custom, across midnight / month / year, DST spring-forward and fall-back, time-zone change, weekday judged in local time, 500-case property check), schedule persistence round trip incl. 1.0.3 keys and corrupt values, distinct request codes/actions, Room migration SQL equals the exported v2 schema, video file naming, formatting.
- Manifest cross-checked: services and foreground types, receivers, permissions, FileProvider paths.

**Not tested on a physical device or emulator (please verify):**
- Real alarm delivery (exact and inexact), Doze, reboot / update / time-zone re-arming.
- Auto start behaviour on Android 11–15 (direct start vs notification), notification actions.
- Camera preview, recording, quality fallback, flip, and the actual video output.
- Background video recording on Back, app switch, screen lock and swipe from Recents; preview re-attach while recording; camera disconnect and low-storage handling; OEM battery-optimisation behaviour (some vendors kill foreground services).
- Room migration on a device with existing 1.0.3 data (only verified against the exported schema).
- Video playback, thumbnails, rename/share/delete, and the light/dark appearance of the new screens.
