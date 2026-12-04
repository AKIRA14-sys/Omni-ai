
package com.aicodingagent.app;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.os.IBinder;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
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

    // AI generation configuration.
    private static final int MAX_OUTPUT_TOKENS = 32768;
    private static final int REASONING_BUDGET = 16384;
    private static final int MAX_CONTINUATIONS = 2;

    // Network configuration.
    private static final int CONNECT_TIMEOUT_MS = 60000;
    private static final int READ_TIMEOUT_MS = 600000;

    // UI and progress optimisation.
    private static final long UI_UPDATE_INTERVAL_MS = 150;

    private volatile boolean cancelled = false;
    private volatile HttpURLConnection activeConnection;

    private Thread worker;
    private String conversationId = "";

    private long lastProgressUpdateMs = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {

        if (intent != null &&
            ACTION_STOP.equals(intent.getAction())) {

            stopGeneration();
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

        if (conversationId == null ||
            conversationId.trim().isEmpty()) {

            stopSelf();
            return START_NOT_STICKY;
        }

        cancelled = false;
        lastProgressUpdateMs = 0;

        startForeground(
            NOTIFICATION_ID,
            buildNotification("Connecting to Nemotron 3 Ultra…")
        );

        saveState("running", "", "", "");
        broadcastUpdate();

        final String payload =
            messagesJson == null ? "[]" : messagesJson;

        worker = new Thread(
            () -> runGeneration(payload),
            "OmniNemotronGeneration"
        );

        worker.start();

        return START_STICKY;
    }

    private void stopGeneration() {

        cancelled = true;

        HttpURLConnection connection = activeConnection;

        if (connection != null) {
            connection.disconnect();
        }

        Thread runningWorker = worker;

        if (runningWorker != null) {
            runningWorker.interrupt();
        }

        String partial = getSharedPreferences(
            PREF_GEN,
            MODE_PRIVATE
        ).getString("partial_" + conversationId, "");

        if (conversationId != null &&
            !conversationId.isEmpty()) {

            saveState("stopped", partial, partial, "");
            broadcastUpdate();
        }

        stopForeground(true);
        stopSelf();
    }

    private void runGeneration(String messagesJson) {

        StringBuilder answer = new StringBuilder();

        try {

            updateNotification(
                "Preparing your Nemotron request…"
            );

            String key = getNvidiaKey();

            if (key == null || key.trim().isEmpty()) {
                throw new Exception(
                    "No NVIDIA API key was found. " +
                    "Open Settings and save your NVIDIA key."
                );
            }

            JSONArray messages = new JSONArray(messagesJson);

            if (messages.length() == 0) {
                throw new Exception(
                    "No chat messages were supplied to Nemotron."
                );
            }

            messages = prepareMessages(messages);

            int continuationCount = 0;
            boolean completed = false;

            while (!cancelled && !completed) {

                StringBuilder currentPart =
                    new StringBuilder();

                String previousAnswer = answer.toString();

                updateNotification(
                    continuationCount == 0
                        ? "Nemotron 3 Ultra is thinking…"
                        : "Nemotron is continuing your response…"
                );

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

                // Always persist progress after each request.
                publishProgress(answer.toString(), true);

                if ("length".equals(finishReason)) {

                    if (continuationCount >=
                        MAX_CONTINUATIONS) {

                        String finalText = answer.toString();

                        saveState(
                            "complete",
                            finalText,
                            finalText,
                            "The response reached its continuation limit."
                        );

                        broadcastUpdate();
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
                                "Continue exactly where your previous " +
                                "response ended. Do not repeat the " +
                                "previous content. Complete the " +
                                "remaining answer."
                            )
                    );

                } else if ("stop".equals(finishReason) ||
                           finishReason.isEmpty()) {

                    completed = true;

                } else {

                    throw new Exception(
                        "Nemotron ended the response with finish reason: " +
                        finishReason
                    );
                }
            }

            if (cancelled) {

                String partial = answer.toString();

                saveState(
                    "stopped",
                    partial,
                    partial,
                    ""
                );

                broadcastUpdate();

            } else if (completed) {

                String finalText = answer.toString();

                if (finalText.trim().isEmpty()) {
                    throw new Exception(
                        "NVIDIA completed the request but returned " +
                        "no visible answer. Try again with a shorter message."
                    );
                }

                saveState(
                    "complete",
                    finalText,
                    finalText,
                    ""
                );

                updateNotification(
                    "Nemotron response completed."
                );

                broadcastUpdate();
            }

        } catch (Exception e) {

            String partial = answer.toString();

            if (partial.isEmpty()) {
                partial = getSharedPreferences(
                    PREF_GEN,
                    MODE_PRIVATE
                ).getString(
                    "partial_" + conversationId,
                    ""
                );
            }

            if (cancelled) {

                saveState(
                    "stopped",
                    partial,
                    partial,
                    ""
                );

            } else {

                String message = e.getMessage();

                if (message == null ||
                    message.trim().isEmpty()) {

                    message = e.getClass().getSimpleName();
                }

                saveState(
                    "error",
                    partial,
                    "",
                    trim(message, 1800)
                );

                updateNotification(
                    "Nemotron request failed."
                );
            }

            broadcastUpdate();

        } finally {

            activeConnection = null;

            stopForeground(true);
            stopSelf();
        }
    }

    // Save and broadcast progress at most once per interval.
    // Force=true is used at important boundaries and completion.
    private synchronized void publishProgress(
        String visibleAnswer,
        boolean force
    ) {

        long now = System.currentTimeMillis();

        if (!force &&
            now - lastProgressUpdateMs < UI_UPDATE_INTERVAL_MS) {
            return;
        }

        lastProgressUpdateMs = now;

        saveState(
            "running",
            visibleAnswer,
            "",
            ""
        );

        broadcastUpdate();
    }

    private JSONArray prepareMessages(JSONArray original)
        throws Exception {

        JSONArray result = new JSONArray();

        boolean hasSystem = false;

        for (int i = 0; i < original.length(); i++) {

            JSONObject item = original.optJSONObject(i);

            if (item == null) {
                continue;
            }

            String role = item.optString("role", "");
            String content = item.optString("content", "");

            if ("system".equals(role)) {
                hasSystem = true;
            }

            if ("assistant".equals(role) &&
                content.trim().isEmpty()) {
                continue;
            }

            if (!"system".equals(role) &&
                !"user".equals(role) &&
                !"assistant".equals(role)) {
                continue;
            }

            result.put(
                new JSONObject()
                    .put("role", role)
                    .put("content", content)
            );
        }

        if (!hasSystem) {

            JSONObject system = new JSONObject();

            system.put("role", "system");

            system.put(
                "content",
                "You are Omni AI, a helpful assistant and expert " +
                "software engineering assistant. Use clear Markdown " +
                "formatting. Use headings, bold text, bullet lists, " +
                "numbered steps, and horizontal separators when useful. " +
                "Put programming code in fenced code blocks with " +
                "language labels. When asked for a complete replacement " +
                "file, provide the complete file. Be accurate and practical."
            );

            JSONArray withSystem = new JSONArray();
            withSystem.put(system);

            for (int i = 0; i < result.length(); i++) {
                withSystem.put(result.get(i));
            }

            result = withSystem;
        }

        if (result.length() < 2) {
            throw new Exception(
                "The request needs a system message and at least " +
                "one user message."
            );
        }

        JSONObject last =
            result.optJSONObject(result.length() - 1);

        if (last == null ||
            !"user".equals(last.optString("role", ""))) {

            throw new Exception(
                "The last message sent to NVIDIA must be a user message. " +
                "The chat history could not be prepared correctly."
            );
        }

        return result;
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

            // High reasoning configuration.
            body.put("reasoning_effort", "high");
            body.put("reasoning_budget", REASONING_BUDGET);

            // Maximum output tokens per request.
            body.put("max_tokens", MAX_OUTPUT_TOKENS);

            body.put("temperature", 0.2);
            body.put("stream", true);

            body.put(
                "chat_template_kwargs",
                new JSONObject()
                    .put("force_nonempty_content", true)
            );

            connection = (HttpURLConnection)
                new URL(ENDPOINT).openConnection();

            activeConnection = connection;

            connection.setRequestMethod("POST");
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setDoOutput(true);
            connection.setUseCaches(false);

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

            byte[] requestBytes =
                body.toString().getBytes(StandardCharsets.UTF_8);

            connection.setFixedLengthStreamingMode(
                requestBytes.length
            );

            try (OutputStream output =
                     connection.getOutputStream()) {

                output.write(requestBytes);
                output.flush();
            }

            if (cancelled) {
                return "cancelled";
            }

            int responseCode = connection.getResponseCode();

            InputStream responseStream =
                responseCode >= 200 && responseCode < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();

            if (responseCode == 202) {

                String pendingBody = readAll(responseStream);

                throw new Exception(
                    "NVIDIA returned HTTP 202: the request was " +
                    "accepted but is still pending. This app currently " +
                    "handles streaming HTTP 200 responses, not NVIDIA's " +
                    "pending-request polling flow. Response: " +
                    trim(pendingBody, 900)
                );
            }

            if (responseCode != HttpURLConnection.HTTP_OK) {

                String errorBody = readAll(responseStream);

                throw new Exception(
                    "NVIDIA HTTP " + responseCode + ": " +
                    trim(errorBody, 1200)
                );
            }

            if (responseStream == null) {
                throw new Exception(
                    "NVIDIA returned HTTP 200 but no response stream."
                );
            }

            String finishReason = "";
            boolean receivedDone = false;
            boolean receivedAnyEvent = false;

            updateNotification(
                "Connected. Waiting for Nemotron…"
            );

            try (
                BufferedReader reader = new BufferedReader(
                    new InputStreamReader(
                        responseStream,
                        StandardCharsets.UTF_8
                    )
                )
            ) {

                String line;

                while ((line = reader.readLine()) != null &&
                       !cancelled) {

                    if (!line.startsWith("data:")) {
                        continue;
                    }

                    String data =
                        line.substring(5).trim();

                    if (data.isEmpty()) {
                        continue;
                    }

                    if ("[DONE]".equals(data)) {
                        receivedDone = true;
                        break;
                    }

                    JSONObject event;

                    try {
                        event = new JSONObject(data);
                    } catch (JSONException ignored) {
                        continue;
                    }

                    receivedAnyEvent = true;

                    JSONArray choices =
                        event.optJSONArray("choices");

                    if (choices == null ||
                        choices.length() == 0) {
                        continue;
                    }

                    JSONObject choice =
                        choices.optJSONObject(0);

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

                    Object contentObject =
                        delta.opt("content");

                    if (!(contentObject instanceof String)) {
                        continue;
                    }

                    String piece = (String) contentObject;

                    if (piece.isEmpty()) {
                        continue;
                    }

                    currentPart.append(piece);

                    String visibleAnswer =
                        previousAnswer + currentPart.toString();

                    // This prevents excessive disk writes and broadcasts.
                    publishProgress(visibleAnswer, false);
                }
            }

            if (cancelled) {
                return "cancelled";
            }

            // Flush the final streamed text before returning.
            publishProgress(
                previousAnswer + currentPart.toString(),
                true
            );

            if (!receivedDone) {

                if (!receivedAnyEvent) {
                    throw new Exception(
                        "NVIDIA connected but sent no usable streaming " +
                        "events. The connection closed before the answer arrived."
                    );
                }

                throw new Exception(
                    "The NVIDIA stream ended before its [DONE] marker. " +
                    "Any received answer text has been preserved."
                );
            }

            if (finishReason.isEmpty()) {
                finishReason = "stop";
            }

            return finishReason;

        } catch (java.net.SocketTimeoutException e) {

            throw new Exception(
                "NVIDIA connection timed out after waiting for response " +
                "data. Check your internet connection and try again. " +
                "If this keeps happening, the NVIDIA endpoint may be busy."
            );

        } finally {

            if (connection != null) {
                connection.disconnect();
            }

            if (activeConnection == connection) {
                activeConnection = null;
            }
        }
    }

    private String readAll(InputStream input) throws Exception {

        if (input == null) {
            return "";
        }

        StringBuilder result = new StringBuilder();

        try (
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(
                    input,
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
            .putString("partial_" + conversationId, safe(partial))
            .putString("result_" + conversationId, safe(result))
            .putString("error_" + conversationId, safe(error))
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
                ? new Notification.Builder(
                    this,
                    "omni_generation"
                )
                : new Notification.Builder(this);

        builder
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Omni AI · Nemotron 3 Ultra")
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

    private String safe(String value) {
        return value == null ? "" : value;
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
