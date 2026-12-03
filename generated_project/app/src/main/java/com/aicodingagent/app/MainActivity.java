
package com.aicodingagent.app;

import android.app.*;
import android.os.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.provider.DocumentsContract;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;
import java.util.zip.*;

import org.json.*;

public class MainActivity extends Activity {
    // OMNI_PHONE_ACCESS_STAGE_3_1
    private static final String PREF = "omni_secure";
    private static final String ALIAS = "omni_nvidia_key";
    private static final String BASE = "https://integrate.api.nvidia.com/v1";
    private static final int CREATE_ZIP = 501;
    private static final long MAX_FILE_SIZE = 1024 * 1024;
    private static final int PICK_PHONE_FILE = 502;
    private static final int PICK_PHONE_FOLDER = 503;

    private Uri grantedFolderUri = null;
    private TextView phoneFolderInfo = null;

    private SharedPreferences prefs;
    private LinearLayout page;
    private EditText keyInput, promptInput, editor, nameInput;
    private TextView status, output, currentFileLabel, projectLabel;

    // OMNI_NEMOTRON_STREAM_TEST_V1
    private EditText nemotronPrompt;
    private TextView nemotronOutput;
    private Button nemotronButton;

    private Spinner mainModel, agentModel, codingModel, researchModel;
    private Spinner projectSpinner;

    private final ArrayList<String> models = new ArrayList<>();
    private final ArrayList<String> projects = new ArrayList<>();

    private String currentProject = "";
    private String currentFile = "";
    private String pendingAiContent = "";

