# Running — offline GPS activity tracker for Android

Records runs, rides and walks with Strava-style stats. No account, no server, and no data leaves the phone.

## Features (v0.1)

- Live recording in a foreground service, so it keeps working with the screen off
- Live stats: time, distance, current and average pace (or speed for rides), elevation gain, GPS accuracy
- Pause and resume, with no distance counted across pauses
- GPS filtering: drops inaccurate fixes, standing-still jitter and impossible jumps
- Activity detail: route drawing, elevation profile, per-km splits with pace bars, moving vs elapsed time
- Best efforts (400 m, 1K, 1 mile, 5K, 10K, half, marathon; for rides 10K to 100K)
- Weekly, monthly and all-time totals, plus personal records
- Import and export in GPX and TCX formats (see below)

Android 8.0+ (minSdk 26). Metric units.

## Get an APK

### Option A: GitHub (no install needed)
1. Create a GitHub repo and push this folder to it.
2. The **Build APK** workflow runs automatically. In the repo, open **Actions → latest run → Artifacts** and download `running-debug-apk`.
3. Unzip it to get `app-debug.apk`.

### Option B: Android Studio
Open the folder in Android Studio, let it sync, then use **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
From a terminal: `./gradlew assembleDebug` (output: `app/build/outputs/apk/debug/app-debug.apk`).

## Install on the phone
1. Copy the APK to the phone, or download it there directly from GitHub.
2. Open it. Android asks you to allow "Install unknown apps" for your browser or file manager. Allow it, then install.
3. On first Start, grant **Precise** location and notifications.
4. On Samsung, Xiaomi or Huawei phones, set Running's battery usage to **Unrestricted**. Otherwise recording may stop when the screen is off.

## Import and export

**Import** (Activities tab → **Import GPX/TCX**, pick one or several files):
- GPX from Strava, Garmin, Komoot, Coros, Suunto and most other apps
- TCX from Garmin Connect and TrainingPeaks
- ZIP files containing GPX/TCX files, including the backup made by **Export all**

You can also share a GPX or TCX file to Running from another app, or open it with Running from a file manager.

The activity type (run, ride or walk) is read from the file. If the file doesn't say, Running guesses from the average speed. Activities already in the app, matched by start time, are skipped, so importing the same file twice is harmless. Planned routes without timestamps can't be imported, since there's no time data to compute stats from.

**Export:**
- One activity: open it, tap **Export**, and choose **GPX** (works almost everywhere) or **TCX** (Garmin Connect, TrainingPeaks). The share sheet then lets you send or save it.
- Everything: Activities tab → **Export all** saves a ZIP of every activity as GPX wherever you choose, such as your phone storage or Google Drive. It's also a full backup: import the ZIP to restore it, for example on a new phone.

## Updates from GitHub Releases

When Running starts, it checks your repo's latest GitHub Release. If that version is newer, it offers to download and install it. It never asks during a recording. There's also a **Check for updates** button at the bottom of the Record screen.

**To publish a new version**, create a tag starting with `v`. You can do this from GitHub's web page (**Releases → Draft a new release → Choose a tag → type `v0.2.0` → Publish**), or from a terminal:
```
git tag v0.2.0
git push origin v0.2.0
```
The **Release** workflow builds the APK and attaches it to the release as `running-0.2.0.apk`. The tag sets the version shown in the app and the Android version code (1.2.3 → 10203), so always use a higher number than the last release.

If you create the release from the web page, the workflow attaches the APK a few minutes after you publish.

Notes:
- **The repo must be public.** The app reads releases without logging in.
- **Signing.** Every build is signed with `app/running.keystore`, which is in the repo, so updates install over each other and your activities stay. Keep this file; if you lose it, you'll have to uninstall the app and reinstall it, which deletes your activities. Anyone with access to the repo can also sign APKs with it. That's fine for a personal app, but switch to a key stored in GitHub Secrets before you distribute Running widely.
- **Older APKs.** If you installed an APK built before this change, it was signed with a different key. Uninstall it once, then install a release.
- The first time you update, Android asks you to allow Running to "install unknown apps". Allow it, return to Running and tap **Install**.
- Builds made on your computer don't know which repo to check, so their update check is turned off. Builds made on GitHub fill this in automatically.

## Logs and troubleshooting (on the phone)

- **Log tab:** a timestamped list of what the app did, such as recording start, pause and finish, GPS problems, saves, exports, update checks and errors. Warnings are coloured and errors are red, and **Problems only** hides everything else. The newest entries are at the bottom.
- **Share:** exports the log, with your phone model and Android version, as a text file that you can email, message or save.
- **Crashes:** if Running crashes, the error details are saved. On the next launch a dialog offers to view or share them.
- **Interrupted recordings:** if Android closed Running during a recording, the next launch tells you so. The fix is usually setting battery usage to "Unrestricted".
- **GPS diagnostics** (on the recording screen, tap **Show**) lists fixes received, fixes kept, fixes rejected and why, the time since the last fix, and the longest gap.

What the GPS messages mean:
- **"Fix back after N s without any location update"**: the phone stopped sending positions for a while, usually because of battery saving with the screen off.
- **"Rejected jump of N m"**: the GPS reported an impossible position, which was ignored.
- **"Accuracy too low"**: weak signal, for example indoors, under trees or between tall buildings.

The log stays on the phone and keeps about 1 MB, deleting the oldest entries as it fills up.

## Code map

| File | What it does |
|---|---|
| `tracking/TrackingService.kt` | Foreground service, GPS updates (1 s), notification |
| `tracking/TrackingSession.kt` | Live state, GPS filtering, live distance, pace and elevation |
| `stats/Stats.kt` | Distance (haversine), elevation gain (smoothing and hysteresis), splits, best efforts |
| `data/ActivityStore.kt` | Saves activities as JSON in app storage |
| `data/Gpx.kt`, `data/Tcx.kt` | GPX and TCX export |
| `data/TrackImport.kt` | GPX/TCX/ZIP parser |
| `data/Importer.kt` | Runs imports from the file picker or shared files |
| `ui/*` | Jetpack Compose screens: Record, Activities, Detail |
| `update/Updates.kt` | GitHub release check, APK download and install |
| `update/UpdateDialog.kt` | "Update available" dialog |
| `log/AppLog.kt` | On-device log file, crash capture, log export |
| `ui/LogScreen.kt` | Log viewer, share and clear, crash and interruption notice |
| `RunningApplication.kt` | Sets up logging and the crash handler at startup |

## Ideas for next versions
- Autosave the in-progress track to disk, so a killed app doesn't lose the recording
- Map background (MapLibre with OpenStreetMap tiles)
- Barometer-based elevation on phones that have one
- Grade-adjusted pace and pace-based training load
- Auto-pause, audio cues every km, miles option
