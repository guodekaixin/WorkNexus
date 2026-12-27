package com.worknexus.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.worknexus.infra.ocr.HttpOcrProvider;
import com.worknexus.infra.ocr.OcrResult;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class OcrProviderUnitTest {

    private static final String OK_BODY =
            "{\"text\":\"报销单 合计 128.50\",\"lines\":[\"报销单 合计 128.50\"],"
                    + "\"tables\":[[\"报销单\",\"合计 128.50\"]]}";

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @Test
    void shouldParseTextLinesTablesFromOcrEndpoint() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        startServer(200, OK_BODY, requestBody);
        int port = server.getAddress().getPort();

        HttpOcrProvider provider = new HttpOcrProvider("http://127.0.0.1:" + port, 5000);
        OcrResult result = provider.recognize(new byte[] {1, 2, 3}, "image/png");

        assertEquals("报销单 合计 128.50", result.text());
        assertEquals(List.of("报销单 合计 128.50"), result.lines());
        assertEquals(List.of(List.of("报销单", "合计 128.50")), result.tables());
        assertTrue(result.hasText());
        assertNotNull(requestBody.get());
        assertTrue(requestBody.get().contains("\"imageBase64\""));
        assertTrue(requestBody.get().contains("\"mime\":\"image/png\""));
    }

    @Test
    void shouldReturnEmptyWhenServerReturns500() throws IOException {
        startServer(500, "{\"error\":\"boom\"}", new AtomicReference<>());
        int port = server.getAddress().getPort();

        HttpOcrProvider provider = new HttpOcrProvider("http://127.0.0.1:" + port, 5000);
        OcrResult result = provider.recognize(new byte[] {1, 2, 3}, "image/png");

        assertFalse(result.hasText());
        assertEquals(OcrResult.empty(), result);
    }

    @Test
    void shouldReturnEmptyWhenEndpointUnavailable() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        HttpOcrProvider provider = new HttpOcrProvider("http://127.0.0.1:" + closedPort, 1000);
        OcrResult result = provider.recognize(new byte[] {1, 2, 3}, "image/png");

        assertFalse(result.hasText());
        assertEquals(OcrResult.empty(), result);
    }

    private void startServer(int status, String body, AtomicReference<String> capturedRequest)
            throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ocr", exchange -> {
            byte[] requestBytes = exchange.getRequestBody().readAllBytes();
            capturedRequest.set(new String(requestBytes, StandardCharsets.UTF_8));
            byte[] responseBytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, responseBytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(responseBytes);
            }
        });
        server.start();
    }
}
