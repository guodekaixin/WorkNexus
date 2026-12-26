package com.worknexus.api.common;

import com.worknexus.api.auth.CurrentUser;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 只读接口短时内存缓存过滤器：按用户维度缓存 GET 响应，避免跨用户泄露。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 40)
public class ResponseCacheFilter extends OncePerRequestFilter {

    private static final Set<String> CACHEABLE_PATHS = Set.of(
            "/api/metrics/efficiency",
            "/api/console/summary",
            "/api/forum/topics");
    private static final int CACHE_MAP_LIMIT = 2000;

    private final GatewayProperties properties;
    private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();

    public ResponseCacheFilter(GatewayProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!properties.isCacheEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }
        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            // 非 GET 请求视为写入，清空缓存以避免读到自己刚写入的旧快照。
            cache.clear();
            filterChain.doFilter(request, response);
            return;
        }
        if (!CACHEABLE_PATHS.contains(request.getRequestURI())) {
            filterChain.doFilter(request, response);
            return;
        }

        Long userId = CurrentUser.get();
        String userPart = userId == null ? "anon" : "user:" + userId;
        String query = request.getQueryString();
        String cacheKey = userPart + "|" + request.getRequestURI() + "?"
                + (query == null ? "" : query);

        long now = System.currentTimeMillis();
        Entry existing = cache.get(cacheKey);
        if (existing != null) {
            if (existing.expiresAt() > now) {
                if (cache.size() > CACHE_MAP_LIMIT) {
                    cleanupExpired(now);
                }
                writeCached(response, existing);
                return;
            }
            cache.remove(cacheKey, existing);
        }

        CachedResponseWrapper wrapper = new CachedResponseWrapper(response);
        filterChain.doFilter(request, wrapper);
        wrapper.finish();

        byte[] body = wrapper.getBody();
        int status = wrapper.getStatus();
        String contentType = wrapper.getContentType();

        if (status == 200
                && contentType != null
                && contentType.contains("application/json")
                && body.length > 0) {
            long writeNow = System.currentTimeMillis();
            if (cache.size() > CACHE_MAP_LIMIT) {
                cleanupExpired(writeNow);
            }
            cache.put(cacheKey, new Entry(body, contentType, writeNow + properties.getCacheTtlMs()));
        }

        response.setStatus(status);
        if (contentType != null) {
            response.setContentType(contentType);
        }
        String encoding = wrapper.getCharacterEncoding();
        if (encoding != null && (contentType == null || !contentType.toLowerCase().contains("charset="))) {
            response.setCharacterEncoding(encoding);
        }
        wrapper.copyHeadersTo(response);
        response.setHeader("X-Cache", "MISS");
        if (body.length > 0) {
            response.getOutputStream().write(body);
        }
    }

    private void writeCached(HttpServletResponse response, Entry entry) throws IOException {
        response.setStatus(200);
        response.setContentType(entry.contentType());
        response.setHeader("X-Cache", "HIT");
        response.getOutputStream().write(entry.body());
    }

    private void cleanupExpired(long now) {
        cache.entrySet().removeIf(entry -> entry.getValue().expiresAt() <= now);
    }

    private record Entry(byte[] body, String contentType, long expiresAt) {
    }

    /**
     * 缓冲响应包装器：状态、响应头、Content-Type 与响应体全部暂存内存，不直接提交底层响应。
     */
    static final class CachedResponseWrapper extends HttpServletResponseWrapper {

        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final Map<String, List<String>> headers =
                new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        private int status = 200;
        private String contentType;
        private String characterEncoding;
        private ServletOutputStream outputStream;
        private PrintWriter writer;

        CachedResponseWrapper(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void setStatus(int sc) {
            this.status = sc;
        }

        @Override
        public int getStatus() {
            return status;
        }

        @Override
        public void sendError(int sc) {
            this.status = sc;
        }

        @Override
        public void sendError(int sc, String msg) {
            this.status = sc;
        }

        @Override
        public void sendRedirect(String location) {
            this.status = 302;
            setHeader("Location", location);
        }

        @Override
        public void setHeader(String name, String value) {
            if ("Content-Type".equalsIgnoreCase(name)) {
                setContentType(value);
                return;
            }
            List<String> values = new ArrayList<>();
            values.add(value);
            headers.put(name, values);
        }

        @Override
        public void addHeader(String name, String value) {
            if ("Content-Type".equalsIgnoreCase(name)) {
                setContentType(value);
                return;
            }
            headers.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
        }

        @Override
        public void setDateHeader(String name, long date) {
            setHeader(name, String.valueOf(date));
        }

        @Override
        public void addDateHeader(String name, long date) {
            addHeader(name, String.valueOf(date));
        }

        @Override
        public void setIntHeader(String name, int value) {
            setHeader(name, String.valueOf(value));
        }

        @Override
        public void addIntHeader(String name, int value) {
            addHeader(name, String.valueOf(value));
        }

        @Override
        public boolean containsHeader(String name) {
            if ("Content-Type".equalsIgnoreCase(name)) {
                return contentType != null;
            }
            return headers.containsKey(name);
        }

        @Override
        public String getHeader(String name) {
            if ("Content-Type".equalsIgnoreCase(name)) {
                return getContentType();
            }
            List<String> values = headers.get(name);
            return values == null || values.isEmpty() ? null : values.get(0);
        }

        @Override
        public Collection<String> getHeaders(String name) {
            if ("Content-Type".equalsIgnoreCase(name)) {
                String value = getContentType();
                return value == null ? List.of() : List.of(value);
            }
            List<String> values = headers.get(name);
            return values == null ? List.of() : new ArrayList<>(values);
        }

        @Override
        public Collection<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>(headers.keySet());
            if (contentType != null) {
                names.add("Content-Type");
            }
            return names;
        }

        @Override
        public void setContentType(String type) {
            this.contentType = type;
            if (type != null) {
                int index = type.toLowerCase().indexOf("charset=");
                if (index >= 0) {
                    String value = type.substring(index + "charset=".length()).trim();
                    int semicolon = value.indexOf(';');
                    if (semicolon >= 0) {
                        value = value.substring(0, semicolon).trim();
                    }
                    if (!value.isEmpty()) {
                        this.characterEncoding = value;
                    }
                }
            }
        }

        @Override
        public String getContentType() {
            if (contentType == null) {
                return null;
            }
            if (characterEncoding != null && !contentType.toLowerCase().contains("charset=")) {
                return contentType + ";charset=" + characterEncoding;
            }
            return contentType;
        }

        @Override
        public void setCharacterEncoding(String charset) {
            this.characterEncoding = charset;
        }

        @Override
        public String getCharacterEncoding() {
            return characterEncoding;
        }

        @Override
        public void setContentLength(int len) {
            // 以缓冲后的实际字节长度为准，不直接提交到底层响应。
        }

        @Override
        public void setContentLengthLong(long len) {
            // 同上。
        }

        @Override
        public ServletOutputStream getOutputStream() {
            if (outputStream == null) {
                outputStream = new BufferedServletOutputStream(buffer);
            }
            return outputStream;
        }

        @Override
        public PrintWriter getWriter() {
            if (writer == null) {
                Charset charset = StandardCharsets.UTF_8;
                if (characterEncoding != null) {
                    try {
                        charset = Charset.forName(characterEncoding);
                    } catch (RuntimeException ignored) {
                        charset = StandardCharsets.UTF_8;
                    }
                }
                writer = new PrintWriter(new OutputStreamWriter(buffer, charset), false);
            }
            return writer;
        }

        @Override
        public void flushBuffer() {
            if (writer != null) {
                writer.flush();
            }
        }

        @Override
        public boolean isCommitted() {
            return false;
        }

        @Override
        public void resetBuffer() {
            buffer.reset();
        }

        @Override
        public void reset() {
            buffer.reset();
            headers.clear();
            status = 200;
            contentType = null;
            characterEncoding = null;
            outputStream = null;
            writer = null;
        }

        void finish() {
            if (writer != null) {
                writer.flush();
            }
        }

        byte[] getBody() {
            return buffer.toByteArray();
        }

        void copyHeadersTo(HttpServletResponse response) {
            for (Map.Entry<String, List<String>> header : headers.entrySet()) {
                List<String> values = header.getValue();
                if (values.isEmpty()) {
                    continue;
                }
                response.setHeader(header.getKey(), values.get(0));
                for (int i = 1; i < values.size(); i++) {
                    response.addHeader(header.getKey(), values.get(i));
                }
            }
        }
    }

    private static final class BufferedServletOutputStream extends ServletOutputStream {

        private final ByteArrayOutputStream buffer;

        BufferedServletOutputStream(ByteArrayOutputStream buffer) {
            this.buffer = buffer;
        }

        @Override
        public void write(int b) {
            buffer.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            buffer.write(b, off, len);
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setWriteListener(WriteListener listener) {
            // 内存缓冲无需异步写出监听。
        }
    }
}
