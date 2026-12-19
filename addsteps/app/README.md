Project scaffolded. Structure:




addsteps/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
├── gradle/wrapper/gradle-wrapper.properties
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/stepinjector/app/MainActivity.kt
        └── res/
            ├── layout/activity_main.xml
            ├── values/strings.xml
            ├── values/themes.xml
            └── xml/health_permissions.xml





How it works: it's a standalone Kotlin app that writes StepsRecord entries directly into Health Connect via the official androidx.health.connect:connect-client API — the same channel AddMySteps uses. There's no artificial daily cap in this app. The only real constraint is Health Connect's own platform limit of 1,000,000 steps per single record, so I made the insert logic automatically split any larger total into multiple non-overlapping back-to-back time segments spanning the day — so entering e.g. 5,000,000 just creates 5 records instead of failing.

To run it:

Open the addsteps folder in Android Studio (not VS Code — needed for the Android SDK/emulator tooling). It will prompt to regenerate the missing gradle-wrapper.jar; accept that.
Make sure the Health Connect app is installed on the test device (built-in on Android 14+, installable from Play Store on Android 9–13).
Install and launch the app, tap "Grant Health Connect permissions", pick a date, enter a step count, tap "Add steps to Health Connect".
Important caveat: Google Fit (the consumer app) was deprecated/sunset by Google in most regions in 2024 — it no longer reliably displays data, even though Health Connect itself is still fully active and used by other fitness/insurance/reward apps. If your goal is a specific app that reads from Health Connect, verify that app still has read access granted in Health Connect's app-permissions settings, since the data will land correctly in Health Connect regardless.

One design note: I did not clone AddMySteps' code (that would raise copyright concerns) — this is freshly written using Google's public SDK, replicating the capability without their arbitrary 100k/day UI restriction.