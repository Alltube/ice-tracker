# Ice Fishing Spin Tracker, Analyzer & Dashboard

Cross-platform companion project for logging spin outcomes, detecting historical sequences, computing empirical next-round probabilities, and tracking forecast accuracy.

> **Reality Check:** Casino RNG and independent wheel spins cannot be predicted with certainty. All probabilities shown are empirical/historical statistics only.

## Components
1. **Android App + Floating Overlay (`app/`)**
   - `MainActivity.kt`: Permission setup, start/stop controls, and full stats dashboard.
   - `OverlayTrackerService.kt`: Draggable floating pop-up (`SYSTEM_ALERT_WINDOW`) with live estimates, pattern tag, accuracy score, and 1-tap logging buttons.
   - `ScreenCaptureAnalyzer.kt`: `MediaProjection` sampler with `FLAG_SECURE` detection and configurable ROI color matching.
   - `SpinStats.kt` (`PatternAnalyzer`, `SpinRepository`): Markov + frequency probability blending, streak/alternation detection, and hit/miss accuracy tracking.
2. **Computer & Mobile Web Dashboard (`web/index.html`)**
   - Works directly in desktop or mobile browsers with zero build step.
   - Includes quick round logging, probability bars, pattern detection, accuracy history table, JSON export, and a local video frame analyzer.

## Build & Run
- **Web Dashboard**: Open `web/index.html` in any desktop or mobile browser.
- **Android APK**: Free up disk space on `C:` (for Gradle/SDK caches), open `D:\IceFishingTracker` in Android Studio (or run Gradle with Android SDK), and build the debug APK.
