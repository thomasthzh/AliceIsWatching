"""Deterministic native art compiler for AliceIsWatching v2.2 Masterpiece Polish.

Reads single-source design JSONs:
  - design/tokens.json
  - design/icons/catalog.json
  - design/art/marks.json (incl. procedural 6-fold Codex rosette, EVENODD DeepSeek Whale, multi-stop LinearGradient Antigravity, refined Alice)
  - design/art/launcher.json
  - design/art/first_run.json
  - design/art/network.json

Emits:
  - android/src/Marks.java (100% pure cubic-Bezier transparent vectors, prebuilt static LinearGradient shaders, ZERO per-draw allocation, ZERO raster fallback)
  - android/res/drawable/{ic_launcher_bg,ic_launcher_fg,ic_launcher_mono,mark,ic_splash_logo}.xml
  - android/res/values/styles.xml & android/res/values-v31/styles.xml
  - 3-mirror byte-identical Cordis CSP-safe static whitelist descriptor module:
      * THZH-Alice/src/plugins/watching/art-assets.mjs
      * THZH-Alice-Marketplace/plugins/alice-watching/art-assets.mjs
      * repo/cordis-plugin/art-assets.mjs
"""
from __future__ import annotations

from pathlib import Path
import hashlib
import json
import math
import sys

from PIL import Image, ImageDraw

sys.path.insert(0, str(Path(__file__).resolve().parent))
import gen_icons  # noqa: E402

KAPPA = gen_icons.KAPPA

CORDIS_MIRRORS = [
    Path(r"c:\Users\thoma\Desktop\爱丽丝想干嘛干嘛\THZH-Alice\src\plugins\watching\art-assets.mjs"),
    Path(r"c:\Users\thoma\Desktop\爱丽丝想干嘛干嘛\THZH-Alice-Marketplace\plugins\alice-watching\art-assets.mjs"),
    Path(r"H:\THZH-Profile-Hub\projects\alice-is-watching\repo\cordis-plugin\art-assets.mjs"),
]


def _fmt_f(v: float) -> str:
    s = f"{v:.4f}".rstrip("0").rstrip(".")
    if s in ("-0", ""):
        s = "0"
    return s + "f"


def _fmt_svg(v: float) -> str:
    s = f"{v:.3f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def segs_to_svg_d(segs: list[tuple]) -> str:
    out = []
    for seg in segs:
        op = seg[0]
        if op == "M":
            out.append(f"M{_fmt_svg(seg[1])} {_fmt_svg(seg[2])}")
        elif op == "L":
            out.append(f"L{_fmt_svg(seg[1])} {_fmt_svg(seg[2])}")
        elif op == "C":
            out.append(
                f"C{_fmt_svg(seg[1])} {_fmt_svg(seg[2])} "
                f"{_fmt_svg(seg[3])} {_fmt_svg(seg[4])} "
                f"{_fmt_svg(seg[5])} {_fmt_svg(seg[6])}"
            )
        elif op == "Z":
            out.append("Z")
    return "".join(out)


def _rot_pt(x: float, y: float, cx: float, cy: float, deg: float) -> tuple[float, float]:
    rad = math.radians(deg)
    ca, sa = math.cos(rad), math.sin(rad)
    dx, dy = x - cx, y - cy
    return (cx + dx * ca - dy * sa, cy + dx * sa + dy * ca)


def build_procedural_codex_layers(proc: dict) -> list[dict]:
    """Generate exact 6-fold 60-degree rotationally symmetric interlocking hexagonal blossom."""
    cx = float(proc["cx"])
    cy = float(proc["cy"])
    r_in = float(proc["innerRadius"])

    # Canonical petal #0 around (cx, cy):
    # Inner hexagon vertices at angles -90, -30, 30, 90, 150, 210 deg:
    # V0 = (50, 50 - r_in), V1 = (50 + r_in*cos30, 50 - r_in*0.5), etc.
    # Each petal starts at V0 (going straight up tangent to edge V5->V0), curves cleanly
    # around a rounded 60-deg lobe at radius ~39, and locks smoothly into V1!
    h30 = math.sqrt(3.0) * 0.5
    v0x, v0y = cx, cy - r_in
    v1x, v1y = cx + r_in * h30, cy - r_in * 0.5
    # Base cubic petal defined in canonical 0-deg frame (symmetric smooth OpenAI/Codex knot loop)
    base_segs = [
        ("M", v0x, v0y),
        ("L", cx, cy - 30.8),
        ("C", cx, cy - 39.2, cx + 8.6, cy - 42.6, cx + 15.8, cy - 38.4),
        ("L", cx + 27.0, cy - 31.9),
        ("C", cx + 33.8, cy - 28.0, cx + 34.4, cy - 18.8, cx + 27.6, cy - 14.4),
        ("L", v1x, v1y),
    ]

    petal_segs: list[tuple] = []
    for k in range(6):
        ang = k * 60.0
        for seg in base_segs:
            op = seg[0]
            if op in ("M", "L"):
                rx, ry = _rot_pt(seg[1], seg[2], cx, cy, ang)
                petal_segs.append((op, rx, ry))
            elif op == "C":
                p1 = _rot_pt(seg[1], seg[2], cx, cy, ang)
                p2 = _rot_pt(seg[3], seg[4], cx, cy, ang)
                p3 = _rot_pt(seg[5], seg[6], cx, cy, ang)
                petal_segs.append(("C", p1[0], p1[1], p2[0], p2[1], p3[0], p3[1]))

    # Inner exact regular hexagon core
    hex_segs: list[tuple] = []
    for k in range(6):
        hx, hy = _rot_pt(v0x, v0y, cx, cy, k * 60.0)
        hex_segs.append(("M" if k == 0 else "L", hx, hy))
    hex_segs.append(("Z",))

    return [
        {
            "id": "rosette_petals",
            "mode": "stroke",
            "fillRule": "WINDING",
            "strokeWidth": float(proc["strokeWidth"]),
            "darkColor": proc["darkColor"],
            "lightColor": proc["lightColor"],
            "alpha": 1.0,
            "segs": petal_segs,
        },
        {
            "id": "rosette_hex_core",
            "mode": "stroke",
            "fillRule": "WINDING",
            "strokeWidth": float(proc["coreStrokeWidth"]),
            "darkColor": proc["coreDarkColor"],
            "lightColor": proc["coreLightColor"],
            "alpha": 1.0,
            "segs": hex_segs,
        },
    ]


