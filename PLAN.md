# Gaze Line App — Plan (Android)

> Date: 2027-01-01 · Target: Android (APK + AAB) · Windows/desktop version baad mein.
> Status: **built** — signed APK + AAB + source zip ready; 25 unit tests pass; on-device test baaki.

## 1. Goal (kya ban raha hai)

User video add kare → app video ko **ek baar** process kare (faces, eyes, estimated gaze,
objects) → phir video play ho aur live toggles ke saath **eye dots** aur **glowing gaze lines**
overlay hon. Optional **Export** enabled layers ko naye MP4 mein burn kar de (original audio ke
saath). Source video kabhi change nahi hoti. Sab kuch **100% offline** — app mein `INTERNET`
permission hi nahi hai.

## 2. Sab se bara faisla: Android-first stack

SKILL.txt ka default stack PC (Windows) ke liye Python + PySide6 hai. Lekin **APK/AAB Python/PySide6
se nahi bante** — is liye Android version native **Kotlin** mein banega. Data format (JSON) aur
pipeline same rakha gaya hai, taake baad mein Windows desktop version (Python) yehi JSON parhle.

| Part | Skill ka default | Android mein kya aur kyun |
|---|---|---|
| Language | Python | **Kotlin** (Android ka official language) |
| UI | PySide6 | **Android Views + Material Components** (XML layouts) |
| Decode / export | FFmpeg, OpenCV | **MediaCodec + MediaExtractor + MediaMuxer** (Android built-in; FFmpeg-kit retire ho chuka hai, x264 GPL hai; koi extra binary nahi) |
| Face + iris | MediaPipe Face Landmarker | **MediaPipe Tasks Vision 0.10.35** (`face_landmarker.task`: 478 landmarks incl. iris, blendshapes, head-pose matrix) |
| Gaze target | Gaze-LLE (ONNX) | **Geometric estimator** (head-pose matrix + iris offset). Gaze-LLE ~300 MB transformer hai (mobile ke liye nahi); research gaze models (L2CS, MPIIFaceGaze) non-commercial hain. Koi extra model = koi license risk nahi |
| Objects | EfficientDet / YOLOX | **MediaPipe ObjectDetector + EfficientDet-Lite0** (Apache-2.0) |
| Data | 1 JSON per video | Same — `filesDir/gaze/<sha256>.json` |

minSdk **24** (Android 7.0) · targetSdk/compileSdk **35**. MediaPipe ka naya 1.5.0 minSdk 28 aur
extra LiteRT dependency maangta hai, is liye abhi 0.10.35 (same API, minSdk 24).

## 3. Architecture (modules)

```
com.gazeline.app
├─ data/        GazeFrame, Person, GazeData (JSON read/write, org.json)
├─ pipeline/    VideoInfo, FrameDecoder (MediaCodec→Bitmap), FaceAnalyzer (MediaPipe),
│               GazeEstimator (math), PersonTracker (IoU IDs), SceneCutDetector (luma histogram),
│               OneEuroFilter, ObjectDetectorRunner, ProcessingJob (thread, progress, cancel)
├─ render/      GazeRenderer (pure Canvas drawing — player + export dono mein same), GazeOverlayView
├─ export/      VideoExporter (decode → render → encode H.264 → mux + original audio copy)
└─ ui/          MainActivity, HomeView, ProcessingView, PlayerView
```

Threading: processing aur export single worker thread par (MediaPipe synchronous hai); UI ko
`Handler` se progress milta hai. Toggles sirf redraw karte hain, kabhi re-process nahi.

## 4. Pipeline (skill ke 7 steps → Android implementation)

1. **Import** — SAF picker (`ACTION_OPEN_DOCUMENT`), share/drop (`ACTION_SEND`, `ACTION_VIEW`,
   `OnReceiveContentListener`). Video cache mein copy → `MediaExtractor` se width/height/fps/
   rotation/duration. Har frame ka **presentationTimeUs** = `t` (VFR videos bhi sync rahenge).
2. **Faces** — `FaceLandmarker` VIDEO mode, `numFaces=5`, blendshapes + facial transformation
   matrix on. Har face ko stable **ID** (IoU tracker). Scene cut par tracker reset.
3. **Gaze** — §5 ka geometric estimator: `target` point + `confidence`.
4. **Camera check** — gaze ray aur camera ki taraf ki ray ke darmiyan angle < 10° **aur** 5
   consecutive frames → `at_camera=true` → sirf dots. Wapas aane ke liye angle > 14° (2 frames).
5. **Objects** — EfficientDet-Lite0 har 2nd frame par (beech mein boxes carry-forward). Gaze line
   kisi object box ko touch kare to line wahin khatam (`object` label attach). Target frame se
   bahar ho to line frame edge par clip aur fade.
6. **Smoothing** — One Euro filter eyes aur target par. Scene cut ya ID change par reset.
7. **Save** — JSON (§6). Overlay aur export sirf isi JSON se chalte hain.

## 5. Gaze estimator (math)

* Head pose: MediaPipe ka 4×4 facial transformation matrix → rotation `R` (3×3) + eye position
  `E` (cm; camera space: x right, y up, −z scene ki taraf; face ka forward = head-frame +z).
