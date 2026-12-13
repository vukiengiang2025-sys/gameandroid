# Architecture and Toolchain Decisions

## 2026-12-13 — Restore the prompt-locked Android toolchain

The repository initially used Gradle 9.3.1, Android Gradle Plugin 9.1.1, Kotlin 2.4.21, compile SDK 36.1, and target SDK 36, although the master prompt locks the initial toolchain to Gradle 8.7, AGP 8.5.2, Kotlin 2.0.20, compileSdk 34, targetSdk 34, minSdk 26, and JDK 17. No rationale for the drift was recorded. This change restores the stated baseline. KSP was aligned to 2.0.20-1.0.25 to match Kotlin.

AndroidX Core 1.18.0 and Activity Compose 1.10.1 require newer Android APIs/AGP than the locked baseline. They were moved to Core KTX 1.13.1 and Activity Compose 1.9.2, respectively, which are compatible with compileSdk 34 and the Compose BOM already in the repository.

AGP 9 had been compiling Kotlin without an explicit Android Kotlin plugin, but AGP 8.5 requires `org.jetbrains.kotlin.android`. The prior Gradle task graph reported Kotlin tests as `NO-SOURCE`; Kotlin Android 2.0.20 is now explicitly applied to the app and Android library modules so Kotlin main/test sources are compiled.

The first real Kotlin compile exceeded the repository's original Gradle metaspace limit (384 MiB). The project Gradle JVM limits are now 4 GiB heap and 1 GiB metaspace to complete compilation of the existing multi-module source set. `android.useAndroidX=true` is also enabled, as required by the existing AndroidX dependency graph.

The existing source already contains implementation beyond Phase 0A (physics, modes, rendering, audio, replay, and recording), so it was preserved rather than deleted to return to a skeleton. A Compose `horizontalScroll` call that failed real Kotlin compilation was corrected to the standard `Modifier.horizontalScroll` extension. Robolectric smoke-test SDK was changed from 36 to 34 to match the locked toolchain.

## Validation record

- Debug APK build: `:app:assembleDebug` succeeded on Linux ARM64 with JDK 17 and Android SDK 34.
- APK signature verification: v2 signature verified; package `com.aistudio.particlephysics.kvxmqz`, minSdk 26, targetSdk 34, and GLES 3.0 feature were inspected in the APK.
- 23 non-Robolectric unit tests across app, renderer, and benchmark modules passed (0 failures/errors).
- The Robolectric smoke test was attempted at SDK 34 but fails on this Linux ARM64 sandbox because its Conscrypt native library is unavailable (`UnsatisfiedLinkError`). It is not counted as passing.
- No ADB device was attached. Installation on a physical device, runtime GLES initialization, Activity lifecycle, and GL context recreation remain **NOT TESTED**.
