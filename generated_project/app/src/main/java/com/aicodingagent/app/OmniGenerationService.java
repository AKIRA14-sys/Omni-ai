package com.aicodingagent.app;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.os.IBinder;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.*;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

public class OmniGenerationService extends Service {
    public static final String ACTION_START = "com.aicodingagent.app.GENERATE";
    public static final String ACTION_STOP = "com.aicodingagent.app.STOP_GENERATION";
    public static final String ACTION_UPDATE = "com.aicodingagent.app.GENERATION_UPDATE";
    private static final String MODEL = "nvidia/nemotron-3-ultra-550b-a55b";
    private static final String ENDPOINT = "https://integrate.api.nvidia.com/v1/chat/completions";
    private static final String PREF_SECURE = "omni_secure";
    private static final String PREF_GEN = "omni_generation";
    private static final String KEY_ALIAS = "omni_nvidia_key";
    private static final int NOTIFICATION_ID = 7412;

    private volatile boolean cancelled = false;
    private Thread worker;
    private String conversationId = "";

    @Override public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            cancelled = true;
            if (worker != null) worker.interrupt();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker != null && worker.isAlive()) return START_STICKY;

        conversationId = intent == null ? "" : intent.getStringExtra("conversation_id");
        String messagesJson = intent == null ? "[]" : intent.getStringExtra("messages_json");
        if (conversationId.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        cancelled = false;
        startForeground(NOTIFICATION_ID, buildNotification("Omni AI is generating your response…"));
        saveState("running", "", "", "");
        broadcastUpdate();

        final String payloadMessages = messagesJson == null ? "[]" : messagesJson;
        worker = new Thread(() -> runGeneration(payloadMessages), "OmniNemotronGeneration");
        worker.start();
        return START_STICKY;
    }

    private void runGeneration(String messagesJson) {
        HttpURLConnection connection = null;
        StringBuilder answer = new StringBuilder();
        try {
            String key = getNvidiaKey();
            if (key.isEmpty()) throw new Exception("No NVIDIA API key is saved. Open Settings and add it.");

            JSONArray incoming = new JSONArray(messagesJson);

            // Strong system prompt so the model stops using *, #, -, etc.
            JSONObject systemMsg = new JSONObject();
            systemMsg.put("role", "system");
            systemMsg.put("content",
                "You are Omni AI, a practical coding assistant. " +
                "CRITICAL RULES YOU MUST FOLLOW: " +
                "1. Never use Markdown formatting. Do not use asterisks (*), double asterisks, hashes (#), dashes for lists (-), or decorative lines (---). " +
                "2. Write answers in plain clean sentences and short paragraphs only. " +
                "3. When you need to show code, put ONLY pure code inside triple-backtick fences like ```java then the code then ```. " +
                "4. Outside of code fences never use *, #, -, or any Markdown symbols. " +
                "5. Be clear, direct and helpful. Prefer short paragraphs over long walls of text."
            );

            JSONArray messages = new JSONArray();
            messages.put(systemMsg);
            for (int i = 0; i < incoming.length(); i++) {
                messages.put(incoming.get(i));
            }

            JSONObject body = new JSONObject();
            body.put("model", MODEL);
            body.put("messages", messages);
            body.put("temperature", 0.2);
            body.put("top_p", 0.9);
            body.put("max_tokens", 4096);
            body.put("stream", true);
            body.put("chat_template_kwargs", new JSONObject().put("enable_thinking", true));

            connection = (HttpURLConnection)new URL(ENDPOINT).openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(300000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream");

            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
            }

            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code < 300
                ? connection.getInputStream() : connection.getErrorStream();
            if (code < 200 || code >= 300) {
                String error = readAll(stream);
                throw new Exception("NVIDIA HTTP " + code + ": " + trim(error, 900));
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null && !cancelled) {
                    if (!line.startsWith("data:")) continue;
                    String data = line.substring(5).trim();
                    if (data.isEmpty() || "[DONE]".equals(data)) continue;
                    try {
                        JSONObject event = new JSONObject(data);
                        JSONArray choices = event.optJSONArray("choices");
                        if (choices == null || choices.length() == 0) continue;
                        JSONObject delta = choices.optJSONObject(0).optJSONObject("delta");
                        if (delta == null) continue;
                        String piece = delta.optString("content", "");
                        if (!piece.isEmpty()) {
                            answer.append(piece);
                            saveState("running", answer.toString(), "", "");
                            broadcastUpdate();
                        }
                    } catch (JSONException ignored) {
                        // Ignore non-JSON keep-alive/event lines.
                    }
                }
            }

            if (cancelled) {
                saveState("stopped", answer.toString(), answer.toString(), "");
                broadcastUpdate();
            } else {
                saveState("complete", answer.toString(), answer.toString(), "");
                updateNotification("Omni AI response completed.");
                broadcastUpdate();
            }
        } catch (Exception e) {
            String message = e.getMessage() == null ? "Generation failed." : e.getMessage();
            saveState("error", answer.toString(), "", trim(message, 900));
            updateNotification("Omni AI generation failed. Open the app for details.");
            broadcastUpdate();
        } finally {
            if (connection != null) connection.disconnect();
            stopForeground(true);
            stopSelf();
        }
    }

    private String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder b = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) b.append(line).append('\n');
        }
        return b.toString();
    }

    private void saveState(String status, String partial, String result, String error) {
        getSharedPreferences(PREF_GEN, MODE_PRIVATE).edit()
            .putString("status_" + conversationId, status)
            .putString("partial_" + conversationId, partial)
            .putString("result_" + conversationId, result)
            .putString("error_" + conversationId, error)
            .putLong("updated_" + conversationId, System.currentTimeMillis())
            .apply();
    }

    private void broadcastUpdate() {
        Intent update = new Intent(ACTION_UPDATE);
        update.setPackage(getPackageName());
        update.putExtra("conversation_id", conversationId);
        sendBroadcast(update);
    }

    private Notification buildNotification(String message) {
        Intent stop = new Intent(this, OmniGenerationService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(this, 7413, stop,
            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent openPending = open == null ? null : PendingIntent.getActivity(this, 7414, open,
            PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, "omni_generation")
            : new Notification.Builder(this);
        builder.setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Omni AI")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPending);
        if (openPending != null) builder.setContentIntent(openPending);
        return builder.build();
    }

    private void updateNotification(String message) {
        NotificationManager nm = (NotificationManager)getSystemService(NOTIFICATION_SERVICE);
        nm.notify(NOTIFICATION_ID, buildNotification(message));
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(
                "omni_generation", "AI response generation", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Shows when Omni AI is generating a response.");
            NotificationManager nm = (NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(channel);
        }
    }

    private String getNvidiaKey() {
        try {
            String stored = getSharedPreferences(PREF_SECURE, MODE_PRIVATE).getString("key", "");
            if (stored.isEmpty()) return "";
            String[] parts = stored.split(":", 2);
            if (parts.length != 2) return "";
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getSecretKey(),
                new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) { return ""; }
    }

    private SecretKey getSecretKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) return (SecretKey)ks.getKey(KEY_ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    private String trim(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}