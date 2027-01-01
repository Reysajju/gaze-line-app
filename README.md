# Gaze Line (Android)

Add a video → the app processes it once (faces, eyes, estimated gaze, objects) → play it back
with live **Eye tracking** dots and glowing **Gaze lines** → optionally **export** a new MP4 with
the overlay burned in (original audio copied untouched). 100% offline: the APK has **no
INTERNET permission** at all, and both ML models ship inside it.

> Gaze is an **estimate** (head pose + iris position). The UI labels it "Estimated gaze" and the
> export carries the same caption. No accuracy figure is claimed — see *Testing*.

## Install

* `gaze-line-app-release.apk` — universal APK (arm64-v8a, armeabi-v7a, x86, x86_64), signed with
  `keystore/gaze-line-release.jks`. Android 7.0+ (API 24). Install by opening the file
  ("install from unknown sources").
* `gaze-line-app-release.aab` — Play Store bundle, signed with the same key.

## Use

1. **Add video** (or share a video from your gallery to *Gaze Line*, or drag & drop it onto the
   home screen on tablets/desktop mode).
2. Processing runs once; the progress screen shows %, frames and time left, with **Cancel**.
   Results are cached per file (SHA-256) — opening the same video again is instant.
3. Player: **Eye tracking** (on), **Gaze lines** (on), **Object boxes** (off) — toggles only redraw,
   they never re-process. Per-person chips toggle a person on/off; long-press a chip to change the
   line colour. ◀ ▶ step one frame; the seek bar stays in sync with the overlay.
4. **Export MP4** writes `Movies/Gaze Line/<name>_gaze.mp4` with the layers you have enabled and
   the original audio. The source video is never modified.
5. ⋮ menu: *Re-process video*, *Delete from device*. Long-press a recent entry to delete it.

## How the estimate works

* Head pose comes from MediaPipe Face Landmarker's 4×4 facial transformation matrix; the iris
  position inside each eye adds eye-in-head rotation. The combined ray is compared with the ray
  to the camera: if they are within 10° for 5 consecutive frames the person is **at camera**
  (dots only). Lines need confidence ≥ 0.35 for 3 frames; closed eyes, tiny faces and head
  turns beyond ~58° produce no line ("a missing line is better than a wrong one").
* The target point follows the gaze ray to roughly twice the face distance (clamped to
  2×face width … 0.8×frame diagonal). If the line crosses a detected object (EfficientDet-Lite0,
  COCO labels) it ends on that object; if it leaves the frame it fades at the edge.
* Eyes and targets are smoothed with a One Euro filter; tracking IDs (IoU) and filters reset at
  scene cuts (luma histogram). Data is one JSON per video: `files/gaze/<sha256>.json`
  (format in `PLAN.md` §6).

## Build from source (Windows / Linux / macOS)

Requirements: JDK 17, Android SDK (platform 35, build-tools 35.0.0). Then:

```bash
gradlew assembleRelease        # app/build/outputs/apk/release/app-release.apk
gradlew bundleRelease          # app/build/outputs/bundle/release/app-release.aab
gradlew testDebugUnitTest      # 25 JVM tests (gaze math, tracker, scene cut, object snap, JSON)
```

Or open the folder in Android Studio (Ladybug or newer). Signing reads
`keystore/keystore.properties`; without it the release build falls back to the debug key.

### Signing key — keep it private

`keystore/gaze-line-release.jks` is the app's identity. Every Play Store update must be signed
with it. Keep a backup; never commit it to a public repository. To rotate:

```bash
keytool -genkeypair -keystore keystore/gaze-line-release.jks -alias gazeline -keyalg RSA -keysize 2048 -validity 10000
```

## Project layout

```
app/src/main/java/com/gazeline/app
├─ data/      GazeData + JSON (v1), DetectedObj, PersonGaze, FrameData, VideoMeta
├─ pipeline/  GazeEstimator (pure math), PersonState (hysteresis + One Euro), PersonTracker,
│             SceneCutDetector, ObjectSnap, FaceAnalyzer + ObjectDetectorRunner (MediaPipe),
│             FrameDecoder/VideoProbe (MediaCodec), ProcessingJob, RecentStore
├─ render/    GazeRenderer (shared by player + export), GazeOverlayView
├─ export/    VideoExporter (decode → overlay → H.264 → mux + audio copy)
└─ ui/        MainActivity (home / processing / player), MainVm
app/src/main/assets/models   face_landmarker.task, efficientdet_lite0.tflite
icons/                       SVG sources, Play Store assets, every launcher PNG, UI icon PNGs
```

## Testing status (honest list)

* ✅ Compiled (debug + release), 25 JVM unit tests pass, APK verified (`apksigner`), manifest has
  no network permission, models + all ABIs present in APK and AAB.
* ✅ Gaze conventions calibrated on 6 synthetic frames with the Python prototype
  (`tests/prototype/gaze_proto.py`): camera-look → dots only; cup-look → line towards the cup;
  phone-look → line through the phone; closed eyes → nothing.
* ⬜ **Not yet run on a device** (this was built in a sandbox without an emulator). Please run
  the checklist below on a real phone before publishing.

### On-device acceptance checklist (from the task spec)

| Check | Pass when |
|---|---|
| Offline | Enable airplane mode on a fresh phone → import, process, play, export all work |
| Looking into the lens | Dots only, no line |
| Looking at a large object in frame | Line ends on the object (turn on *Object boxes* to see the label) |
| No face / closed eyes / extreme side angle | No line |
| Two people | Each person keeps its own colour and chip; toggles work per person |
| Seek sync | Scrub the video → overlay follows the right frame |
| Export audio sync | Exported MP4 audio matches the video |
| Accuracy | Measure on ≥ 5 clips with known targets before quoting any number |

## Known limitations / next steps

* Processing runs in the foreground (no background service); keep the screen on for long clips.
* Frame stepping uses `MediaPlayer.seekTo(SEEK_CLOSEST)` (±1 frame).
* Very wide profiles (> ~65°) can still show a line because MediaPipe's head-pose estimate
  saturates at large turns.
* Export uses BT.601 limited-range colour for the YUV conversions (typical phone video);
  BT.709 sources may shift slightly.
* MediaPipe 1.5.0 (the current release) requires minSdk 28 and adds a LiteRT dependency; the
  upgrade is a one-line version bump once minSdk 28 is acceptable.
* For a Play Store submission in 2027 check the current targetSdk requirement (bump
  `compileSdk`/`targetSdk` and AGP if needed).
* Windows/desktop (Python + PySide6) version can read the same JSON format (see `PLAN.md`).