def flatten_segs_to_polylines(segs: list[tuple], scale: float = 1.0, tx: float = 0.0, ty: float = 0.0, steps: int = 24) -> list[tuple[list[tuple[float, float]], bool]]:
    polys: list[tuple[list[tuple[float, float]], bool]] = []
    cur: list[tuple[float, float]] = []
    cx = cy = sx = sy = 0.0

    def pt(x: float, y: float) -> tuple[float, float]:
        return (x * scale + tx, y * scale + ty)

    for seg in segs:
        op = seg[0]
        if op == "M":
            if len(cur) >= 2:
                polys.append((cur, False))
            cx, cy = seg[1], seg[2]
            sx, sy = cx, cy
            cur = [pt(cx, cy)]
        elif op == "L":
            cx, cy = seg[1], seg[2]
            cur.append(pt(cx, cy))
        elif op == "C":
            _, x1, y1, x2, y2, x3, y3 = seg
            p0x, p0y = cx, cy
            for i in range(1, steps + 1):
                t = i / steps
                mt = 1.0 - t
                bx = mt**3 * p0x + 3 * mt**2 * t * x1 + 3 * mt * t**2 * x2 + t**3 * x3
                by = mt**3 * p0y + 3 * mt**2 * t * y1 + 3 * mt * t**2 * y2 + t**3 * y3
                cur.append(pt(bx, by))
            cx, cy = x3, y3
        elif op == "Z":
            if cur:
                cur.append(pt(sx, sy))
                polys.append((cur, True))
                cur = []
            cx, cy = sx, sy
    if len(cur) >= 2:
        polys.append((cur, False))
    return polys


def rasterize_even_odd_mask(polys: list[tuple[list[tuple[float, float]], bool]], size: int) -> Image.Image:
    """Exact EVENODD parity mask via XOR compositing of each closed subpath."""
    mask = Image.new("L", (size, size), 0)
    mpx = mask.load()
    for poly, closed in polys:
        if len(poly) < 3:
            continue
        sub = Image.new("L", (size, size), 0)
        ImageDraw.Draw(sub).polygon(poly, fill=255)
        spx = sub.load()
        bb = sub.getbbox()
        if not bb:
            continue
        for y in range(bb[1], bb[3]):
            for x in range(bb[0], bb[2]):
                if spx[x, y]:
                    mpx[x, y] = 0 if mpx[x, y] else 255
    return mask


def rasterize_mark_alpha(layers: list[dict], artboard: float, res: int = 256) -> Image.Image:
    """Supersampled alpha rasterizer supporting EVENODD & strokes for exact optical centroid."""
    img = Image.new("L", (res, res), 0)
    draw = ImageDraw.Draw(img)
    sc = res / artboard
    for layer in layers:
        mode = layer["mode"]
        fill_rule = layer.get("fillRule", "WINDING")
        sw = max(1, int(round(float(layer.get("strokeWidth", 3.0)) * sc)))
        alpha_val = max(1, min(255, int(round(float(layer.get("alpha", 1.0)) * 255))))
        polys = flatten_segs_to_polylines(layer["segs"], sc, 0.0, 0.0, steps=24)
        if mode == "fill" and fill_rule == "EVENODD" and len(polys) > 1:
            eo = rasterize_even_odd_mask(polys, res)
            epx = eo.load()
            ipx = img.load()
            bb = eo.getbbox()
            if bb:
                for y in range(bb[1], bb[3]):
                    for x in range(bb[0], bb[2]):
                        if epx[x, y]:
                            ipx[x, y] = max(ipx[x, y], alpha_val)
        else:
            for poly, closed in polys:
                if mode == "fill" and len(poly) >= 3:
                    draw.polygon(poly, fill=alpha_val)
                elif len(poly) >= 2:
                    draw.line(poly, fill=alpha_val, width=sw, joint="curve")
                    r = sw * 0.5
                    for px, py in (poly[0], poly[-1]):
                        draw.ellipse((px - r, py - r, px + r, py + r), fill=alpha_val)
    return img


def compile_mark_layers(mark_spec: dict) -> list[dict]:
    if "procedural" in mark_spec:
        proc = mark_spec["procedural"]
        if proc.get("type") == "codex_rosette_6fold":
            return build_procedural_codex_layers(proc)
        raise ValueError(f"Unknown procedural mark type: {proc.get('type')}")
    out = []
    for layer in mark_spec["layers"]:
        segs: list[tuple] = []
        for raw in layer["cmds"]:
            segs.extend(gen_icons.compile_cmd_to_canonical(raw, KAPPA))
        out.append({
            **layer,
            "fillRule": layer.get("fillRule", "WINDING"),
            "segs": segs,
        })
    return out


