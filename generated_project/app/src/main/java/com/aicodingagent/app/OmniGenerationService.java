
package com.aicodingagent.app;

import android.app.*;
import android.content.*;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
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

    public static final String ACTION_CANCEL_QUEUED =
        "com.aicodingagent.app.CANCEL_QUEUED_GENERATION";

    public static final String ACTION_RESUME_QUEUE =
        "com.aicodingagent.app.RESUME_GENERATION_QUEUE";

    private static final String MODEL =
        "nvidia/nemotron-3-ultra-550b-a55b";

    private static final String ENDPOINT =
        "https://integrate.api.nvidia.com/v1/chat/completions";

    private static final String PREF_SECURE = "omni_secure";
    private static final String PREF_GEN = "omni_generation";
    private static final String KEY_ALIAS = "omni_nvidia_key";
    private static final String STATE_KEY_ALIAS = "omni_generation_state";
    private static final String QUEUE_KEY = "queued_requests";
    private static final int MAX_QUEUED_REQUESTS = 3;
    private static final int MAX_QUEUE_PAYLOAD_BYTES = 192 * 1024;

    private static final int NOTIFICATION_ID = 7412;

    // AI generation limits.
    private static final int DEFAULT_OUTPUT_TOKENS = 4096;
    private static final int MAX_OUTPUT_TOKENS = 32768;
    private static final int REASONING_BUDGET = 16384;
    private static final int MAX_CONTINUATIONS = 2;

    // Network configuration.
    private static final int CONNECT_TIMEOUT_MS = 60000;
    private static final int READ_TIMEOUT_MS = 600000;

    // UI and progress optimisation.
    private static final long UI_UPDATE_INTERVAL_MS = 450;

    private volatile boolean cancelled = false;
    private volatile HttpURLConnection activeConnection;

    private Thread worker;
    private String conversationId = "";
    private String activeModel = MODEL;
    private int activeMaxTokens = DEFAULT_OUTPUT_TOKENS;
    private float activeTemperature = 0.2f;
    private static volatile String activeConversationId = "";
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private long lastProgressUpdateMs = 0;

    public static String getActiveConversationId() {
        return activeConversationId;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();

        if (ACTION_STOP.equals(action)) {
            stopGeneration();
            return START_NOT_STICKY;
        }

        if (ACTION_CANCEL_QUEUED.equals(action)) {
            cancelQueuedRequest(intent.getStringExtra("conversation_id"));
            if (!isWorkerAlive() && !startNextQueued()) {
                stopForeground(true);
                stopSelf(startId);
            }
            return START_NOT_STICKY;
        }

        if (ACTION_RESUME_QUEUE.equals(action)) {
            if (isWorkerAlive()) return START_STICKY;
            if (!startNextQueued()) {
                markOrphanedQueuedRequests();
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            return START_STICKY;
        }

        if (intent == null) {
            handleServiceRestart(startId);
            return START_NOT_STICKY;
        }

        String requestedId = intent.getStringExtra("conversation_id");
        String payload = intent.getStringExtra("messages_json");
        if (requestedId == null || requestedId.trim().isEmpty()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (payload == null) payload = "[]";

        SharedPreferences settings = getSharedPreferences(PREF_GEN, MODE_PRIVATE);
        String model = intent.getStringExtra("model_id");
        if (model == null || model.trim().isEmpty()) {
            model = settings.getString("model", MODEL);
        }
        int maxTokens = intent.getIntExtra(
            "max_output_tokens",
            settings.getInt("max_output_tokens", DEFAULT_OUTPUT_TOKENS)
        );
        float temperature = intent.getFloatExtra(
            "temperature",
            settings.getFloat("temperature", 0.2f)
        );

        if (isWorkerAlive() || getQueuedRequests().length() > 0) {
            enqueueRequest(requestedId, payload, model, maxTokens, temperature);
            if (!isWorkerAlive()) startNextQueued();
            return START_STICKY;
        }

        beginGeneration(requestedId, payload, model, maxTokens, temperature);
        return START_STICKY;
    }

    private boolean isWorkerAlive() {
        return worker != null && worker.isAlive();
    }

    private void beginGeneration(
        String id,
        String payload,
        String model,
        int maxTokens,
        float temperature
    ) {
        conversationId = id;
        activeModel = model == null || model.trim().isEmpty() ? MODEL : model;
        activeMaxTokens = Math.max(512, Math.min(MAX_OUTPUT_TOKENS, maxTokens));
        activeTemperature = Float.isNaN(temperature)
            ? 0.2f
            : Math.max(0f, Math.min(2f, temperature));
        cancelled = false;
        lastProgressUpdateMs = 0;
        activeConversationId = id;

        getSharedPreferences(PREF_GEN, MODE_PRIVATE)
            .edit()
            .putString("active_conversation_id", id)
            .apply();

        startForeground(
            NOTIFICATION_ID,
            buildNotification("Connecting to Nemotron 3 Ultra…")
        );
        saveState("running", "", "", "");
        broadcastUpdate();

        worker = new Thread(
            () -> runGeneration(payload),
            "OmniNemotronGeneration"
        );
        worker.start();
    }

    private void enqueueRequest(
        String id,
        String payload,
        String model,
        int maxTokens,
        float temperature
    ) {
        if (id.equals(conversationId) && isWorkerAlive()) {
            // Ignore duplicate service starts without clobbering the active request state.
            broadcastUpdate(id);
            return;
        }

        if (payload.getBytes(StandardCharsets.UTF_8).length > MAX_QUEUE_PAYLOAD_BYTES) {
            saveStateForConversation(
                id,
                "error",
                "",
                "",
                "This request is too large to queue. Wait for the active response, then retry."
            );
            broadcastUpdate(id);
            return;
        }

        JSONArray queue = getQueuedRequests();
        for (int i = 0; i < queue.length(); i++) {
            JSONObject queued = queue.optJSONObject(i);
            if (queued != null && id.equals(queued.optString("id", ""))) {
                // Keep the original encrypted queue item and queued status intact.
                broadcastUpdate(id);
                return;
            }
        }

        if (queue.length() >= MAX_QUEUED_REQUESTS) {
            saveStateForConversation(
                id,
                "error",
                "",
                "",
                "The response queue is full. Wait for a response to finish, then retry."
            );
            broadcastUpdate(id);
            return;
        }

        String encryptedPayload = encryptPrivateText(payload);
        if (encryptedPayload == null) {
            saveStateForConversation(
                id,
                "error",
                "",
                "",
                "Could not securely store this queued request. Please retry."
            );
            broadcastUpdate(id);
            return;
        }

        JSONObject item = new JSONObject();
        try {
            item.put("id", id);
            item.put("payload", encryptedPayload);
            item.put("model", model == null || model.trim().isEmpty() ? MODEL : model);
            item.put("max_tokens", Math.max(512, Math.min(MAX_OUTPUT_TOKENS, maxTokens)));
            float normalizedTemperature = Float.isNaN(temperature)
                ? 0.2f
                : Math.max(0f, Math.min(2f, temperature));
            item.put("temperature", normalizedTemperature);
        } catch (JSONException e) {
            saveStateForConversation(
                id,
                "error",
                "",
                "",
                "Could not queue this request. Please retry."
            );
            broadcastUpdate(id);
            return;
        }

        queue.put(item);
        saveQueuedRequests(queue);
        saveStateForConversation(id, "queued", "", "", "");
        broadcastUpdate(id);
    }

    private JSONArray getQueuedRequests() {
        String stored = getSharedPreferences(PREF_GEN, MODE_PRIVATE)
            .getString(QUEUE_KEY, "[]");
        try {
            return new JSONArray(stored);
        } catch (Exception e) {
            getSharedPreferences(PREF_GEN, MODE_PRIVATE)
                .edit()
                .remove(QUEUE_KEY)
                .apply();
            return new JSONArray();
        }
    }

    private void saveQueuedRequests(JSONArray queue) {
        SharedPreferences.Editor editor = getSharedPreferences(
            PREF_GEN,
            MODE_PRIVATE
        ).edit();
        if (queue == null || queue.length() == 0) {
            editor.remove(QUEUE_KEY);
        } else {
            editor.putString(QUEUE_KEY, queue.toString());
        }
        editor.apply();
    }

    private boolean startNextQueued() {
        if (isWorkerAlive()) return true;

        while (true) {
            JSONArray queue = getQueuedRequests();
            if (queue.length() == 0) return false;

            JSONObject next = queue.optJSONObject(0);
            JSONArray remaining = new JSONArray();
            for (int i = 1; i < queue.length(); i++) {
                JSONObject item = queue.optJSONObject(i);
                if (item != null) remaining.put(item);
            }
            saveQueuedRequests(remaining);

            if (next == null) continue;
            String id = next.optString("id", "");
            String status = getSharedPreferences(PREF_GEN, MODE_PRIVATE)
                .getString("status_" + id, "");
            if (id.isEmpty() || !"queued".equals(status)) continue;

            String payload = decryptPrivateText(next.optString("payload", ""));
            if (payload == null || payload.isEmpty()) {
                saveStateForConversation(
                    id,
                    "error",
                    "",
                    "",
                    "The queued request could not be decrypted. Please retry it."
                );
                broadcastUpdate(id);
                continue;
            }

            beginGeneration(
                id,
                payload,
                next.optString("model", MODEL),
                next.optInt("max_tokens", DEFAULT_OUTPUT_TOKENS),
                (float) next.optDouble("temperature", 0.2)
            );
            return true;
        }
    }

    private void cancelQueuedRequest(String id) {
        if (id == null || id.isEmpty()) return;

        JSONArray queue = getQueuedRequests();
        JSONArray remaining = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < queue.length(); i++) {
            JSONObject item = queue.optJSONObject(i);
            if (item == null) continue;
            if (id.equals(item.optString("id", ""))) {
                removed = true;
            } else {
                remaining.put(item);
            }
        }

        if (removed) {
            saveQueuedRequests(remaining);
            saveStateForConversation(id, "cancelled", "", "", "");
            broadcastUpdate(id);
        }
    }

    private void markOrphanedQueuedRequests() {
        SharedPreferences prefs = getSharedPreferences(PREF_GEN, MODE_PRIVATE);
        for (String name : prefs.getAll().keySet()) {
            if (!name.startsWith("status_")
                    || !"queued".equals(prefs.getString(name, ""))) {
                continue;
            }
            String id = name.substring("status_".length());
            saveStateForConversation(
                id,
                "error",
                "",
                "",
                "The response queue was interrupted. Retry this request."
            );
            broadcastUpdate(id);
        }
    }

    private void handleServiceRestart(int startId) {
        SharedPreferences prefs = getSharedPreferences(PREF_GEN, MODE_PRIVATE);
        String interruptedId = prefs.getString("active_conversation_id", "");
        if (interruptedId != null && !interruptedId.isEmpty()) {
            String partial = readGenerationValue(this, "partial_" + interruptedId);
            saveStateForConversation(
                interruptedId,
                "stopped",
                partial,
                partial,
                "Generation was interrupted when Android restarted the service."
            );
            broadcastUpdate(interruptedId);
        }

        JSONArray queued = getQueuedRequests();
        for (int i = 0; i < queued.length(); i++) {
            JSONObject item = queued.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id", "");
            if (id.isEmpty()) continue;
            saveStateForConversation(
                id,
                "error",
                "",
                "",
                "The response queue was interrupted. Retry this request."
            );
            broadcastUpdate(id);
        }
        saveQueuedRequests(new JSONArray());
        prefs.edit().remove("active_conversation_id").apply();
        activeConversationId = "";
        stopForeground(true);
        stopSelf(startId);
    }

    private void stopGeneration() {
        SharedPreferences prefs = getSharedPreferences(PREF_GEN, MODE_PRIVATE);
        String id = prefs.getString("active_conversation_id", "");
        if (id == null || id.isEmpty()) id = conversationId;

        if (!isWorkerAlive()) {
            if (id != null && !id.isEmpty()) {
                String state = prefs.getString("status_" + id, "");
                if ("running".equals(state) || "starting".equals(state)) {
                    prefs.edit()
                        .putString("status_" + id, "stopped")
                        .putLong("updated_" + id, System.currentTimeMillis())
                        .apply();
                    broadcastUpdate(id);
                }
            }
            if (!startNextQueued()) {
                stopForeground(true);
                stopSelf();
            }
            return;
        }

        cancelled = true;
        HttpURLConnection connection = activeConnection;
        if (connection != null) connection.disconnect();

        Thread runningWorker = worker;
        if (runningWorker != null) runningWorker.interrupt();

        if (id != null && !id.isEmpty()) {
            prefs.edit()
                .putString("status_" + id, "stopped")
                .putLong("updated_" + id, System.currentTimeMillis())
                .apply();
            broadcastUpdate(id);
        }
        updateNotification("Stopping the active response…");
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

                String partial = getLatestPartial(answer.toString());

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

            String partial = getLatestPartial(answer.toString());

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
            final String finishedId = conversationId;
            final Thread finishedWorker = Thread.currentThread();

            mainHandler.post(() -> {
                SharedPreferences prefs = getSharedPreferences(PREF_GEN, MODE_PRIVATE);
                if (finishedId.equals(prefs.getString("active_conversation_id", ""))) {
                    prefs.edit().remove("active_conversation_id").apply();
                }
                if (finishedId.equals(activeConversationId)) {
                    activeConversationId = "";
                }
                if (worker == finishedWorker) worker = null;

                if (isWorkerAlive()) return;
                if (!startNextQueued()) {
                    stopForeground(true);
                    stopSelf();
                }
                broadcastUpdate(finishedId);
            });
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
        boolean progressFlushed = false;

        try {

            if (cancelled) {
                return "cancelled";
            }

            String model = activeModel;
            int maxTokens = activeMaxTokens;
            float temperature = activeTemperature;

            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("messages", messages);
            body.put("max_tokens", maxTokens);
            body.put("temperature", temperature);
            body.put("stream", true);

            // Nemotron-specific request parameters are omitted for other model IDs.
            if (MODEL.equals(model)) {
                body.put("reasoning_effort", "high");
                body.put(
                    "reasoning_budget",
                    Math.min(REASONING_BUDGET, Math.max(256, maxTokens / 2))
                );
                body.put(
                    "chat_template_kwargs",
                    new JSONObject().put("force_nonempty_content", true)
                );
            }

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
            progressFlushed = true;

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
            if (!progressFlushed && currentPart.length() > 0) {
                publishProgress(
                    previousAnswer + currentPart.toString(),
                    true
                );
            }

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

    private String getLatestPartial(String current) {
        String stored = readGenerationValue(this, "partial_" + conversationId);
        if (stored != null && stored.length() > current.length()) {
            return stored;
        }
        return current;
    }

    private void saveState(
        String status,
        String partial,
        String result,
        String error
    ) {
        saveStateForConversation(
            conversationId,
            status,
            partial,
            result,
            error
        );
    }

    private void saveStateForConversation(
        String id,
        String status,
        String partial,
        String result,
        String error
    ) {
        if (id == null || id.isEmpty()) return;

        String encryptedPartial = encryptPrivateText(safe(partial));
        String encryptedResult = encryptPrivateText(safe(result));
        String encryptedError = encryptPrivateText(safe(error));
        if (encryptedPartial == null || encryptedResult == null || encryptedError == null) {
            status = "error";
            encryptedPartial = "";
            encryptedResult = "";
            encryptedError = "";
        }

        getSharedPreferences(PREF_GEN, MODE_PRIVATE)
            .edit()
            .putString("status_" + id, status)
            .putString("partial_" + id, encryptedPartial)
            .putString("result_" + id, encryptedResult)
            .putString("error_" + id, encryptedError)
            .putLong("updated_" + id, System.currentTimeMillis())
            .apply();
    }

    private String encryptPrivateText(String clearText) {
        return encryptGenerationValue(this, clearText);
    }

    private String decryptPrivateText(String encryptedText) {
        if (encryptedText == null || encryptedText.isEmpty()
                || !encryptedText.startsWith("v1:")) {
            return null;
        }
        try {
            String[] parts = encryptedText.substring(3).split(":", 2);
            if (parts.length != 2) return null;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                Cipher.DECRYPT_MODE,
                getSecretKey(STATE_KEY_ALIAS),
                new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
            );
            return new String(
                cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)),
                StandardCharsets.UTF_8
            );
        } catch (Exception e) {
            return null;
        }
    }

    public static String encryptGenerationValue(Context context, String clearText) {
        if (clearText == null || clearText.isEmpty()) return "";
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getSecretKey(STATE_KEY_ALIAS));
            byte[] encrypted = cipher.doFinal(
                clearText.getBytes(StandardCharsets.UTF_8)
            );
            return "v1:"
                + Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
                + ":"
                + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    public static String readGenerationValue(Context context, String preferenceKey) {
        SharedPreferences prefs = context.getSharedPreferences(PREF_GEN, Context.MODE_PRIVATE);
        String stored = prefs.getString(preferenceKey, "");
        if (stored == null || stored.isEmpty()) return "";

        // Older app versions kept this transient state as clear text.
        if (!stored.startsWith("v1:")) {
            String encrypted = encryptGenerationValue(context, stored);
            if (encrypted != null) {
                prefs.edit().putString(preferenceKey, encrypted).apply();
            }
            return stored;
        }
        try {
            String[] parts = stored.substring(3).split(":", 2);
            if (parts.length != 2) return "";
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                Cipher.DECRYPT_MODE,
                getSecretKey(STATE_KEY_ALIAS),
                new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
            );
            return new String(
                cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)),
                StandardCharsets.UTF_8
            );
        } catch (Exception e) {
            return "";
        }
    }

    private void broadcastUpdate() {
        broadcastUpdate(conversationId);
    }

    private void broadcastUpdate(String id) {
        if (id == null || id.isEmpty()) return;

        Intent update = new Intent(ACTION_UPDATE);
        update.setPackage(getPackageName());
        update.putExtra("conversation_id", id);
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
        return getSecretKey(KEY_ALIAS);
    }

    private static SecretKey getSecretKey(String alias) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);

        if (keyStore.containsAlias(alias)) {
            return (SecretKey) keyStore.getKey(alias, null);
        }

        KeyGenerator generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        );
        generator.init(new KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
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