    private boolean running = false;
    private boolean loadingProjects = false;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(PREF, MODE_PRIVATE);
        restorePhoneFolderPermission();
        ensureWorkspace();
        buildScreen();
        loadSavedModels();
        refreshProjects();
    }

    private int cyan() {
        return Color.rgb(0, 205, 220);
    }

    private TextView text(String value, int size) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setPadding(0, 9, 0, 9);
        return t;
    }

    private Button button(String value) {
        Button b = new Button(this);
        b.setText(value);
        b.setTextColor(Color.WHITE);
        b.setBackgroundTintList(
            android.content.res.ColorStateList.valueOf(
                Color.rgb(0, 115, 130)
            )
        );
        return b;
    }

    private EditText edit(String hint, int lines) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Color.LTGRAY);
        e.setTextColor(Color.WHITE);
        e.setTextSize(14);
        e.setPadding(12, 10, 12, 10);
        e.setMinLines(lines);
        e.setGravity(Gravity.TOP | Gravity.START);
        return e;
    }

    private void section(String title) {
        TextView t = text(title, 19);
        t.setTextColor(cyan());
        page.addView(t);
    }

    private void addGap() {
        View v = new View(this);
        page.addView(v, new LinearLayout.LayoutParams(1, 12));
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);

        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(22, 24, 22, 30);
        page.setBackgroundColor(Color.rgb(7, 16, 29));

        scroll.addView(page);

        page.addView(text("OMNI AI", 30));
        page.addView(text("Your AI coding workspace", 15));

        section("NVIDIA API KEY");

        keyInput = edit("Paste your NVIDIA API key", 1);
        keyInput.setSingleLine(true);
        keyInput.setInputType(129);

        if (!getEncryptedKey().isEmpty()) {
            keyInput.setText("Saved API key");
        }

        page.addView(keyInput);

        Button saveKey = button("Save API Key");
        page.addView(saveKey);

        saveKey.setOnClickListener(v -> {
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
                show("Could not save API key: " + safeError(e));
            }
        });

        Button removeKey = button("Remove API Key");
        page.addView(removeKey);

        removeKey.setOnClickListener(v -> {
            prefs.edit().remove("key").apply();
            keyInput.setText("");
            show("Saved API key removed.");
        });

        Button discover = button("Discover NVIDIA Models");
        page.addView(discover);
        discover.setOnClickListener(v -> discoverModels());

        status = text("Save your NVIDIA key, then discover models.", 13);
        page.addView(status);

        section("YOUR AI TEAM");

        mainModel = addRole("Main AI — plans and reviews");
        agentModel = addRole("Agent AI — task support");
        codingModel = addRole("Coding AI — coding and debugging");
        researchModel = addRole("Research AI — research and analysis");

        Button saveRoles = button("Save AI Team");
        page.addView(saveRoles);
        saveRoles.setOnClickListener(v -> saveRoles());

        section("PROJECT WORKSPACE");

        projectLabel = text("Choose or create a project.", 14);
        page.addView(projectLabel);

        projectSpinner = new Spinner(this);
        page.addView(projectSpinner);

        projectSpinner.setOnItemSelectedListener(
            new android.widget.AdapterView.OnItemSelectedListener() {
                @Override public void onNothingSelected(
                    android.widget.AdapterView<?> parent) {}

                @Override public void onItemSelected(
                    android.widget.AdapterView<?> parent,
                    View view,
                    int position,
                    long id
                ) {
                    if (loadingProjects || position < 0 ||
                        position >= projects.size()) return;

                    currentProject = projects.get(position);
                    currentFile = "";
                    refreshFileList();
                    updateProjectLabel();
                }
            }
        );

        Button newProject = button("Create New Project");
        page.addView(newProject);
        newProject.setOnClickListener(v -> createProjectDialog());

        Button renameProject = button("Rename Current Project");
        page.addView(renameProject);
        renameProject.setOnClickListener(v -> renameProjectDialog());

        Button deleteProject = button("Delete Current Project");
        page.addView(deleteProject);
        deleteProject.setOnClickListener(v -> confirmDeleteProject());

        section("PROJECT FILES");

        page.addView(text(
            "Files are stored in Omni AI's private app storage.", 12
        ));

        section("PHONE FILE ACCESS");

        page.addView(text(
            "Choose files or folders on your phone. " +
            "Omni AI only accesses locations you select.",
            12
        ));

        Button choosePhoneFile = button("Import a File From My Phone");
        page.addView(choosePhoneFile);
        choosePhoneFile.setOnClickListener(v -> choosePhoneFile());

        Button choosePhoneFolder = button("Grant Access to a Phone Folder");
        page.addView(choosePhoneFolder);
        choosePhoneFolder.setOnClickListener(v -> choosePhoneFolder());

        Button browsePhoneFolder = button("Browse Granted Phone Folder");
        page.addView(browsePhoneFolder);
        browsePhoneFolder.setOnClickListener(v -> browseGrantedFolder());

        phoneFolderInfo = text(
            "Phone folder access is controlled by Android.", 12
        );
        page.addView(phoneFolderInfo);
        updatePhoneFolderLabel(phoneFolderInfo);

        Button newFolder = button("Create Folder");
        page.addView(newFolder);
        newFolder.setOnClickListener(v -> createEntryDialog(true));

        Button newFile = button("Create File");
        page.addView(newFile);
        newFile.setOnClickListener(v -> createEntryDialog(false));

        Button refresh = button("Refresh File List");
        page.addView(refresh);
        refresh.setOnClickListener(v -> refreshFileList());

        fileListContainer = new LinearLayout(this);
        fileListContainer.setOrientation(LinearLayout.VERTICAL);
        page.addView(fileListContainer);

        section("CODE EDITOR");

        currentFileLabel = text("No file selected.", 13);
        page.addView(currentFileLabel);

        editor = edit("Open or create a file, then write your code here.", 12);
        editor.setTypeface(android.graphics.Typeface.MONOSPACE);
        editor.setTextSize(13);
        page.addView(editor);

        Button saveFile = button("Save Current File");
        page.addView(saveFile);
        saveFile.setOnClickListener(v -> saveCurrentFile());

        Button renameFile = button("Rename Current File");
        page.addView(renameFile);
        renameFile.setOnClickListener(v -> renameCurrentFileDialog());

        Button deleteFile = button("Delete Current File");
        page.addView(deleteFile);
        deleteFile.setOnClickListener(v -> confirmDeleteFile());

        section("CODING AI — EDIT THIS FILE");

        promptInput = edit(
            "Describe the code change or feature you want...", 3
        );
        page.addView(promptInput);

        Button askCoding = button("Ask Coding AI to Modify File");
        page.addView(askCoding);
        askCoding.setOnClickListener(v -> askCodingToEdit());

        Button acceptAi = button("Use AI Proposal in Editor");
        page.addView(acceptAi);

        acceptAi.setOnClickListener(v -> {
            if (pendingAiContent.isEmpty()) {
                show("There is no AI proposal to use.");
                return;
            }

            editor.setText(pendingAiContent);
            show("Proposal placed in the editor. Review it and save when ready.");
        });

        section("PROJECT CHAT HISTORY");

        Button showHistory = button("View Project Chat History");
        page.addView(showHistory);
        showHistory.setOnClickListener(v -> viewChatHistory());

        Button clearHistory = button("Clear Project Chat History");
        page.addView(clearHistory);
        clearHistory.setOnClickListener(v -> confirmClearHistory());

        section("EXPORT");

        Button export = button("Export Project as ZIP");
        page.addView(export);
        export.setOnClickListener(v -> exportProject());

        section("NVIDIA NEMOTRON — CONNECTION TEST");

        page.addView(text(
            "Testing nvidia/nemotron-3-ultra-550b-a55b. " +
            "The response appears as the model generates it.",
            12
        ));

        nemotronPrompt = edit(
            "Ask Nemotron a question or give it a coding task...", 4
        );
        page.addView(nemotronPrompt);

        nemotronButton = button("Test Nemotron (Streaming)");
        page.addView(nemotronButton);

        nemotronButton.setOnClickListener(v ->
            testNemotronStreaming(nemotronPrompt.getText().toString())
        );

        nemotronOutput = text(
            "Nemotron's streaming response will appear here.", 13
        );
        nemotronOutput.setTextIsSelectable(true);
        page.addView(nemotronOutput);

        section("OMNI AI TEAM CHAT");

        EditText teamPrompt = edit(
            "Describe a task for Main AI and its specialist team...", 3
        );
        page.addView(teamPrompt);

        Button runTeam = button("Run AI Team");
        page.addView(runTeam);
        runTeam.setOnClickListener(v ->
            runTeam(teamPrompt.getText().toString())
        );

        output = text(
            "AI responses and coding proposals will appear here.", 13
        );
        page.addView(output);

        page.addView(text(
            "Model discovery does not confirm free pricing. " +
            "Check NVIDIA's model catalogue and pricing.",
            12
        ));

        setContentView(scroll);
    }

    private LinearLayout fileListContainer;

    private Spinner addRole(String label) {
        page.addView(text(label, 13));

        Spinner s = new Spinner(this);
        page.addView(s);

        return s;
    }

    private void show(String message) {
        if (status != null) status.setText(message);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private String safeError(Exception e) {
        String m = e.getMessage();

        if (m == null) return e.getClass().getSimpleName();

        m = m.replace(getEncryptedKey(), "[hidden]");

        return m.length() > 500 ? m.substring(0, 500) : m;
    }

    // ---------------------------------------------------------
    // Secure NVIDIA API key storage
    // ---------------------------------------------------------

    private SecretKey getSecretKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);

        if (ks.containsAlias(ALIAS)) {
            return (SecretKey) ks.getKey(ALIAS, null);
        }

        KeyGenerator generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        );

        generator.init(new KeyGenParameterSpec.Builder(
            ALIAS,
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

    private String getEncryptedKey() {
        try {
            String stored = prefs.getString("key", "");

            if (stored.isEmpty()) return "";

            String[] parts = stored.split(":", 2);

            if (parts.length != 2) return "";

            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] data = Base64.decode(parts[1], Base64.NO_WRAP);

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");

            cipher.init(
                Cipher.DECRYPT_MODE,
                getSecretKey(),
                new GCMParameterSpec(128, iv)
            );

            return new String(
                cipher.doFinal(data),
                StandardCharsets.UTF_8
            );

        } catch (Exception e) {
            return "";
        }
    }

    private void saveEncryptedKey(String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");

        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey());

        byte[] encrypted = cipher.doFinal(
            value.getBytes(StandardCharsets.UTF_8)
        );

        String stored =
            Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)
            + ":"
            + Base64.encodeToString(encrypted, Base64.NO_WRAP);

        prefs.edit().putString("key", stored).apply();
    }

    // ---------------------------------------------------------
    // NVIDIA model discovery and AI calls
    // ---------------------------------------------------------

    private void discoverModels() {
        final String key = getEncryptedKey();

        if (key.isEmpty()) {
            show("Save your NVIDIA API key first.");
            return;
        }

        show("Discovering models...");

        new Thread(() -> {
            try {
                JSONObject response = requestJson(
                    BASE + "/models", key, null
                );

                JSONArray data = response.optJSONArray("data");

                if (data == null) {
                    throw new Exception("No model list returned.");
                }

                ArrayList<String> found = new ArrayList<>();

                for (int i = 0; i < data.length(); i++) {
                    String id = data.getJSONObject(i)
                        .optString("id", "").trim();

                    if (!id.isEmpty() && !found.contains(id)) {
                        found.add(id);
                    }
                }

                Collections.sort(found);

                runOnUiThread(() -> {
                    models.clear();
                    models.addAll(found);
                    refreshSpinners();
                    show("Found " + found.size() + " accessible models.");
                });

            } catch (Exception e) {
                runOnUiThread(() ->
                    show("Model discovery failed: " + safeError(e))
                );
            }
        }).start();
    }

    private void refreshSpinners() {
        Spinner[] all = {
            mainModel, agentModel, codingModel, researchModel
        };

        String[] keys = {
            "main", "agent", "coding", "research"
        };

        for (int i = 0; i < all.length; i++) {
            ArrayAdapter<String> a = new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_item,
                models
            );

            a.setDropDownViewResource(
                android.R.layout.simple_spinner_dropdown_item
            );

            all[i].setAdapter(a);

            int pos = models.indexOf(prefs.getString(keys[i], ""));

            if (pos >= 0) all[i].setSelection(pos);
        }
    }

    private void loadSavedModels() {
        try {
            JSONArray a = new JSONArray(
                prefs.getString("models", "[]")
            );

            for (int i = 0; i < a.length(); i++) {
                String m = a.getString(i);

                if (!models.contains(m)) {
                    models.add(m);
                }
            }

            refreshSpinners();

        } catch (Exception ignored) {}
    }

    private String selected(Spinner s) {
        Object value = s.getSelectedItem();

        return value == null ? "" : value.toString();
    }

    private void saveRoles() {
        if (models.isEmpty()) {
            show("Discover models first.");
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

        show("AI team saved.");
    }

    // ---------------------------------------------------------
    // NVIDIA Nemotron 3 Ultra streaming connection test
    // ---------------------------------------------------------

    private void testNemotronStreaming(String prompt) {
        final String question = prompt == null ? "" : prompt.trim();

        if (question.isEmpty()) {
            show("Enter a question or coding task first.");
            return;
        }

        final String key = getEncryptedKey();

        if (key.isEmpty()) {
            show("Save your NVIDIA API key first.");
            return;
        }

        if (nemotronButton != null) {
            nemotronButton.setEnabled(false);
        }

        if (nemotronOutput != null) {
            nemotronOutput.setText("Connecting to NVIDIA Nemotron...\n");
        }

        new Thread(() -> {
            HttpURLConnection connection = null;

            try {
                String model = "nvidia/nemotron-3-ultra-550b-a55b";

                JSONObject body = new JSONObject();

                body.put("model", model);

                JSONArray messages = new JSONArray();

                messages.put(new JSONObject()
                    .put("role", "user")
                    .put("content", question));

                body.put("messages", messages);
                body.put("temperature", 1.0);
                body.put("top_p", 0.95);
                body.put("max_tokens", 16384);
                body.put("stream", true);

                // CORRECTED NVIDIA REQUEST:
                // chat_template_kwargs belongs directly in the JSON body.
                // Do not wrap it inside "extra_body".
                body.put(
                    "chat_template_kwargs",
                    new JSONObject().put("enable_thinking", true)
                );

                URL url = new URL(
                    BASE + "/chat/completions"
                );

                connection = (HttpURLConnection)
                    url.openConnection();

                connection.setRequestMethod("POST");
                connection.setConnectTimeout(30000);
                connection.setReadTimeout(240000);
                connection.setDoOutput(true);

                connection.setRequestProperty(
                    "Authorization", "Bearer " + key
                );

                connection.setRequestProperty(
                    "Content-Type", "application/json"
                );

                connection.setRequestProperty(
                    "Accept", "text/event-stream"
                );

                try (OutputStream stream = connection.getOutputStream()) {
                    stream.write(
                        body.toString().getBytes(StandardCharsets.UTF_8)
                    );
                    stream.flush();
                }

                int code = connection.getResponseCode();

                if (code < 200 || code >= 300) {
                    InputStream errorStream =
                        connection.getErrorStream();

                    ByteArrayOutputStream errorBytes =
                        new ByteArrayOutputStream();

                    if (errorStream != null) {
                        try (InputStream in = errorStream) {
                            byte[] buffer = new byte[4096];
                            int count;

                            while ((count = in.read(buffer)) != -1) {
                                errorBytes.write(buffer, 0, count);
                            }
                        }
                    }

                    throw new Exception(
                        "NVIDIA API HTTP " + code + ": "
                        + errorBytes.toString("UTF-8")
                    );
                }

                StringBuilder answer = new StringBuilder();

                try (BufferedReader reader =
                    new BufferedReader(
                        new InputStreamReader(
                            connection.getInputStream(),
                            StandardCharsets.UTF_8
                        )
                    )
                ) {
                    String line;

                    while ((line = reader.readLine()) != null) {
                        if (!line.startsWith("data:")) {
                            continue;
                        }

                        String data = line.substring(5).trim();

                        if (data.isEmpty()) continue;
                        if ("[DONE]".equals(data)) break;

                        JSONObject event;

                        try {
                            event = new JSONObject(data);
                        } catch (Exception ignored) {
                            continue;
                        }

                        JSONArray choices =
                            event.optJSONArray("choices");

                        if (choices == null || choices.length() == 0) {
                            continue;
                        }

                        JSONObject choice =
                            choices.optJSONObject(0);

                        if (choice == null) continue;

                        JSONObject delta =
                            choice.optJSONObject("delta");

                        if (delta == null) continue;

                        Object content = delta.opt("content");

                        if (content instanceof String) {
                            String piece = (String) content;

                            if (!piece.isEmpty()) {
                                answer.append(piece);

                                final String visible = answer.toString();

                                runOnUiThread(() -> {
                                    if (nemotronOutput != null) {
                                        nemotronOutput.setText(visible);
                                    }
                                });
                            }
                        }
                    }
                }

                if (answer.length() == 0) {
                    throw new Exception(
                        "The stream connected, but no answer text "
                        + "was received. Try again or check the "
                        + "model endpoint response."
                    );
                }

                runOnUiThread(() ->
                    show("Nemotron finished responding.")
                );

            } catch (Exception e) {
                String message = safeError(e);

                runOnUiThread(() -> {
                    if (nemotronOutput != null) {
                        nemotronOutput.setText(
                            "Nemotron test failed:\n" + message
                        );
                    }

                    show(
                        "Nemotron test failed. "
                        + "See the response area for details."
                    );
                });

            } finally {
                if (connection != null) {
                    connection.disconnect();
                }

                runOnUiThread(() -> {
                    if (nemotronButton != null) {
                        nemotronButton.setEnabled(true);
                    }
                });
            }
        }).start();
    }

    private JSONObject requestJson(
        String address,
        String key,
        JSONObject body
    ) throws Exception {

        HttpURLConnection c =
            (HttpURLConnection) new URL(address).openConnection();

        c.setRequestMethod(body == null ? "GET" : "POST");
        c.setConnectTimeout(20000);
        c.setReadTimeout(90000);

        c.setRequestProperty("Authorization", "Bearer " + key);
        c.setRequestProperty("Content-Type", "application/json");

        try {
            if (body != null) {
                c.setDoOutput(true);

                try (OutputStream os = c.getOutputStream()) {
                    os.write(
                        body.toString().getBytes(StandardCharsets.UTF_8)
                    );
                }
            }

            int code = c.getResponseCode();

            InputStream stream =
                code >= 200 && code < 300
                    ? c.getInputStream()
                    : c.getErrorStream();

            ByteArrayOutputStream out = new ByteArrayOutputStream();

            if (stream != null) {
                try (InputStream in = stream) {
                    byte[] buffer = new byte[4096];
                    int n;

                    while ((n = in.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                    }
                }
            }

            String raw = out.toString("UTF-8");

            if (code < 200 || code >= 300) {
                throw new Exception(
                    "NVIDIA API HTTP " + code + ": " + raw
                );
            }

            return new JSONObject(raw);

        } finally {
            c.disconnect();
        }
    }

    private String askModel(
        String model,
        String system,
        String user,
        String key
    ) throws Exception {

        if (model == null || model.trim().isEmpty()) {
            throw new Exception("Select a model for this AI role.");
        }

        JSONObject body = new JSONObject();

        body.put("model", model);
        body.put("temperature", 0.25);
        body.put("max_tokens", 3000);

        JSONArray messages = new JSONArray();

        messages.put(new JSONObject()
            .put("role", "system")
            .put("content", system));

        messages.put(new JSONObject()
            .put("role", "user")
            .put("content", user));

        body.put("messages", messages);

        JSONObject response = requestJson(
            BASE + "/chat/completions", key, body
        );

        JSONArray choices = response.optJSONArray("choices");

        if (choices == null || choices.length() == 0) {
            throw new Exception("The model returned no choices.");
        }

        JSONObject message = choices.getJSONObject(0)
            .optJSONObject("message");

        if (message == null) {
            throw new Exception("Incomplete model response.");
        }

        String answer = message.optString("content", "").trim();

        if (answer.isEmpty()) {
            throw new Exception("The model returned an empty answer.");
        }

        return answer;
    }

    // ---------------------------------------------------------
    // Private project workspace
    // ---------------------------------------------------------

    private File workspace() {
        return new File(getFilesDir(), "workspace");
    }

    private void ensureWorkspace() {
        workspace().mkdirs();
    }

    private boolean validName(String name) {
        if (name == null) return false;

        name = name.trim();

        return !name.isEmpty()
            && name.length() <= 60
            && name.matches("[A-Za-z0-9._ -]+")
            && !name.equals(".")
            && !name.equals("..");
    }

    private File projectDirectory(String project) throws Exception {
        if (!validName(project)) {
            throw new Exception("Invalid project name.");
        }

        File base = workspace().getCanonicalFile();

        File target = new File(base, project).getCanonicalFile();

        if (!target.getParentFile().equals(base)) {
            throw new Exception("Invalid project path.");
        }

        return target;
    }

    private File safeProjectPath(String relative) throws Exception {
        if (currentProject.isEmpty()) {
            throw new Exception("Select a project first.");
        }

        if (relative == null || relative.trim().isEmpty()) {
            throw new Exception("Enter a file or folder name.");
        }

        String clean = relative.replace('\\', '/');

        if (clean.startsWith("/")
            || clean.contains("../")
            || clean.equals("..")
            || clean.contains("/..")
            || clean.contains("//")) {
            throw new Exception("That path is not allowed.");
        }

        File root = projectDirectory(currentProject).getCanonicalFile();
        File target = new File(root, clean).getCanonicalFile();

        String rootPath = root.getPath() + File.separator;

        if (!target.getPath().startsWith(rootPath)) {
            throw new Exception("The path is outside the project.");
        }

        return target;
    }

    private void refreshProjects() {
        ensureWorkspace();

        projects.clear();

        File[] dirs = workspace().listFiles();

        if (dirs != null) {
            for (File f : dirs) {
                if (f.isDirectory() && validName(f.getName())) {
                    projects.add(f.getName());
                }
            }
        }

        Collections.sort(projects);

        loadingProjects = true;

        ArrayAdapter<String> adapter = new ArrayAdapter<>(
            this,
            android.R.layout.simple_spinner_item,
            projects
        );

        adapter.setDropDownViewResource(
            android.R.layout.simple_spinner_dropdown_item
        );

        projectSpinner.setAdapter(adapter);

        String saved = prefs.getString("current_project", "");

        int position = projects.indexOf(saved);

        if (position < 0 && !projects.isEmpty()) {
            position = 0;
        }

        if (position >= 0) {
            projectSpinner.setSelection(position);
            currentProject = projects.get(position);
        } else {
            currentProject = "";
            currentFile = "";
        }

        loadingProjects = false;

        updateProjectLabel();
        refreshFileList();
    }

    private void updateProjectLabel() {
        projectLabel.setText(
            currentProject.isEmpty()
                ? "No project selected."
                : "Current project: " + currentProject
        );

        prefs.edit()
            .putString("current_project", currentProject)
            .apply();
    }

    private void createProjectDialog() {
        EditText input = edit("Project name", 1);

        new AlertDialog.Builder(this)
            .setTitle("Create project")
            .setView(input)
            .setPositiveButton("Create", (d, w) -> {
                String name = input.getText().toString().trim();

                try {
                    if (!validName(name)) {
                        throw new Exception(
                            "Use letters, numbers, spaces, dots, underscores or hyphens."
                        );
                    }

                    File dir = projectDirectory(name);

                    if (dir.exists()) {
                        throw new Exception("That project already exists.");
                    }

                    if (!dir.mkdirs()) {
                        throw new Exception("Could not create project.");
                    }

                    currentProject = name;
                    currentFile = "";

                    refreshProjects();

                    show("Project created.");

                } catch (Exception e) {
                    show(safeError(e));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void renameProjectDialog() {
        if (currentProject.isEmpty()) {
            show("Select a project first.");
            return;
        }

        EditText input = edit("New project name", 1);
        input.setText(currentProject);

        new AlertDialog.Builder(this)
            .setTitle("Rename project")
            .setView(input)
            .setPositiveButton("Rename", (d, w) -> {
                String name = input.getText().toString().trim();

                try {
                    if (!validName(name)) {
                        throw new Exception("Invalid project name.");
                    }

                    File oldDir = projectDirectory(currentProject);
                    File newDir = projectDirectory(name);

                    if (newDir.exists()) {
                        throw new Exception("That name already exists.");
                    }

                    if (!oldDir.renameTo(newDir)) {
                        throw new Exception("Could not rename project.");
                    }

                    currentProject = name;
                    currentFile = "";

                    refreshProjects();

                    show("Project renamed.");

                } catch (Exception e) {
                    show(safeError(e));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void confirmDeleteProject() {
        if (currentProject.isEmpty()) {
            show("Select a project first.");
            return;
        }

        new AlertDialog.Builder(this)
            .setTitle("Delete project?")
            .setMessage(
                "This permanently deletes the project and its files from this app."
            )
            .setPositiveButton("Delete", (d, w) -> {
                try {
                    deleteTree(projectDirectory(currentProject));

                    currentProject = "";
                    currentFile = "";

                    editor.setText("");

                    refreshProjects();

                    show("Project deleted.");

                } catch (Exception e) {
                    show(safeError(e));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void deleteTree(File file) throws Exception {
        if (file.isDirectory()) {
            File[] children = file.listFiles();

            if (children != null) {
                for (File child : children) {
                    deleteTree(child);
                }
            }
        }

        if (file.exists() && !file.delete()) {
            throw new Exception("Could not delete " + file.getName());
        }
    }

    private void createEntryDialog(boolean folder) {
        if (currentProject.isEmpty()) {
            show("Create or select a project first.");
            return;
        }

        EditText input = edit(
            folder
                ? "Folder name, or folder/subfolder"
                : "File name, for example Main.java",
            1
        );

        new AlertDialog.Builder(this)
            .setTitle(folder ? "Create folder" : "Create file")
            .setView(input)
            .setPositiveButton("Create", (d, w) -> {
                try {
                    String name = input.getText().toString().trim();

                    File target = safeProjectPath(name);

                    if (target.exists()) {
                        throw new Exception("That item already exists.");
                    }

                    File parent = target.getParentFile();

                    if (parent != null && !parent.exists()
                        && !parent.mkdirs()) {
                        throw new Exception("Could not create parent folder.");
                    }

                    if (folder) {
                        if (!target.mkdirs()) {
                            throw new Exception("Could not create folder.");
                        }
                    } else {
                        if (!target.createNewFile()) {
                            throw new Exception("Could not create file.");
                        }

                        writeUtf8(target, "");
                        openFile(name);
                    }

                    refreshFileList();

                    show(folder ? "Folder created." : "File created.");

                } catch (Exception e) {
                    show(safeError(e));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void refreshFileList() {
        if (fileListContainer == null) return;

        fileListContainer.removeAllViews();

        if (currentProject.isEmpty()) {
            fileListContainer.addView(
                text("Create a project to begin.", 13)
            );
            return;
        }

        try {
            addFileRows(projectDirectory(currentProject), "");
        } catch (Exception e) {
            fileListContainer.addView(text(safeError(e), 12));
        }
    }

    private void addFileRows(File directory, String relative) {
        File[] children = directory.listFiles();

        if (children == null) return;

        Arrays.sort(children, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) {
                return a.isDirectory() ? -1 : 1;
            }

            return a.getName().compareToIgnoreCase(b.getName());
        });

        for (File child : children) {
            String path = relative.isEmpty()
                ? child.getName()
                : relative + "/" + child.getName();

            if (child.isDirectory()) {
                Button folder = button("📁 " + path);

                folder.setOnClickListener(v -> {
                    new AlertDialog.Builder(this)
                        .setTitle(child.getName())
                        .setItems(
                            new String[]{
                                "Create file here",
                                "Create folder here"
                            },
                            (dialog, which) -> {
                                String prefix = path + "/";
                                createEntryAt(prefix, which == 1);
                            }
                        )
                        .setNegativeButton("Close", null)
                        .show();
                });

                fileListContainer.addView(folder);

                addFileRows(child, path);

            } else {
                Button file = button("📄 " + path);

                file.setOnClickListener(v -> openFile(path));

                fileListContainer.addView(file);
            }
        }
    }

    private void createEntryAt(String prefix, boolean folder) {
        EditText input = edit(
            folder ? "Folder name" : "File name", 1
        );

        new AlertDialog.Builder(this)
            .setTitle(folder ? "New folder" : "New file")
            .setView(input)
            .setPositiveButton("Create", (d, w) -> {
                try {
                    String path =
                        prefix + input.getText().toString().trim();

                    File target = safeProjectPath(path);

                    if (target.exists()) {
                        throw new Exception("Already exists.");
                    }

                    if (folder) {
                        if (!target.mkdirs()) {
                            throw new Exception("Could not create folder.");
                        }
                    } else {
                        File parent = target.getParentFile();

                        if (parent != null) parent.mkdirs();

                        if (!target.createNewFile()) {
                            throw new Exception("Could not create file.");
                        }

                        openFile(path);
                    }

                    refreshFileList();

                } catch (Exception e) {
                    show(safeError(e));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private String readUtf8(File file) throws Exception {
        if (file.length() > MAX_FILE_SIZE) {
            throw new Exception(
                "This editor supports text files up to 1 MB."
            );
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();

        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int n;

            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
        }

        return out.toString("UTF-8");
    }

    private void writeUtf8(File file, String content) throws Exception {
        byte[] data = content.getBytes(StandardCharsets.UTF_8);

        if (data.length > MAX_FILE_SIZE) {
            throw new Exception(
                "Files are limited to 1 MB in this editor."
            );
        }

        try (OutputStream out = new FileOutputStream(file)) {
            out.write(data);
        }
    }

    private void openFile(String relative) {
        try {
            File file = safeProjectPath(relative);

            if (!file.isFile()) {
                throw new Exception("That is not a file.");
            }

            editor.setText(readUtf8(file));

            currentFile = relative;

            currentFileLabel.setText("Editing: " + currentFile);

            show("File opened.");

        } catch (Exception e) {
            show(safeError(e));
        }
    }

    private void saveCurrentFile() {
        if (currentFile.isEmpty()) {
            show("Open or create a file first.");
            return;
        }

        try {
            File file = safeProjectPath(currentFile);

            writeUtf8(file, editor.getText().toString());

            show("File saved.");

        } catch (Exception e) {
            show(safeError(e));
        }
    }

    private void renameCurrentFileDialog() {
        if (currentFile.isEmpty()) {
            show("Open a file first.");
            return;
        }

        EditText input = edit("New file name or relative path", 1);
        input.setText(currentFile);

        new AlertDialog.Builder(this)
            .setTitle("Rename file")
            .setView(input)
            .setPositiveButton("Rename", (d, w) -> {
                try {
                    File oldFile = safeProjectPath(currentFile);

                    File newFile = safeProjectPath(
                        input.getText().toString().trim()
                    );

                    if (newFile.exists()) {
                        throw new Exception("Destination already exists.");
                    }

                    File parent = newFile.getParentFile();

                    if (parent != null && !parent.exists()) {
                        parent.mkdirs();
                    }

                    if (!oldFile.renameTo(newFile)) {
                        throw new Exception("Could not rename file.");
                    }

                    currentFile = input.getText().toString().trim();

                    currentFileLabel.setText("Editing: " + currentFile);

                    refreshFileList();

                    show("File renamed.");

                } catch (Exception e) {
                    show(safeError(e));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void confirmDeleteFile() {
        if (currentFile.isEmpty()) {
            show("Open a file first.");
            return;
        }

        new AlertDialog.Builder(this)
            .setTitle("Delete file?")
            .setMessage("This permanently deletes " + currentFile + ".")
            .setPositiveButton("Delete", (d, w) -> {
                try {
                    File file = safeProjectPath(currentFile);

                    if (!file.delete()) {
                        throw new Exception("Could not delete file.");
                    }

                    currentFile = "";

                    editor.setText("");

                    currentFileLabel.setText("No file selected.");

                    refreshFileList();

                    show("File deleted.");

                } catch (Exception e) {
                    show(safeError(e));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    // ---------------------------------------------------------
    // Coding AI file assistance
    // ---------------------------------------------------------

    private void askCodingToEdit() {
        if (running) {
            show("An AI request is already running.");
            return;
        }

        if (currentProject.isEmpty() || currentFile.isEmpty()) {
            show("Open a project file first.");
            return;
        }

        String instruction = promptInput.getText().toString().trim();

        if (instruction.isEmpty()) {
            show("Describe the code change you want.");
            return;
        }

        final String key = getEncryptedKey();
        final String model = selected(codingModel);
        final String path = currentFile;
        final String original = editor.getText().toString();

        if (key.isEmpty()) {
            show("Save your NVIDIA API key first.");
            return;
        }

        if (model.isEmpty()) {
            show("Choose and save a Coding AI model first.");
            return;
        }

        running = true;
        pendingAiContent = "";

        show("Coding AI is preparing a proposed file update...");

        output.setText("Coding AI is working...");

        new Thread(() -> {
            try {
                String response = askModel(
                    model,
                    "You are Omni AI Coding AI. Modify the supplied source file according " +
                    "to the user's instructions. Return the COMPLETE replacement file " +
                    "content only. Do not use Markdown fences, explanations, or omit " +
                    "unchanged sections. Never claim the file has been saved. If the " +
                    "request is unsafe or impossible, explain that instead of fabricating code.",
                    "FILE PATH: " + path +
                    "\n\nUSER INSTRUCTION:\n" + instruction +
                    "\n\nCURRENT FILE CONTENT:\n" + original,
                    key
                );

                String cleaned = response.trim();

                if (cleaned.startsWith("```")) {
                    int firstNewline = cleaned.indexOf('\n');
                    int lastFence = cleaned.lastIndexOf("```");

                    if (firstNewline >= 0 && lastFence > firstNewline) {
                        cleaned = cleaned.substring(
                            firstNewline + 1, lastFence
                        ).trim();
                    }
                }

                final String proposal = cleaned;

                runOnUiThread(() -> {
                    pendingAiContent = proposal;

                    output.setText(
                        "CODING AI PROPOSAL\n\n" + proposal +
                        "\n\nReview the proposal. Tap 'Use AI Proposal in Editor' " +
                        "to place it in the editor, then save it yourself."
                    );

                    addChat(
                        "User: " + instruction +
                        "\n\nCoding AI proposal:\n" + proposal
                    );

                    show(
                        "Proposal ready. Your original file has not been overwritten."
                    );
                });

            } catch (Exception e) {
                runOnUiThread(() -> {
                    output.setText(
                        "Coding AI error: " + safeError(e)
                    );

                    show("Coding AI request failed.");
                });

            } finally {
                running = false;
            }
        }).start();
    }

    // ---------------------------------------------------------
    // Per-project chat history
    // ---------------------------------------------------------

    private File historyFile() throws Exception {
        return safeProjectPath(".omni-chat-history.txt");
    }

    private void addChat(String message) {
        if (currentProject.isEmpty()) return;

        try {
            File f = historyFile();

            try (FileOutputStream out = new FileOutputStream(f, true)) {
                String entry =
                    "\n\n[" + new Date().toString() + "]\n" + message;

                out.write(entry.getBytes(StandardCharsets.UTF_8));
            }

        } catch (Exception e) {
            runOnUiThread(() ->
                show("Could not save chat history.")
            );
        }
    }

    private void viewChatHistory() {
        if (currentProject.isEmpty()) {
            show("Select a project first.");
            return;
        }

        try {
            File f = historyFile();

            String history = f.exists()
                ? readUtf8(f)
                : "No chat history yet.";

            TextView view = text(history, 13);
            view.setTextIsSelectable(true);

            ScrollView scroll = new ScrollView(this);
            scroll.addView(view);

            new AlertDialog.Builder(this)
                .setTitle("Project chat history")
                .setView(scroll)
                .setPositiveButton("Close", null)
                .show();

        } catch (Exception e) {
            show(safeError(e));
        }
    }

    private void confirmClearHistory() {
        if (currentProject.isEmpty()) {
            show("Select a project first.");
            return;
        }

        new AlertDialog.Builder(this)
            .setTitle("Clear chat history?")
            .setMessage(
                "This removes the saved chat history for this project."
            )
            .setPositiveButton("Clear", (d, w) -> {
                try {
                    File f = historyFile();

                    if (f.exists() && !f.delete()) {
                        throw new Exception("Could not clear history.");
                    }

                    show("Project chat history cleared.");

                } catch (Exception e) {
                    show(safeError(e));
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    // ---------------------------------------------------------
    // Android phone-file access using Storage Access Framework
    // ---------------------------------------------------------

    private void choosePhoneFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);

        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");

        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION |
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        );

        startActivityForResult(intent, PICK_PHONE_FILE);
    }

    private void choosePhoneFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);

        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION |
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        );

        startActivityForResult(intent, PICK_PHONE_FOLDER);
    }

    private void updatePhoneFolderLabel(TextView label) {
        if (label == null) return;

        String saved = prefs.getString("phone_folder_uri", "");

        if (saved.isEmpty()) {
            label.setText("No phone folder has been selected.");
        } else {
            label.setText(
                "A phone folder has been selected. " +
                "You can browse it below."
            );
        }
    }

    private void restorePhoneFolderPermission() {
        String saved = prefs.getString("phone_folder_uri", "");

        if (saved.isEmpty()) return;

        try {
            Uri savedUri = Uri.parse(saved);

            for (android.content.UriPermission permission :
                getContentResolver().getPersistedUriPermissions()) {

                if (permission.getUri().equals(savedUri)
                    && permission.isReadPermission()) {

                    grantedFolderUri = savedUri;
                    return;
                }
            }

            grantedFolderUri = null;

        } catch (Exception ignored) {
            grantedFolderUri = null;
        }
    }

    private void browseGrantedFolder() {
        if (grantedFolderUri == null) {
            String saved = prefs.getString("phone_folder_uri", "");

            if (saved.isEmpty()) {
                show("Choose a phone folder first.");
                return;
            }

            restorePhoneFolderPermission();
        }

        if (grantedFolderUri == null) {
            show(
                "Folder permission is unavailable. Select the folder again."
            );
            return;
        }

        browsePhoneFolder(grantedFolderUri, "Selected phone folder");
    }

    private String getDocumentName(Uri uri) {
        Cursor cursor = null;

        try {
            cursor = getContentResolver().query(
                uri,
                new String[]{OpenableColumns.DISPLAY_NAME},
                null,
                null,
                null
            );

            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(
                    OpenableColumns.DISPLAY_NAME
                );

                if (index >= 0) {
                    return cursor.getString(index);
                }
            }

        } catch (Exception ignored) {

        } finally {
            if (cursor != null) cursor.close();
        }

        return "imported-file.txt";
    }

    private String cleanDocumentName(String name) {
        if (name == null) name = "imported-file.txt";

        name = name.replace("/", "_")
            .replace("\\", "_")
            .replace("..", "_")
            .trim();

        if (name.isEmpty()) {
            name = "imported-file.txt";
        }

        if (name.length() > 100) {
            name = name.substring(0, 100);
        }

        return name;
    }

    private void importPhoneFile(Uri uri) {
        if (currentProject == null || currentProject.isEmpty()) {
            show("Create or select a project before importing files.");
            return;
        }

        final String name = cleanDocumentName(getDocumentName(uri));

        new Thread(() -> {
            try {
                File folder = safeProjectPath("phone-imports");

                if (!folder.exists() && !folder.mkdirs()) {
                    throw new Exception("Could not create import folder.");
                }

                File destination =
                    safeProjectPath("phone-imports/" + name);

                if (destination.exists()) {
                    throw new Exception(
                        "A file with that name already exists in phone-imports."
                    );
                }

                InputStream input =
                    getContentResolver().openInputStream(uri);

                if (input == null) {
                    throw new Exception(
                        "Android could not open this file."
                    );
                }

                long total = 0;

                try (InputStream in = input;
                     OutputStream out =
                        new FileOutputStream(destination)) {

                    byte[] buffer = new byte[8192];
                    int count;

                    while ((count = in.read(buffer)) != -1) {
                        total += count;

                        if (total > MAX_FILE_SIZE) {
                            throw new Exception(
                                "Files larger than 1 MB cannot be imported " +
                                "into the current editor."
                            );
                        }

                        out.write(buffer, 0, count);
                    }
                }

                runOnUiThread(() -> {
                    refreshFileList();

                    openFile("phone-imports/" + name);

                    show("Phone file imported into your project.");
                });

            } catch (Exception e) {
                runOnUiThread(() ->
                    show("File import failed: " + safeError(e))
                );
            }
        }).start();
    }

    private void browsePhoneFolder(Uri folderUri, String folderName) {
        if (grantedFolderUri == null) {
            show("Grant access to a folder first.");
            return;
        }

        try {
            String documentId =
                DocumentsContract.getDocumentId(folderUri);

            Uri childrenUri =
                DocumentsContract.buildChildDocumentsUriUsingTree(
                    grantedFolderUri,
                    documentId
                );

            Cursor cursor = getContentResolver().query(
                childrenUri,
                new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                },
                null,
                null,
                null
            );

            if (cursor == null) {
                throw new Exception(
                    "Android could not list this folder."
                );
            }

            ArrayList<String> names = new ArrayList<>();
            ArrayList<Uri> uris = new ArrayList<>();
            ArrayList<Boolean> directories = new ArrayList<>();

            try {
                while (cursor.moveToNext()) {
                    String id = cursor.getString(0);
                    String name = cursor.getString(1);
                    String mime = cursor.getString(2);

                    boolean isDirectory =
                        DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);

                    names.add(
                        (isDirectory ? "📁 " : "📄 ") + name
                    );

                    uris.add(
                        DocumentsContract.buildDocumentUriUsingTree(
                            grantedFolderUri,
                            id
                        )
                    );

                    directories.add(isDirectory);
                }

            } finally {
                cursor.close();
            }

            if (names.isEmpty()) {
                show("This folder is empty.");
                return;
            }

            String[] items = names.toArray(new String[0]);

            new AlertDialog.Builder(this)
                .setTitle(folderName)
                .setItems(items, (dialog, which) -> {
                    Uri selectedUri = uris.get(which);

                    String selectedName =
                        names.get(which).substring(2);

                    if (directories.get(which)) {
                        browsePhoneFolder(
                            selectedUri,
                            folderName + " / " + selectedName
                        );

                    } else {
                        new AlertDialog.Builder(this)
                            .setTitle(selectedName)
                            .setMessage(
                                "Import this file into the current Omni AI project?"
                            )
                            .setPositiveButton("Import", (d, w) ->
                                importPhoneFile(selectedUri)
                            )
                            .setNegativeButton("Cancel", null)
                            .show();
                    }
                })
                .setNegativeButton("Close", null)
                .show();

        } catch (Exception e) {
            show("Folder browsing failed: " + safeError(e));
        }
    }

    // ---------------------------------------------------------
    // ZIP export using Android's document picker
    // ---------------------------------------------------------

    private void exportProject() {
        if (currentProject.isEmpty()) {
            show("Select a project first.");
            return;
        }

        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);

        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");

        intent.putExtra(
            Intent.EXTRA_TITLE,
            currentProject + ".zip"
        );

        startActivityForResult(intent, CREATE_ZIP);
    }

    @Override protected void onActivityResult(
        int requestCode,
        int resultCode,
        Intent data
    ) {
        super.onActivityResult(requestCode, resultCode, data);

        if (resultCode != RESULT_OK
            || data == null
            || data.getData() == null) {
            return;
        }

        Uri uri = data.getData();

        if (requestCode == PICK_PHONE_FILE) {
            int flags = data.getFlags()
                & Intent.FLAG_GRANT_READ_URI_PERMISSION;

            try {
                if (flags != 0) {
                    getContentResolver().takePersistableUriPermission(
                        uri, flags
                    );
                }
            } catch (Exception ignored) {}

            importPhoneFile(uri);
            return;
        }

        if (requestCode == PICK_PHONE_FOLDER) {
            int flags = data.getFlags()
                & (
                    Intent.FLAG_GRANT_READ_URI_PERMISSION |
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                );

            try {
                if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) {
                    throw new Exception(
                        "Android did not grant read access."
                    );
                }

                getContentResolver().takePersistableUriPermission(
                    uri, flags
                );

                grantedFolderUri = uri;

                prefs.edit()
                    .putString("phone_folder_uri", uri.toString())
                    .apply();

                updatePhoneFolderLabel(phoneFolderInfo);

                show("Phone folder permission saved.");

            } catch (Exception e) {
                show(
                    "Could not save folder permission: " + safeError(e)
                );
            }

            return;
        }

        if (requestCode != CREATE_ZIP) return;

        String project = currentProject;

        new Thread(() -> {
            try {
                File root = projectDirectory(project);

                OutputStream raw =
                    getContentResolver().openOutputStream(uri);

                if (raw == null) {
                    throw new Exception(
                        "Could not open ZIP destination."
                    );
                }

                try (ZipOutputStream zip = new ZipOutputStream(raw)) {
                    zipDirectory(root, root, zip);
                }

                runOnUiThread(() ->
                    show("Project ZIP export completed.")
                );

            } catch (Exception e) {
                runOnUiThread(() ->
                    show("ZIP export failed: " + safeError(e))
                );
            }
        }).start();
    }

    private void zipDirectory(
        File root,
        File current,
        ZipOutputStream zip
    ) throws Exception {

        File[] children = current.listFiles();

        if (children == null) return;

        for (File child : children) {
            if (child.isDirectory()) {
                zipDirectory(root, child, zip);

            } else {
                String relative =
                    root.toURI().relativize(child.toURI()).getPath();

                zip.putNextEntry(new ZipEntry(relative));

                try (InputStream in = new FileInputStream(child)) {
                    byte[] buffer = new byte[8192];
                    int n;

                    while ((n = in.read(buffer)) != -1) {
                        zip.write(buffer, 0, n);
                    }
                }

                zip.closeEntry();
            }
        }
    }

    // ---------------------------------------------------------
    // Main AI coordinator and specialist team
    // ---------------------------------------------------------

    private void runTeam(String promptValue) {
        if (running) {
            show("The AI team is already working.");
            return;
        }

        final String prompt = promptValue.trim();
        final String key = getEncryptedKey();

        final String main = selected(mainModel);
        final String agent = selected(agentModel);
        final String coding = selected(codingModel);
        final String research = selected(researchModel);

        if (key.isEmpty()) {
            show("Save your NVIDIA API key first.");
            return;
        }

        if (prompt.isEmpty()) {
            show("Enter a task for the AI team.");
            return;
        }

        if (main.isEmpty()) {
            show("Choose a Main AI model.");
            return;
        }

        running = true;

        output.setText("Main AI is planning...");

        show("Starting the AI team.");

        new Thread(() -> {
            StringBuilder report = new StringBuilder();

            try {
                String plan = askModel(
                    main,
                    "You are Omni AI's lead coordinator. Make a concise plan and assign " +
                    "relevant tasks to Agent, Coding and Research specialists. Do not " +
                    "claim that files were changed or research was performed.",
                    "User request:\n" + prompt,
                    key
                );

                report.append("MAIN AI — PLAN\n\n").append(plan);

                String agentResult = "";
                String codingResult = "";
                String researchResult = "";

                if (!agent.isEmpty()) {
                    agentResult = askModel(
                        agent,
                        "You are Omni AI Agent AI. Complete the relevant assigned subtask. " +
                        "Be specific and state limitations.",
                        "Request:\n" + prompt +
                        "\n\nCoordinator plan:\n" + plan,
                        key
                    );

                    report.append("\n\nAGENT AI\n\n")
                        .append(agentResult);
                }

                if (!coding.isEmpty()) {
                    codingResult = askModel(
                        coding,
                        "You are Omni AI Coding AI. Handle the coding subtask. Provide " +
                        "complete files where practical. Do not claim files were saved.",
                        "Request:\n" + prompt +
                        "\n\nPlan:\n" + plan +
                        "\n\nAgent notes:\n" + agentResult,
                        key
                    );

                    report.append("\n\nCODING AI\n\n")
                        .append(codingResult);
                }

                if (!research.isEmpty()) {
                    researchResult = askModel(
                        research,
                        "You are Omni AI Research AI. Separate verified facts from " +
                        "uncertainty. Do not invent sources.",
                        "Request:\n" + prompt +
                        "\n\nPlan:\n" + plan,
                        key
                    );

                    report.append("\n\nRESEARCH AI\n\n")
                        .append(researchResult);
                }

                String finalAnswer = askModel(
                    main,
                    "Review the specialist results and produce one clear final answer. " +
                    "Do not claim that files were saved or actions were performed unless true.",
                    "Original request:\n" + prompt +
                    "\n\nPlan:\n" + plan +
                    "\n\nAgent:\n" + agentResult +
                    "\n\nCoding:\n" + codingResult +
                    "\n\nResearch:\n" + researchResult,
                    key
                );

                report.append("\n\nMAIN AI — FINAL REVIEW\n\n")
                    .append(finalAnswer);

                String result = report.toString();

                runOnUiThread(() -> {
                    output.setText(result);

                    addChat(
                        "AI team request:\n" + prompt +
                        "\n\nAI team response:\n" + result
                    );

                    show("AI team completed.");
                });

            } catch (Exception e) {
                String error = "AI team error: " + safeError(e);

                runOnUiThread(() -> {
                    output.setText(error);
                    addChat(error);
                    show("AI team request failed.");
                });

            } finally {
                running = false;
            }
        }).start();
    }
}