def compute_optical_metrics(mark_name: str, mark_spec: dict, artboard: float, target_fill: float) -> dict:
    compiled_layers = compile_mark_layers(mark_spec)
    res = 256
    alpha_img = rasterize_mark_alpha(compiled_layers, artboard, res=res)
    bbox = alpha_img.getbbox()
    if not bbox:
        raise ValueError(f"Empty raster for mark '{mark_name}'")
    x0, y0, x1, y1 = bbox
    px = alpha_img.load()
    cx_num = cy_num = a_sum = 0.0
    for y in range(y0, y1):
        for x in range(x0, x1):
            a = px[x, y]
            if a > 0:
                cx_num += (x + 0.5) * a
                cy_num += (y + 0.5) * a
                a_sum += a
    cx = (cx_num / a_sum) * (artboard / res)
    cy = (cy_num / a_sum) * (artboard / res)
    bw = (x1 - x0) * (artboard / res)
    bh = (y1 - y0) * (artboard / res)
    bx_mid = ((x0 + x1) * 0.5) * (artboard / res)
    by_mid = ((y0 + y1) * 0.5) * (artboard / res)

    bx0 = x0 * (artboard / res)
    by0 = y0 * (artboard / res)
    bx1 = x1 * (artboard / res)
    by1 = y1 * (artboard / res)
    bias_x, bias_y = map(float, mark_spec.get("opticalBias", [0.0, 0.0]))
    anchor_x = cx + bias_x * 0.15
    anchor_y = cy + bias_y * 0.15
    margin = 3.0
    max_half_x = max(anchor_x - bx0, bx1 - anchor_x, 1.0)
    max_half_y = max(anchor_y - by0, by1 - anchor_y, 1.0)
    scale_fill = (artboard * target_fill) / max(bw, bh)
    scale_fit = (artboard * 0.5 - margin) / max(max_half_x, max_half_y)
    scale = min(scale_fill, scale_fit)
    tx = artboard * 0.5 - anchor_x * scale
    ty = artboard * 0.5 - anchor_y * scale

    final_cx = cx * scale + tx
    final_cy = cy * scale + ty
    err_dp_24 = math.hypot(final_cx - 50.0, final_cy - 50.0) * (24.0 / artboard)
    limit = 0.05 if mark_name == "codex" else (0.15 if mark_name == "dsh" else 0.5)
    if err_dp_24 > limit:
        raise SystemExit(
            f"OPTICAL CENTROID FAIL: mark '{mark_name}' err={err_dp_24:.4f}dp > {limit}dp "
            f"(cx={cx:.2f}, cy={cy:.2f}, final=({final_cx:.2f},{final_cy:.2f}))"
        )

    return {
        "layers": compiled_layers,
        "scale": scale,
        "tx": tx,
        "ty": ty,
        "rawCentroid": (cx, cy),
        "finalCentroid": (final_cx, final_cy),
        "centroidErrorDp": err_dp_24,
        "rawBbox": (x0 * artboard / res, y0 * artboard / res, x1 * artboard / res, y1 * artboard / res),
    }


def _argb_hex_with_alpha(color_hex: str, alpha: float) -> str:
    a, r, g, b = gen_icons.parse_hex_argb(color_hex)
    eff_a = max(0, min(255, int(round(a * alpha))))
    return f"0x{eff_a:02X}{r:02X}{g:02X}{b:02X}"


