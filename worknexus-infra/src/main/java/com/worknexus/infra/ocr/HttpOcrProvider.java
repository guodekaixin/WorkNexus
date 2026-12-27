package com.worknexus.infra.ocr;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/**
 * 真实 OCR 边车客户端：POST {endpoint}/ocr，任何失败都返回空结果，不阻断流水线。
 */
public class HttpOcrProvider implements OcrProvider {

    private static final Logger log = LoggerFactory.getLogger(HttpOcrProvider.class);

    private final RestClient restClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public HttpOcrProvider(String endpoint, long timeoutMs) {
        String normalized = endpoint == null || endpoint.isBlank()
                ? "http://localhost:8866"
                : endpoint.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        long safeTimeout = timeoutMs > 0 ? timeoutMs : 15000L;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(safeTimeout));
        requestFactory.setReadTimeout(Duration.ofMillis(safeTimeout));
        this.restClient = RestClient.builder()
                .baseUrl(normalized)
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public OcrResult recognize(byte[] bytes, String mime) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("imageBase64",
                    Base64.getEncoder().encodeToString(bytes == null ? new byte[0] : bytes));
            body.put("mime", mime == null ? "" : mime);
            String response = restClient.post()
                    .uri("/ocr")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return parseResponse(response);
        } catch (RestClientResponseException ex) {
            log.warn("OCR service returned HTTP {}", ex.getStatusCode().value());
            return OcrResult.empty();
        } catch (Exception ex) {
            log.warn("OCR request failed: {}", ex.getClass().getSimpleName());
            return OcrResult.empty();
        }
    }

    private OcrResult parseResponse(String response) {
        if (response == null || response.isBlank()) {
            log.warn("OCR service returned empty response");
            return OcrResult.empty();
        }
        try {
            Object parsed = objectMapper.readValue(response, Object.class);
            if (!(parsed instanceof Map<?, ?> root)) {
                log.warn("OCR response is not a JSON object");
                return OcrResult.empty();
            }
            String text = root.get("text") == null ? "" : String.valueOf(root.get("text"));
            List<String> lines = toStringList(root.get("lines"));
            List<List<String>> tables = toTableList(root.get("tables"));
            return new OcrResult(text, lines, tables);
        } catch (RuntimeException ex) {
            log.warn("OCR response parse failed: {}", ex.getClass().getSimpleName());
            return OcrResult.empty();
        }
    }

    private List<String> toStringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
        }
        return result;
    }

    private List<List<String>> toTableList(Object value) {
        List<List<String>> result = new ArrayList<>();
        if (value instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof List<?> cells) {
                    List<String> rowTexts = new ArrayList<>();
                    for (Object cell : cells) {
                        rowTexts.add(cell == null ? "" : String.valueOf(cell));
                    }
                    result.add(rowTexts);
                }
            }
        }
        return result;
    }
}
