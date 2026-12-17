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

## Keeping libraries up to date

Every test build (Actions → Build APK) starts with a *Check for library updates* step that lists the version in use next to the latest stable one. You can also run it yourself: `bash scripts/check-updates.sh`. Bump versions in `app/build.gradle.kts`, `build.gradle.kts`, `gradle/wrapper/gradle-wrapper.properties` and the workflow `uses:` lines, then run a test build. AndroidX libraries sometimes need a newer `compileSdk`; that's safe to raise, since `minSdk` decides which phones can install the app and `targetSdk` its behaviour.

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

**Distance while moving** comes from the GPS chip's own speed, integrated over time (speed × seconds between fixes, averaging consecutive readings). It doesn't come from adding up the smoothed positions, because smoothing cuts corners: in simulation, -0.6% on a city grid at 1 s intervals and -3.6% at 5 s, versus about -0.9% either way with speed integration. Positions are only used across gaps longer than 5 s, or when the chip reports no speed. All distances use the WGS84 ellipsoid rather than a sphere; a sphere makes east-west distances about 0.3% too short at European latitudes.

Fixes less accurate than the **GPS accuracy filter** setting (default 25 m) are ignored, as are positions wildly inconsistent with the expected one (outliers). After a manual pause the filter restarts, and no distance is counted across the pause.

### Step counter (runs and walks)

The phone's hardware step counter (needs the "physical activity" permission) is combined with GPS:

- **No steps for 4 s:** you're standing still. No distance is added, however much the GPS drifts. This removes the ±15 m wandering that used to add distance while the phone sat still.
- **Stepping with a good fix** (accuracy ≤ 20 m): GPS distance is used. The stride length is learned from stretches with a precise fix (≤ 12 m, at least 40 m and 30 steps), separately for the **running and walking gaits**, told apart by cadence: running at 140 steps/min or more, walking at 125 or less, with anything in between ignored. Walking breaks during a run therefore teach the walking stride, not the running one. Once a gait has 3 samples, samples more than 30% away from its stride are rejected.
- **Stepping with a weak or missing fix:** steps × the learned stride for the current gait (from the live cadence). Track points are still stored every 3 s (best known position plus step distance), so charts and the map keep working. Indoors or on a treadmill, steps alone give the distance.

Each track point stores the cumulative distance and step count measured live, so saved stats, charts, splits and TCX export use the combined distance. Rides and phones without a step counter use GPS only. When the Doppler speed's own reported uncertainty is large, the "moving" threshold rises with it.

### Fitness and training load (`stats/Fitness.kt`)

Estimated from pace and terrain alone, without heart rate:

- **VO2max estimate:** Jack Daniels' VDOT from your best run efforts of 1 mile or more in the last 90 days. From it come the **threshold pace** and **race predictions** (checked against Daniels' tables: a 20:00 5K gives VDOT 49.8; VDOT 50 gives a threshold pace of 4:15/km).
- **Training load** per activity, TSS-style: hours × intensity² × 100. Intensity is the intensity-weighted (4th-power mean of 30 s), grade-adjusted (Minetti energy cost) speed divided by your threshold speed at the time. Rides use about 95% of your best 20 km speed as their threshold.
- **Fitness** is the 42-day exponentially weighted average of daily load, **Fatigue** the 7-day one, and **Form** = Fitness − Fatigue.

Activities saved by older versions get these statistics computed the first time the Progress tab opens.

### Map (`ui/Maps.kt`)

Maps use MapLibre Android with OpenFreeMap vector tiles: OpenStreetMap data, free, no API key, attribution shown on the map. The style is chosen in Settings (Liberty, Bright, Positron, or no map). The activity screen shows a static preview; tap it for a full-screen map you can pan and zoom. While recording, an optional live map follows your position; tap it for a full-screen live map with zoom and a **Follow me** button to re-centre after panning.

### Charts

Line charts: pinch to zoom on the X axis, drag horizontally to move once zoomed, tap for the values at a point, double-tap to reset. When zoomed in, the Y axis fits the visible part. Bar charts: tap a bar for its value. If the map can't load (offline), the simple drawing is shown instead. Only ARM native code is shipped, which keeps the APK at about 32 MB instead of 58 MB.

### Auto-pause

With auto-pause on, the timer stops after 5 s of standing still (as detected by the GPS) and restarts as soon as you move.

### Friends (`friends/`, `ui/FriendsUi.kt`)

There's no server: friends exchange files, or connect phone to phone.

