package com.justenoughagents.llm;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure Java 8 HTTP client built on HttpURLConnection (zero Java 11+ java.net.http dependency).
 */
public final class Java8HttpClient {
    public static final class HttpResponse {
        private final int statusCode;
        private final String body;
        private final Map<String, String> headers;

        public HttpResponse(int statusCode, String body, Map<String, String> headers) {
            this.statusCode = statusCode;
            this.body = body == null ? "" : body;
            this.headers = headers == null ? Collections.<String, String>emptyMap() : headers;
        }

        public int statusCode() {
            return statusCode;
        }

        public String body() {
            return body;
        }

        public String header(String name) {
            if (name == null) return null;
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                    return e.getValue();
                }
            }
            return null;
        }
    }

    private Java8HttpClient() {
    }

    public static HttpResponse postJson(String urlStr, String jsonBody, Map<String, String> headers, int timeoutSeconds) throws IOException {
        int timeoutMs = Math.max(5, timeoutSeconds) * 1000;
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(Math.min(timeoutMs, 15000));
        conn.setReadTimeout(timeoutMs);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json, text/event-stream");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
        }
        byte[] payload = (jsonBody == null ? "" : jsonBody).getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
            os.flush();
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String respBody = readAllUtf8(stream);
        Map<String, String> respHeaders = new HashMap<String, String>();
        Map<String, List<String>> rawHeaders = conn.getHeaderFields();
        if (rawHeaders != null) {
            for (Map.Entry<String, List<String>> e : rawHeaders.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                    respHeaders.put(e.getKey(), e.getValue().get(0));
                }
            }
        }
        conn.disconnect();
        return new HttpResponse(status, respBody, respHeaders);
    }

    private static String readAllUtf8(InputStream is) throws IOException {
        if (is == null) return "";
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try {
                is.close();
            } catch (IOException ignored) {
            }
        }
    }
}
