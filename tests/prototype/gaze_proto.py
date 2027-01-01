#!/usr/bin/env python3
"""Prototype of the Gaze Line estimator (same math as the Kotlin port).

Runs MediaPipe Face Landmarker on test frames, derives head pose, iris offsets,
gaze direction, the camera-look angle and a target point, prints a summary and
writes an annotated image next to each input (<name>_overlay.png).
"""
import json
import math
import sys
from pathlib import Path

import cv2
import numpy as np
import mediapipe as mp
from mediapipe.tasks import python as mp_python
from mediapipe.tasks.python import vision

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
MODEL = ROOT / "models" / "face_landmarker.task"
IMAGES = ROOT / "tests" / "images"

# ---- Landmark indices (MediaPipe Face Mesh, 478 points) ----
# "right"/"left" are the person's own sides (right eye appears on the image's left).
R_EYE = dict(outer=33, inner=133, top=159, bottom=145, iris=468)
L_EYE = dict(outer=263, inner=362, top=386, bottom=374, iris=473)

# ---- Tunables (ported to Kotlin as constants) ----
EYE_YAW_MAX_DEG = 30.0   # iris at the corner -> eye-in-head yaw
EYE_PITCH_GAIN = 50.0    # degrees per unit of (iris vertical offset / eye half width)
RV0 = -0.22              # iris y offset (vs corner midpoint, in half widths) when looking straight in the head
CAMERA_ANGLE_ON_DEG = 8.0
CAMERA_ANGLE_OFF_DEG = 12.0
FOCAL_SCALE = 0.85       # fx = fy = FOCAL_SCALE * image width
MIN_FACE_W = 0.04        # face width / frame width -> confidence 0 below this
FULL_FACE_W = 0.08       # -> confidence 1 above this
MAX_YAW_FULL = 40.0      # head yaw/pitch: full confidence below, zero above MAX_YAW_ZERO
MAX_YAW_ZERO = 58.0
CLOSED_APERTURE = 0.12   # eye height / width below this -> eyes closed
BLINK_SCORE = 0.5        # blendshape eyeBlink score above this -> eyes closed


def lmk(p, i, w, h):
    return np.array([p[i].x * w, p[i].y * h])


def rot_yaw_pitch(R):
    """yaw/pitch (deg) of the head's forward vector R @ (0,0,-1)."""
    f = R @ np.array([0.0, 0.0, 1.0])  # MediaPipe: the face looks along the head frame's +z (towards the camera)
    yaw = math.degrees(math.atan2(f[0], f[2]))
    pitch = math.degrees(math.atan2(f[1], math.hypot(f[0], f[2])))
    return yaw, pitch, f


def eye_measure(p, eye, w, h):
    o, i = lmk(p, eye["outer"], w, h), lmk(p, eye["inner"], w, h)
    t, b = lmk(p, eye["top"], w, h), lmk(p, eye["bottom"], w, h)
    ir = lmk(p, eye["iris"], w, h)
    mid = (o + i) / 2
    half_w = np.linalg.norm(i - o) / 2
    # iris offset along image x (+x = camera right) and image y (+y = down), in eye half widths
    r = float((ir[0] - mid[0]) / max(half_w, 1e-6))
    rv = float((ir[1] - mid[1]) / max(half_w, 1e-6))
    aperture = float(np.linalg.norm(t - b) / max(np.linalg.norm(i - o), 1e-6))
    center = mid
    return dict(center=center, half_w=half_w, r=r, rv=rv, aperture=aperture)