* Eye-in-head rotation (iris offset): har aankh ke liye iris center (idx 468 / 473) vs. eye
  corners (33–133, 362–263) → ratio `r∈[−1,1]` → `eyeYaw = r·30°`, `eyePitch = −(rv + 0.22)·50°`
  (vertical ratio ko eye half-width se normalize; −0.22 = "straight ahead" reference, 6 synthetic
  frames par calibrate kiya gaya — `tests/prototype/gaze_proto.py`).
* Gaze (camera space): `g = R · gazeHead`, jahan `gazeHead = (sin(yaw)cos(pitch), sin(pitch),
  −cos(yaw)cos(pitch))`.
* 2D direction: eye → vanishing point `(fx·gx/−gz, −fy·gy/−gz)`, `fx = fy = 0.9·width`.
* **Target length** depth-anchored: ray ko ~2× face-distance tak follow karke clamp
  `[2×face_width_px, 0.8×frame_diag]`, phir object snapping (§4.5). Yeh sirf estimate hai —
  UI isi liye "Estimated gaze" kehta hai.
* **Confidence** = face-size × head-pose × eyes-open × eye-visibility factors. Line sirf tab jab
  confidence ≥ 0.35 (3 frames tak). Aankhein band (blendshape `eyeBlink*` > 0.5 ya aperture
  ratio < 0.12) → koi line nahi. Head turn 40° se 58° tak confidence 1 → 0 (matrix + landmark
  yaw ka max).

## 6. Data format (JSON v1)

```json
{
  "version": 1,
  "video": {"file": "clip.mp4", "width": 1920, "height": 1080, "fps": 30.0, "rotation": 0,
            "duration": 10.0, "frame_count": 300, "sha256": "…"},
  "people": [{"id": 1, "color": "#22D3EE"}],
  "objects": ["cup", "cell phone"],
  "frames": [
    {"t": 0.033, "scene": 0,
     "objects": [{"label": "cup", "box": [120, 300, 300, 460], "score": 0.81}],
     "people": [{"id": 1, "eyes": [[812, 400], [868, 402]], "at_camera": false,
                 "target": [1300, 720], "object": "cup", "confidence": 0.82}]}
  ]
}
```

## 7. UI screens

* **Home** — app icon, "Add video" button, drop/share hint, recent videos list.
* **Processing** — progress bar, `% · frames · time left (ETA)`, Cancel.
* **Player** — video (TextureView) + overlay; "Estimated gaze" label; toggles: Eye Tracking (on),
  Gaze Lines (on), Object Boxes (off); per-person chips: color dot + on/off + tap-to-change-color;
  controls: frame-step ◀ ▶, play/pause, seekbar + time; Export button with progress; overflow:
  New video / Re-process.
* **Drag & drop** — Android par yeh share-intent ya system drag-drop (`OnReceiveContentListener`) hota hai.

## 8. Acceptance tests (SKILL.txt → Android)

| Test | Kaise poora hoga |
|---|---|
| Offline on clean PC | Manifest mein `INTERNET` permission nahi; models + code sab app ke andar |
| Looking into lens → dots only | §5 ka `at_camera` rule + hysteresis; unit test `GazeEstimatorTest` |
| Large object → line ends on it | Object snapping (§4.5); unit test `ObjectSnapTest` |
| Closed eyes / no face / extreme angle → no line | Confidence rule; unit tests |
| Two people → apni IDs & colors | IoU tracker; unit test `PersonTrackerTest` |
| Seek ke baad sync; export audio sync | Timestamp-based lookup; PTS-based export (manual check) |
| Accuracy ≥ 5 clips | **Baaki hai** — koi accuracy figure claim nahi kiya jata jab tak measure na ho |

Instrumented (on-device) tests is sandbox mein mumkin nahi (emulator nahi) — device par manual
checklist README mein hai.

## 9. Icons & assets

* Launcher: adaptive icon (foreground vector, background color, monochrome layer) + legacy PNGs
  mdpi→xxxhdpi (48/72/96/144/192 px), round + square.
* Play Store: 512×512 icon, 1024×500 feature graphic.
* In-app: vector drawables (play, pause, frame-step, add video, eye, gaze line, object box,
  export, cancel, delete, palette) + PNG exports in `icons/`.

## 10. Build order

1. Project skeleton + Gradle → smoke build. 2. Pure-Kotlin logic + unit tests. 3. Python prototype
se gaze-math validation. 4. MediaPipe wrapper + ProcessingJob. 5. Renderer + Player UI. 6. Export.
7. Icons. 8. Signed release APK + AAB, verify. 9. Zip + README + LICENSES.

## 11. Deliverables

* `gaze-line-app-release.apk` (signed, universal) · `gaze-line-app-release.aab` (Play Store)
* `gaze-line-app-source.zip` (poora project + models + keystore + docs) · `icons.zip`

## 12. Known limitations (v1)

* Gaze geometric estimate hai; head turn + iris offset se. Person-specific calibration nahi.
* Accuracy figure measure nahi kiya gaya (5 real clips chahiye).
* Frame-step `MediaPlayer` seek par based hai (±1 frame accuracy).
* Processing foreground mein chalti hai (no background service).
* Play Store par targetSdk 36 requirement aa sakti hai — upgrade path README mein.
