package com.worknexus.infra.ocr;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OCR 装配：provider=http 时走 PaddleOCR 边车，其余（stub/空）用离线桩。
 * 保证容器中只有一个 OcrProvider bean。
 */
@Configuration
public class OcrConfig {

    @Value("${worknexus.ocr.provider:stub}")
    private String provider;

    @Value("${worknexus.ocr.endpoint:http://localhost:8866}")
    private String endpoint;

    @Value("${worknexus.ocr.timeout-ms:15000}")
    private long timeoutMs;

    @Bean
    public OcrProvider ocrProvider() {
        if ("http".equalsIgnoreCase(provider == null ? "" : provider.trim())) {
            return new HttpOcrProvider(endpoint, timeoutMs);
        }
        return new StubOcrProvider();
    }
}
