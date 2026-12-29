# HeptaColors Android (Java / Android Studio)

Full-screen native Android Studio port of [McDaniel5/HeptaColors](https://github.com/McDaniel5/HeptaColors), written in **Java** with offline-first SQLite storage reusing the existing **`hepta_colors.db`** schema (`platform = 'android'`).

## What's Included

- **HeptaColors visual style & rotated background**: 90°-rotated cosmic starfield (`blue_space_rotated.jpg`) sized for portrait screens, original logo (`logo_bgrm_edit.png`), `#27272a99` frosted panels, `#3f3f46` borders, `#00ffe1` / `#1ed484` accents, and all 9 original `.wav` sound effects in `app/src/main/res/raw/`.
- **Dual Navigation Bars**:
  - **Top navbar** (`include_topbar.xml`): Hepta Colors logo + title on the left; **Profile**, **Controls**, and **Sign In / Logout** on the right (no code browser shortcut).
  - **Bottom always-shown navbar** (`include_bottomnav.xml`): **Play**, **Leaderboards**, and **My Scores** tabs with a rounded pill highlight behind the active icon.
- **Full-screen edge-to-edge canvas** (`FullScreenGameView.java`): uses sticky immersive mode (`WindowInsetsControllerCompat`) so the animated RGB plasma canvas and black polygon trail fill 100% of the Android screen regardless of aspect ratio or cutout.
- **All 3 game modes**:
  - **Zen Mode** (3 to 9 sides, 180s timer, green parking square win condition, `score = timeLeft * 2`)
  - **Arcade Mode** (Level 1 Heptagon + green dot + alternating hazards; Level 2 Pentagon + green dot + 4-wall hazards; Level 3 Triangle + 4-wall hazards; hold-to-charge launch, 10 lives, 120s timer, `score = lives * 5 + timeLeft * 2`)
  - **Competitive Mode (Always Online)**: 1v1 rooms created or joined with a 6-digit code via WebSocket `/ws/competitive` matching `backends/server.js`.
- **Shared `hepta_colors.db` schema (`platform = 'android'`)**:
  - Uses the same `users`, `levels`, and `scores` tables (`CHECK(platform IN ('webapp', 'android'))`) as `backends/config/database.js` (`HeptaColorsDbHelper.java`).
  - Inserts and queries strictly with `platform = 'android'` so Android scores stay separated from desktop webapp scores while sharing the exact same database file.
  - Works offline for Zen and Arcade modes as a guest or signed-in local user; unsynced scores (`synced = 0`) can be flushed to `POST /api/scores` from the **Profile** screen.
- **Mobile Controls**:
  - Swipe steering anywhere on the full-screen canvas
  - Optional Tilt (Accelerometer) steering toggle inside the Pause menu
  - Optional on-screen D-pad overlay toggle inside the Pause menu
  - Touch-and-hold on the canvas to charge Arcade/Competitive launch
  - On-canvas Pause button and Camera PNG Snapshot with black-silhouette player cutout (saved to `Pictures/HeptaColors`)

## How to Open in Android Studio

1. Open **Android Studio** (2026.2+ with bundled **Java 25** Embedded JDK, or any Studio supporting **Gradle 9.6.0 / AGP 9.4.0**).
2. Choose **File → Open** and select this `android_app` folder (or the extracted ZIP folder).
3. If prompted for a Gradle JDK, select **Use Embedded JDK (`jbr`)**.
4. Wait for Gradle Sync to finish (**Gradle 9.6.0**, **AGP 9.4.0**, **compileSdk 35**, **minSdk 24**).
5. Connect an Android device (API 24+) or start an Emulator and click **Run**.

## Connecting to Your Node.js Backend

1. Start your backend server (`node server.js` on port `3001`).
2. In the app, go to **Profile → Server URL**.
   - On Android Emulator: `https://10.0.2.2:3001`
   - On physical phone (same Wi-Fi): `https://192.168.1.103:3001` (or your PC's LAN IP)
3. Enable **"Trust local self-signed dev cert"** if you are using the repo's `backends/certs/cert.pem` self-signed HTTPS certificate.
4. Sign in or register to play online **Competitive Mode** rooms and tap **Sync Offline Scores**.
