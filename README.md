# BVVR – Background Voice & Audio Recorder

Lightweight native Android voice recorder (Kotlin). Records reliably in the background and with the screen locked, using a microphone-type foreground service. Local storage only: no login, no internet, no cloud.

- **Package:** `com.bvvr.icc`
- **Version:** 1.0.9 (versionCode 10) — see the release notes below
- **minSdk 26 · targetSdk 35**
- **Release files:** [`release/1.0.7`](release/1.0.7) (latest signed APK); older releases in [`release/`](release)
- **Design system:** [`design.md`](design.md)

## Features
- Start, pause, resume and stop with a live timer and status indicator
- Background / locked-screen recording through a foreground service (`foregroundServiceType="microphone"`) with an ongoing notification and a **Stop Recording** action
- Automatic save on stop, M4A (AAC, 24 kHz mono, 48 kbps; recordings from 1.0.5 and earlier at 44.1 kHz / 128 kbps still play)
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

## 1.0.5 (2026-12-14)

### Video
- **1x1 video widget** (tap to start / stop video). Taps go through an invisible trampoline activity so the camera foreground service is started while BVVR is visible, as Android 14+ requires. The old 3x2 widget was removed.
- **Torch** button on the camera screen (only when the camera has a flash) and a default torch setting.
- **Aspect ratio** 16:9 / 4:3 and **orientation** Auto / Portrait / Landscape (fixed per file at start), landscape camera layout.
- **Video Settings** rows: default quality, camera, aspect ratio, orientation, torch.
- Video details: swipe left/right between videos; thumbnail fix. Home: removed redundant text, button-row fix.

### Armed auto record (Audio and Video)
Root cause of the 1.0.4 "tap the notification" fallback: from Android 11 a foreground service started while BVVR is in the background gets no microphone/camera access, and Android 14+ refuses to start such a service from the background at all. 1.0.5 does not bypass this; it uses the allowed pattern:
- When you switch on **Auto start** (or **Start when charging**) on a visible settings screen, BVVR starts its recording service right away in an idle **armed** state: a foreground service of type `microphone` (audio) or `camera|microphone` (video) with a silent, low-priority "Auto record armed — Next at HH:MM" notification. While armed and idle it holds **no microphone, no open camera and no wake lock** (video: no CameraX use cases are bound until a recording starts; the camera is unbound again after every recording when no camera screen is showing).
- Because it was started from the foreground it keeps while-in-use access. When the alarm fires, the receiver hands the start to the running service in-process (no new service start, no repeated `startForeground`) and it records directly — app closed, screen off, Doze. Auto stop stops it and the service returns to armed.
- If the armed service is not running (reboot, app update, force-stop, killed by the system/OEM battery saver), Android 11+ cannot start recording in the background: BVVR posts a clear notification (**Start** to record now / tap to re-arm) instead of pretending. Opening BVVR or a settings screen re-arms automatically. On Android 8–10 the service is re-armed / started directly.
- Clear failure notifications: not armed, microphone/camera permission missing, microphone busy (audio and video share it — one recording at a time), camera in use / unavailable (video, incl. a 15 s start timeout), storage low, start blocked by Android.

