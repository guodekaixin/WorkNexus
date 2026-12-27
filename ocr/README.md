# OCR 边车（RapidOCR）

本地 OCR 与表格还原服务：`POST /ocr` 接收 base64 图片，交给 RapidOCR（内置 PP-OCR 中文模型，onnxruntime 推理）识别，
按识别框重建行与表格行后返回 `{text, lines, tables}`；Java 侧 `OcrProvider` 在 `http` 模式下调用它。

## 构建与启动

```bash
docker compose -p worknexus up -d --build ocr
```

## 健康检查

- 地址：`http://localhost:8866/health`，返回 `{"status":"UP"}`
- 识别接口：`POST http://localhost:8866/ocr`，请求体 `{"imageBase64":"...","mime":"image/png"}`

## 单测

```bash
cd ocr && python -m unittest test_grouping.py
```
