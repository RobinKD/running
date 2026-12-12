# Development notes

## Branches, test builds and releases

- `main` holds released code. Work happens on other branches (for example `claude/dev`) and reaches `main` through a pull request.
- **Test build:** on GitHub, go to **Actions → Build APK → Run workflow** and pick a branch. The APK is published as the **Development build** pre-release, so you can install it from the Releases page on your phone. It installs as a separate app, **Running Dev** (purple icon), with its own data, next to the stable app. It never updates itself, and the stable app never offers it as an update.
- **Release:** create a tag starting with `v`, either on GitHub (**Releases → Draft a new release → Choose a tag → `v0.2.0` → Publish**) or with git. The **Release** workflow builds the signed APK and attaches it as `running-0.2.0.apk`. The tag sets the app version and the Android version code (1.2.3 → 10203), so each release needs a higher number.

### Release text

The release text is what installed apps show in their "Update available" dialog. It comes from:

1. **A release created on the GitHub website:** the description you type is kept.
2. **A tag pushed with git:** the annotated tag message, written with `git tag -a v0.2.0 -m "…"` or `git tag -a v0.2.0` (which opens an editor).
3. Otherwise, GitHub generates notes from the commits.

Markdown works. The app shows it as plain text, with bullets kept and formatting marks removed.

### Signing

Release and test builds are signed with your key, stored as GitHub Actions secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`. Android only installs an update signed with the same key, so keep a private copy of the keystore. Builds made on your computer without these variables use Android Studio's debug key.

### Building locally

Open the project in Android Studio, or run `./gradlew assembleDebug`. Local builds don't know which GitHub repo to check, so their update check is off.

## How it works

### GPS filtering (`tracking/GpsFilter.kt`)

GPS positions wander by several metres even when you stand still. Adding up raw positions inflates distance a lot on short or slow activities: +200% on a short walk in simulation. Running does two things:

- **Kalman filter:** each position is weighted by its reported accuracy, using a constant-velocity model, so noise averages out.
- **Doppler speed:** the speed the GPS chip measures (`Location.speed`) is far more precise than speed worked out from positions. Running uses it as a velocity measurement and to detect standing still. While you're stopped, no distance is added and no points are stored.

Simulated results, with realistic noise and 20 runs averaged per scenario:

| Scenario | True distance | Old filter (2 m rule) | Current |
|---|---|---|---|
| Standing 10 min | 0 m | 1,653 m | 14 m |
| Short walk | 248 m | +202% | +3% |
| Short run | 798 m | +47% | 0% |
| 10 km run with a stop | 9.9 km | +31% | +1% |

Fixes less accurate than the **GPS accuracy filter** setting (default 25 m) are ignored, as are positions wildly inconsistent with the expected one (outliers). After a manual pause the filter restarts, and no distance is counted across the pause.

### Auto-pause

With auto-pause on, the timer stops after 5 s of standing still (as detected by the GPS) and restarts as soon as you move.

### Import and export

- **Import** (Activities → Import GPX/TCX): accepts GPX (most apps), TCX (Garmin, TrainingPeaks) and ZIPs of them, including the **Export all** backup. You can also share or "Open with" a file from other apps. Activities already present, matched by start time, are skipped. Routes without timestamps can't be imported.
- **Export:** one activity as GPX or TCX through the share sheet, or **Export all** as a ZIP of GPX files saved wherever you choose.

### Logs

Settings → **Log** shows what the app did: recording events, GPS problems, saves, imports, update checks and errors. **Share** exports it with device info. Crashes and recordings interrupted by Android are reported at the next launch. The log keeps about 1 MB.

What the GPS messages mean:
- **"Fix back after N s without any location update":** the phone stopped sending positions for a while, usually because of battery saving with the screen off.
- **"Ignoring fixes far from the expected position":** outliers, which are ignored.
- **"Accuracy too low":** weak signal, for example indoors, under trees or between tall buildings.

## Code map

| File | What it does |
|---|---|
| `tracking/TrackingService.kt` | Foreground service, GPS updates, notification, voice coach |
| `tracking/TrackingSession.kt` | Live state, auto-pause, distance and elevation |
| `tracking/GpsFilter.kt` | Kalman filter and standing-still detection |
| `tracking/VoiceCoach.kt` | Spoken updates (text-to-speech) |
| `settings/Settings.kt` | User settings, saved in SharedPreferences |
| `stats/Stats.kt` | Distance, elevation gain, splits, best efforts |
| `data/ActivityStore.kt` | Activities saved as JSON in app storage; export |
| `data/Gpx.kt`, `data/Tcx.kt` | GPX and TCX writers |
| `data/TrackImport.kt`, `data/Importer.kt` | GPX/TCX/ZIP import |
| `ui/Fmt.kt` | Unit-aware formatting (metric/imperial, adaptive units) |
| `ui/Charts.kt` | Line chart with axes and grid |
| `ui/Location.kt` | "Turn on location" prompt, GPS status before starting |
| `ui/*Screen.kt` | Record, Activities, Activity detail, Settings, Log |
| `update/*` | GitHub release check, download and install |
| `log/AppLog.kt` | On-device log, crash capture, log export |

## Screenshots for the README

Put phone screenshots in `docs/screenshots/` named `record.png`, `activity.png`, `activities.png` and `settings.png`. The README shows them automatically.
