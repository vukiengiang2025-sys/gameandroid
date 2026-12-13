# ParticlePhysics (ParticleLab)

Ứng dụng Android native Kotlin cho sandbox mô phỏng hạt. Repo hiện có chung physics core, renderer OpenGL ES 3.0, audio/simulation modules, HUD Compose và các mode iris, sweeping, hydraulic press, sandbox cùng benchmark/recorder. Tên nhãn app hiện tại là **ParticleLab**.

## Toolchain

- JDK 17
- Gradle Wrapper 8.7
- Android Gradle Plugin 8.5.2
- Kotlin 2.0.20
- compileSdk/targetSdk 34; minSdk 26
- Android SDK Platform 34 và Build Tools 34.0.0

Không dùng Gradle cài toàn cục; dùng wrapper trong repo.

## Build APK debug

Đảm bảo Android SDK đã được cài và `ANDROID_HOME` hoặc `ANDROID_SDK_ROOT` trỏ tới SDK. Chạy:

```bash
./gradlew :app:assembleDebug
```

APK đầu ra:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Build type debug đang dùng keystore `debug.keystore` ở thư mục gốc với thông tin debug tiêu chuẩn; file này bị ignore khỏi Git. Android Studio/SDK cần tạo hoặc cung cấp file đó trước khi build sạch.

## Kiểm chứng hiện tại

- `:app:assembleDebug`: BUILD SUCCESSFUL trên sandbox Linux ARM64 với JDK 17 và Android SDK 34.
- APK đã xác thực chữ ký APK v2; manifest cho thấy package `com.aistudio.particlephysics.kvxmqz`, GLES 3.0, minSdk 26 và targetSdk 34.
- 23 unit tests không dùng Robolectric đã chạy: 23 pass, 0 fail.
- Test smoke Robolectric được ghim SDK 34, nhưng không chạy được trên host Linux ARM64 này do thiếu native Conscrypt (`UnsatisfiedLinkError`). Không tính test đó là pass.
- Chưa có thiết bị ADB kết nối; cài đặt trên máy thật, lifecycle/context recreation và GLES runtime vẫn **NOT TESTED**.

Xem [AI_CONTEXT/DECISIONS.md](AI_CONTEXT/DECISIONS.md) để biết lý do khôi phục toolchain và các giới hạn xác thực.