### Auto record options (separate for Audio and Video, Settings → Auto record)
| Option (key) | Real behaviour |
|---|---|
| Start after phone restart (`autoRecBootStart`) | Android 8–10: starts recording after boot. Android 11+: Android does not allow it (14+ forbids mic/camera services from `BOOT_COMPLETED`), so a notification with **Start** is posted. |
| Keep CPU awake while recording (`autoRecServiceWakeLock`) | Partial wake lock only while a recording runs (2 h timeout, refreshed hourly); released when it stops. Never while armed/idle. |
| Resume on system events (`autoRecStartOnSystemEvents`) | After boot, app update, time or time-zone change: if Auto start and Auto stop are both on and the window is in progress (start passed, its stop not reached), auto-start. Records directly when armed (e.g. clock change) or on Android ≤10; otherwise the Start notification. |
| Start when charging (`autoRecPowerStart`) | Starts when the charger is connected. Charger broadcasts only reach a running app on Android 8+, so this keeps auto record armed. |
| Stop when unplugged (`autoRecPowerStop`) | Stops and saves when the charger is disconnected (while BVVR's service runs). |
| Open BVVR when auto record starts (`launchActivityOnAutoRecStart`) | Brings BVVR forward if it is already visible; otherwise Android blocks background activity starts, so a high-priority tap-to-open notification is shown. |
| Continuous recording (`continuousRecording`) + segment 15/30/60 min | Saves a new file every segment and keeps going in the same armed service; restarts after a recoverable recorder/camera error (max 3 per 10 min); not restarted after a manual/Auto stop, low storage or camera taken by another app. There is a short gap (well under a second for audio, about a second for video) at each split. |

New permission: `WAKE_LOCK` (normal). No existing setting, schedule, file or database row changes; Room stays at version 2 with no destructive migration.

### Tested / Not tested (1.0.5)
**Tested (build machine, no device):**
- Signed release build (Kotlin, KSP/Room, R8 minify + resource shrinking); `apksigner verify` OK, certificate SHA-1 18:7F:86:19:A8:B5:41:C2:50:6C:BD:66:56:B6:AE:E1:8F:33:BD:1D (same key as 1.0.0–1.0.4).
- `testReleaseUnitTest`: 61 tests, 0 failures — new `AutoRecTest` (Auto record prefs defaults/round trip/keys, arm policy, start path per Android version, background-arm rule, segment choices/rotation, storage guard, restart limiter, `ScheduleMath.previous` and `isInWindow` incl. overnight and weekday windows), `VideoSettingsTest`, and all 1.0.4 tests (schedule math, persistence, video data, format).
- `lintRelease`: 0 errors (113 warnings: dependency versions, unused legacy strings, layout hints; none blocking).
- Room stays at version 2; no new migration and no destructive fallback.

**Not tested on a device or emulator:** everything at runtime — armed-service retention of mic/camera access on Android 11/14/15/16, scheduled starts with the app closed / screen off / Doze, OEM battery savers killing the armed service, boot / update / clock-change behaviour, charger start/stop, continuous segment rotation and error restart, wake lock, camera-in-use and low-storage notifications, the new widget, torch, aspect/orientation output, details swipe, and the new settings section's look in light/dark.

Release: `release/1.0.5/BVVR-1.0.5.apk`, checksum in `release/1.0.5/SHA256SUMS.txt`.

## 1.0.6 (2026-12-14)

### Fix: chosen video quality ignored (Auto record and everywhere else)
- **Root cause:** the CameraX `QualitySelector` fell back with `lowerQualityOrHigherThan(Quality.SD)`, and the
  Recorder only knew the qualities in the phone's camcorder profiles. On phones without a 480p profile the
  chosen SD (and any other unsupported choice) silently became **HD 720p**, at the device's default bitrate
  (~17 Mbps, ~125 MB per minute). This hit Auto record, the widget and the camera screen alike.
- Recorder now uses `VIDEO_CAPABILITIES_SOURCE_CODEC_CAPABILITIES`, so SD 480p can be recorded when the
  camera and encoder support it even without a camcorder profile.
- Fallback is relative to the chosen quality: chosen → nearest lower → nearest higher.
- Per-quality target video bitrate: SD 2 Mbps, HD 5 Mbps, FHD 10 Mbps (≈15 / 38 / 75 MB per minute).
- A long-running (armed) video service now re-reads the saved Video settings before every start and when the
  camera screen opens, so the Settings page, the camera page and Auto record always use the same defaults.
  A torch toggled on the camera screen is kept for that session.

### Audio format
- `RecordingService.kt`: M4A (MPEG-4 container, AAC encoder), **mono, 24 kHz, 48 kbps**
  (≈21.6 MB per hour, was ≈57.6 MB per hour at 44.1 kHz / 128 kbps). Speech stays clear.
- Older recordings (44.1 kHz / 128 kbps) are untouched and play as before; storage, names, database unchanged.

### Hide App Icon (Profile → Privacy)
- ON disables the launcher activity-alias `.ui.LauncherAlias` with `PackageManager.setComponentEnabledSetting`
  (`DONT_KILL_APP`); OFF re-enables it. MainActivity, services, schedules, widgets and data are not touched.
- No new permission, notification or widget. BVVR stays reachable from **Android Settings → Apps → BVVR → Open**
  (MainActivity has a `CATEGORY_INFO` entry) and via the App info "app settings" entry.
- Note: Android 10+ launchers may show a placeholder icon that opens App info for apps without a launcher
  entry; some launchers (Xiaomi/HyperOS) take a few seconds or a launcher restart to refresh.

### Tested / Not tested (1.0.6)
- Unit tests (JVM): quality fallback order, per-quality bitrate, audio format constants and file size per hour,
  Hide App Icon state mapping for both ON and OFF, plus all earlier suites.
- Built, R8-minified and signed with the BVVR release key (same certificate as 1.0.0–1.0.5, installs as an update).
- Not tested on a physical device here: real 480p output on your phone, launcher icon refresh timing.


## 1.0.7 (2026-12-14)

Notification privacy controls in Profile → Privacy, below Hide App Icon (three MaterialSwitch rows, saved in `bvvr_prefs`):

- **Hide Audio Notifications** (`notif_hide_audio`): audio Auto record started / failure alerts, the audio recording, armed and playback notifications.
- **Hide Video Notifications** (`notif_hide_video`): video Auto record started / failure alerts, the video recording and armed notifications.
- **Hide All Other Notifications** (`notif_hide_other`): every remaining notification (the "re-arm Auto record" reminder; new notifications default to this group).

One central policy, `notify/NotificationPrivacy.kt`, decides for every notification: **show**, **suppress** (regular notifications are not posted and already-shown ones are cancelled at once and on app start) or **minimise**. Foreground-service notifications for the microphone, camera and media playback are required by Android while those services run, so they are never removed: with their group hidden they switch to a silent, minimum-importance "BVVR · Running" notification on a private channel, with no timer, file name, camera details or buttons, hidden on the lock screen and without a badge. Android's own microphone / camera privacy indicator cannot be hidden by apps. Recording, Auto record scheduling and service lifecycles are unchanged; all toggles default to off, so 1.0.6 behaviour is kept until changed.

Tests: `NotificationPrivacyTest` covers all 8 toggle combinations for every notification, persistence across restarts and upgrade defaults. All 77 unit tests pass; `lintRelease` reports 0 errors.

## 1.0.8 (2026-12-14)

Goal: with a Profile → Privacy switch ON, BVVR posts **no** notification and **no** toast of that kind at all. Switches (unchanged keys in `bvvr_prefs`, default OFF, read at post time so changes apply immediately): **Hide Audio Notifications**, **Hide Video Notifications**, **Hide Other Notifications**.

- **One gate** (`notify/NotificationPrivacy.kt`, `NotifKind` × `NotifEvent`): every non-mandatory `notify()` goes through `NotificationPrivacy.post`, every recording foreground notification through `decorate`, every background / recording toast through `NotificationPrivacy.toast`. A hidden notification is not posted (and a showing one is cancelled). Audio / Video switches cover their recorder's notifications and toasts; Auto record / scheduler messages (armed, started, scheduled, failure) are hidden by their media switch **or** Hide Other; the re-arm reminder and scheduler toasts by Hide Other.
- **No idle armed service when hidden.** The "Audio / Video auto record armed — Next at …" foreground service only runs while its notification is allowed. With the switch ON it is stopped at once, and the schedule's auto start becomes an exact alarm clock (`setAlarmClock`, needs "Alarms & reminders" / `canScheduleExactAlarms`) that opens the invisible Auto record screen at the start time; BVVR is then visible, so the microphone / camera service is started only when recording really begins. Without exact-alarm access the broadcast alarm is used, and where Android forbids a background microphone / camera start (Android 11+, app not visible) the start fails gracefully — with a failure notification only when its switches are OFF. Boot / package-replaced / time-change rescheduling is unchanged.
- **Mandatory notification only while recording.** Android requires a visible foreground notification while the microphone / camera records (`startForeground`, types microphone / camera|microphone declared for Android 14+). BVVR never bypasses it: with the switch ON it is one silent minimal "BVVR" notification on the recorder's own id, and only for the duration of the recording. The playback service and its notification are not started while Hide Audio is ON (playback runs in the app).
- **Duplicates fixed.** Stable ids per type (`NotifIds`); armed and recording share the service's single foreground id and updates reuse it; no "Auto record started" notification next to the recording notification; stale notifications are cancelled on state changes and app start; repeated arm requests are debounced; all channels are created once, centrally. The two identical "BVVR · Running" notifications of 1.0.7 (the minimised audio + video armed services, auto-grouped by Android under a "BVVR" summary) no longer exist.


Tests (1.0.8): `NotificationGateRobolectricTest` (Robolectric 4.16, run on SDK 34, 35 and 36) covers all 8 switch combinations × every notification type (armed, recording, started, failure, scheduled, duplicate, playback, re-arm), the mandatory recording-FGS exception, toast gating, live switch changes, persistence across a recreated context, channels created once, and BOOT_COMPLETED / MY_PACKAGE_REPLACED rescheduling (alarm clock when hidden, broadcast alarm when shown or without exact-alarm access, never duplicated). SDK 35+ Robolectric jars need a Java 21 test JVM. 124 unit tests pass. Not covered: real devices / emulators (reboot, Android 14–16 background-start behaviour, OEM auto-grouping).

## 1.0.9 (2026-12-14) — auto record with hidden notifications

Bug (1.0.8): with Hide Audio / Hide Video (or Hide Other) ON, scheduled auto record never started on Android 14–16.

Root cause: 1.0.8 stopped the idle armed foreground service when its notification was hidden and woke the schedule with `setAlarmClock()` whose operation was an **activity** PendingIntent (invisible Auto record screen). Android delivers every alarm operation with background activity launches denied (`AlarmManagerService` → `mActivityOptsRestrictBal` / `mOptsWithFgsForAlarmClock.setPendingIntentBackgroundActivityLaunchAllowed(false)`, since Android 13 and back-ported), and BVVR as creator (targetSdk 35) grants no privileges and is not visible — so the screen never opened ("Background activity launch blocked"). Even if it had, without `showWhenLocked` it would only resume after unlock and then be skipped by the 2-minute lateness check. The broadcast fallback reached `StartPath.NOTIFY`, whose notification the gate suppressed — a silent failure.

Fix:
- **The armed service always runs while Auto record is enabled** (it is the only legal way Android 11–16 let an app start the microphone / camera later from the background). With its switch ON its notification is the minimal private form: `bvvr_private` channel, IMPORTANCE_MIN (silent, no status-bar icon, collapsed, no badge), VISIBILITY_SECRET on the lock screen, no actions, on the service's single foreground id. The gate now treats ARMED like RECORDING (mandatory → minimise, never suppress).
- **Start alarm is always the exact broadcast alarm** handled in process by the armed service (as with switches OFF). The 1.0.8 alarm clock is only cancelled (cleans up upgraded installs and its status-bar alarm icon).
- **Zero visible notifications:** Profile → Privacy → "For zero notifications" opens Android's notification settings for BVVR. With BVVR notifications off (POST_NOTIFICATIONS denied) Android shows no foreground-service notification in the shade, and recording / auto record still work. BVVR no longer asks for the notification permission for a kind whose notifications are hidden, and the home "Allow notifications" card is not shown when both recorders' notifications are hidden.
- **Optional "Display over other apps"** (Profile → Privacy): when the armed service is missing on Android 11+ (killed, reboot, update), BVVR opens its invisible Auto record screen from the background (SYSTEM_ALERT_WINDOW exemption, with a 1×1 transparent overlay for the Android 15+ visible-window rules) and re-arms / starts silently. Without it, the (gated) re-arm notification is used as in 1.0.8 — with the switch ON, opening BVVR once re-arms.
- Failed automatic starts are logged with tag `BVVR-Auto` (`adb logcat -s BVVR-Auto`); failure notifications still obey the gate.
