#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
verify_dxf_export.py — DXF 导出逻辑的本地模拟验证脚本（配合 pip 安装的 ezdxf 运行）。

验证范围：
  1. 区间数字朝向纯函数（Kotlin RangeLabelLayout）的输出 → 预计算 textLayout 写入 JSON，
     Python 端直接消费，校验 DXF TEXT 旋转角/对齐（组 72/73=MIDDLE_CENTER、第二对齐点组 11）
     符合竖屏/横屏预期，与画布渲染一致。
  2. 参考图导出完整性：IMAGEDEF（挂 ACAD_IMAGE_DICT）+ IMAGE 实体（340 软指针指向 IMAGEDEF）+
     裁剪边界；IMAGEDEF 路径为相对文件名（非手机绝对路径）；DXF 版本 R2000（AC1015）。
  最后跑 ezdxf audit，全部通过才返回 0。

运行方式：
  pip install ezdxf
  python docs/verify_dxf_export.py
"""
import io
import json
import math
import os
import sys

import ezdxf
from ezdxf import recover

APP_PY = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                      "..", "app", "src", "main", "python"))

TOL = 1e-3


def rot(v):
    return round(float(v), 3)


def approx(a, b, tol=TOL):
    return abs(float(a) - float(b)) < tol


# ═══ 模拟 Kotlin DxfExporter 的 JSON 输出 ═══

def build_range_json(rotation, is_landscape, x=0.0, y=0.0, start=1, end=2,
                     fs=30.0, span=1.0, reversed_=False):
    """按 Kotlin RangeLabelLayout 纯函数逻辑生成 range 图元 JSON（含 textLayout）。"""
    half = max(40.0 * span, 10.0)
    d = half + fs
    arrow_angle = rotation + (math.pi / 2.0 if is_landscape else 0.0)
    text_angle = (math.pi / 2.0 if is_landscape else 0.0)

    def rotate_local(lx, ly):
        ca, sa = math.cos(arrow_angle), math.sin(arrow_angle)
        return (x + lx * ca - ly * sa, y + lx * sa + ly * ca)

    sl = d if reversed_ else -d
    el = -d if reversed_ else d
    sx, sy = rotate_local(sl, 0.0)
    ex, ey = rotate_local(el, 0.0)
    return {
        "type": "range", "layerId": 0, "color": -16777216, "strokeWidth": 2,
        "lineType": "SOLID",
        "startValue": start, "endValue": end, "fontSize": fs,
        "x": x, "y": y, "rotation": rotation, "reversed": reversed_,
        "horizontalOnly": abs(rotation) < 1e-3, "arrowSpan": span,
        "textLayout": {
            "arrowAngle": arrow_angle,
            "arrowHalf": half,
            "reversed": reversed_,
            "texts": [
                {
                    "text": str(end if reversed_ else start),
                    "x": sx, "y": sy, "angle": text_angle,
                },
                {
                    "text": str(start if reversed_ else end),
                    "x": ex, "y": ey, "angle": text_angle,
                },
            ],
        },
    }


def build_image_json():
    return [
        {"filename": "image_ref.jpg", "cx": 100.0, "cy": 50.0, "w": 200.0, "h": 100.0,
         "rotationDeg": 30.0, "layerId": 0, "pixelWidth": 100, "pixelHeight": 50}
    ]


def build_scheda_json(ranges, images):
    return {
        "primitives": ranges,
        "layers": [{"id": 0, "name": "图层0", "isVisible": True, "color": -16777216}],
        "images": images,
    }


# ═══ Arc 图元导出用例 ═══

def build_arc_json():
    base = {"layerId": 0, "color": -16777216, "strokeWidth": 2, "lineType": "SOLID"}
    return [
        # 0: 正圆弧 sweep>0
        {**base, "type": "arc", "centerX": 100.0, "centerY": 50.0,
         "radiusX": 30.0, "radiusY": 30.0, "rotation": 0.0,
         "startAngle": 0.4, "sweepAngle": 1.1},
        # 1: 正圆弧 sweep<0（公式带 rotation）+ DASHED
        {**base, "type": "arc", "centerX": -20.0, "centerY": -70.0,
         "radiusX": 15.0, "radiusY": 15.0, "rotation": 0.3,
         "startAngle": 5.5, "sweepAngle": -1.1, "lineType": "DASHED"},
        # 2: 椭圆弧 rx>ry 旋转 sweep>0
        {**base, "type": "arc", "centerX": -40.0, "centerY": 80.0,
         "radiusX": 40.0, "radiusY": 20.0, "rotation": 0.3,
         "startAngle": 0.4, "sweepAngle": 1.3},
        # 3: 椭圆弧 rx<ry 旋转 sweep<0 + DASHED
        {**base, "type": "arc", "centerX": 25.0, "centerY": -60.0,
         "radiusX": 20.0, "radiusY": 40.0, "rotation": -0.7,
         "startAngle": 5.0, "sweepAngle": -2.1, "lineType": "DASHED"},
        # 4: 脏整圆 Arc（|sweep|≈2π）→ CIRCLE 兜底
        {**base, "type": "arc", "centerX": 0.0, "centerY": 0.0,
         "radiusX": 15.0, "radiusY": 15.0, "rotation": 0.0,
         "startAngle": 0.0, "sweepAngle": 2 * math.pi},
        # 5: 脏整椭圆 Arc → 整 ELLIPSE 兜底
        {**base, "type": "arc", "centerX": 60.0, "centerY": 10.0,
         "radiusX": 30.0, "radiusY": 10.0, "rotation": 0.2,
         "startAngle": 0.0, "sweepAngle": -2 * math.pi + 0.0002},
    ]


def expected_arc_angles(arc):
    """复刻 Kotlin ArcMath.toDxfArc / Python _write_arc 的 ARC 角度公式（度，[0,360)）。"""
    base = float(arc.get("rotation", 0.0)) + float(arc["startAngle"])
    sweep = float(arc["sweepAngle"])
    if sweep > 0.0:
        s_raw, e_raw = -(base + sweep), -base
    else:
        s_raw, e_raw = -base, -(base + sweep)
    return math.degrees(s_raw) % 360.0, math.degrees(e_raw) % 360.0


def expected_ellipse_params(arc):
    """复刻 Kotlin ArcMath.toDxfEllipse / Python _write_arc 的 ELLIPSE 参数公式。"""
    rx = abs(float(arc["radiusX"])); ry = abs(float(arc["radiusY"]))
    rot = float(arc.get("rotation", 0.0))
    start = float(arc["startAngle"]); sweep = float(arc["sweepAngle"])
    if rx >= ry:
        major = (rx * math.cos(rot), -rx * math.sin(rot))
        ratio = ry / rx; phi0 = 0.0
    else:
        major = (-ry * math.sin(rot), -ry * math.cos(rot))
        ratio = rx / ry; phi0 = math.pi / 2.0
    two_pi = 2.0 * math.pi
    if sweep > 0.0:
        sp = (phi0 - (start + sweep)) % two_pi
        ep = (phi0 - start) % two_pi
    else:
        sp = (phi0 - start) % two_pi
        ep = (phi0 - (start + sweep)) % two_pi
    return major, ratio, sp, ep


def angle_diff(a, b):
    """两角（弧度）的最小差，取模比较。"""
    return abs((a - b + math.pi) % (2.0 * math.pi) - math.pi)


def deg_diff(a, b):
    return abs((a - b + 180.0) % 360.0 - 180.0)


def point_on_app_arc(arc, px, py, tol=1e-2):
    """校验 DXF 点翻回 app 坐标 (px, py=-dxf_y) 落在 app 圆弧上（半径/椭圆方程 + 扫角内）。"""
    cx, cy = float(arc["centerX"]), float(arc["centerY"])
    rx, ry = abs(float(arc["radiusX"])), abs(float(arc["radiusY"]))
    rot = float(arc.get("rotation", 0.0))
    start, sweep = float(arc["startAngle"]), float(arc["sweepAngle"])
    dx, dy = px - cx, py - cy
    ca, sa = math.cos(rot), math.sin(rot)
    lx = dx * ca + dy * sa
    ly = -dx * sa + dy * ca
    theta = math.atan2(ly / ry, lx / rx)
    # 回代椭圆方程，确认点在弧所在椭圆上（端点/采样数值误差容限）
    ex = rx * math.cos(theta); ey = ry * math.sin(theta)
    if math.hypot(ex - lx, ey - ly) > tol:
        return False
    if abs(sweep) >= 2.0 * math.pi - 1e-3:
        return True
    tol_ang = max(1e-4, tol / max(rx, ry, 1.0))
    if sweep > 0.0:
        rel = (theta - start) % (2.0 * math.pi)
        return rel <= sweep + tol_ang or rel >= 2.0 * math.pi - tol_ang
    rel = (start - theta) % (2.0 * math.pi)
    return rel <= -sweep + tol_ang or rel >= 2.0 * math.pi - tol_ang


def sample_dxf_arc_points(center_x, center_y, radius, start_deg, end_deg, n=24):
    """DXF ARC 恒逆时针：从 start_deg CCW 扫到 end_deg。返回 DXF 点 (x, y)。"""
    ccw = (end_deg - start_deg) % 360.0
    if ccw <= 0.0:
        ccw = 360.0
    a1 = math.radians(start_deg)
    out = []
    for k in range(n + 1):
        a = a1 + math.radians(ccw) * k / n
        out.append((center_x + radius * math.cos(a), center_y + radius * math.sin(a)))
    return out


def sample_dxf_ellipse_points(center_x, center_y, major_x, major_y, ratio,
                              start_param, end_param, n=32):
    """DXF ELLIPSE 从 41 CCW 扫到 42。返回 DXF 点 (x, y)。"""
    delta = (end_param - start_param) % (2.0 * math.pi)
    if delta <= 0.0:
        delta = 2.0 * math.pi
    minor_x, minor_y = -major_y * ratio, major_x * ratio
    out = []
    for k in range(n + 1):
        t = start_param + delta * k / n
        out.append((
            center_x + major_x * math.cos(t) + minor_x * math.sin(t),
            center_y + major_y * math.cos(t) + minor_y * math.sin(t),
        ))
    return out


def verify_arcs(m, check):
    """校验 arc 导出：正圆弧→ARC、椭圆弧→ELLIPSE、脏整圆兜底、DASHED、无效几何告警、audit。"""
    arcs = build_arc_json()
    dxf_bytes = m.scheda_json_to_dxf(json.dumps(build_scheda_json(arcs, [])))
    check("arc: 导出无告警", not m.get_last_warnings(), f"warnings={m.get_last_warnings()}")
    doc, auditor = recover.read(io.BytesIO(dxf_bytes))
    check("arc: ezdxf audit 无错误", not auditor.has_errors,
          f"errors={[str(e) for e in auditor.errors]}")
    check("arc: DXF 版本 AC1015", doc.dxfversion == "AC1015", f"version={doc.dxfversion}")

    msp = doc.modelspace()
    arc_ent = list(msp.query("ARC"))
    ellipse_ent = list(msp.query("ELLIPSE"))
    circle_ent = list(msp.query("CIRCLE"))
    check("arc: 2 个正圆弧 → 2 个 ARC", len(arc_ent) == 2, f"n={len(arc_ent)}")
    check("arc: 2 个椭圆弧 + 1 个脏整椭圆 → 3 个 ELLIPSE", len(ellipse_ent) == 3,
          f"n={len(ellipse_ent)}")
    check("arc: 1 个脏整圆 → 1 个 CIRCLE", len(circle_ent) == 1, f"n={len(circle_ent)}")

    # ── 正圆弧 ARC ──
    for idx in (0, 1):
        a = arcs[idx]
        cx, cy = a["centerX"], a["centerY"]
        r = (a["radiusX"] + a["radiusY"]) / 2.0
        ent = min(arc_ent, key=lambda e, cx=cx, cy=cy: math.hypot(
            e.dxf.center.x - cx, e.dxf.center.y - (-cy)))
        check(f"ARC[{idx}] 圆心 == (cx, fy(cy))",
              approx(ent.dxf.center.x, cx) and approx(ent.dxf.center.y, -cy),
              f"center=({rot(ent.dxf.center.x)},{rot(ent.dxf.center.y)})")
        check(f"ARC[{idx}] 半径 == (rx+ry)/2", approx(ent.dxf.radius, r),
              f"r={rot(ent.dxf.radius)} expected={rot(r)}")
        s_exp, e_exp = expected_arc_angles(a)
        check(f"ARC[{idx}] start_angle 符合公式",
              deg_diff(ent.dxf.start_angle, s_exp) < 1e-2,
              f"start={rot(ent.dxf.start_angle)} expected={rot(s_exp)}")
        check(f"ARC[{idx}] end_angle 符合公式",
              deg_diff(ent.dxf.end_angle, e_exp) < 1e-2,
              f"end={rot(ent.dxf.end_angle)} expected={rot(e_exp)}")
        check(f"ARC[{idx}] 起始/终止角在 [0,360)",
              0.0 <= ent.dxf.start_angle < 360.0 and 0.0 <= ent.dxf.end_angle < 360.0,
              f"start={ent.dxf.start_angle} end={ent.dxf.end_angle}")
        if a.get("lineType") == "DASHED":
            check(f"ARC[{idx}] DASHED 设 linetype", ent.dxf.linetype.upper() == "DASHED",
                  f"linetype={ent.dxf.linetype}")
        # 几何集合一致：ARC 采样点（翻回 app 坐标）都落在 app 圆弧上
        pts = sample_dxf_arc_points(ent.dxf.center.x, ent.dxf.center.y, ent.dxf.radius,
                                    ent.dxf.start_angle, ent.dxf.end_angle)
        check(f"ARC[{idx}] 采样点几何与 app 圆弧一致",
              all(point_on_app_arc(a, x, -y) for x, y in pts))

    # ── 部分椭圆弧 ELLIPSE ──
    for idx in (2, 3):
        a = arcs[idx]
        cx, cy = a["centerX"], a["centerY"]
        ent = min(ellipse_ent, key=lambda e, cx=cx, cy=cy: math.hypot(
            e.dxf.center.x - cx, e.dxf.center.y - (-cy)))
        check(f"ELLIPSE[{idx}] 圆心 == (cx, fy(cy))",
              approx(ent.dxf.center.x, cx) and approx(ent.dxf.center.y, -cy),
              f"center=({rot(ent.dxf.center.x)},{rot(ent.dxf.center.y)})")
        (maj_x, maj_y), ratio, sp, ep = expected_ellipse_params(a)
        check(f"ELLIPSE[{idx}] major_axis 符合长轴重选/旋转公式",
              approx(ent.dxf.major_axis.x, maj_x) and approx(ent.dxf.major_axis.y, maj_y),
              f"major=({rot(ent.dxf.major_axis.x)},{rot(ent.dxf.major_axis.y)}) "
              f"expected=({rot(maj_x)},{rot(maj_y)})")
        check(f"ELLIPSE[{idx}] ratio == 短轴/长轴", approx(ent.dxf.ratio, ratio),
              f"ratio={rot(ent.dxf.ratio)} expected={rot(ratio)}")
        check(f"ELLIPSE[{idx}] start_param 符合公式",
              angle_diff(ent.dxf.start_param, sp) < 1e-2,
              f"start={rot(ent.dxf.start_param)} expected={rot(sp)}")
        check(f"ELLIPSE[{idx}] end_param 符合公式",
              angle_diff(ent.dxf.end_param, ep) < 1e-2,
              f"end={rot(ent.dxf.end_param)} expected={rot(ep)}")
        if a.get("lineType") == "DASHED":
            check(f"ELLIPSE[{idx}] DASHED 设 linetype", ent.dxf.linetype.upper() == "DASHED",
                  f"linetype={ent.dxf.linetype}")
        pts = sample_dxf_ellipse_points(ent.dxf.center.x, ent.dxf.center.y,
                                        ent.dxf.major_axis.x, ent.dxf.major_axis.y,
                                        ent.dxf.ratio, ent.dxf.start_param, ent.dxf.end_param)
        check(f"ELLIPSE[{idx}] 采样点几何与 app 椭圆弧一致",
              all(point_on_app_arc(a, x, -y, tol=0.05) for x, y in pts))

    # ── 脏整圆兜底 CIRCLE ──
    a4 = arcs[4]
    c_ent = min(circle_ent, key=lambda e: math.hypot(e.dxf.center.x - a4["centerX"],
                                                     e.dxf.center.y - (-a4["centerY"])))
    check("脏整圆 Arc 兜底 CIRCLE 圆心/半径",
          approx(c_ent.dxf.center.x, a4["centerX"]) and
          approx(c_ent.dxf.center.y, -a4["centerY"]) and
          approx(c_ent.dxf.radius, 15.0),
          f"c=({rot(c_ent.dxf.center.x)},{rot(c_ent.dxf.center.y)}) r={rot(c_ent.dxf.radius)}")

    # ── 脏整椭圆兜底 整 ELLIPSE ──
    a5 = arcs[5]
    full_ent = min(ellipse_ent, key=lambda e: math.hypot(e.dxf.center.x - a5["centerX"],
                                                         e.dxf.center.y - (-a5["centerY"])))
    (maj_x, maj_y), ratio, _, _ = expected_ellipse_params(a5)
    check("脏整椭圆 Arc 兜底整 ELLIPSE 参数（无部分弧 41/42 限制）",
          approx(full_ent.dxf.center.x, a5["centerX"]) and
          approx(full_ent.dxf.center.y, -a5["centerY"]) and
          approx(full_ent.dxf.major_axis.x, maj_x) and
          approx(full_ent.dxf.major_axis.y, maj_y) and
          approx(full_ent.dxf.ratio, ratio) and
          approx(full_ent.dxf.start_param, 0.0) and
          approx(full_ent.dxf.end_param, 2.0 * math.pi),
          f"center=({rot(full_ent.dxf.center.x)},{rot(full_ent.dxf.center.y)}) "
          f"major=({rot(full_ent.dxf.major_axis.x)},{rot(full_ent.dxf.major_axis.y)}) "
          f"ratio={rot(full_ent.dxf.ratio)} "
          f"params=({rot(full_ent.dxf.start_param)},{rot(full_ent.dxf.end_param)})")
    pts = sample_dxf_ellipse_points(full_ent.dxf.center.x, full_ent.dxf.center.y,
                                    full_ent.dxf.major_axis.x, full_ent.dxf.major_axis.y,
                                    full_ent.dxf.ratio,
                                    full_ent.dxf.start_param, full_ent.dxf.end_param)
    check("脏整椭圆兜底采样点几何与 app 整椭圆一致",
          all(point_on_app_arc(a5, x, -y, tol=0.05) for x, y in pts))

    # ── 无效几何：记告警并跳过，不中断其余实体 ──
    invalid = [
        {"type": "arc", "layerId": 0, "color": -16777216, "strokeWidth": 2,
         "centerX": 0.0, "centerY": 0.0, "radiusX": 0.0, "radiusY": 10.0,
         "rotation": 0.0, "startAngle": 0.0, "sweepAngle": 1.0},
        {"type": "arc", "layerId": 0, "color": -16777216, "strokeWidth": 2,
         "centerX": 0.0, "centerY": 0.0, "radiusX": 10.0, "radiusY": 10.0,
         "rotation": 0.0, "startAngle": 0.0, "sweepAngle": 1e-6},
        {"type": "arc", "layerId": 0, "color": -16777216, "strokeWidth": 2,
         "centerX": 0.0, "centerY": 0.0},  # 缺半径/角度
    ]
    valid_one = [{
        **{k: v for k, v in arcs[0].items() if k != "lineType"},
        "lineType": "SOLID", "centerX": 300.0,
    }]
    bad_bytes = m.scheda_json_to_dxf(json.dumps(build_scheda_json(invalid + valid_one, [])))
    warns = m.get_last_warnings()
    bad_doc, bad_auditor = recover.read(io.BytesIO(bad_bytes))
    bad_msp = bad_doc.modelspace()
    check("无效 arc: 记 warning 并跳过（3 条告警）",
          warns.count("arc:") == 3, f"warnings={warns!r}")
    check("无效 arc: 仅写出 1 个有效 ARC 且 audit 通过",
          len(list(bad_msp.query("ARC"))) == 1 and not bad_auditor.has_errors,
          f"n={len(list(bad_msp.query('ARC')))} errors={[str(e) for e in bad_auditor.errors]}")


# ═══ 验证入口 ═══

def main():
    sys.path.insert(0, APP_PY)
    import scheda_dxf_export as m  # 实际使用 App 内的导出引擎

    failures = []

    def check(name, cond, detail=""):
        if cond:
            print(f"  [PASS] {name}")
        else:
            failures.append(name)
            print(f"  [FAIL] {name} {detail}")

    # ── 竖屏 + 横屏两种输入的区间数字 ──
    portrait_ranges = [build_range_json(0.0, False), build_range_json(math.pi / 2, False)]
    landscape_ranges = [build_range_json(0.0, True), build_range_json(math.pi / 2, True)]
    images = build_image_json()

    dxf_bytes = m.scheda_json_to_dxf(json.dumps(build_scheda_json(landscape_ranges, images)))
    if m.get_last_warnings():
        failures.append("export_warnings")
        print(f"  [FAIL] 导出告警: {m.get_last_warnings()}")

    doc, auditor = recover.read(io.BytesIO(dxf_bytes))

    # ── ezdxf audit 通过 ──
    check("ezdxf audit 无错误", not auditor.has_errors,
          f"errors={[str(e) for e in auditor.errors]}")

    # ── DXF 版本 R2000+ ──
    check("DXF 版本 AC1015", doc.dxfversion == "AC1015", f"version={doc.dxfversion}")

    # ── 区间数字 TEXT：旋转角 / 对齐组 ──
    msp = doc.modelspace()
    texts = sorted(msp.query("TEXT"), key=lambda t: (t.dxf.text, t.dxf.insert.x, t.dxf.insert.y))
    check("TEXT 数量==4（横屏 2 个区间 × 2 端数字）", len(texts) == 4, f"n={len(texts)}")
    for t in texts:
        halign = t.dxf.get("halign", 0)
        valign = t.dxf.get("valign", 0)
        # MIDDLE_CENTER = halign 1 (CENTER) + valign 2 (MIDDLE)，对应组 72/73
        check(f"TEXT({t.dxf.text}) 对齐组 72/73=MIDDLE_CENTER", halign == 1 and valign == 2,
              f"72={halign} 73={valign}")
        check(f"TEXT({t.dxf.text}) 旋转角 == -90°（横屏，屏幕顺时针+90°→DXF 逆时针−90°）",
              approx(t.dxf.rotation, -90.0), f"rotation={t.dxf.rotation}")

    # ── 参考图 IMAGE 三件套 ──
    images_ent = list(msp.query("IMAGE"))
    check("IMAGE 实体存在", len(images_ent) == 1, f"n={len(images_ent)}")
    if images_ent:
        img = images_ent[0]
        idef_handle = img.dxf.image_def_handle
        idef = doc.entitydb.get(idef_handle) if idef_handle else None
        check("IMAGE 340 软指针完整（指向 IMAGEDEF）",
              idef is not None and idef.dxftype() == "IMAGEDEF",
              f"handle={idef_handle}")
        if idef is not None:
            fname = idef.dxf.filename
            check("IMAGEDEF 路径为相对文件名（非手机绝对路径）",
                  fname == "image_ref.jpg" and not os.path.isabs(fname),
                  f"filename={fname}")
        check("IMAGE 启用裁剪边界（clipping=1, boundary_type=2 矩形, 点数≥5）",
              int(img.dxf.clipping) == 1 and int(img.dxf.clipping_boundary_type) == 2
              and int(img.dxf.count_boundary_points) >= 5,
              f"clip={img.dxf.clipping} btype={img.dxf.clipping_boundary_type} "
              f"npts={img.dxf.count_boundary_points}")
        # 中心校验：App 旋转参考图是绕图片中心，导出后图片中心仍须落在 (cx, fy(cy))
        half_px_w = img.dxf.image_size[0] / 2.0
        half_px_h = img.dxf.image_size[1] / 2.0
        center = img.dxf.insert + img.dxf.u_pixel * half_px_w + img.dxf.v_pixel * half_px_h
        check("图片中心 == (cx, fy(cy))",
              approx(center.x, 100.0) and approx(center.y, -50.0),
              f"center=({rot(center.x)},{rot(center.y)})")

    # ── ACAD_IMAGE_DICT（IMAGEDEF 挂 named object dictionary） ──
    dict_ok = False
    try:
        dict_ok = doc.rootdict.get("ACAD_IMAGE_DICT") is not None
    except Exception:
        dict_ok = False
    check("ACAD_IMAGE_DICT 存在于 named object dictionary", dict_ok)

    # ── 竖屏输入的 TEXT 校验（旋转角应为 0） ──
    b2 = m.scheda_json_to_dxf(json.dumps(build_scheda_json(portrait_ranges, [])))
    doc2, auditor2 = recover.read(io.BytesIO(b2))
    check("竖屏：audit 无错误", not auditor2.has_errors)
    t2 = sorted(doc2.modelspace().query("TEXT"),
                key=lambda t: (t.dxf.text, t.dxf.insert.x, t.dxf.insert.y))
    check("竖屏：TEXT 数量==4", len(t2) == 4, f"n={len(t2)}")
    for t in t2:
        check(f"竖屏 TEXT({t.dxf.text}) 旋转角==0", approx(t.dxf.rotation, 0.0),
              f"rotation={t.dxf.rotation}")

    # ── Arc 图元导出（ARC / ELLIPSE / 兜底 / 无效几何 / audit） ──
    verify_arcs(m, check)

    print()
    if failures:
        print(f"FAILED ({len(failures)}): {failures}")
        return 1
    print("ALL DXF VERIFY CHECKS PASSED")
    return 0


if __name__ == "__main__":
    sys.exit(main())