def emit_marks_java(marks_cfg: dict, compiled_marks: dict[str, dict]) -> str:
    artboard = float(marks_cfg["artboard"])
    lines = [
        "// AUTO-GENERATED by tools/gen_native_art.py from design/art/marks.json (v2.2.0).",
        "// P0-01: 100% pure cubic-Bezier transparent brand marks (vector-only, prebuilt static shaders, zero per-draw allocation).",
        "package studio.prism.deck;",
        "",
        "import android.graphics.Canvas;",
        "import android.graphics.LinearGradient;",
        "import android.graphics.Paint;",
        "import android.graphics.Path;",
        "import android.graphics.Shader;",
        "import java.util.Collections;",
        "import java.util.HashMap;",
        "import java.util.Locale;",
        "import java.util.Map;",
        "",
        "public final class Marks {",
        f"    public static final float ARTBOARD = {artboard}f;",
        "    public static final String UNKNOWN = \"unknown\";",
        "",
        "    private static final class Layer {",
        "        final Path path;",
        "        final boolean fill;",
        "        final float strokeWidth;",
        "        final int darkColor;",
        "        final int lightColor;",
        "        final Shader darkShader;",
        "        final Shader lightShader;",
        "        Layer(Path path, boolean fill, float strokeWidth, int darkColor, int lightColor, Shader darkShader, Shader lightShader) {",
        "            this.path = path; this.fill = fill; this.strokeWidth = strokeWidth;",
        "            this.darkColor = darkColor; this.lightColor = lightColor;",
        "            this.darkShader = darkShader; this.lightShader = lightShader;",
        "        }",
        "    }",
        "",
        "    private static final class Spec {",
        "        final Layer[] layers;",
        "        final float scale, tx, ty, centroidErrDp;",
        "        Spec(Layer[] layers, float scale, float tx, float ty, float centroidErrDp) {",
        "            this.layers = layers; this.scale = scale; this.tx = tx; this.ty = ty; this.centroidErrDp = centroidErrDp;",
        "        }",
        "    }",
        "",
        "    private static final Map<String, Spec> SPECS;",
        "    static {",
        "        Map<String, Spec> m = new HashMap<>();",
    ]

    for mark_name in sorted(compiled_marks.keys()):
        cm = compiled_marks[mark_name]
        layers = cm["layers"]
        lines.append(f"        {{ Layer[] ls = new Layer[{len(layers)}];")
        for idx, layer in enumerate(layers):
            lines.append("          { Path p = new Path();")
            if layer.get("fillRule") == "EVENODD":
                lines.append("            p.setFillType(Path.FillType.EVEN_ODD);")
            for seg in layer["segs"]:
                op = seg[0]
                if op == "M":
                    lines.append(f"            p.moveTo({_fmt_f(seg[1])}, {_fmt_f(seg[2])});")
                elif op == "L":
                    lines.append(f"            p.lineTo({_fmt_f(seg[1])}, {_fmt_f(seg[2])});")
                elif op == "C":
                    lines.append(
                        f"            p.cubicTo({_fmt_f(seg[1])}, {_fmt_f(seg[2])}, "
                        f"{_fmt_f(seg[3])}, {_fmt_f(seg[4])}, {_fmt_f(seg[5])}, {_fmt_f(seg[6])});"
                    )
                elif op == "Z":
                    lines.append("            p.close();")
            is_fill = "true" if layer["mode"] == "fill" else "false"
            sw = float(layer.get("strokeWidth", 0.0))
            alpha = float(layer.get("alpha", 1.0))
            dark_hex = _argb_hex_with_alpha(layer["darkColor"], alpha)
            light_hex = _argb_hex_with_alpha(layer["lightColor"], alpha)
            grad = layer.get("gradient")
            if grad:
                ds = ", ".join(_argb_hex_with_alpha(c, alpha) for c in grad["darkStops"])
                ls_c = ", ".join(_argb_hex_with_alpha(c, alpha) for c in grad["lightStops"])
                pos = ", ".join(_fmt_f(float(v)) for v in grad["positions"])
                lines.append(
                    f"            Shader dSh = new LinearGradient({_fmt_f(grad['x0'])}, {_fmt_f(grad['y0'])}, "
                    f"{_fmt_f(grad['x1'])}, {_fmt_f(grad['y1'])}, new int[]{{{ds}}}, new float[]{{{pos}}}, Shader.TileMode.CLAMP);"
                )
                lines.append(
                    f"            Shader lSh = new LinearGradient({_fmt_f(grad['x0'])}, {_fmt_f(grad['y0'])}, "
                    f"{_fmt_f(grad['x1'])}, {_fmt_f(grad['y1'])}, new int[]{{{ls_c}}}, new float[]{{{pos}}}, Shader.TileMode.CLAMP);"
                )
                lines.append(
                    f"            ls[{idx}] = new Layer(p, {is_fill}, {_fmt_f(sw)}, {dark_hex}, {light_hex}, dSh, lSh); }}"
                )
            else:
                lines.append(
                    f"            ls[{idx}] = new Layer(p, {is_fill}, {_fmt_f(sw)}, {dark_hex}, {light_hex}, null, null); }}"
                )
        lines.append(
            f"          m.put(\"{mark_name}\", new Spec(ls, {_fmt_f(cm['scale'])}, {_fmt_f(cm['tx'])}, "
            f"{_fmt_f(cm['ty'])}, {_fmt_f(cm['centroidErrorDp'])})); }}"
        )

    lines.extend([
        "        SPECS = Collections.unmodifiableMap(m);",
        "    }",
        "",
        "    private Marks() {}",
        "",
        "    public static String canonical(String name) {",
        "        if (name == null) return UNKNOWN;",
        "        String k = name.trim().toLowerCase(Locale.ROOT);",
        "        if (\"alice\".equals(k) || \"logo\".equals(k)) return \"alice\";",
        "        if (\"codex\".equals(k) || \"cd\".equals(k)) return \"codex\";",
        "        if (\"antigravity\".equals(k) || \"ag\".equals(k) || \"anti\".equals(k)) return \"antigravity\";",
        "        if (\"dsh\".equals(k) || \"ds\".equals(k)) return \"dsh\";",
        "        return UNKNOWN;",
        "    }",
        "",
        "    public static float opticalCentroidErrorDp(String name) {",
        "        Spec s = SPECS.get(canonical(name));",
        "        return s != null ? s.centroidErrDp : 0f;",
        "    }",
        "",
        "    public static void draw(Canvas canvas, Paint paint, String name, float size) {",
        "        draw(canvas, paint, name, 0f, 0f, size, false);",
        "    }",
        "",
        "    public static void draw(Canvas canvas, Paint paint, String name, float size, boolean lightSurface) {",
        "        draw(canvas, paint, name, 0f, 0f, size, lightSurface);",
        "    }",
        "",
        "    public static void draw(Canvas canvas, Paint paint, String name, float left, float top, float size, boolean lightSurface) {",
        "        if (canvas == null || paint == null || size <= 0f) return;",
        "        Spec spec = SPECS.get(canonical(name));",
        "        if (spec == null) spec = SPECS.get(UNKNOWN);",
        "        float u = size / ARTBOARD;",
        "        int sc = canvas.save();",
        "        canvas.translate(left, top);",
        "        canvas.scale(u, u);",
        "        canvas.translate(spec.tx, spec.ty);",
        "        canvas.scale(spec.scale, spec.scale);",
        "        paint.setColorFilter(null);",
        "        paint.setStrokeCap(Paint.Cap.ROUND);",
        "        paint.setStrokeJoin(Paint.Join.ROUND);",
        "        for (int i = 0; i < spec.layers.length; i++) {",
        "            Layer l = spec.layers[i];",
        "            Shader sh = lightSurface ? l.lightShader : l.darkShader;",
        "            paint.setShader(sh);",
        "            paint.setColor(sh != null ? 0xFFFFFFFF : (lightSurface ? l.lightColor : l.darkColor));",
        "            if (l.fill) {",
        "                paint.setStyle(Paint.Style.FILL);",
        "            } else {",
        "                paint.setStyle(Paint.Style.STROKE);",
        "                paint.setStrokeWidth(l.strokeWidth);",
        "            }",
        "            canvas.drawPath(l.path, paint);",
        "        }",
        "        paint.setShader(null);",
        "        canvas.restoreToCount(sc);",
        "    }",
        "}",
        "",
    ])
    return "\n".join(lines)


