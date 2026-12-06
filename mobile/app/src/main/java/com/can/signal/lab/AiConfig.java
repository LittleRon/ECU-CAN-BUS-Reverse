package com.can.signal.lab;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.security.KeyStore;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Persistent settings for an OpenAI-compatible chat completion endpoint. */
final class AiConfig {
    String baseUrl = "https://api.openai.com/v1";
    String apiKey = "";
    String model = "gpt-4o-mini";
    String extraJson = "{}";

    private static final String PREF = "can_signal_lab_ai";
    private static final String KEY_ALIAS = "can_signal_lab_ai_key";
    private static final String CIPHER_PREFIX = "v1:";

    static AiConfig load(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        AiConfig config = new AiConfig();
        config.baseUrl = prefs.getString("base_url", config.baseUrl);
        config.model = prefs.getString("model", config.model);
        config.extraJson = prefs.getString("extra_json", "{}");
        String encrypted = prefs.getString("api_key_ciphertext", "");
        if (!encrypted.isEmpty()) {
            config.apiKey = decrypt(encrypted);
        } else {
            String legacy = prefs.getString("api_key", "");
            config.apiKey = legacy;
            if (!legacy.isEmpty()) {
                String cipher = encrypt(legacy);
                if (!cipher.isEmpty()) prefs.edit().putString("api_key_ciphertext", cipher).remove("api_key").apply();
            }
        }
        return config;
    }

    void save(Context context) {
        SharedPreferences.Editor editor = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString("base_url", normalizedBaseUrl())
                .putString("model", normalizedModel())
                .putString("extra_json", extraJson == null || extraJson.trim().isEmpty() ? "{}" : extraJson.trim())
                .remove("api_key");
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) editor.remove("api_key_ciphertext");
        else {
            String encrypted = encrypt(key);
            if (encrypted.isEmpty()) editor.remove("api_key_ciphertext");
            else editor.putString("api_key_ciphertext", encrypted);
        }
        editor.apply();
    }

    String normalizedBaseUrl() {
        String value = baseUrl == null ? "" : baseUrl.trim();
        while (value.endsWith("/") && value.length() > 1) value = value.substring(0, value.length() - 1);
        return value;
    }

    String normalizedModel() { return model == null ? "" : model.trim(); }

    JSONObject extraObject() throws JSONException {
        String value = extraJson == null || extraJson.trim().isEmpty() ? "{}" : extraJson.trim();
        return new JSONObject(value);
    }

    String validationError() {
        String url = normalizedBaseUrl();
        if (url.isEmpty()) return "请填写 AI Base URL";
        try {
            URI parsed = URI.create(url);
            String scheme = parsed.getScheme();
            String host = parsed.getHost();
            boolean https = "https".equalsIgnoreCase(scheme);
            boolean localHttp = "http".equalsIgnoreCase(scheme) && isLoopback(host);
            if (!parsed.isAbsolute() || (!https && !localHttp)) return "Base URL 必须使用 HTTPS，本机调试可使用 localhost/127.0.0.1 的 HTTP";
            if (host == null || parsed.getUserInfo() != null || parsed.getQuery() != null || parsed.getFragment() != null) {
                return "Base URL 必须包含有效主机，且不能包含账号、查询参数或片段";
            }
        } catch (IllegalArgumentException ex) {
            return "Base URL 格式无效";
        }
        if (normalizedModel().isEmpty()) return "请填写模型型号";
        try {
            JSONObject extra = extraObject();
            String[] reserved = {"model", "messages", "stream"};
            for (String key : reserved) if (extra.has(key)) return "额外配置不能覆盖 " + key;
        } catch (JSONException ex) {
            return "额外模型配置必须是 JSON 对象";
        }
        return "";
    }

    static String completionEndpoint(String base) {
        String value = base == null ? "" : base.trim();
        try {
            URI parsed = URI.create(value);
            boolean localHttp = "http".equalsIgnoreCase(parsed.getScheme()) && isLoopback(parsed.getHost());
            if (!parsed.isAbsolute() || parsed.getHost() == null || parsed.getUserInfo() != null
                    || parsed.getQuery() != null || parsed.getFragment() != null
                    || !("https".equalsIgnoreCase(parsed.getScheme()) || localHttp)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("服务地址须为 HTTPS 或本机 HTTP，且不包含账号、查询参数或片段。", ex);
        }
        String normalized = value.replaceAll("/+$", "");
        return normalized.endsWith("/chat/completions") ? normalized : normalized + "/chat/completions";
    }

    private static boolean isLoopback(String host) {
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host);
    }

    private static String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(plain.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(encrypted, 0, payload, iv.length, encrypted.length);
            return CIPHER_PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (Exception ex) {
            return "";
        }
    }

    private static String decrypt(String value) {
        if (value == null || !value.startsWith(CIPHER_PREFIX)) return "";
        try {
            byte[] payload = Base64.getDecoder().decode(value.substring(CIPHER_PREFIX.length()));
            int ivLength = 12;
            byte[] iv = java.util.Arrays.copyOfRange(payload, 0, ivLength);
            byte[] encrypted = java.util.Arrays.copyOfRange(payload, ivLength, payload.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return "";
        }
    }

    private static SecretKey getOrCreateKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) return ((KeyStore.SecretKeyEntry) store.getEntry(KEY_ALIAS, null)).getSecretKey();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }
}