- **Identity:** each install has a random ID (created once) and a display name. The QR code and the friend link are `running://friend?v=1&id=…&name=…`. Scanning uses Google's code scanner, which needs no camera permission; a phone camera app can also open the link.
- **Share package:** a ZIP containing `share.json` with the sender's ID and name and the **stats** of the chosen activities, never GPS routes. It's sent through the share sheet (Signal, WhatsApp, email…). Opening it in Running, or "Open received file", stores it under that friend, and the sender is added as a friend if needed.
- **No duplicates:** received activities are stored by activity ID (start time). Sending overlapping selections ("this week", then "this month") replaces rather than duplicates, and only truly new ones count as new.
- **Request:** a message with `running://request?…`. When the friend opens it, Running offers to choose and send activities back. Messaging apps don't always make custom links clickable; the message also says where to find the button.
- **Nearby:** Google Nearby Connections, point to point. One phone advertises while showing its QR code; the other scans it, then searches for exactly that ID and connects. The advertising phone accepts the incoming connection while its code is on screen. Packages go as a file payload; "Ask for theirs" sends a small request message. Needs Bluetooth, Wi-Fi and location permissions, requested when used.
- **Compare:** the leaderboard (week/month/year by distance, time or elevation, per activity type) and the friend page (weekly distance side by side, totals, Fitness curves, best efforts and VO2max) use only what friends have sent.

### Import and export

- **Import** (Activities → Import GPX/TCX): accepts GPX (most apps), TCX (Garmin, TrainingPeaks) and ZIPs of them, including the **Export all** backup. You can also share or "Open with" a file from other apps. Activities already present, matched by start time, are skipped. Routes without timestamps can't be imported. Imported tracks are measured the way the source app recorded them: every point is kept, segment or lap breaks shorter than 60 s are treated as continuous (many apps write one every kilometre), and a TCX file's own per-point distance is used when present, so the distance matches the source app.
- **Export:** one activity as GPX or TCX through the share sheet, or **Export all** as a ZIP of GPX files saved wherever you choose.

### Logs

Settings → **Log** shows what the app did: recording events, GPS problems, saves, imports, update checks and errors. **Share** exports it with device info. Crashes and recordings interrupted by Android are reported at the next launch. The log keeps about 1 MB.

What the GPS messages mean:
- **"Fix back after N s without any location update":** the phone stopped sending positions for a while, usually because of battery saving with the screen off.
- **"Ignoring fixes far from the expected position":** outliers, which are ignored.
- **"Accuracy too low":** weak signal, for example indoors, under trees or between tall buildings.

### Health Connect

`health/HealthData.kt` reads and writes Health Connect, and nothing else touches it. Each Settings switch asks only for its own permissions. Reads: heart-rate samples during an activity, max HR (6-month aggregate), resting HR, weight, sleep and HRV. Writes: an exercise session with distance, steps and calories, using `clientRecordId = running-<id>-<kind>` so saving twice updates instead of duplicating. Routes are never written. Zones use heart-rate reserve (Karvonen) when resting HR is known, otherwise % of max.

`health/HealthImport.kt` imports workouts (run, ride, walk types only) saved by other apps. Routes go through the same `TrackImport.prepare` as GPX files. Workouts without a route are saved with the other app's totals and an empty track (`ActivityStore.saveStatsOnly`). These show no map, charts or splits, and "Export all" skips them. Workouts from Running's own package are skipped, and ones overlapping an existing activity by more than half start unticked. Routes from other apps can only be read while the app is in the foreground.

## Code map

| File | What it does |
|---|---|
| `tracking/TrackingService.kt` | Foreground service, GPS updates, notification, voice coach |
| `tracking/TrackingSession.kt` | Live state, auto-pause, distance and elevation |
| `tracking/GpsFilter.kt` | Kalman filter and standing-still detection |
| `tracking/VoiceCoach.kt` | Spoken updates (text-to-speech) |
| `tracking/StepCounter.kt` | Hardware step counter |
| `stats/Analysis.kt` | Grade, grade-adjusted pace, rolling speed, cadence, stride |
| `stats/Fitness.kt` | VDOT, threshold, training load, Fitness/Fatigue/Form |
| `settings/Settings.kt` | User settings, saved in SharedPreferences |
| `stats/Stats.kt` | Distance, elevation gain, splits, best efforts |
| `data/ActivityStore.kt` | Activities saved as JSON in app storage; export |
| `data/Gpx.kt`, `data/Tcx.kt` | GPX and TCX writers |
| `data/TrackImport.kt`, `data/Importer.kt` | GPX/TCX/ZIP import |
| `ui/Fmt.kt` | Unit-aware formatting (metric/imperial, adaptive units) |
| `ui/Charts.kt` | Line and bar charts with axes and grid |
| `ui/Maps.kt` | OpenStreetMap route map (MapLibre) |
| `ui/Location.kt` | "Turn on location" prompt, GPS status before starting |
| `ui/*Screen.kt` | Record, Activities, Activity detail, Progress, Settings, Log |
| `ui/ActivityCharts.kt` | Chart picker on the activity screen |
| `update/*` | GitHub release check, download and install |
| `friends/*` | Identity, friends and their shared stats, Nearby exchange |
| `ui/FriendsUi.kt` | Friends tab, friend comparison, activity picker, Nearby screen |
| `log/AppLog.kt` | On-device log, crash capture, log export |

## Screenshots for the README

Put phone screenshots in `docs/screenshots/` named `record.png`, `activity.png`, `progress.png` and `settings.png`. The README shows them automatically.
