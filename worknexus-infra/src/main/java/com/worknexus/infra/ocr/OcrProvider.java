package com.worknexus.infra.ocr;

/**
 * OCR 服务抽象：输入图片字节与 MIME，输出识别全文、行列表与表格行列表。
 */
public interface OcrProvider {

    OcrResult recognize(byte[] bytes, String mime);
}
