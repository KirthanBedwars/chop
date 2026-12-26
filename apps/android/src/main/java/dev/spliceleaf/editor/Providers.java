package dev.spliceleaf.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;

final class Providers {
    private static HttpsURLConnection connect(String path, String key, boolean claude, String type) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(path).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(120000);
        connection.setDoOutput(true);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", type);
        if (claude) {
            connection.setRequestProperty("x-api-key", key);
            connection.setRequestProperty("anthropic-version", "2023-06-01");
        } else connection.setRequestProperty("Authorization", "Bearer " + key);
        return connection;
    }

    private static String read(HttpsURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status != 200) throw new IOException("HTTP " + status + ". Check API key, model, quota and file format.");
        StringBuilder text = new StringBuilder();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) {
                text.append(line).append('\n');
                if (text.length() > 1000000) throw new IOException("Response too large");
            }
        }
        return text.toString();
    }

    static String plan(boolean claude, String key, String model, String prompt) throws Exception {
        JSONObject body = new JSONObject().put("model", model);
        if (claude) body.put("max_tokens", 1200).put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", prompt)));
        else body.put("input", prompt).put("store", false).put("max_output_tokens", 1500);
        HttpsURLConnection connection = connect(claude ? "https://api.anthropic.com/v1/messages" : "https://api.openai.com/v1/responses", key, claude, "application/json");
        try {
            try (OutputStream output = connection.getOutputStream()) { output.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
            JSONObject response = new JSONObject(read(connection));
            if (claude) return response.getJSONArray("content").getJSONObject(0).getString("text");
            JSONArray items = response.getJSONArray("output");
            for (int index = 0; index < items.length(); index++) {
                JSONObject item = items.getJSONObject(index);
                if ("message".equals(item.optString("type"))) return item.getJSONArray("content").getJSONObject(0).getString("text");
            }
            throw new IOException("No text returned");
        } finally { connection.disconnect(); }
    }

    static String transcribe(File audio, String key) throws IOException {
        String boundary = UUID.randomUUID().toString();
        HttpsURLConnection connection = connect("https://api.openai.com/v1/audio/transcriptions", key, false, "multipart/form-data; boundary=" + boundary);
        connection.setChunkedStreamingMode(65536);
        try {
            try (DataOutputStream output = new DataOutputStream(connection.getOutputStream()); FileInputStream stream = new FileInputStream(audio)) {
                String field = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"";
                output.writeBytes(field + "model\"\r\n\r\nwhisper-1\r\n" + field + "response_format\"\r\n\r\nverbose_json\r\n");
                output.writeBytes(field + "file\"; filename=\"audio.m4a\"\r\nContent-Type: audio/mp4\r\n\r\n");
                byte[] buffer = new byte[65536];
                int count;
                while ((count = stream.read(buffer)) != -1) output.write(buffer, 0, count);
                output.writeBytes("\r\n--" + boundary + "--\r\n");
            }
            return read(connection);
        } finally { connection.disconnect(); }
    }
}
