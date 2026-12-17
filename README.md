# PkCamera

A minimal Kotlin and Material 3 camera for the PkLauncher app family. Android Camera2 supplies the preview, lens discovery, photo capture, and video feed. PkCamera requires Android 10 or newer.

- Tap the shutter for a photo. In Photo mode, hold the shutter to start recording. Release to keep recording, then tap the red stop control to save. In Video mode, tap to start.
- Use the top-left settings for photo flash, video torch, timer, framing, and video quality. The grid and level are optional. Tap the preview to focus and adjust brightness, or press and hold to lock focus and exposure.
- Choose a camera above the lower-left thumbnail. Drag the center zoom control for presets, tap a preset, or pinch the preview for continuous zoom.
- The mode button is on the right. Its More menu shows the specialty modes available on the selected camera. In Panorama, hold still for the first frame, then follow the three-frame sweep prompt.
- Open the latest shot with the thumbnail. Android MediaStore adds photos to `Pictures/PkCamera` and videos to `Movies/PkCamera`. Video uses the microphone if allowed. Leaving the app ends an active recording.
- The viewfinder stays in portrait while text controls rotate. Captures preserve display orientation and remove optional embedded device and lens metadata.

## Build

Use JDK 17 and Android SDK Platform 35.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The root `VERSION` supplies Android's version name and version code, with the same major, minor, and patch encoding as PkLauncher.

The host tests cover image and video metadata and panorama frame alignment. The new capture modes and control layout still need physical-device verification on a Pixel 6a.