def emit_launcher_xmls(repo: Path, launcher_cfg: dict, compiled_marks: dict[str, dict]):
    res_drawable = repo / "android" / "res" / "drawable"
    res_values = repo / "android" / "res" / "values"
    res_values_v31 = repo / "android" / "res" / "values-v31"
    res_drawable.mkdir(parents=True, exist_ok=True)
    res_values.mkdir(parents=True, exist_ok=True)
    res_values_v31.mkdir(parents=True, exist_ok=True)

    ad = launcher_cfg["adaptive"]
    vp = int(ad["viewport"])

    bg_lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        f'    android:width="{vp}dp"',
        f'    android:height="{vp}dp"',
        f'    android:viewportWidth="{vp}"',
        f'    android:viewportHeight="{vp}">',
    ]
    for lyr in ad["bgLayers"]:
        attrs = [f'android:pathData="{lyr["pathData"]}"']
        for k in ("fillColor", "fillAlpha", "strokeColor", "strokeAlpha", "strokeWidth"):
            if k in lyr:
                attrs.append(f'android:{k}="{lyr[k]}"')
        bg_lines.append("    <path " + " ".join(attrs) + " />")
    bg_lines.append("</vector>\n")
    (res_drawable / "ic_launcher_bg.xml").write_text("\n".join(bg_lines), encoding="utf-8", newline="\n")

    fg_t = ad["fgTransform"]
    alice = compiled_marks[ad["fgMark"]]
    fg_lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        f'    android:width="{vp}dp"',
        f'    android:height="{vp}dp"',
        f'    android:viewportWidth="{vp}"',
        f'    android:viewportHeight="{vp}">',
        f'    <group android:translateX="{fg_t["translateX"]}" android:translateY="{fg_t["translateY"]}" '
        f'android:scaleX="{fg_t["scale"]}" android:scaleY="{fg_t["scale"]}">',
    ]
    for lyr in alice["layers"]:
        d = segs_to_svg_d(lyr["segs"])
        alpha = float(lyr.get("alpha", 1.0))
        if lyr["mode"] == "fill":
            a_attr = f' android:fillAlpha="{alpha:.2f}"' if alpha < 0.999 else ""
            fg_lines.append(f'        <path android:pathData="{d}" android:fillColor="{lyr["darkColor"]}"{a_attr} />')
        else:
            a_attr = f' android:strokeAlpha="{alpha:.2f}"' if alpha < 0.999 else ""
            fg_lines.append(
                f'        <path android:pathData="{d}" android:strokeColor="{lyr["darkColor"]}" '
                f'android:strokeWidth="{lyr["strokeWidth"]}" android:strokeLineCap="round" '
                f'android:strokeLineJoin="round"{a_attr} />'
            )
    fg_lines.append("    </group>")
    fg_lines.append("</vector>\n")
    (res_drawable / "ic_launcher_fg.xml").write_text("\n".join(fg_lines), encoding="utf-8", newline="\n")

    mono_lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        f'    android:width="{vp}dp"',
        f'    android:height="{vp}dp"',
        f'    android:viewportWidth="{vp}"',
        f'    android:viewportHeight="{vp}">',
    ]
    for lyr in ad["monoLayers"]:
        ft = f' android:fillType="{lyr["fillType"]}"' if "fillType" in lyr else ""
        mono_lines.append(
            f'    <path android:pathData="{lyr["pathData"]}" android:fillColor="{lyr["fillColor"]}"{ft} />'
        )
    mono_lines.append("</vector>\n")
    (res_drawable / "ic_launcher_mono.xml").write_text("\n".join(mono_lines), encoding="utf-8", newline="\n")

    mark_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_bg" />
    <foreground android:drawable="@drawable/ic_launcher_fg" />
    <monochrome android:drawable="@drawable/ic_launcher_mono" />
