package com.can.signal.lab;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Throttled, latest-snapshot analyzer for OpenAI-compatible chat endpoints.
 * The analyzer never blocks the Bluetooth reader or the Android main thread.
 */
final class AiAnalyzer {
    interface Listener {
        void onResult(String result);
        void onStatus(String status);
        void onError(String message);
    }

    private static final long MIN_INTERVAL_MS = 12000;
    private static final int MAX_RESPONSE_CHARS = 1_000_000;
    private final AiConfig config;
    private final Listener listener;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "can-ai-analyzer");
        thread.setDaemon(true);
        return thread;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private volatile String latestContext = "";
    private volatile long lastRequestAt;
    private volatile boolean closed;
    private final Runnable scheduledSubmit = this::submitLatest;
    private volatile HttpURLConnection activeConnection;

    AiAnalyzer(AiConfig config, Listener listener) {
        this.config = config;
        this.listener = listener;
    }

    void offer(String context) {
        if (closed || context == null || context.trim().isEmpty()) return;
        latestContext = context;
        long wait = Math.max(0, MIN_INTERVAL_MS - (System.currentTimeMillis() - lastRequestAt));
        if (!inFlight.compareAndSet(false, true)) return;
        main.removeCallbacks(scheduledSubmit);
        main.postDelayed(scheduledSubmit, wait);
    }

    void close() {
        closed = true;
        executor.shutdownNow();
        main.removeCallbacks(scheduledSubmit);
        HttpURLConnection connection = activeConnection;
        if (connection != null) connection.disconnect();
    }

    private void submitLatest() {
        if (closed) { inFlight.set(false); return; }
        final String context = latestContext;
        lastRequestAt = System.currentTimeMillis();
        publishStatus("AI 正在分析最近报文…");
        executor.execute(() -> {
            try {
                String result = request(context);
                publishResult(result);
            } catch (Exception ex) {
                publishError(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            } finally {
                inFlight.set(false);
                if (!closed && !latestContext.equals(context)) offer(latestContext);
            }
        });
    }

    private String request(String context) throws Exception {
        String endpoint = AiConfig.completionEndpoint(config.normalizedBaseUrl());
        JSONObject body = new JSONObject();
        body.put("model", config.normalizedModel());
        body.put("messages", new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", systemPrompt()))
                .put(new JSONObject().put("role", "user").put("content", context)));
        JSONObject extra = config.extraObject();
        JSONArray names = extra.names();
        if (names != null) {
            for (int i = 0; i < names.length(); i++) {
                String key = names.optString(i);
                if ("model".equals(key) || "messages".equals(key) || "stream".equals(key)) continue;
                body.put(key, extra.get(key));
            }
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        activeConnection = connection;
        if (closed) {
            connection.disconnect();
            throw new IOException("AI 分析已取消");
        }
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(30000);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        connection.setRequestProperty("Accept", "application/json");
        if (config.apiKey != null && !config.apiKey.trim().isEmpty()) {
            connection.setRequestProperty("Authorization", "Bearer " + config.apiKey.trim());
        }
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        try {
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? connection.getInputStream() : connection.getErrorStream();
            String response = read(stream);
            if (code < 200 || code >= 300) throw new Exception("AI 请求失败（" + code + "）" + compactError(response));
            return extractContent(new JSONObject(response));
        } finally {
            activeConnection = null;
            connection.disconnect();
        }
    }

    private String systemPrompt() {
        return "你是 CAN 总线逆向工程助手。根据实时样本识别可能的报文含义、变化字节、频率和风险。" +
                "只陈述证据支持的推断，明确标注不确定性。输出简洁中文，分为观察、假设、下一步验证。";
    }

    private static String extractContent(JSONObject response) throws JSONException {
        JSONArray choices = response.optJSONArray("choices");
        if (choices == null || choices.length() == 0) throw new JSONException("AI 返回中没有 choices");
        JSONObject message = choices.optJSONObject(0);
        if (message == null) throw new JSONException("AI 返回格式无效");
        JSONObject nested = message.optJSONObject("message");
        if (nested != null) {
            String content = nested.optString("content", "");
            if (!content.isEmpty()) return content.trim();
            JSONArray parts = nested.optJSONArray("content");
            if (parts != null) {
                StringBuilder text = new StringBuilder();
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject part = parts.optJSONObject(i);
                    if (part != null) text.append(part.optString("text", ""));
                }
                if (text.length() > 0) return text.toString().trim();
            }
        }
        String direct = message.optString("text", "");
        if (!direct.isEmpty()) return direct.trim();
        throw new JSONException("AI 返回中没有文本内容");
    }

    private static String read(InputStream stream) throws Exception {
        if (stream == null) return "";
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                text.append(line);
                if (text.length() > MAX_RESPONSE_CHARS) throw new IOException("AI 响应过大，已停止读取");
            }
        }
        return text.toString();
    }

    private static String compactError(String response) {
        if (response == null || response.isEmpty()) return "";
        return response.length() > 240 ? response.substring(0, 240) : response;
    }

    private void publishStatus(String value) { main.post(() -> { if (!closed) listener.onStatus(value); }); }
    private void publishResult(String value) { main.post(() -> { if (!closed) listener.onResult(value); }); }
    private void publishError(String value) { main.post(() -> { if (!closed) listener.onError(value); }); }
}
