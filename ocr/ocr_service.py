"""WorkNexus OCR 边车：Flask + RapidOCR（内置 PP-OCR 中文模型），识别文字并按识别框重建表格行。"""

import base64
import io
import threading

try:
    from flask import Flask, jsonify, request
except ImportError:  # pragma: no cover - 本地仅跑纯函数单测时可无 flask
    Flask = None
    jsonify = None
    request = None


def group_into_rows(items, y_tolerance=6.0):
    """把识别框按纵向位置归并成行，行内按 left 升序，返回 List[List[str]]。"""
    entries = []
    for item in items or []:
        top = float(item.get("top", 0.0))
        bottom = float(item.get("bottom", top))
        left = float(item.get("left", 0.0))
        center_y = (top + bottom) / 2.0
        height = max(bottom - top, 0.0)
        entries.append((center_y, left, height, str(item.get("text", ""))))

    entries.sort(key=lambda entry: (entry[0], entry[1]))

    rows = []
    for center_y, left, height, text in entries:
        target = None
        for row in rows:
            count = len(row["entries"])
            row_center = row["center_sum"] / count
            row_height = row["height_sum"] / count
            tolerance = max(float(y_tolerance), 0.5 * row_height)
            if abs(center_y - row_center) <= tolerance:
                target = row
                break
        if target is None:
            target = {"entries": [], "center_sum": 0.0, "height_sum": 0.0}
            rows.append(target)
        target["entries"].append((left, text))
        target["center_sum"] += center_y
        target["height_sum"] += height

    rows.sort(key=lambda row: row["center_sum"] / len(row["entries"]))
    result = []
    for row in rows:
        ordered = sorted(row["entries"], key=lambda entry: entry[0])
        result.append([text for _, text in ordered])
    return result


def build_result(items):
    """根据 items 生成 text/lines/tables 结果。"""
    rows = group_into_rows(items)
    lines = [" ".join(row) for row in rows]
    text = "\n".join(lines)
    tables = [row for row in rows if len(row) >= 2]
    return {"text": text, "lines": lines, "tables": tables}


def _is_point(value):
    if not isinstance(value, (list, tuple)) or len(value) < 2:
        return False
    for coord in value[:2]:
        if isinstance(coord, bool) or not isinstance(coord, (int, float)):
            return False
    return True


def _looks_like_entry(node):
    if not isinstance(node, (list, tuple)) or len(node) != 2:
        return False
    box, rec = node
    if not isinstance(box, (list, tuple)) or len(box) < 4:
        return False
    if not all(_is_point(point) for point in box[:4]):
        return False
    if not isinstance(rec, (list, tuple)) or len(rec) < 2:
        return False
    return isinstance(rec[0], str)


def _iter_entries(node):
    """兼容 [[entry, ...]] 与 [entry, ...] 两种 PaddleOCR 返回结构。"""
    if _looks_like_entry(node):
        yield node
        return
    if isinstance(node, (list, tuple)):
        for child in node:
            yield from _iter_entries(child)


def items_from_ocr_result(result, min_score=0.5):
    """把 RapidOCR 结果整理为 items 列表，丢弃 score < 0.5 的条目。

    RapidOCR 每条结果为 [box, text, score]，box 为 4 个点的坐标。
    """
    items = []
    for entry in result or []:
        if not isinstance(entry, (list, tuple)) or len(entry) < 3:
            continue
        box, text, score = entry[0], entry[1], entry[2]
        try:
            score_value = float(score)
        except (TypeError, ValueError):
            score_value = 1.0
        if score_value < min_score:
            continue
        if not isinstance(box, (list, tuple)) or len(box) < 4:
            continue
        xs = [float(point[0]) for point in box[:4]]
        ys = [float(point[1]) for point in box[:4]]
        items.append({
            "text": str(text),
            "left": min(xs),
            "top": min(ys),
            "right": max(xs),
            "bottom": max(ys),
        })
    return items


_ocr_instance = None
_ocr_lock = threading.Lock()


def get_ocr():
    """懒加载 RapidOCR 单例。"""
    global _ocr_instance
    if _ocr_instance is None:
        with _ocr_lock:
            if _ocr_instance is None:
                from rapidocr_onnxruntime import RapidOCR
                _ocr_instance = RapidOCR()
    return _ocr_instance


def recognize_image_bytes(raw_bytes):
    """把图片字节交给 RapidOCR 并整理为 items。"""
    import numpy as np
    from PIL import Image

    image = Image.open(io.BytesIO(raw_bytes)).convert("RGB")
    img = np.array(image)
    ocr = get_ocr()
    outcome = ocr(img)
    result = outcome[0] if isinstance(outcome, tuple) else outcome
    return items_from_ocr_result(result)


def create_app():
    app = Flask(__name__)

    @app.get("/health")
    def health():
        return jsonify({"status": "UP"})

    @app.post("/ocr")
    def ocr_endpoint():
        body = request.get_json(silent=True)
        if not isinstance(body, dict):
            return jsonify({"error": "invalid JSON body"}), 400
        image_b64 = body.get("imageBase64")
        if not isinstance(image_b64, str) or not image_b64.strip():
            return jsonify({"error": "imageBase64 is required"}), 400
        try:
            normalized = "".join(image_b64.split())
            if normalized.startswith("data:") and "," in normalized:
                normalized = normalized.split(",", 1)[1]
            raw = base64.b64decode(normalized, validate=True)
            if not raw:
                raise ValueError("empty image")
            from PIL import Image
            Image.open(io.BytesIO(raw)).verify()
        except Exception:
            return jsonify({"error": "invalid base64 or image data"}), 400
        try:
            items = recognize_image_bytes(raw)
            return jsonify(build_result(items))
        except Exception as exc:
            print("[ocr] recognition failed: %s" % exc.__class__.__name__, flush=True)
            return jsonify({"error": "ocr failed"}), 500

    return app


app = create_app() if Flask is not None else None


if __name__ == "__main__":
    if app is None:
        raise RuntimeError("flask is not installed")
    app.run(host="0.0.0.0", port=8866)
