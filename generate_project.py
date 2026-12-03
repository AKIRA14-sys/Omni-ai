#!/usr/bin/env python3
"""Generate the native Android project for Omni AI.

Stage 2 adds a coordinator workflow:
1. Main AI creates a task plan.
2. Agent, Coding and Research specialists receive focused subtasks.
3. Main AI reviews and combines their work into one final response.

The app displays generated code as text only. Creating/editing project files is
Stage 3 and is intentionally not claimed here.
"""
from pathlib import Path
import textwrap

ROOT = Path(__file__).resolve().parent / "generated_project"

FILES = {
    "settings.gradle": """
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "OmniAI"
include(":app")
""",
    "build.gradle": """
plugins {
    id 'com.android.application' version '8.5.2' apply false
}
""",
    "gradle.properties": """
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
""",
    "app/build.gradle": """
plugins { id 'com.android.application' }
android {
    namespace 'com.aicodingagent.app'
    compileSdk 35
    defaultConfig {
        applicationId 'com.aicodingagent.app'
        minSdk 23
        targetSdk 35
        versionCode 2
        versionName '1.1'
    }
}
""",
    "app/src/main/AndroidManifest.xml": """
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET"/>
    <application
        android:theme="@android:style/Theme.Material.NoActionBar"
        android:label="Omni AI"
        android:usesCleartextTraffic="false">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>
    </application>
</manifest>
""",
    "app/src/main/java/com/aicodingagent/app/MainActivity.java": r"""
package com.aicodingagent.app;

import android.app.Activity;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.graphics.Color;
import android.view.View;
import android.widget.*;
import android.content.SharedPreferences;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.*;
import java.security.KeyStore;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final String PREF = "omni_secure";
    private static final String ALIAS = "omni_nvidia_key";
    private static final String BASE = "https://integrate.api.nvidia.com/v1";
    private SharedPreferences prefs;
    private EditText keyInput, promptInput;
    private TextView status, output;
    private Spinner mainModel, agentModel, codingModel, researchModel;
    private final ArrayList<String> models = new ArrayList<>();
    private boolean running = false;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        buildScreen();
        loadSavedModels();
    }

    private TextView text(String value, int size) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setPadding(0, 10, 0, 10);
        return t;
    }

    private Button button(String value) {
        Button b = new Button(this);
        b.setText(value);
        return b;
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(26, 28, 26, 28);
        page.setBackgroundColor(Color.rgb(7, 16, 29));
        scroll.addView(page);

        page.addView(text("OMNI AI", 30));
        page.addView(text("Your AI coding workspace", 16));
        page.addView(text("NVIDIA API KEY", 19));

        keyInput = new EditText(this);
        keyInput.setSingleLine(true);
        keyInput.setHint("Paste your NVIDIA API key");
        keyInput.setHintTextColor(Color.LTGRAY);
        keyInput.setTextColor(Color.WHITE);
        keyInput.setInputType(129);
        if (!getEncryptedKey().isEmpty()) keyInput.setText("Saved API key");
        page.addView(keyInput);

        Button save = button("Save API Key");
        page.addView(save);
        save.setOnClickListener(v -> {
            String value = keyInput.getText().toString().trim();
            if (value.isEmpty() || value.equals("Saved API key")) {
                show("Enter a new NVIDIA API key first.");
                return;
            }
            try {
                saveEncryptedKey(value);
                keyInput.setText("Saved API key");
                show("API key encrypted and saved on this device.");
            } catch (Exception e) {
                show("Could not save the key: " + safeError(e));
            }
        });

        Button remove = button("Remove API Key");
        page.addView(remove);
        remove.setOnClickListener(v -> {
            prefs.edit().remove("key").apply();
            keyInput.setText("");
            show("Saved key removed.");
        });

        Button discover = button("Discover NVIDIA Models");
        page.addView(discover);
        discover.setOnClickListener(v -> discoverModels());

        status = text("Save your NVIDIA key, then discover models.", 14);
        page.addView(status);

        page.addView(text("YOUR AI TEAM", 21));
        mainModel = addRole(page, "Main AI — plans and reviews");
        agentModel = addRole(page, "Agent AI — task support");
        codingModel = addRole(page, "Coding AI — code and debugging");
        researchModel = addRole(page, "Research AI — research and analysis");

        Button saveRoles = button("Save AI Team");
        page.addView(saveRoles);
        saveRoles.setOnClickListener(v -> saveRoles());

        page.addView(text("MODEL PRICING", 18));
        page.addView(text(
            "The model list shows models accessible to your key. It does not prove that a model is free. Check the NVIDIA model catalogue and pricing before use: https://build.nvidia.com/",
            13));

        page.addView(text("WORK WITH OMNI AI", 21));
        promptInput = new EditText(this);
        promptInput.setMinLines(3);
        promptInput.setGravity( topGravity() );
        promptInput.setHint("Describe what you want Omni AI to plan, research or code...");
        promptInput.setHintTextColor(Color.LTGRAY);
        promptInput.setTextColor(Color.WHITE);
        page.addView(promptInput);

        Button run = button("Run AI Team");
        page.addView(run);
        run.setOnClickListener(v -> runTeam());

        output = text("Your team's plan, specialist work and final answer will appear here.", 14);
        page.addView(output);
        setContentView(scroll);
    }

    private int topGravity() {
        return android.view.Gravity.TOP | android.view.Gravity.START;
    }

    private Spinner addRole(LinearLayout page, String label) {
        page.addView(text(label, 14));
        Spinner spinner = new Spinner(this);
        page.addView(spinner);
        return spinner;
    }

    private void show(String message) {
        if (status != null) status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private String safeError(Exception e) {
        String m = e.getMessage();
        if (m == null) return e.getClass().getSimpleName();
        // Avoid accidentally printing request headers or the saved key.
        return m.length() > 700 ? m.substring(0, 700) : m;
    }

    private SecretKey getSecretKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
        KeyGenerator generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    private String getEncryptedKey() {
        try {
            String stored = prefs.getString("key", "");
            if (stored.isEmpty()) return "";
            String[] parts = stored.split(":", 2);
            if (parts.length != 2) return "";
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] data = Base64.decode(parts[1], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getSecretKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(data), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private void saveEncryptedKey(String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey());
        byte[] encrypted = cipher.doFinal(value.getBytes("UTF-8"));
        String stored = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" +
            Base64.encodeToString(encrypted, Base64.NO_WRAP);
        prefs.edit().putString("key", stored).apply();
    }

    private void discoverModels() {
        final String key = getEncryptedKey();
        if (key.isEmpty()) { show("Save your NVIDIA API key first."); return; }
        show("Discovering models available to your key...");
        new Thread(() -> {
            try {
                JSONObject response = requestJson(BASE + "/models", key, null);
                JSONArray data = response.optJSONArray("data");
                if (data == null) throw new Exception("The API returned no model list.");
                ArrayList<String> found = new ArrayList<>();
                for (int i = 0; i < data.length(); i++) {
                    String id = data.getJSONObject(i).optString("id", "").trim();
                    if (!id.isEmpty() && !found.contains(id)) found.add(id);
                }
                Collections.sort(found);
                runOnUiThread(() -> {
                    models.clear();
                    models.addAll(found);
                    refreshSpinners();
                    show(found.isEmpty() ? "No accessible models were returned." :
                        "Found " + found.size() + " models. Select the roles and save your team.");
                });
            } catch (Exception e) {
                runOnUiThread(() -> show("Model discovery failed: " + safeError(e)));
            }
        }).start();
    }

    private void refreshSpinners() {
        Spinner[] all = {mainModel, agentModel, codingModel, researchModel};
        for (Spinner s : all) {
            ArrayAdapter<String> a = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, models);
            a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            s.setAdapter(a);
        }
        String[] keys = {"main", "agent", "coding", "research"};
        for (int i = 0; i < all.length; i++) {
            int pos = models.indexOf(prefs.getString(keys[i], ""));
            if (pos >= 0) all[i].setSelection(pos);
        }
    }

    private void loadSavedModels() {
        String saved = prefs.getString("models", "");
        if (saved.isEmpty()) return;
        try {
            JSONArray a = new JSONArray(saved);
            for (int i = 0; i < a.length(); i++) {
                String model = a.getString(i);
                if (!models.contains(model)) models.add(model);
            }
            refreshSpinners();
        } catch (Exception ignored) {}
    }

    private String selected(Spinner s) {
        Object value = s.getSelectedItem();
        return value == null ? "" : value.toString();
    }

    private void saveRoles() {
        if (models.isEmpty()) { show("Discover models first."); return; }
        JSONArray a = new JSONArray();
        for (String m : models) a.put(m);
        prefs.edit().putString("models", a.toString())
            .putString("main", selected(mainModel))
            .putString("agent", selected(agentModel))
            .putString("coding", selected(codingModel))
            .putString("research", selected(researchModel)).apply();
        show("AI team saved.");
    }

    private JSONObject requestJson(String address, String key, JSONObject body)
        throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setRequestMethod(body == null ? "GET" : "POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(90000);
        c.setRequestProperty("Authorization", "Bearer " + key);
        c.setRequestProperty("Content-Type", "application/json");
        try {
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body.toString().getBytes("UTF-8"));
                }
            }
            int code = c.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ?
                c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (stream != null) {
                try (InputStream in = stream) {
                    byte[] buffer = new byte[4096];
                    int n;
                    while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                }
            }
            String raw = new String(out.toByteArray(), "UTF-8");
            if (code < 200 || code >= 300)
                throw new Exception("NVIDIA API HTTP " + code + ": " + raw);
            return new JSONObject(raw);
        } finally {
            c.disconnect();
        }
    }

    private String askModel(String model, String system, String user, String key)
        throws Exception {
        if (model == null || model.trim().isEmpty())
            throw new Exception("A required model role has not been selected.");
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("temperature", 0.3);
        body.put("max_tokens", 1600);
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject().put("role", "system").put("content", system));
        messages.put(new JSONObject().put("role", "user").put("content", user));
        body.put("messages", messages);
        JSONObject response = requestJson(BASE + "/chat/completions", key, body);
        JSONArray choices = response.optJSONArray("choices");
        if (choices == null || choices.length() == 0)
            throw new Exception("The model returned no choices.");
        JSONObject message = choices.getJSONObject(0).optJSONObject("message");
        if (message == null) throw new Exception("The model response was incomplete.");
        String answer = message.optString("content", "").trim();
        if (answer.isEmpty()) throw new Exception("The model returned an empty answer.");
        return answer;
    }

    private void setProgress(String message) {
        runOnUiThread(() -> {
            if (status != null) status.setText(message);
        });
    }

    private void appendPhase(StringBuilder b, String heading, String body) {
        b.append("\n\n==============================\n")
            .append(heading).append("\n==============================\n")
            .append(body);
    }

    private void runTeam() {
        if (running) { show("The AI team is already working."); return; }
        final String prompt = promptInput.getText().toString().trim();
        final String key = getEncryptedKey();
        final String main = selected(mainModel);
        final String agent = selected(agentModel);
        final String coding = selected(codingModel);
        final String research = selected(researchModel);

        if (key.isEmpty()) { show("Save your NVIDIA API key first."); return; }
        if (prompt.isEmpty()) { show("Describe the task first."); return; }
        if (main.isEmpty()) { show("Choose a Main AI model."); return; }
        if (agent.isEmpty() && coding.isEmpty() && research.isEmpty()) {
            show("Choose at least one specialist model as well as Main AI."); return;
        }

        running = true;
        output.setText("Starting coordinator...");
        show("Main AI is planning the task.");
        new Thread(() -> {
            StringBuilder report = new StringBuilder();
            try {
                // Phase 1: the Main AI creates a concrete plan and assigns only
                // relevant subtasks to the available specialist roles.
                String plan = askModel(main,
                    "You are Omni AI's lead coordinator. Analyse the user's request. " +
                    "Create a concise execution plan. Assign focused subtasks to Agent AI, " +
                    "Coding AI and Research AI only when relevant. Clearly label each " +
                    "specialist's task. Do not claim that files were changed or research " +
                    "was performed unless that actually happened.",
                    "USER REQUEST:\n" + prompt +
                    "\n\nAvailable specialist roles: " +
                    (agent.isEmpty() ? "Agent AI unavailable. " : "Agent AI available. ") +
                    (coding.isEmpty() ? "Coding AI unavailable. " : "Coding AI available. ") +
                    (research.isEmpty() ? "Research AI unavailable." : "Research AI available."),
                    key);
                appendPhase(report, "MAIN AI — PLAN", plan);
                publish(report.toString(), "Plan ready. Specialists are working...");

                String agentResult = "";
                String codingResult = "";
                String researchResult = "";

                // Phase 2: specialist prompts include the coordinator's plan,
                // not merely a repeated copy of the original request.
                if (!agent.isEmpty()) {
                    setProgress("Agent AI is handling its assigned work...");
                    agentResult = askModel(agent,
                        "You are Omni AI's Agent specialist. Complete the Agent-related " +
                        "subtasks from the coordinator plan. Be specific. State limitations. " +
                        "Do not pretend to execute actions outside this app.",
                        "Original user request:\n" + prompt +
                        "\n\nCoordinator plan:\n" + plan +
                        "\n\nComplete the Agent AI portion only.", key);
                    appendPhase(report, "AGENT AI — SPECIALIST RESULT", agentResult);
                    publish(report.toString(), "Agent AI finished. Continuing...");
                }

                if (!coding.isEmpty()) {
                    setProgress("Coding AI is preparing the technical work...");
                    codingResult = askModel(coding,
                        "You are Omni AI's Coding specialist. Handle the coding and " +
                        "technical subtasks in the coordinator plan. When code is requested, " +
                        "provide complete clearly named files where practical, explain where " +
                        "each file belongs, and mention assumptions. Do not claim code was " +
                        "saved into a project; this app's file workspace is a later stage.",
                        "Original user request:\n" + prompt +
                        "\n\nCoordinator plan:\n" + plan +
                        "\n\nAgent specialist notes:\n" + (agentResult.isEmpty() ?
                        "No Agent AI result." : agentResult) +
                        "\n\nComplete the Coding AI portion.", key);
                    appendPhase(report, "CODING AI — SPECIALIST RESULT", codingResult);
                    publish(report.toString(), "Coding AI finished. Continuing...");
                }

                if (!research.isEmpty()) {
                    setProgress("Research AI is analysing the research tasks...");
                    researchResult = askModel(research,
                        "You are Omni AI's Research specialist. Handle research and " +
                        "fact-checking subtasks from the coordinator plan. Separate known " +
                        "facts from uncertainty. Never invent citations, URLs or sources.",
                        "Original user request:\n" + prompt +
                        "\n\nCoordinator plan:\n" + plan +
                        "\n\nAgent specialist notes:\n" + (agentResult.isEmpty() ?
                        "No Agent AI result." : agentResult) +
                        "\n\nComplete the Research AI portion.", key);
                    appendPhase(report, "RESEARCH AI — SPECIALIST RESULT", researchResult);
                    publish(report.toString(), "Research AI finished. Main AI is reviewing...");
                }

                // Phase 3: Main AI reviews the plan and specialist outputs and
                // produces one coherent answer, resolving conflicts and gaps.
                setProgress("Main AI is reviewing and combining the team's work...");
                String combined = "Original user request:\n" + prompt +
                    "\n\nCoordinator plan:\n" + plan +
                    "\n\nAgent AI result:\n" + (agentResult.isEmpty() ?
                    "Not selected." : agentResult) +
                    "\n\nCoding AI result:\n" + (codingResult.isEmpty() ?
                    "Not selected." : codingResult) +
                    "\n\nResearch AI result:\n" + (researchResult.isEmpty() ?
                    "Not selected." : researchResult);
                String finalAnswer = askModel(main,
                    "You are Omni AI's lead reviewer. Review the coordinator plan and " +
                    "specialist results. Produce one clear, useful final answer for the " +
                    "user. Resolve contradictions where possible, identify unresolved " +
                    "uncertainty, and do not claim that files were created, edited, tested, " +
                    "or saved unless a tool actually did that. Keep any code clearly labelled.",
                    combined, key);
                appendPhase(report, "MAIN AI — REVIEWED FINAL ANSWER", finalAnswer);
                publish(report.toString(), "AI team completed successfully.");
            } catch (Exception e) {
                appendPhase(report, "TEAM ERROR", safeError(e));
                publish(report.toString(), "The AI team stopped because a request failed.");
            } finally {
                running = false;
            }
        }).start();
    }

    private void publish(String value, String message) {
        runOnUiThread(() -> {
            output.setText(value);
            if (status != null) status.setText(message);
        });
    }
}
"""
}

def write_file(name, content):
    path = ROOT / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(textwrap.dedent(content).strip() + "\n", encoding="utf-8")

def main():
    ROOT.mkdir(parents=True, exist_ok=True)
    for name, content in FILES.items():
        write_file(name, content)
    print("Omni AI Stage 2 Android project generated successfully.")

if __name__ == "__main__":
    main()
