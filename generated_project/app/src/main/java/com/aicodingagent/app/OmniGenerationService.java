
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

    public static final String ACTION_START =
        "com.aicodingagent.app.GENERATE";

    public static final String ACTION_STOP =
        "com.aicodingagent.app.STOP_GENERATION";

    public static final String ACTION_UPDATE =
        "com.aicodingagent.app.GENERATION_UPDATE";

    private static final String MODEL =
        "nvidia/nemotron-3-ultra-550b-a55b";

    private static final String ENDPOINT =
        "https://integrate.api.nvidia.com/v1/chat/completions";

    private static final String PREF_SECURE = "omni_secure";
    private static final String PREF_GEN = "omni_generation";
    private static final String KEY_ALIAS = "omni_nvidia_key";

    private static final int NOTIFICATION_ID = 7412;
    private static final int MAX_OUTPUT_TOKENS = 32768;
    private static final int MAX_CONTINUATIONS = 2;

    private volatile boolean cancelled = false;
    private volatile HttpURLConnection activeConnection;

    private Thread worker;
    private String conversationId = "";

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {

        if (intent != null &&
            ACTION_STOP.equals(intent.getAction())) {

            cancelled = true;

            HttpURLConnection connection = activeConnection;
            if (connection != null) {
                connection.disconnect();
            }

            if (worker != null) {
                worker.interrupt();
            }

            String partial = getSharedPreferences(
                PREF_GEN,
                MODE_PRIVATE
            ).getString("partial_" + conversationId, "");

            if (!conversationId.isEmpty()) {
                saveState("stopped", partial, partial, "");
                broadcastUpdate();
            }

            stopForeground(true);
            stopSelf();

            return START_NOT_STICKY;
        }

        if (worker != null && worker.isAlive()) {
            return START_STICKY;
        }

        conversationId = intent == null
            ? ""
            : intent.getStringExtra("conversation_id");

        String messagesJson = intent == null
            ? "[]"
            : intent.getStringExtra("messages_json");

        if (conversationId == null || conversationId.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        cancelled = false;

        startForeground(
            NOTIFICATION_ID,
            buildNotification("Omni AI is generating your response…")
        );

        saveState("running", "", "", "");
        broadcastUpdate();

        final String payloadMessages =
            messagesJson == null ? "[]" : messagesJson;

        worker = new Thread(
            () -> runGeneration(payloadMessages),
            "OmniNemotronGeneration"
        );

        worker.start();

        return START_STICKY;
    }

    private void runGeneration(String messagesJson) {

        StringBuilder answer = new StringBuilder();

        try {
            String key = getNvidiaKey();

            if (key.isEmpty()) {
                throw new Exception(
                    "No NVIDIA API key is saved. Open Settings and add it."
                );
            }

            JSONArray messages = new JSONArray(messagesJson);

            boolean hasSystemMessage = false;

            for (int i = 0; i < messages.length(); i++) {
                JSONObject message = messages.optJSONObject(i);

                if (message != null &&
                    "system".equals(message.optString("role", ""))) {
                    hasSystemMessage = true;
                    break;
                }
            }

            if (!hasSystemMessage) {
                JSONObject systemMessage = new JSONObject();

                systemMessage.put("role", "system");
                systemMessage.put(
                    "content",
                    "You are Omni AI, a helpful expert assistant and software engineering assistant. " +
                    "Use standard Markdown formatting whenever it improves readability. " +
                    "Use #, ## and ### for headings. Use **bold** and *italic* for emphasis. " +
                    "Use - for bullet lists and numbered lists for ordered steps. " +
                    "Use --- for horizontal separators when appropriate. " +
                    "Put programming code inside fenced Markdown code blocks and include the language name. " +
                    "When asked for a complete replacement file, provide the entire file, not fragments. " +
                    "Do not claim to have edited the user's repository or device unless that action actually happened. " +
                    "Be accurate, clear, and practical."
                );

                JSONArray updated = new JSONArray();
                updated.put(systemMessage);

                for (int i = 0; i < messages.length(); i++) {
                    updated.put(messages.get(i));
                }

                messages = updated;
            }

            int continuationCount = 0;
            boolean completed = false;

            while (!cancelled && !completed) {

                StringBuilder currentPart = new StringBuilder();

                String previousAnswer = answer.toString();

                String finishReason = sendStreamingRequest(
                    key,
                    messages,
                    currentPart,
                    previousAnswer
                );

                if (cancelled) {
                    break;
                }

                answer.append(currentPart);

                if ("length".equals(finishReason)) {

                    if (continuationCount >= MAX_CONTINUATIONS) {

                        String finalPartial = answer.toString();

                        saveState(
                            "stopped",
                            finalPartial,
                            finalPartial,
                            "The response reached its continuation limit. " +
                            "Ask Omni AI to continue if more content is needed."
                        );

                        broadcastUpdate();

                        updateNotification(
                            "Omni AI response reached its continuation limit."
                        );

                        completed = true;
                        break;
                    }

                    continuationCount++;

                    messages.put(
                        new JSONObject()
                            .put("role", "assistant")
                            .put("content", currentPart.toString())
                    );

                    messages.put(
                        new JSONObject()
                            .put("role", "user")
                            .put(
                                "content",
                                "Continue exactly where your previous response stopped. " +
                                "Do not repeat the previous text. " +
                                "Finish the remaining answer, code, or file completely. " +
                                "Preserve the same format and structure."
                            )
                    );

                    saveState(
                        "running",
                        answer.toString(),
                        "",
                        ""
                    );

                    broadcastUpdate();

                    updateNotification(
                        "Omni AI is continuing your response…"
                    );

                } else {
                    completed = true;
                }
            }

            if (cancelled) {

                String finalPartial = answer.toString();

                saveState(
                    "stopped",
                    finalPartial,
                    finalPartial,
                    ""
                );

                broadcastUpdate();

            } else if (completed) {

                String finalAnswer = answer.toString();

                if (finalAnswer.trim().isEmpty()) {
                    throw new Exception(
                        "Nemotron returned an empty response. " +
                        "Check the NVIDIA API key and try again."
                    );
                }

                saveState(
                    "complete",
                    finalAnswer,
                    finalAnswer,
                    ""
                );

                updateNotification("Omni AI response completed.");
                broadcastUpdate();
            }

        } catch (Exception e) {

            if (cancelled) {

                String partial = getSharedPreferences(
                    PREF_GEN,
                    MODE_PRIVATE
                ).getString("partial_" + conversationId, answer.toString());

                saveState("stopped", partial, partial, "");
                broadcastUpdate();

            } else {

                String partial = getSharedPreferences(
                    PREF_GEN,
                    MODE_PRIVATE
                ).getString("partial_" + conversationId, answer.toString());

                String message = e.getMessage() == null
                    ? "Generation failed. Please try again."
                    : e.getMessage();

                saveState(
                    "error",
                    partial,
                    "",
                    trim(message, 1200)
                );

                updateNotification(
                    "Omni AI generation failed. Open the app for details."
                );

                broadcastUpdate();
            }

        } finally {
            activeConnection = null;
            stopForeground(true);
            stopSelf();
        }
    }

    private String sendStreamingRequest(
        String key,
        JSONArray messages,
        StringBuilder currentPart,
        String previousAnswer
    ) throws Exception {

        HttpURLConnection connection = null;

        try {
            if (cancelled) {
                return "cancelled";
            }

            JSONObject body = new JSONObject();

            body.put("model", MODEL);
            body.put("messages", messages);
            body.put("temperature", 0.2);
            body.put("top_p", 0.9);
            body.put("max_tokens", MAX_OUTPUT_TOKENS);
            body.put("stream", true);

            body.put(
                "chat_template_kwargs",
                new JSONObject().put("enable_thinking", true)
            );

            connection = (HttpURLConnection)
                new URL(ENDPOINT).openConnection();

            activeConnection = connection;

            connection.setRequestMethod("POST");
            connection.setConnectTimeout(45000);
            connection.setReadTimeout(180000);
            connection.setDoOutput(true);

            connection.setRequestProperty(
                "Authorization",
                "Bearer " + key
            );

            connection.setRequestProperty(
                "Content-Type",
                "application/json; charset=UTF-8"
            );

            connection.setRequestProperty(
                "Accept",
                "text/event-stream"
            );

            connection.setRequestProperty(
                "Cache-Control",
                "no-cache"
            );

            try (OutputStream out = connection.getOutputStream()) {
                out.write(
                    body.toString().getBytes(StandardCharsets.UTF_8)
                );
                out.flush();
            }

            if (cancelled) {
                return "cancelled";
            }

            int responseCode = connection.getResponseCode();

            InputStream stream =
                responseCode >= 200 && responseCode < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();

            if (responseCode < 200 || responseCode >= 300) {
                String error = readAll(stream);

                throw new Exception(
                    "NVIDIA HTTP " + responseCode + ": " +
                    trim(error, 1200)
                );
            }

            if (stream == null) {
                throw new Exception(
                    "NVIDIA returned an empty response stream."
                );
            }

            String finishReason = "";
            boolean receivedDone = false;

            try (
                BufferedReader reader = new BufferedReader(
                    new InputStreamReader(
                        stream,
                        StandardCharsets.UTF_8
                    )
                )
            ) {
                String line;

                while ((line = reader.readLine()) != null && !cancelled) {

                    if (!line.startsWith("data:")) {
                        continue;
                    }

                    String data = line.substring(5).trim();

                    if (data.isEmpty()) {
                        continue;
                    }

                    if ("[DONE]".equals(data)) {
                        receivedDone = true;
                        break;
                    }

                    try {
                        JSONObject event = new JSONObject(data);

                        JSONArray choices =
                            event.optJSONArray("choices");

                        if (choices == null || choices.length() == 0) {
                            continue;
                        }

                        JSONObject choice = choices.optJSONObject(0);

                        if (choice == null) {
                            continue;
                        }

                        String reason =
                            choice.optString("finish_reason", "");

                        if (!reason.isEmpty() &&
                            !"null".equals(reason)) {
                            finishReason = reason;
                        }

                        JSONObject delta =
                            choice.optJSONObject("delta");

                        if (delta == null) {
                            continue;
                        }

                        String piece =
                            delta.optString("content", "");

                        if (!piece.isEmpty()) {

                            currentPart.append(piece);

                            // Save the previous completed chunks plus the
                            // current stream chunk exactly once.
                            String visibleAnswer =
                                previousAnswer + currentPart.toString();

                            saveState(
                                "running",
                                visibleAnswer,
                                "",
                                ""
                            );

                            broadcastUpdate();
                        }

                    } catch (JSONException ignored) {
                        // Ignore non-JSON SSE event lines.
                    }
                }
            }

            if (cancelled) {
                return "cancelled";
            }

            if (!receivedDone) {
                throw new Exception(
                    "The NVIDIA response stream ended unexpectedly. " +
                    "Your partial response has been preserved. " +
                    "Please try again."
                );
            }

            if (finishReason.isEmpty()) {
                finishReason = "stop";
            }

            return finishReason;

        } finally {
            if (connection != null) {
                connection.disconnect();
            }

            if (activeConnection == connection) {
                activeConnection = null;
            }
        }
    }

    private String readAll(InputStream in) throws Exception {

        if (in == null) {
            return "";
        }

        StringBuilder result = new StringBuilder();

        try (
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                    in,
                    StandardCharsets.UTF_8
                )
            )
        ) {
            String line;

            while ((line = reader.readLine()) != null) {
                result.append(line).append('\n');
            }
        }

        return result.toString();
    }

    private void saveState(
        String status,
        String partial,
        String result,
        String error
    ) {
        getSharedPreferences(PREF_GEN, MODE_PRIVATE)
            .edit()
            .putString("status_" + conversationId, status)
            .putString("partial_" + conversationId, partial)
            .putString("result_" + conversationId, result)
            .putString("error_" + conversationId, error)
            .putLong(
                "updated_" + conversationId,
                System.currentTimeMillis()
            )
            .apply();
    }

    private void broadcastUpdate() {

        Intent update = new Intent(ACTION_UPDATE);

        update.setPackage(getPackageName());
        update.putExtra("conversation_id", conversationId);

        sendBroadcast(update);
    }

    private Notification buildNotification(String message) {

        Intent stop = new Intent(
            this,
            OmniGenerationService.class
        );

        stop.setAction(ACTION_STOP);

        PendingIntent stopPending = PendingIntent.getService(
            this,
            7413,
            stop,
            PendingIntent.FLAG_UPDATE_CURRENT |
                (Build.VERSION.SDK_INT >= 23
                    ? PendingIntent.FLAG_IMMUTABLE
                    : 0)
        );

        Intent open =
            getPackageManager().getLaunchIntentForPackage(
                getPackageName()
            );

        PendingIntent openPending = open == null
            ? null
            : PendingIntent.getActivity(
                this,
                7414,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT |
                    (Build.VERSION.SDK_INT >= 23
                        ? PendingIntent.FLAG_IMMUTABLE
                        : 0)
            );

        Notification.Builder builder =
            Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "omni_generation")
                : new Notification.Builder(this);

        builder
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Omni AI")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop",
                stopPending
            );

        if (openPending != null) {
            builder.setContentIntent(openPending);
        }

        return builder.build();
    }

    private void updateNotification(String message) {

        NotificationManager manager =
            (NotificationManager) getSystemService(
                NOTIFICATION_SERVICE
            );

        if (manager != null) {
            manager.notify(
                NOTIFICATION_ID,
                buildNotification(message)
            );
        }
    }

    private void createNotificationChannel() {

        if (Build.VERSION.SDK_INT >= 26) {

            NotificationChannel channel =
                new NotificationChannel(
                    "omni_generation",
                    "AI response generation",
                    NotificationManager.IMPORTANCE_LOW
                );

            channel.setDescription(
                "Shows when Omni AI is generating a response."
            );

            NotificationManager manager =
                (NotificationManager) getSystemService(
                    NOTIFICATION_SERVICE
                );

            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private String getNvidiaKey() {

        try {
            String stored = getSharedPreferences(
                PREF_SECURE,
                MODE_PRIVATE
            ).getString("key", "");

            if (stored == null || stored.isEmpty()) {
                return "";
            }

            String[] parts = stored.split(":", 2);

            if (parts.length != 2) {
                return "";
            }

            Cipher cipher =
                Cipher.getInstance("AES/GCM/NoPadding");

            cipher.init(
                Cipher.DECRYPT_MODE,
                getSecretKey(),
                new GCMParameterSpec(
                    128,
                    Base64.decode(parts[0], Base64.NO_WRAP)
                )
            );

            return new String(
                cipher.doFinal(
                    Base64.decode(parts[1], Base64.NO_WRAP)
                ),
                StandardCharsets.UTF_8
            );

        } catch (Exception e) {
            return "";
        }
    }

    private SecretKey getSecretKey() throws Exception {

        KeyStore keyStore =
            KeyStore.getInstance("AndroidKeyStore");

        keyStore.load(null);

        if (keyStore.containsAlias(KEY_ALIAS)) {
            return (SecretKey) keyStore.getKey(
                KEY_ALIAS,
                null
            );
        }

        KeyGenerator generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        );

        generator.init(
            new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT |
                    KeyProperties.PURPOSE_DECRYPT
            )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(
                KeyProperties.ENCRYPTION_PADDING_NONE
            )
            .setRandomizedEncryptionRequired(true)
            .build()
        );

        return generator.generateKey();
    }

    private String trim(String value, int max) {

        if (value == null) {
            return "";
        }

        return value.length() > max
            ? value.substring(0, max)
            : value;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
