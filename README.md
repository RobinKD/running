# Running

A simple, private GPS tracker for runs, rides and walks, with Strava-style stats.
No account, no ads, no server: your activities stay on your phone.

- Live time, distance, pace or speed, elevation and cadence, with voice updates if you want them
- Accurate distance even on short or slow outings: GPS filtering plus the phone's step counter, so standing still adds nothing
- Your route on an OpenStreetMap map, live while recording and full screen afterwards
- Charts for pace, grade-adjusted pace, speed, elevation, grade, cadence and stride; splits and best efforts
- Progress: weekly, monthly and yearly totals, streaks, best efforts over time
- Fitness from pace alone: training load, Fitness/Fatigue/Form, VO2max estimate and race predictions
- Friends: add each other with a QR code, send activity stats through any messaging app or phone to phone, leaderboard and side-by-side progress
- Optional Health Connect: heart rate from your watch (chart, zones), calories from your weight, a sleep & HRV recovery check, and saving activities to Health Connect
- Import and export GPX/TCX (Strava, Garmin, Komoot…), plus a full backup in one ZIP
- Import workouts other apps saved in Health Connect (Samsung Health, Fitbit, Garmin Connect…), with their route when they have one
- Metric or imperial, light or dark, auto-pause, keep screen on

## Screenshots

| Recording | Activity | Progress | Settings |
|---|---|---|---|
| <img src="docs/screenshots/record.png" width="200"> | <img src="docs/screenshots/activity.png" width="200"> | <img src="docs/screenshots/progress.png" width="200"> | <img src="docs/screenshots/settings.png" width="200"> |

## Install

Running is for Android 8.0 or newer.

1. On your phone, open the **[latest release](https://github.com/RobinKD/running/releases/latest)** and tap the `running-….apk` file.
2. Open the download. If Android asks, allow your browser to "install unknown apps", then tap **Install**.
3. Open Running, tap **Start**, and allow **precise** location, notifications and physical activity (for the step counter).
4. On Samsung, Xiaomi, Huawei and similar phones, go to **Settings → Battery optimisation** in the app and set Running to **Unrestricted**. Otherwise the phone may stop the recording when the screen is off.

Running checks for new versions when it starts and offers to install them. You can turn this off in Settings.

---

Building, releasing and how the app works: see [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).
