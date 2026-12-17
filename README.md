# PkCamera

A minimal Kotlin and Material 3 camera for the PkLauncher app family. Android Camera2 supplies the preview, lens discovery, photo capture, and video feed. PkCamera requires Android 10 or newer.

- Tap the shutter for a photo. In Photo mode, hold the shutter to start recording. Release to keep recording, then tap the red stop control to save. In Video mode, tap to start.
- Choose a camera from the lens menu. The available lenses and zoom range come from Android. Drag the zoom control up or down for presets, tap an adjacent preset, or pinch the preview for continuous zoom.
- Open the latest shot with the thumbnail. Android MediaStore adds photos to `Pictures/PkCamera` and videos to `Movies/PkCamera`. Video uses the microphone if allowed. Leaving the app ends an active recording.

## Build

Use JDK 17 and Android SDK Platform 35.

```sh
./gradlew :app:assembleDebug :app:lintDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The root `VERSION` supplies Android's version name and version code, with the same major, minor, and patch encoding as PkLauncher.

Pixel 6a lens selection, zoom, shutter gestures, recording audio, and gallery playback still need physical-device verification.
