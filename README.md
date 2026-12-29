<p align="center">
  <img src="docs/banner.svg" alt="Trainer+, an unofficial companion app for Vitruvian strength trainers" width="100%">
</p>

<p align="center">
  <img alt="Android 8+" src="https://img.shields.io/badge/Android-8%2B-0F1115?style=flat-square&logo=android&logoColor=00E5FF">
  <a href="LICENSE"><img alt="MIT licence" src="https://img.shields.io/badge/licence-MIT-0F1115?style=flat-square&labelColor=1A1F29&color=00E5FF"></a>
  <a href="https://karmada147964.github.io/TrainerPlus/app/"><img alt="Open Trainer+ Web App" src="https://img.shields.io/badge/Web%20app-Launch-00E5FF?style=flat-square&logo=googlechrome&logoColor=0F1115"></a>
  <a href="https://karmada147964.github.io/TrainerPlus/privacy/"><img alt="Privacy policy" src="https://img.shields.io/badge/Privacy-Offline%20only-0F1115?style=flat-square&labelColor=1A1F29&color=00E5FF"></a>
</p>

<h1 align="center">Trainer+</h1>

<p align="center">
  An unofficial, offline-first workout companion for the Vitruvian V-Form and Trainer+.<br>
  Dark telemetry UI, direct Bluetooth control, custom exercises, supersets, and Just Lift. No accounts, no subscriptions, no tracking.
</p>

<p align="center">
  <a href="https://karmada147964.github.io/TrainerPlus/app/"><img alt="Launch Trainer+ Web App" src="https://img.shields.io/badge/Web%20app-Launch%20Trainer%2B-00E5FF?style=for-the-badge&logo=googlechrome&logoColor=0F1115"></a>
</p>

<p align="center">
  <a href="#features">Features</a> · <a href="#web-app">Web app</a> · <a href="#build">Build</a> · <a href="#faq">FAQ</a> · <a href="#changelog">Changelog</a> · <a href="https://karmada147964.github.io/TrainerPlus/privacy/">Privacy</a> · <a href="https://github.com/karmada147964/TrainerPlus/issues/new?template=feedback.yml">Feedback</a>
</p>

> [!NOTE]
> Trainer+ is an independent, unofficial open-source project for the Vitruvian V-Form and Trainer+.
> It is not affiliated with, made, endorsed, or supported by Vitruvian. "Vitruvian", "V-Form", and
> "Trainer+" are trademarks of their respective owners and are used only to describe hardware compatibility.
> Use at your own risk.

## Why Trainer+

| | |
|---|---|
| **Offline first & private** | Everything stays on your device. Zero cloud accounts, zero ads, zero analytics, and single-file JSON backups. |
| **Dark telemetry UI** | Obsidian and Electric Cyan interface built for low glare and readable resistance arcs, reps, and live load from the floor. |
| **Train your way** | Structured routines with supersets, custom cable or bodyweight exercises, % of 1RM loading, or quick one-off Just Lift sessions. |
| **Train together** | Up to 4 local profiles per session with rotating sets, separate 1RMs, and optional PIN protection. |
| **Android & Web** | Shared Kotlin Multiplatform UI for Android (Google Play / APK) and browsers via Web Bluetooth. |

## Features

**Training**

| Feature | What it does |
| --- | --- |
| Just Lift | Start a one-off session right from Home. Pick weight, reps, sets, rest, and training mode directly, adjust anything between sets, and finish without triggering 1RM or routine updates. |
| All trainer modes | Old School, Pump, TUT, TUT Beast, Eccentric Only, Echo (with level and eccentric load), AMRAP, and timed sets. |
| Custom exercises | Add your own cable or zero-load bodyweight exercises (rep-based or timed) to the exercise library and include them in any routine. |
| Supersets & routines | Build and save routines, add the same exercise more than once, link exercises into supersets, configure per-exercise modes/sets/reps, and reorder or group by equipment. |
| % of 1RM loading | Guided 1RM testing plus estimated 1RMs across the exercise library. Adjusting weight mid-workout gives a 4-option prompt to update your 1RM, update the routine, update both, or keep it for that session only. |
| Workout builder | Pick muscle groups and available time to generate a balanced session grouped by equipment to minimize cable switches. |
| During a workout | Automatic rest countdown with background timer and audio alerts, live resistance gauge and rep counter, mid-set weight/rep/mode adjustments, pause/resume, and screen wake lock. |
| Live heart rate | Connects to a Garmin watch broadcast or Bluetooth heart rate strap per lifter and logs it with your sets. |

