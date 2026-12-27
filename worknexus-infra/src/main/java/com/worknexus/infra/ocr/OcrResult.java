package com.worknexus.infra.ocr;

import java.util.List;

/**
 * OCR 识别结果：全文、按行文本与表格行列表。
 */
public record OcrResult(String text, List<String> lines, List<List<String>> tables) {

    public static OcrResult empty() {
        return new OcrResult("", List.of(), List.of());
    }

    public boolean hasText() {
        return text != null && !text.isBlank();
    }
}