</adaptive-icon>
"""
    (res_drawable / "mark.xml").write_text(mark_xml, encoding="utf-8", newline="\n")

    sp = launcher_cfg["splash"]
    svp = int(sp["viewport"])
    sp_lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        f'    android:width="{svp}dp"',
        f'    android:height="{svp}dp"',
        f'    android:viewportWidth="{svp}"',
        f'    android:viewportHeight="{svp}">',
    ]
    for ring in sp["haloRings"]:
        r_segs = gen_icons._circle_segments(float(ring["cx"]), float(ring["cy"]), float(ring["r"]), KAPPA)
        sp_lines.append(
            f'    <path android:pathData="{segs_to_svg_d(r_segs)}" '
            f'android:strokeColor="{ring["strokeColor"]}" android:strokeAlpha="{ring["strokeAlpha"]}" '
            f'android:strokeWidth="{ring["strokeWidth"]}" />'
        )
    sp_lines.append(
        f'    <group android:translateX="{sp["translateX"]}" android:translateY="{sp["translateY"]}" '
        f'android:scaleX="{sp["scale"]}" android:scaleY="{sp["scale"]}">'
    )
    for lyr in alice["layers"]:
        d = segs_to_svg_d(lyr["segs"])
        alpha = float(lyr.get("alpha", 1.0))
        if lyr["mode"] == "fill":
            a_attr = f' android:fillAlpha="{alpha:.2f}"' if alpha < 0.999 else ""
            sp_lines.append(f'        <path android:pathData="{d}" android:fillColor="{lyr["darkColor"]}"{a_attr} />')
        else:
            a_attr = f' android:strokeAlpha="{alpha:.2f}"' if alpha < 0.999 else ""
            sp_lines.append(
                f'        <path android:pathData="{d}" android:strokeColor="{lyr["darkColor"]}" '
                f'android:strokeWidth="{lyr["strokeWidth"]}" android:strokeLineCap="round" '
                f'android:strokeLineJoin="round"{a_attr} />'
            )
    sp_lines.append("    </group>")
    sp_lines.append("</vector>\n")
    (res_drawable / "ic_splash_logo.xml").write_text("\n".join(sp_lines), encoding="utf-8", newline="\n")

    styles_base = """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="night">#0E1015</color>
    <style name="Alice" parent="android:style/Theme.Material.NoActionBar">
        <item name="android:windowBackground">#0E1015</item>
        <item name="android:statusBarColor">#0E1015</item>
        <item name="android:navigationBarColor">#0E1015</item>
        <item name="android:colorAccent">#74E3C2</item>
        <item name="android:fontFamily">sans-serif</item>
        <item name="android:windowLightStatusBar">false</item>
        <item name="android:windowLightNavigationBar">false</item>
        <item name="android:windowActionModeOverlay">true</item>
    </style>
</resources>
"""
    styles_v31 = """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="Alice" parent="android:style/Theme.Material.NoActionBar">
        <item name="android:windowBackground">#0E1015</item>
        <item name="android:statusBarColor">#0E1015</item>
        <item name="android:navigationBarColor">#0E1015</item>
        <item name="android:colorAccent">#74E3C2</item>
        <item name="android:fontFamily">sans-serif</item>
        <item name="android:windowLightStatusBar">false</item>
        <item name="android:windowLightNavigationBar">false</item>
        <item name="android:windowActionModeOverlay">true</item>
        <item name="android:windowSplashScreenBackground">#0E1015</item>
        <item name="android:windowSplashScreenAnimatedIcon">@drawable/ic_splash_logo</item>
        <item name="android:windowSplashScreenIconBackgroundColor">#0E1015</item>
    </style>
