
#!/usr/bin/env python3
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
plugins {
    id 'com.android.application'
}
android {
    namespace 'com.aicodingagent.app'
    compileSdk 35
    defaultConfig {
        applicationId 'com.aicodingagent.app'
        minSdk 23
        targetSdk 35
        versionCode 1
        versionName '1.0'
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

import android.app.*;
import android.os.*;
import android.content.*;
import android.graphics.Color;
import android.security.keystore.*;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import java.net.*;
import java.io.*;
import java.security.*;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final String PREF = "omni_secure";
    private static final String ALIAS = "omni_nvidia_key";
    private static final String BASE = "https://integrate.api.nvidia.com/v1";
    private EditText keyInput, promptInput;
    private TextView status, output;
    private Spinner mainModel, agentModel, codingModel, researchModel;
    private ArrayList<String> models = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private SharedPreferences prefs;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        buildScreen();
        loadSavedModels();
    }

    private TextView text(String value, int size) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setPadding(0, 12, 0, 12);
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
        page.setPadding(28, 30, 28, 30);
        page.setBackgroundColor(Color.rgb(8, 16, 29));
        scroll.addView(page);

        page.addView(text("OMNI AI", 30));
        page.addView(text("Your AI workspace and model team", 16));

        page.addView(text("NVIDIA PROVIDER SETTINGS", 20));
        keyInput = new EditText(this);
        keyInput.setSingleLine(true);
        keyInput.setHint("Paste your NVIDIA API key");
        keyInput.setHintTextColor(Color.LTGRAY);
        keyInput.setTextColor(Color.WHITE);
        keyInput.setInputType(129);
        keyInput.setText(getEncryptedKey().isEmpty() ? "" : "Saved API key");
        page.addView(keyInput);

        Button save = button("Save API Key");
        page.addView(save);
        save.setOnClickListener(v -> {
            String value = keyInput.getText().toString().trim();
            if (value.isEmpty() || value.equals("Saved API key")) {
                show("Enter a new API key first.");
                return;
            }
            try {
                saveEncryptedKey(value);
                keyInput.setText("Saved API key");
                show("API key saved securely on this device.");
            } catch (Exception e) {
                show("Could not securely save key: " + e.getMessage());
            }
        });

        Button remove = button("Remove API Key");
        page.addView(remove);
        remove.setOnClickListener(v -> {
            prefs.edit().remove("key").apply();
            keyInput.setText("");
            show("Saved API key removed.");
        });

        Button discover = button("Discover Available NVIDIA Models");
        page.addView(discover);
        discover.setOnClickListener(v -> discoverModels());

        status = text("Add your NVIDIA key to begin.", 14);
        page.addView(status);

        page.addView(text("MODEL TEAM", 20));
        page.addView(text("Choose which model handles each role.", 14));

        mainModel = addRole(page, "Main AI");
        agentModel = addRole(page, "Agent AI");
        codingModel = addRole(page, "Coding AI");
        researchModel = addRole(page, "Research AI");

        Button saveRoles = button("Save Model Team");
        page.addView(saveRoles);
        saveRoles.setOnClickListener(v -> saveRoles());

        page.addView(text("MODEL PRICING", 18));
        page.addView(text(
            "The NVIDIA model-list API shows models accessible to your key. " +
            "It does not reliably identify free pricing. Check NVIDIA's model " +
            "catalogue before choosing a model: https://build.nvidia.com/",
            13
        ));

        page.addView(text("CHAT WITH YOUR AI TEAM", 20));
        promptInput = new EditText(this);
        promptInput.setHint("Ask Omni AI to do something...");
        promptInput.setHintTextColor(Color.LTGRAY);
        promptInput.setTextColor(Color.WHITE);
        page.addView(promptInput);

        Button send = button("Run AI Team");
        page.addView(send);
        send.setOnClickListener(v -> runTeam());

        output = text("Your AI team's responses will appear here.", 15);
        page.addView(output);
        setContentView(scroll);
    }

    private Spinner addRole(LinearLayout page, String label) {
        page.addView(text(label, 15));
        Spinner s = new Spinner(this);
        adapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_dropdown_item, models);
        s.setAdapter(adapter);
        page.addView(s);
        return s;
    }

    private void show(String message) {
        if (status != null) status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private String getEncryptedKey() {
        try {
            String stored = prefs.getString("key", "");
            if (stored.isEmpty()) return "";
            String[] parts = stored.split(":", 2);
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] data = Base64.decode(parts[1], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getSecretKey(),
                new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(data), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private void saveEncryptedKey(String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey());
        byte[] encrypted = cipher.doFinal(value.getBytes("UTF-8"));
        String stored = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
            + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        prefs.edit().putString("key", stored).apply();
    }

    private SecretKey getSecretKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS))
            return (SecretKey) ks.getKey(ALIAS, null);

        KeyGenerator generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build());
        return generator.generateKey();
    }

    private void discoverModels() {
        String key = getEncryptedKey();
        if (key.isEmpty()) {
            show("Save your NVIDIA API key first.");
            return;
        }
        show("Searching models available to your NVIDIA key...");
        new Thread(() -> {
            try {
                JSONObject result = requestJson(BASE + "/models", key, null);
                JSONArray data = result.optJSONArray("data");
                if (data == null) throw new Exception("No model list returned.");

                ArrayList<String> found = new ArrayList<>();
                for (int i = 0; i < data.length(); i++) {
                    String id = data.getJSONObject(i).optString("id");
                    if (!id.isEmpty()) found.add(id);
                }
                Collections.sort(found);
                runOnUiThread(() -> {
                    models.clear();
                    models.addAll(found);
                    if (models.isEmpty()) {
                        show("No models were returned for this key.");
                    } else {
                        refreshSpinners();
                        show("Found " + models.size() +
                            " accessible models. Check NVIDIA's catalogue for free status.");
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> show("Model discovery failed: " + e.getMessage()));
            }
        }).start();
    }

    private void refreshSpinners() {
        setSpinner(mainModel);
        setSpinner(agentModel);
        setSpinner(codingModel);
        setSpinner(researchModel);
    }

    private void setSpinner(Spinner s) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_dropdown_item, models);
        s.setAdapter(a);
    }

    private void loadSavedModels() {
        String saved = prefs.getString("models", "");
        if (saved.isEmpty()) return;
        try {
            JSONArray a = new JSONArray(saved);
            for (int i = 0; i < a.length(); i++) models.add(a.getString(i));
            refreshSpinners();
            String[] roles = {"main", "agent", "coding", "research"};
            Spinner[] spinners = {mainModel, agentModel, codingModel, researchModel};
            for (int i = 0; i < roles.length; i++) {
                String chosen = prefs.getString(roles[i], "");
                int pos = models.indexOf(chosen);
                if (pos >= 0) spinners[i].setSelection(pos);
            }
        } catch (Exception ignored) {}
    }

    private String selected(Spinner s) {
        Object value = s.getSelectedItem();
        return value == null ? "" : value.toString();
    }

    private void saveRoles() {
        if (models.isEmpty()) {
            show("Discover models before saving your team.");
            return;
        }
        JSONArray a = new JSONArray();
        for (String m : models) a.put(m);
        prefs.edit()
            .putString("models", a.toString())
            .putString("main", selected(mainModel))
            .putString("agent", selected(agentModel))
            .putString("coding", selected(codingModel))
            .putString("research", selected(researchModel))
            .apply();
        show("Your AI model team has been saved.");
    }

    private JSONObject requestJson(String url, String key, JSONObject body)
        throws Exception {
        HttpURLConnection c = (HttpURLConnection)
            new URL(url).openConnection();
        c.setRequestMethod(body == null ? "GET" : "POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Authorization", "Bearer " + key);
        c.setRequestProperty("Content-Type", "application/json");
        if (body != null) {
            c.setDoOutput(true);
            OutputStream os = c.getOutputStream();
            os.write(body.toString().getBytes("UTF-8"));
            os.close();
        }
        int code = c.getResponseCode();
        InputStream stream = code >= 200 && code < 300
            ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = stream.read(buffer)) > 0) out.write(buffer, 0, n);
        stream.close();
        String response = new String(out.toByteArray(), "UTF-8");
        c.disconnect();
        if (code < 200 || code >= 300)
            throw new Exception("HTTP " + code + ": " + response);
        return new JSONObject(response);
    }

    private String askModel(String model, String message, String key)
        throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("temperature", 0.4);
        body.put("max_tokens", 1200);
        JSONArray messages = new JSONArray();
        messages.put(new JSONObject()
            .put("role", "user").put("content", message));
        body.put("messages", messages);

        JSONObject response = requestJson(BASE + "/chat/completions", key, body);
        return response.getJSONArray("choices")
            .getJSONObject(0).getJSONObject("message")
            .optString("content", "No response text.");
    }

    private void runTeam() {
        String prompt = promptInput.getText().toString().trim();
        String key = getEncryptedKey();
        if (key.isEmpty()) { show("Save your NVIDIA API key first."); return; }
        if (prompt.isEmpty()) { show("Enter a message first."); return; }
        if (models.isEmpty()) { show("Discover models and choose your team first."); return; }

        String main = selected(mainModel);
        String agent = selected(agentModel);
        String coding = selected(codingModel);
        String research = selected(researchModel);
        output.setText("Your AI team is working...");
        new Thread(() -> {
            StringBuilder result = new StringBuilder();
            try {
                String mainAnswer = askModel(main,
                    "You are the main coordinator of an AI team. " +
                    "Answer the user clearly and identify any work that benefits " +
                    "from coding, research, or agent assistance.\n\nUser: " + prompt, key);
                result.append("MAIN AI\n").append(mainAnswer).append("\n\n");

                if (!agent.isEmpty()) {
                    result.append("AGENT AI\n").append(
                        askModel(agent, "Assist the main AI with this task. " +
                        "Give useful additional analysis.\n\n" + prompt, key))
                        .append("\n\n");
                }
                if (!coding.isEmpty()) {
                    result.append("CODING AI\n").append(
                        askModel(coding, "You are the coding specialist. " +
                        "Provide code or technical help only where relevant.\n\n" +
                        prompt, key)).append("\n\n");
                }
                if (!research.isEmpty()) {
                    result.append("RESEARCH AI\n").append(
                        askModel(research, "You are the research specialist. " +
                        "Analyse the request and provide useful research context. " +
                        "Do not invent sources.\n\n" + prompt, key))
                        .append("\n\n");
                }
                runOnUiThread(() -> output.setText(result.toString()));
            } catch (Exception e) {
                runOnUiThread(() -> output.setText(
                    "AI team request failed: " + e.getMessage()));
            }
        }).start();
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
    print("Omni AI Android project generated.")

if __name__ == "__main__":
    main()