def estimate(result, idx, w, h):
    p = result.face_landmarks[idx]
    M = np.array(result.facial_transformation_matrixes[idx], dtype=np.float64).reshape(4, 4)
    R = M[:3, :3]
    E = M[:3, 3]
    yaw, pitch, fwd = rot_yaw_pitch(R)
    re = eye_measure(p, R_EYE, w, h)
    le = eye_measure(p, L_EYE, w, h)
    # eye-in-head rotation: iris toward image-right (+x) -> yaw toward +x
    r = (re["r"] + le["r"]) / 2
    rv = (re["rv"] + le["rv"]) / 2
    eye_yaw = math.radians(r * EYE_YAW_MAX_DEG)
    eye_pitch = math.radians(-(rv - RV0) * EYE_PITCH_GAIN)
    gh = np.array([math.sin(eye_yaw) * math.cos(eye_pitch), math.sin(eye_pitch), math.cos(eye_yaw) * math.cos(eye_pitch)])
    g = R @ gh
    g /= np.linalg.norm(g)
    to_cam = -E / np.linalg.norm(E)
    ang = math.degrees(math.acos(float(np.clip(g @ to_cam, -1, 1))))
    eye_mid = (re["center"] + le["center"]) / 2
    # 2D direction
    if g[2] < -0.05:  # looking away from the camera half-space (into the scene behind the person)
        f = FOCAL_SCALE * w
        vp = np.array([w / 2 + f * g[0] / -g[2], h / 2 - f * g[1] / -g[2]])
        d2 = vp - eye_mid
    else:
        d2 = np.array([g[0], -g[1]]) * (w / 2)
    d2 /= np.linalg.norm(d2)
    face_w = float(np.linalg.norm(lmk(p, 234, w, h) - lmk(p, 454, w, h)))  # cheeks
    Lmin, Lmax = 2.0 * face_w, 0.8 * math.hypot(w, h)
    if g[2] < -math.sin(math.radians(8)):
        s = abs(E[2]) / -g[2]
        Pt = E + s * g
        f = FOCAL_SCALE * w
        ut = np.array([w / 2 + f * Pt[0] / -Pt[2], h / 2 - f * Pt[1] / -Pt[2]])
        Ldepth = float(np.linalg.norm(ut - eye_mid))
    else:
        Ldepth = float("inf")
    L = float(np.clip(Ldepth, Lmin, Lmax))
    target = eye_mid + d2 * L
    # confidence
    c_size = min(1.0, max(0.0, (face_w / w - MIN_FACE_W) / (FULL_FACE_W - MIN_FACE_W)))
    ro, lo, nose = lmk(p, 33, w, h), lmk(p, 263, w, h), lmk(p, 1, w, h)
    offx = (nose[0] - (ro[0] + lo[0]) / 2) / max(np.linalg.norm(lo - ro), 1e-6)
    yaw_lm = math.degrees(math.atan(2 * abs(offx)))
    hp = max(abs(yaw), abs(yaw_lm), abs(pitch))
    c_pose = min(1.0, max(0.0, (MAX_YAW_ZERO - hp) / (MAX_YAW_ZERO - MAX_YAW_FULL)))
    ap = min(re["aperture"], le["aperture"])
    c_eyes = 0.0 if ap < CLOSED_APERTURE else 1.0
    if result.face_blendshapes:
        bs = {c.category_name: c.score for c in result.face_blendshapes[idx]}
        if max(bs.get("eyeBlinkLeft", 0), bs.get("eyeBlinkRight", 0)) > BLINK_SCORE:
            c_eyes = 0.0
    wr = min(re["half_w"], le["half_w"]) / max(max(re["half_w"], le["half_w"]), 1e-6)
    c_vis = min(1.0, max(0.0, (wr - 0.15) / 0.25))
    conf = c_size * c_pose * c_eyes * c_vis
    return dict(E=E, yaw=yaw, pitch=pitch, r=r, rv=rv, aperture=ap, g=g, cam_angle=ang, eye_ratio=wr,
                eye_mid=eye_mid, d2=d2, Ldepth=Ldepth, L=L, target=target, face_w=face_w, conf=conf,
                at_camera=(ang < CAMERA_ANGLE_ON_DEG) and conf >= 0.5)


def draw(img, est, show_cut=False):
    h, w = img.shape[:2]
    x, y = est["eye_mid"]
    cv2.circle(img, (int(x), int(y)), 6, (255, 255, 255), -1)
    tx, ty = est["target"]
    cv2.line(img, (int(x), int(y)), (int(tx), int(ty)), (0, 220, 255), 2)
    cv2.circle(img, (int(tx), int(ty)), 12, (0, 220, 255), 2)


def main():
    opts = vision.FaceLandmarkerOptions(
        base_options=mp_python.BaseOptions(model_asset_path=str(MODEL)),
        running_mode=vision.RunningMode.IMAGE,
        num_faces=5,
        output_face_blendshapes=True,
        output_facial_transformation_matrixes=True,
    )
    lm = vision.FaceLandmarker.create_from_options(opts)
    out = {}
    for path in sorted(IMAGES.glob("*.png")):
        if "_overlay" in path.stem:
            continue
        img = cv2.imread(str(path))
        h, w = img.shape[:2]
        rgb = cv2.cvtColor(img, cv2.COLOR_BGR2RGB)
        mp_image = mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb)
        res = lm.detect(mp_image)
        faces = []
        for i in range(len(res.face_landmarks)):
            est = estimate(res, i, w, h)
            faces.append({k: (v.tolist() if isinstance(v, np.ndarray) else v) for k, v in est.items()})
        out[path.name] = faces
        print(f"\n== {path.name}: {len(faces)} face(s)")
        for k, f in enumerate(faces):
            print(f"  face{k}: yaw={f['yaw']:6.1f} pitch={f['pitch']:6.1f}  r={f['r']:+.2f} rv={f['rv']:+.2f} "
                  f"ap={f['aperture']:.2f}  g=({f['g'][0]:+.2f},{f['g'][1]:+.2f},{f['g'][2]:+.2f})  "
                  f"camAngle={f['cam_angle']:5.1f} eyeRatio={f['eye_ratio']:.2f}  Ldepth={f['Ldepth']:.0f} L={f['L']:.0f}  conf={f['conf']:.2f} "
                  f"atCam={f['at_camera']}  target=({f['target'][0]:.0f},{f['target'][1]:.0f})")
            if k == 0:
                M = np.array(res.facial_transformation_matrixes[i if False else k]).reshape(4, 4)
                print("  M=\n", np.round(M, 3))
            ov = img.copy()
            draw(ov, f)
            cv2.imwrite(str(path.with_name(path.stem + f"_overlay{k}.png")), ov)
    (HERE / "proto_out.json").write_text(json.dumps(out, indent=1))


if __name__ == "__main__":
    main()
