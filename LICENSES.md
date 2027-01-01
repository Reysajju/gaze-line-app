# Licenses — Gaze Line (Android)

Verified on 2027-01-01 from the official sources listed. Everything that ships inside the
APK/AAB is permissively licensed; **no GPL/AGPL or non-commercial component is included**.
FFmpeg is **not** used (the app relies on Android's built-in MediaCodec/MediaMuxer).

| Component | Version | License | Where it runs | Source |
|---|---|---|---|---|
| MediaPipe Tasks Vision (`com.google.mediapipe:tasks-vision`, incl. `tasks-core`) | 0.10.35 | Apache License 2.0 | App runtime | [github.com/google-ai-edge/mediapipe](https://github.com/google-ai-edge/mediapipe) |
| Face Landmarker model `face_landmarker.task` | float16/1 | Apache License 2.0 | App runtime (assets) | [litert-community/MediaPipe-FaceLandmarker](https://huggingface.co/litert-community/MediaPipe-FaceLandmarker) |
| EfficientDet-Lite0 `efficientdet_lite0.tflite` | float16/1 | Apache License 2.0 | App runtime (assets) | [litert-community/MediaPipe-ObjectDetector-EfficientDet-Lite0](https://huggingface.co/litert-community/MediaPipe-ObjectDetector-EfficientDet-Lite0) |
| AndroidX (core, appcompat, activity, lifecycle, splashscreen, profileinstaller) | 1.x / 2.8.x | Apache License 2.0 | App runtime | [developer.android.com/jetpack/androidx](https://developer.android.com/jetpack/androidx) |
| Material Components for Android | 1.12.0 | Apache License 2.0 | App runtime | [github.com/material-components/material-components-android](https://github.com/material-components/material-components-android) |
| Kotlin Standard Library | 2.0.21 | Apache License 2.0 | App runtime | [kotlinlang.org](https://kotlin.org) |
| Guava (`com.google.guava:guava`, transitive via MediaPipe) | 27.0.1-android | Apache License 2.0 | App runtime | [github.com/google/guava](https://github.com/google/guava) |
| Material icon paths used in `res/drawable/ic_*.xml` | — | Apache License 2.0 | App UI | [fonts.google.com/icons](https://fonts.google.com/icons) |
| Android Gradle Plugin / Gradle / JDK | 8.7.3 / 8.9 / 17 | Apache 2.0 (AGP), Gradle license, GPL v2 + CE (JDK, build-time only) | Build only | — |
| JUnit 4 | 4.13.2 | Eclipse Public License 1.0 | Unit tests only (not shipped) | [junit.org](https://junit.org/junit4/) |
| org.json (`org.json:json`) | 20240303 | JSON License ("Good, not Evil") | Unit tests only (not shipped; the app uses Android's built-in org.json) | [github.com/stleary/JSON-java](https://github.com/stleary/JSON-java) |

## Notes

* MediaPipe's POM declares a dependency on Firebase's `transport-backend-cct` (a telemetry
  uploader). Its classes are never referenced by MediaPipe's Java code, so it is **excluded**
  in `app/build.gradle.kts`, and the manifest strips `INTERNET` / `ACCESS_NETWORK_STATE`
  with `tools:node="remove"`. The app cannot reach the network even if a future dependency
  tried to.
* The release signing key in `keystore/` belongs to the user of this project; it is not a
  third-party component.