**Profiles, progress & data**

| Feature | What it does |
| --- | --- |
| Local profiles | Up to 4 lifters with separate histories, 1RMs, colours, and optional 4 to 6 digit PIN lock. |
| History & analytics | Interactive muscle body map, volume and rep trends, personal records, and tappable 1RM overrides. |
| Export & import | Back up profiles, workouts, routines, custom exercises, 1RMs, and settings to a single JSON file and restore on Android or web. Also supports Project Phoenix backup import and export. |
| Experimental Old School options | Optional resistance ramp, eccentric load scaling (100 to 150%), and drop-set controls in Settings. |

## Web app

Open [karmada147964.github.io/TrainerPlus/app](https://karmada147964.github.io/TrainerPlus/app/) to run Trainer+ directly in a browser or install it to your home screen.

| Device | Browser | Trainer and heart rate |
| --- | --- | --- |
| Android, Windows, Mac, Linux | Chrome or Edge (supports **Install app**) | Yes, over Web Bluetooth |
| iPhone, iPad | **Bluefy** (free Web BLE browser) | Yes, over Web Bluetooth |
| iPhone, iPad | Safari | Simulated trainer only (Safari does not support Web Bluetooth) |
| Any | Firefox | Simulated trainer only |

**Using Bluefy on iPhone or iPad**

1. Install **Bluefy – Web BLE Browser** from the App Store.
2. Open `https://karmada147964.github.io/TrainerPlus/app/` in Bluefy and allow Bluetooth access.
3. Start a set and select your trainer (`Vee` or `Vitruvian`) from the device picker.
4. Bookmark the page in Bluefy for quick access next time.

Notes on the web app:

- Browser data stays inside that browser on that device. Use **Settings → Export and import** to move backups between devices or between web and Android.
- Reloading the page requires reconnecting Bluetooth when you start your next set.

## Build

```sh
# Android debug APK
./gradlew :app:assembleProductionDebug

# Signed Google Play App Bundle (.aab)
./gradlew :app:bundleProductionRelease -Pplay=true

# Web app (Kotlin/Wasm)
./gradlew :web-app:wasmJsBrowserDistribution
```

Modules: `:app` (Android Bluetooth bridge, storage, and packaging), `:clean-ui` (shared Compose Multiplatform UI and logic), and `:web-app` (browser Web Bluetooth host and PWA shell).

## FAQ

**Where are the training modes (Echo, Eccentric, TUT, Pump)?**
Open Just Lift, any cable exercise, or a routine editor. All modes are shown as selectable chips under Training mode, with a one-line explanation of what the active mode does.

**Does Just Lift change my 1RMs or routines?**
No. Just Lift is built for quick one-off sessions. Changing weight, reps, sets, or mode before or between sets will not prompt or modify your 1RMs or saved routines.

**How do I disconnect from the trainer?**
Tap the trainer connection pill at the top of Home or Settings and choose Disconnect. Starting a new set reconnects automatically.

**Will this affect my official Vitruvian account or data?**
No. Trainer+ talks directly to your hardware over Bluetooth and stores all data locally on your device.

## Changelog

- **Just Lift & privacy cleanup:** Added a full-width Just Lift tile on Home with direct weight/rep/set/rest/mode setup and live between-set adjustments (zero 1RM or routine prompts). Routed feedback and privacy policy links to this repository and removed all external web analytics.
- **Trainer+ brand UI & audio fix:** Applied the Obsidian and Electric Cyan dark telemetry design spec, custom `T+` app icon and monogram, resistance arc gauge, and fixed overlapping double-beeps at the end of sets and rest timers.
- **Core features:** Added custom cable and zero-load bodyweight exercises (rep or timed), duplicate exercises and supersets in routines, 4-option 1RM and routine weight-change prompts, reliable web background rest timers, and Play Store bundle packaging.

## Credits

Trainer+ is built on top of the MIT-licensed [Cable-4-Vitruvian](https://github.com/NielsNotsmurf/Cable-4-Vitruvian) and [Vitruvian Project Phoenix](https://github.com/9thLevelSoftware/VitruvianProjectPhoenix) open-source projects, and the community contributors who documented the trainer's Bluetooth protocol. The original licence notice is preserved in [LICENSE](LICENSE).
