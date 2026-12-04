# Roventure

A Forza Horizon-style road exploration app for Android. Every road near you is drawn in **grey**, and each stretch you drive turns **glowing white**. The HUD shows what percentage of the roads in view you've discovered.

## Features
- Dark game-style map (OpenStreetMap + CARTO dark tiles, no API keys)
- Real road network downloaded on the fly from OpenStreetMap (Overpass API) in ~2 km tiles, cached offline in SQLite
- GPS map-matching: interpolates between fixes, snaps to roads within the GPS accuracy, and checks direction of travel so cross streets at junctions aren't counted by mistake
- Roads are split into ≤30 m pieces, so long roads fill in gradually as you drive
- If you drive into an area before its roads finish downloading, your last ~15 minutes of track are re-matched once the data arrives
- Background tracking with a foreground service: keeps working with the screen off, with a Stop button in the notification
- "NEW ROAD +120 m" pop-ups, a % discovered for the area in view, total km discovered, and km this drive
- Scroll anywhere and zoom in to preview the roads there
- Speedometer with all-time and per-ride top speed (separate records for car and motorcycle)
- **Motorcycle mode** (menu ⋮): live lean-angle gauge for a handlebar-mounted phone, with max lean left/right records

## Motorcycle lean angle
A plain tilt sensor reads about 0° in a corner, because in a balanced turn the cornering force cancels the tilt. Roventure instead integrates the **gyroscope** roll rate and continuously corrects it with the physics of a balanced turn, `tan(lean) = speed × turn rate / g`, using GPS speed and the gyro's turn rate. When you're stopped it uses gravity instead, which is accurate there.

1. Mount the phone firmly (any orientation: portrait, landscape, flat on the tank).
2. Menu ⋮ → Motorcycle mode. Sit on the bike, hold it upright and still, and let it calibrate (2 s). Long-press the gauge to recalibrate.
3. If left and right are swapped, use Menu → Flip lean direction.

Records only count above 20 km/h and when a lean is held for 0.5 s. Top speed needs two consecutive accurate GPS readings, so GPS glitches don't count. The gauge shows white marks for your all-time best and orange for this ride. Phones without a gyroscope fall back to a GPS-only estimate. The screen stays on while tracking.

## Get the APK (no computer needed)
1. Create a new GitHub repository and upload the contents of this folder (keep the `.github` folder).
2. GitHub Actions builds the app automatically (Actions tab, about 5 minutes).
3. Open **Releases** on your phone, download `RoadDiscover.apk` and install it (allow "Install unknown apps" for your browser).

## Or build locally
Open the folder in Android Studio (Ladybug or newer) and press Run, or from a terminal:
```
./gradlew assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

## Using it
1. Allow precise location (and notifications, on Android 13+).
2. Tap the orange ▶ button and drive. Tap ■ (or Stop in the notification) to finish.
3. Tip: set battery usage for Roventure to "Unrestricted" so long drives aren't interrupted.

## Project layout
| File | What it does |
|---|---|
| `MainActivity.kt` | Map, HUD, buttons, permissions |
| `TrackingService.kt` | Foreground GPS service |
| `RoadRepo.kt` | Shared state: loading/downloading road cells, applying GPS fixes |
| `Matcher.kt` | Snaps GPS track to road segments |
| `LeanEstimator.kt` | Lean-angle maths (gyro + turn physics) |
| `LeanSensor.kt` | Motion sensors, calibration |
| `RideStats.kt` | Live speed/lean and records |
| `LeanGaugeView.kt` | Lean gauge |
| `RoadOverlay.kt` | Draws grey/white roads |
| `RoadDatabase.kt` | SQLite storage of roads and progress |
| `Overpass.kt` | Downloads OSM roads |

Map data © OpenStreetMap contributors. Tiles © CARTO.
