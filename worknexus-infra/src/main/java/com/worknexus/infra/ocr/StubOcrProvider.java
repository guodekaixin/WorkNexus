package com.worknexus.infra.ocr;

/**
 * 离线桩：永远返回空结果，不改变既有解析行为。
 */
public class StubOcrProvider implements OcrProvider {

    @Override
    public OcrResult recognize(byte[] bytes, String mime) {
        return OcrResult.empty();
    }
}