</resources>
"""
    (res_values / "styles.xml").write_text(styles_base, encoding="utf-8", newline="\n")
    (res_values_v31 / "styles.xml").write_text(styles_v31, encoding="utf-8", newline="\n")


def _build_icon_descriptor(layers: list[dict], stroke_w: float) -> dict:
    children = []
    for lyr in layers:
        d = segs_to_svg_d(lyr["segs"])
        attrs: dict[str, str] = {"d": d}
        slot = lyr["slot"]
        color_ref = "currentColor" if slot != "accent" else "var(--aw-accent, currentColor)"
        if lyr["mode"] == "fill":
            attrs["fill"] = color_ref
            attrs["stroke"] = "none"
            if lyr["fillRule"] == "EVENODD":
                attrs["fill-rule"] = "evenodd"
        else:
            attrs["fill"] = "none"
            attrs["stroke"] = color_ref
            attrs["stroke-width"] = _fmt_svg(stroke_w)
            attrs["stroke-linecap"] = "round"
            attrs["stroke-linejoin"] = "round"
        if lyr["alpha"] < 0.999:
            attrs["opacity"] = _fmt_svg(lyr["alpha"])
        children.append({"tag": "path", "attrs": attrs})
    return {
        "tag": "svg",
        "attrs": {"viewBox": "0 0 24 24", "fill": "none", "aria-hidden": "true"},
        "children": children,
    }


def _build_mark_descriptor(cm: dict, light_surface: bool) -> dict:
    """Strictly whitelist-only SVG descriptors (svg/g/path/circle/rect/line/polyline — zero url()/defs)."""
    g_children = []
    for lyr in cm["layers"]:
        d = segs_to_svg_d(lyr["segs"])
        col = lyr["lightColor"] if light_surface else lyr["darkColor"]
        attrs: dict[str, str] = {"d": d}
        if lyr["mode"] == "fill":
            attrs["fill"] = col
            attrs["stroke"] = "none"
            if lyr.get("fillRule") == "EVENODD":
                attrs["fill-rule"] = "evenodd"
        else:
            attrs["fill"] = "none"
            attrs["stroke"] = col
            attrs["stroke-width"] = _fmt_svg(float(lyr["strokeWidth"]))
            attrs["stroke-linecap"] = "round"
            attrs["stroke-linejoin"] = "round"
        if float(lyr.get("alpha", 1.0)) < 0.999:
            attrs["opacity"] = _fmt_svg(float(lyr["alpha"]))
        g_children.append({"tag": "path", "attrs": attrs})
    tr = f"translate({_fmt_svg(cm['tx'])} {_fmt_svg(cm['ty'])}) scale({_fmt_svg(cm['scale'])})"
    return {
        "tag": "svg",
        "attrs": {"viewBox": "0 0 100 100", "fill": "none", "aria-hidden": "true"},
        "children": [
            {"tag": "g", "attrs": {"transform": tr}, "children": g_children}
        ],
    }


def _build_scene_descriptors(first_run: dict, network: dict, tokens: dict) -> dict:
    sh = tokens["shell"]
    fp = first_run["firstPair"]
    dx1, dy1, dx2, dy2, dr = fp["desktopRect"]
    px1, py1, px2, py2, pr = fp["phoneRect"]
    rcx, rcy = fp["reticleCenter"]
    rr = fp["reticleRadius"]
    bl = fp["brokenLinkLeft"]
    br = fp["brokenLinkRight"]

    first_pair_desc = {
        "tag": "svg",
        "attrs": {"viewBox": "0 0 240 140", "fill": "none", "aria-hidden": "true"},
        "children": [
            {"tag": "rect", "attrs": {"x": str(dx1), "y": str(dy1), "width": str(dx2 - dx1), "height": str(dy2 - dy1), "rx": str(dr), "fill": sh["surface"], "stroke": sh["edgeStrong"], "stroke-width": "2"}},
            {"tag": "line", "attrs": {"x1": "30", "y1": "50", "x2": "56", "y2": "50", "stroke": sh["accent"], "stroke-width": "2.4", "stroke-linecap": "round"}},
            {"tag": "line", "attrs": {"x1": "30", "y1": "62", "x2": "72", "y2": "62", "stroke": sh["muted"], "stroke-width": "2", "stroke-linecap": "round"}},
            {"tag": "line", "attrs": {"x1": "54", "y1": "94", "x2": "54", "y2": "106", "stroke": sh["edgeStrong"], "stroke-width": "2.4", "stroke-linecap": "round"}},
            {"tag": "line", "attrs": {"x1": "36", "y1": "106", "x2": "72", "y2": "106", "stroke": sh["edgeStrong"], "stroke-width": "2.4", "stroke-linecap": "round"}},
            {"tag": "line", "attrs": {"x1": str(bl[0]), "y1": str(bl[1]), "x2": str(bl[2]), "y2": str(bl[3]), "stroke": sh["info"], "stroke-width": "2", "stroke-dasharray": "4 4", "stroke-linecap": "round"}},
            {"tag": "circle", "attrs": {"cx": str(rcx), "cy": str(rcy), "r": str(rr), "fill": sh["elevated"], "stroke": sh["accent"], "stroke-width": "2"}},
            {"tag": "rect", "attrs": {"x": str(rcx - 7), "y": str(rcy - 7), "width": "14", "height": "14", "rx": "3", "stroke": sh["ink"], "stroke-width": "1.8"}},
            {"tag": "line", "attrs": {"x1": str(br[0]), "y1": str(br[1]), "x2": str(br[2]), "y2": str(br[3]), "stroke": sh["info"], "stroke-width": "2", "stroke-dasharray": "4 4", "stroke-linecap": "round"}},
            {"tag": "rect", "attrs": {"x": str(px1), "y": str(py1), "width": str(px2 - px1), "height": str(py2 - py1), "rx": str(pr), "fill": sh["surface"], "stroke": sh["edgeStrong"], "stroke-width": "2"}},
            {"tag": "line", "attrs": {"x1": "190", "y1": "34", "x2": "206", "y2": "34", "stroke": sh["muted"], "stroke-width": "2", "stroke-linecap": "round"}},
            {"tag": "rect", "attrs": {"x": "184", "y": "48", "width": "28", "height": "28", "rx": "5", "stroke": sh["accent"], "stroke-width": "1.8"}},
        ],
    }

    hub = network["topology"]
    hcx, hcy = hub["hubCenter"]
    network_hub_desc = {
        "tag": "svg",
        "attrs": {"viewBox": "0 0 280 132", "fill": "none", "aria-hidden": "true"},
        "children": [
            {"tag": "circle", "attrs": {"cx": str(hcx), "cy": str(hcy), "r": "52", "stroke": sh["edge"], "stroke-width": "1.4", "stroke-dasharray": "4 5"}},
            {"tag": "line", "attrs": {"x1": "56", "y1": "44", "x2": str(hcx - 18), "y2": str(hcy - 6), "stroke": sh["info"], "stroke-width": "2", "stroke-linecap": "round"}},
            {"tag": "line", "attrs": {"x1": "224", "y1": "44", "x2": str(hcx + 18), "y2": str(hcy - 6), "stroke": sh["muted"], "stroke-width": "1.8", "stroke-dasharray": "5 5", "stroke-linecap": "round"}},
            {"tag": "circle", "attrs": {"cx": "52", "cy": "42", "r": "12", "fill": sh["surface"], "stroke": sh["info"], "stroke-width": "2"}},
            {"tag": "circle", "attrs": {"cx": "228", "cy": "42", "r": "12", "fill": sh["surface"], "stroke": sh["muted"], "stroke-width": "1.8"}},
            {"tag": "circle", "attrs": {"cx": str(hcx), "cy": str(hcy), "r": str(hub["hubRadius"]), "fill": sh["elevated"], "stroke": sh["accent"], "stroke-width": "2.2"}},
        ],
    }

    return {
        "first_pair": first_pair_desc,
        "network_hub": network_hub_desc,
    }


def emit_cordis_art_assets(tokens: dict, catalog: dict, compiled_icons: dict, compiled_marks: dict, first_run: dict, network: dict) -> str:
    icons_map = {
        name: _build_icon_descriptor(compiled_icons[name], float(catalog["strokeWidth"]))
        for name in sorted(compiled_icons.keys())
    }
    marks_map = {}
    for name in sorted(compiled_marks.keys()):
        marks_map[name] = _build_mark_descriptor(compiled_marks[name], light_surface=False)
        marks_map[f"{name}_light"] = _build_mark_descriptor(compiled_marks[name], light_surface=True)
    scenes_map = _build_scene_descriptors(first_run, network, tokens)

    qr_meta = {
        "ecLevel": "M",
        "fg": "#000000",
        "bg": "#FFFFFF",
        "contrastRatio": 21,
        "quietZoneModules": 4,
        "minModulePx": 4,
        "allowOverlay": False,
    }

    payload_tokens = json.dumps(tokens, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
    payload_qr = json.dumps(qr_meta, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
    payload_icons = json.dumps(icons_map, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
    payload_marks = json.dumps(marks_map, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
    payload_scenes = json.dumps(scenes_map, ensure_ascii=False, separators=(",", ":"), sort_keys=True)

    return f"""// AUTO-GENERATED by repo/tools/gen_native_art.py from repo/design/*.json (v2.2.0).
