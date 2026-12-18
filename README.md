# PkCamera

A minimal Kotlin and Material 3 camera for the PkLauncher app family. Android Camera2 supplies the preview, lens discovery, photo capture, and video feed. PkCamera requires Android 10 or newer.

- Tap the shutter for a photo, or tap repeatedly to queue a short burst while other photos save. Photos default to 16:9 framing. With the timer off, hold the Photo shutter to start recording. Release to keep recording, then tap the red stop control to save. In Video mode, tap to start. The selected timer delays both photos and video and shows its duration on the shutter.
- Open the bottom-right settings sheet for Photo, Video, and Viewfinder controls. Tap the preview to focus and adjust brightness, or press and hold to lock focus and exposure.
- In Viewfinder settings, turn on **Focus peaking** to mark sharp edges or **Zebra stripes** to mark areas at or above the selected brightness level. Both are off by default and appear only in the viewfinder.
- Open **Filters** in the settings sheet to compare looks on a viewfinder snapshot. The selected look appears in the live photo viewfinder and applies to still photos, including panoramas. **Original** returns to unfiltered capture.
- Open **Lens** above the lower-left thumbnail to choose a camera. Drag the center zoom control for presets, tap a preset, or pinch the preview for continuous zoom.
- The mode button on the right lists all modes in one dropdown. Portrait uses the camera's portrait extension when available, with on-device person segmentation as a fallback. In Panorama, hold still for the first frame, then sweep slowly and keep the moving arrow on the line. The stitched preview grows during the sweep. Sweep up to 180°, or tap the shutter again to save a shorter shot. You can switch modes and keep shooting while the panorama saves.
- Open the lower-left thumbnail to review this session's photos and videos. Swipe or use Previous and Next. Delete removes the capture from the session and from the system gallery after confirmation. To open the latest capture with Android's default viewer, go to Viewfinder settings and choose **Android default** under **Open thumbnail in**.
- Android MediaStore adds photos to `Pictures/PkCamera` and videos to `Movies/PkCamera`. Video uses the microphone if allowed. Leaving the app ends an active recording.
- The viewfinder stays in portrait while text controls rotate. The mode and lens dropdowns stay upright. Captures preserve display orientation and remove optional embedded device and lens metadata.

## Build

Use JDK 17 and Android SDK Platform 35.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The root `VERSION` supplies Android's version name and version code, with the same major, minor, and patch encoding as PkLauncher.

The host tests cover image and video metadata and panorama frame alignment. The new capture modes and control layout still need physical-device verification on a Pixel 6a.