// Pure static CSP-safe whitelist SVG descriptors for host createElementNS rendering.
// Zero Node builtins, zero eval, zero DOM mutation, zero raw HTML sinks.

export const ART_ASSETS_VERSION = '2.2.0'

export const ALLOWED_SVG_TAGS = Object.freeze([
  'svg',
  'g',
  'path',
  'circle',
  'rect',
  'line',
  'polyline',
])

function deepFreeze(obj) {{
  if (obj && typeof obj === 'object' && !Object.isFrozen(obj)) {{
    Object.freeze(obj)
    for (const k of Object.keys(obj)) {{
      deepFreeze(obj[k])
    }}
  }}
  return obj
}}

export const TOKENS = deepFreeze({payload_tokens})

export const QR_FRAME_META = deepFreeze({payload_qr})

export const ICONS = deepFreeze({payload_icons})

export const MARKS = deepFreeze({payload_marks})

export const SCENES = deepFreeze({payload_scenes})

export function canonicalMarkId(name = '') {{
  const k = String(name || '').trim().toLowerCase()
  if (k === 'alice' || k === 'logo') return 'alice'
  if (k === 'codex' || k === 'cd') return 'codex'
  if (k === 'antigravity' || k === 'ag' || k === 'anti') return 'antigravity'
  if (k === 'dsh' || k === 'ds') return 'dsh'
  return 'unknown'
}}

export function getIconDescriptor(id = '') {{
  const k = String(id || '').trim()
  return Object.prototype.hasOwnProperty.call(ICONS, k) ? ICONS[k] : ICONS.unknown_mark
}}

export function getMarkDescriptor(id = '', {{ lightSurface = false }} = {{}}) {{
  const canon = canonicalMarkId(id)
  const key = lightSurface ? `${{canon}}_light` : canon
  return Object.prototype.hasOwnProperty.call(MARKS, key) ? MARKS[key] : MARKS.unknown
}}

export function getSceneDescriptor(id = '') {{
  const k = String(id || '').trim()
  return Object.prototype.hasOwnProperty.call(SCENES, k) ? SCENES[k] : null
}}
"""


def main() -> int:
    repo = Path(__file__).resolve().parent.parent
    tokens = json.loads((repo / "design" / "tokens.json").read_text(encoding="utf-8"))
    contrast_cfg = json.loads((repo / "design" / "contrast.json").read_text(encoding="utf-8"))
    catalog = json.loads((repo / "design" / "icons" / "catalog.json").read_text(encoding="utf-8"))
    marks_cfg = json.loads((repo / "design" / "art" / "marks.json").read_text(encoding="utf-8"))
    launcher_cfg = json.loads((repo / "design" / "art" / "launcher.json").read_text(encoding="utf-8"))
    first_run_cfg = json.loads((repo / "design" / "art" / "first_run.json").read_text(encoding="utf-8"))
    network_cfg = json.loads((repo / "design" / "art" / "network.json").read_text(encoding="utf-8"))

    gen_icons.verify_wcag(tokens, contrast_cfg)
    compiled_icons = gen_icons.verify_catalog_geometry(catalog)

    artboard = float(marks_cfg["artboard"])
    target_fill = float(marks_cfg["opticalTargetFill"])
    compiled_marks = {
        name: compute_optical_metrics(name, spec, artboard, target_fill)
        for name, spec in marks_cfg["marks"].items()
    }

    out_marks = repo / "android" / "src" / "Marks.java"
    out_marks.write_text(emit_marks_java(marks_cfg, compiled_marks), encoding="utf-8", newline="\n")

    emit_launcher_xmls(repo, launcher_cfg, compiled_marks)

    mjs_text = emit_cordis_art_assets(tokens, catalog, compiled_icons, compiled_marks, first_run_cfg, network_cfg)
    mjs_bytes = mjs_text.encode("utf-8")
    mjs_sha = hashlib.sha256(mjs_bytes).hexdigest()
    for dst in CORDIS_MIRRORS:
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_bytes(mjs_bytes)

    metrics_summary = ", ".join(
        f"{k}(err={v['centroidErrorDp']:.3f}dp)" for k, v in sorted(compiled_marks.items())
    )
    print(f"[gen_native_art] Generated Marks.java (v2.2), 5 VectorDrawable XMLs, values-v31/styles.xml, 3x art-assets.mjs")
    print(f"                 Optical marks: {metrics_summary}")
    print(f"                 art-assets.mjs SHA-256 (3 mirrors): {mjs_sha}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
