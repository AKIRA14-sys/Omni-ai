package com.aicodingagent.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Opt-in, patch-only coding agent. The GitHub Actions runner is configured
 * separately; this screen never executes repository code on the phone.
 */
public class AgentModeActivity extends Activity {
    private static final String PREFS = "omni_agent_settings";
    private static final String SECURE_PREFS = "omni_agent_secure";
    private static final String KEY_ALIAS = "omni_agent_secure_v1";
    private static final int CYAN = Color.rgb(0, 205, 220);
    private static final int BG = Color.rgb(8, 14, 25);
    private static final int PANEL = Color.rgb(17, 27, 43);
    private static final int MAX_ARTIFACT_BYTES = 900 * 1024;
    // Leave room for the full maximum-size artifact plus UI headings; do not hide hunks before approval.
    private static final int MAX_VISIBLE_DIFF_CHARS = 800000;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private SharedPreferences securePrefs;
    private EditText coordinatorInput;
    private EditText taskInput;
    private EditText branchInput;
    private Spinner repositorySpinner;
    private Spinner plannerSpinner;
    private Spinner coderSpinner;
    private Spinner reviewerSpinner;
    private CheckBox consentCheck;
    private TextView connectionStatus;
    private TextView jobStatus;
    private TextView resultView;
    private Button startButton;
    private Button refreshButton;
    private Button approveButton;
    private Button rejectButton;
    private Button publicationButton;
    private Button installAppButton;
    private final ArrayList<JSONObject> repositories = new ArrayList<>();
    private final ArrayList<String> repositoryNames = new ArrayList<>();

    private String sessionToken = "";
    private String jobId = "";
    private String jobTicket = "";
    private String lastDownloadForJob = "";
    private JSONObject patchResult;
    private JSONObject latestPublication;
    private boolean jobsEnabled;
    private boolean loadingRepositories;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        securePrefs = getSharedPreferences(SECURE_PREFS, MODE_PRIVATE);
        sessionToken = readSecret("session");
        jobId = readSecret("job_id");
        jobTicket = readSecret("job_ticket");
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        buildUi();
        handleCallback(getIntent());
        refreshHealth();
        if (!sessionToken.isEmpty()) loadRepositories(false);
        if (!prefs.getString("github_install_url", "").isEmpty()) {
            showInstallActions();
            setConnectionStatus("Install the GitHub App, return to Omni AI, then connect again.", Color.rgb(255, 193, 7));
        }
        if (!jobId.isEmpty() && !jobTicket.isEmpty()) refreshJob();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleCallback(intent);
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(20), dp(18), dp(28));
        page.setBackgroundColor(BG);
        scroll.addView(page);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("‹  Back");
        back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(-2, dp(44)));
        TextView title = label("Agent Mode", 25, Color.WHITE, true);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.leftMargin = dp(14);
        header.addView(title, titleParams);
        page.addView(header);

        TextView intro = label(
            "One planner → one coder patch → one reviewer pass. The runner is patch-only: no repository commands, tests, builds, or package installation.",
            13, Color.LTGRAY, false
        );
        intro.setPadding(0, dp(10), 0, dp(8));
        page.addView(intro);
        page.addView(label(
            "Tests: Not run. A proposed patch is never pushed automatically or auto-merged.",
            12, CYAN, true
        ));

        section(page, "COORDINATOR");
        coordinatorInput = edit("https://your-coordinator.vercel.app", 1);
        coordinatorInput.setSingleLine(true);
        coordinatorInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        coordinatorInput.setText(prefs.getString("coordinator_url", ""));
        page.addView(coordinatorInput, matchWrap());
        LinearLayout configActions = new LinearLayout(this);
        Button saveUrl = button("Save URL");
        saveUrl.setOnClickListener(v -> saveCoordinatorUrl());
        configActions.addView(saveUrl, new LinearLayout.LayoutParams(0, dp(46), 1));
        Button check = button("Check status");
        check.setOnClickListener(v -> refreshHealth());
        LinearLayout.LayoutParams checkParams = new LinearLayout.LayoutParams(0, dp(46), 1);
        checkParams.leftMargin = dp(8);
        configActions.addView(check, checkParams);
        page.addView(configActions);
        connectionStatus = label("Coordinator is not configured.", 12, Color.LTGRAY, false);
        connectionStatus.setPadding(0, dp(6), 0, dp(8));
        page.addView(connectionStatus);

        section(page, "GITHUB REPOSITORY");
        Button connect = button("Connect GitHub with secure PKCE");
        connect.setOnClickListener(v -> connectGitHub());
        page.addView(connect, matchWrap());
        installAppButton = button("Install the GitHub App");
        installAppButton.setVisibility(View.GONE);
        installAppButton.setOnClickListener(v -> openGitHubInstallation());
        page.addView(installAppButton, matchWrap());
        TextView privacy = label(
            "GitHub App access is limited to repositories allowed by its installation. Choose one repository per run. The backend also requires a private runner repository.",
            11, Color.LTGRAY, false
        );
        privacy.setPadding(0, dp(4), 0, dp(8));
        page.addView(privacy);
        repositorySpinner = spinner();
        page.addView(repositorySpinner, matchWrap());
        repositorySpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) {}
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (loadingRepositories || position < 0 || position >= repositories.size()) return;
                JSONObject repo = repositories.get(position);
                if (branchInput != null && branchInput.getText().toString().trim().isEmpty()) {
                    branchInput.setText(repo.optString("default_branch", "main"));
                }
            }
        });
        Button reloadRepos = button("Refresh repository list");
        reloadRepos.setOnClickListener(v -> loadRepositories(true));
        page.addView(reloadRepos, matchWrap());
        branchInput = edit("Base branch (for example, main)", 1);
        branchInput.setSingleLine(true);
        page.addView(branchInput, matchWrap());

        section(page, "MODEL ROLES — EDITABLE DEFAULTS");
        plannerSpinner = addModelSelector(page, "Planner", "nvidia/nemotron-3-ultra-550b-a55b");
        coderSpinner = addModelSelector(page, "Coder", "nvidia/nemotron-3.5-bolt-e4b");
        reviewerSpinner = addModelSelector(page, "Reviewer", "moonshotai/kimi-k3.1-pro");
        page.addView(label(
            "Model access and pricing depend on your NVIDIA account. A job can make at most 3 model requests, with a 512 KB combined prompt-input cap and a fixed 12,992-token total output ceiling.",
            11, Color.LTGRAY, false
        ));

        section(page, "TASK");
        taskInput = edit("Describe the change you want (8–5,000 characters)", 5);
        taskInput.setMinLines(4);
        taskInput.setMaxLines(8);
        page.addView(taskInput, matchWrap());
        consentCheck = new CheckBox(this);
        consentCheck.setTextColor(Color.WHITE);
        consentCheck.setTextSize(12);
        consentCheck.setText("For this run, I consent to sending the task and selected private repository code to NVIDIA for planning, coding, and review.");
        consentCheck.setButtonTintList(android.content.res.ColorStateList.valueOf(CYAN));
        page.addView(consentCheck);
        TextView consentInfo = label(
            "No code is sent until this box is checked and Start is pressed. Patch and review artifacts are stored in GitHub Actions for up to 24 hours.",
            11, Color.LTGRAY, false
        );
        page.addView(consentInfo);

        startButton = button("Start one patch-only job");
        startButton.setOnClickListener(v -> startJob());
        page.addView(startButton, matchWrap());

        section(page, "CURRENT JOB");
        jobStatus = label("No active job.", 13, Color.WHITE, false);
        jobStatus.setPadding(0, dp(4), 0, dp(8));
        page.addView(jobStatus);
        LinearLayout jobActions = new LinearLayout(this);
        refreshButton = button("Refresh job");
        refreshButton.setOnClickListener(v -> refreshJob());
        jobActions.addView(refreshButton, new LinearLayout.LayoutParams(0, dp(46), 1));
        approveButton = button("Approve & create draft PR");
        approveButton.setVisibility(View.GONE);
        approveButton.setOnClickListener(v -> confirmApproval());
        LinearLayout.LayoutParams approveParams = new LinearLayout.LayoutParams(0, dp(46), 1);
        approveParams.leftMargin = dp(8);
        jobActions.addView(approveButton, approveParams);
        page.addView(jobActions);

        LinearLayout secondActions = new LinearLayout(this);
        rejectButton = button("Reject / delete patch");
        rejectButton.setVisibility(View.GONE);
        rejectButton.setOnClickListener(v -> confirmReject());
        secondActions.addView(rejectButton, new LinearLayout.LayoutParams(0, dp(46), 1));
        publicationButton = button("Check PR status");
        publicationButton.setOnClickListener(v -> checkPublication());
        LinearLayout.LayoutParams publicationParams = new LinearLayout.LayoutParams(0, dp(46), 1);
        publicationParams.leftMargin = dp(8);
        secondActions.addView(publicationButton, publicationParams);
        page.addView(secondActions);

        resultView = label("Diff and reviewer feedback will appear here when the patch is ready.", 12, Color.WHITE, false);
        resultView.setTypeface(Typeface.MONOSPACE);
        resultView.setTextIsSelectable(true);
        resultView.setPadding(dp(12), dp(12), dp(12), dp(12));
        resultView.setBackground(rounded(PANEL, 12, Color.rgb(45, 65, 85)));
        LinearLayout.LayoutParams resultParams = matchWrap();
        resultParams.topMargin = dp(12);
        page.addView(resultView, resultParams);

        page.addView(label(
            "Security: no database is used. App session credentials are encrypted with Android Keystore. The runner receives a repository-scoped read token; a separate, short-lived publisher receives write access only after your explicit approval. Nothing is merged automatically.",
            11, Color.LTGRAY, false
        ));
        setContentView(scroll);
        restoreModelSelections();
        updateJobControls();
    }

    private Spinner addModelSelector(LinearLayout parent, String title, String defaultModel) {
        parent.addView(label(title, 13, CYAN, true));
        Spinner spinner = spinner();
        List<String> modelIds = NvidiaModelCatalog.knownModelIds();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, modelIds);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        parent.addView(spinner, matchWrap());
        spinner.setTag(defaultModel);
        return spinner;
    }

    private void restoreModelSelections() {
        selectModel(plannerSpinner, prefs.getString("planner_model", "nvidia/nemotron-3-ultra-550b-a55b"));
        selectModel(coderSpinner, prefs.getString("coder_model", "nvidia/nemotron-3.5-bolt-e4b"));
        selectModel(reviewerSpinner, prefs.getString("reviewer_model", "moonshotai/kimi-k3.1-pro"));
        AdapterView.OnItemSelectedListener save = new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) {}
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                prefs.edit()
                    .putString("planner_model", selected(plannerSpinner, "nvidia/nemotron-3-ultra-550b-a55b"))
                    .putString("coder_model", selected(coderSpinner, "nvidia/nemotron-3.5-bolt-e4b"))
                    .putString("reviewer_model", selected(reviewerSpinner, "moonshotai/kimi-k3.1-pro"))
                    .apply();
            }
        };
        plannerSpinner.setOnItemSelectedListener(save);
        coderSpinner.setOnItemSelectedListener(save);
        reviewerSpinner.setOnItemSelectedListener(save);
    }

    private void selectModel(Spinner spinner, String value) {
        if (spinner == null || spinner.getAdapter() == null) return;
        for (int i = 0; i < spinner.getAdapter().getCount(); i++) {
            if (value.equals(spinner.getAdapter().getItem(i))) {
                spinner.setSelection(i);
                return;
            }
        }
    }

    private String selected(Spinner spinner, String fallback) {
        Object value = spinner == null ? null : spinner.getSelectedItem();
        return value == null ? fallback : value.toString();
    }

    private void saveCoordinatorUrl() {
        try {
            String value = normalizeCoordinatorUrl(coordinatorInput.getText().toString());
            prefs.edit().putString("coordinator_url", value).apply();
            coordinatorInput.setText(value);
            setConnectionStatus("Saved coordinator URL.", CYAN);
            refreshHealth();
        } catch (Exception error) {
            show(error.getMessage());
        }
    }

    private String coordinatorUrl() {
        String value = coordinatorInput.getText().toString().trim();
        if (value.isEmpty()) value = prefs.getString("coordinator_url", "");
        return normalizeCoordinatorUrl(value);
    }

    private String normalizeCoordinatorUrl(String value) {
        String input = value == null ? "" : value.trim();
        if (input.isEmpty()) throw new IllegalArgumentException("Enter the deployed HTTPS coordinator URL first.");
        if (!input.startsWith("https://")) throw new IllegalArgumentException("Coordinator URL must use HTTPS.");
        while (input.endsWith("/")) input = input.substring(0, input.length() - 1);
        try {
            URL parsed = new URL(input);
            if (!"https".equalsIgnoreCase(parsed.getProtocol()) || parsed.getHost().isEmpty() ||
                (parsed.getPath() != null && !parsed.getPath().isEmpty() && !"/".equals(parsed.getPath())) ||
                parsed.getUserInfo() != null || parsed.getQuery() != null || parsed.getRef() != null) {
                throw new IllegalArgumentException("Enter a valid HTTPS origin without credentials, query, or fragment.");
            }
        } catch (java.net.MalformedURLException error) {
            throw new IllegalArgumentException("Coordinator URL is invalid.");
        }
        return input;
    }

    private void refreshHealth() {
        final String base;
        try { base = coordinatorUrl(); }
        catch (Exception error) {
            setConnectionStatus("Coordinator URL is not configured. Deploy/configure it before agent jobs can run.", Color.LTGRAY);
            return;
        }
        setConnectionStatus("Checking coordinator and billing gate…", Color.LTGRAY);
        io.execute(() -> {
            try {
                JSONObject health = requestJson(base + "/api/health", "GET", null, "", "", 12000).json;
                boolean ready = health.optBoolean("ready", false);
                boolean enabled = ready && health.optBoolean("jobs_enabled", false);
                int maxTokens = health.optInt("max_output_tokens_per_job", 12992);
                int maxInputBytes = health.optInt("max_model_input_bytes_per_job", 524288);
                int retention = health.optInt("retention_hours", 24);
                runOnUiThread(() -> {
                    jobsEnabled = enabled;
                    updateJobControls();
                    if (!ready) {
                        setConnectionStatus("Coordinator is reachable but missing required server configuration. Jobs remain disabled.", Color.rgb(255, 193, 7));
                    } else if (enabled) {
                        setConnectionStatus("Coordinator ready; agent jobs are enabled. Confirm Vercel, GitHub, and NVIDIA caps remain within your limits.", CYAN);
                    } else {
                        setConnectionStatus("Coordinator reachable. Jobs remain disabled until an administrator verifies billing caps and explicitly enables them.", Color.rgb(255, 193, 7));
                    }
                    if (jobStatus != null && jobId.isEmpty()) {
                        jobStatus.setText("Per-job caps: " + maxInputBytes + " prompt bytes, " + maxTokens + " output tokens, 20 runner minutes, " + retention + "-hour artifact retention. Tests: Not run.");
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> setConnectionStatus("Coordinator check failed: " + safeMessage(error), Color.rgb(255, 130, 110)));
            }
        });
    }

    private void connectGitHub() {
        final String base;
        final String verifier;
        final String challenge;
        try {
            base = coordinatorUrl();
            verifier = createCodeVerifier();
            challenge = createCodeChallenge(verifier);
        } catch (Exception error) { show(safeMessage(error)); return; }
        setConnectionStatus("Preparing secure GitHub authorization…", Color.LTGRAY);
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("code_challenge", challenge);
                JSONObject response = requestJson(base + "/api/github/connect/start", "POST", body, "", "", 15000).json;
                String authorizationUrl = response.optString("authorization_url", "");
                String state = response.optString("state", "");
                if (!authorizationUrl.startsWith("https://github.com/login/oauth/authorize") || state.isEmpty()) {
                    throw new IllegalStateException("Coordinator did not return a valid GitHub PKCE authorization link.");
                }
                saveSecret("oauth_state", state);
                saveSecret("oauth_verifier", verifier);
                runOnUiThread(() -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(authorizationUrl)));
                        setConnectionStatus("Complete GitHub sign-in in your browser. The app session will return through a PKCE-protected code exchange.", CYAN);
                    } catch (Exception error) {
                        show("Could not open the browser: " + safeMessage(error));
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> setConnectionStatus("GitHub connection could not start: " + safeMessage(error), Color.rgb(255, 130, 110)));
            }
        });
    }

    private String createCodeVerifier() throws Exception {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return Base64.encodeToString(random, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private String createCodeChallenge(String verifier) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.encodeToString(digest, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private void handleCallback(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri uri = intent.getData();
        if (!"com.aicodingagent.app".equals(uri.getScheme()) ||
            !"agent".equals(uri.getAuthority()) ||
            !"/github/callback".equals(uri.getPath())) return;
        intent.setData(null);

        String state = uri.getQueryParameter("state");
        String expectedState = readSecret("oauth_state");
        String verifier = readSecret("oauth_verifier");
        if (state == null || expectedState.isEmpty() || !state.equals(expectedState) || verifier.isEmpty()) {
            setConnectionStatus("GitHub callback did not match the pending PKCE request. Start the connection again.", Color.rgb(255, 130, 110));
            return;
        }
        securePrefs.edit().remove("oauth_state").remove("oauth_verifier").apply();
        String oauthError = uri.getQueryParameter("error");
        if (oauthError != null) {
            setConnectionStatus("GitHub authorization was cancelled or denied.", Color.rgb(255, 193, 7));
            return;
        }
        String code = uri.getQueryParameter("code");
        if (code == null || code.length() > 2048) {
            setConnectionStatus("GitHub returned an invalid authorization code.", Color.rgb(255, 130, 110));
            return;
        }
        exchangeGitHubCode(code, state, verifier);
    }

    private void exchangeGitHubCode(String code, String state, String verifier) {
        final String base;
        try { base = coordinatorUrl(); }
        catch (Exception error) { setConnectionStatus(safeMessage(error), Color.rgb(255, 130, 110)); return; }
        setConnectionStatus("Finishing PKCE-protected GitHub connection…", Color.LTGRAY);
        io.execute(() -> {
            try {
                JSONObject body = new JSONObject()
                    .put("code", code)
                    .put("state", state)
                    .put("code_verifier", verifier);
                JSONObject response = requestJson(base + "/api/github/oauth/exchange", "POST", body, "", "", 20000).json;
                completeGitHubSession(response);
            } catch (ApiException error) {
                if (error.status == 409 && error.body.optBoolean("needs_installation")) {
                    String url = error.body.optString("installation_url", "");
                    if (!url.startsWith("https://github.com/apps/")) {
                        runOnUiThread(() -> setConnectionStatus("GitHub App is not installed and no valid installation link was returned.", Color.rgb(255, 130, 110)));
                        return;
                    }
                    prefs.edit().putString("github_install_url", url).apply();
                    runOnUiThread(() -> {
                        showInstallActions();
                        setConnectionStatus("Install the GitHub App, return to Omni AI, then connect again. No GitHub access token was stored on this device.", Color.rgb(255, 193, 7));
                        openGitHubInstallation();
                    });
                } else {
                    runOnUiThread(() -> setConnectionStatus("GitHub code exchange failed: " + safeMessage(error), Color.rgb(255, 130, 110)));
                }
            } catch (Exception error) {
                runOnUiThread(() -> setConnectionStatus("GitHub code exchange failed: " + safeMessage(error), Color.rgb(255, 130, 110)));
            }
        });
    }

    private void completeGitHubSession(JSONObject response) {
        String token = response.optString("session", "");
        if (token.isEmpty()) {
            runOnUiThread(() -> setConnectionStatus("Coordinator did not return a GitHub session.", Color.rgb(255, 130, 110)));
            return;
        }
        try {
            saveSecret("session", token);
            securePrefs.edit().remove("oauth_state").remove("oauth_verifier").apply();
            prefs.edit().remove("github_install_url").apply();
            sessionToken = token;
            jobId = "";
            jobTicket = "";
            patchResult = null;
            securePrefs.edit().remove("job_id").remove("job_ticket").apply();
            runOnUiThread(() -> {
                if (installAppButton != null) installAppButton.setVisibility(View.GONE);
                resultView.setText("GitHub connected. Choose one repository for each agent run.");
                setConnectionStatus("Connected to GitHub as " + response.optString("login", "user") + ". Loading repositories…", CYAN);
                loadRepositories(true);
            });
        } catch (Exception error) {
            runOnUiThread(() -> setConnectionStatus("Could not store the encrypted GitHub session: " + safeMessage(error), Color.rgb(255, 130, 110)));
        }
    }

    private void showInstallActions() {
        if (installAppButton != null) installAppButton.setVisibility(View.VISIBLE);
    }

    private void openGitHubInstallation() {
        String value = prefs.getString("github_install_url", "");
        if (!value.startsWith("https://github.com/apps/")) {
            show("The GitHub App installation link is unavailable. Start GitHub connection again.");
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(value)));
        } catch (Exception error) {
            show("Could not open GitHub installation: " + safeMessage(error));
        }
    }

    private void loadRepositories(boolean showStatus) {
        if (sessionToken.isEmpty()) {
            if (showStatus) show("Connect GitHub first.");
            return;
        }
        final String base;
        try { base = coordinatorUrl(); }
        catch (Exception error) { show(error.getMessage()); return; }
        if (showStatus) setConnectionStatus("Loading repositories available to the GitHub App…", Color.LTGRAY);
        io.execute(() -> {
            try {
                JSONObject response = requestJson(base + "/api/github/repos", "GET", null, sessionToken, "", 20000).json;
                JSONArray rows = response.optJSONArray("repositories");
                ArrayList<JSONObject> found = new ArrayList<>();
                ArrayList<String> names = new ArrayList<>();
                if (rows != null) {
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject repo = rows.optJSONObject(i);
                        if (repo == null) continue;
                        String fullName = repo.optString("full_name", "");
                        if (fullName.isEmpty()) continue;
                        found.add(repo);
                        names.add(fullName + (repo.optBoolean("private") ? " · private" : " · public"));
                    }
                }
                runOnUiThread(() -> {
                    repositories.clear();
                    repositories.addAll(found);
                    repositoryNames.clear();
                    repositoryNames.addAll(names);
                    loadingRepositories = true;
                    ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, repositoryNames);
                    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                    repositorySpinner.setAdapter(adapter);
                    loadingRepositories = false;
                    if (repositoryNames.isEmpty()) {
                        setConnectionStatus("No repositories are available. Install the GitHub App for the repositories you want to use.", Color.rgb(255, 193, 7));
                    } else {
                        setConnectionStatus("GitHub connected as " + sessionLogin() + "; " + repositoryNames.size() + " repositories available.", CYAN);
                        int selected = Math.max(0, prefs.getInt("repository_position", 0));
                        if (selected < repositoryNames.size()) repositorySpinner.setSelection(selected);
                        if (!repositories.isEmpty()) branchInput.setText(repositories.get(Math.min(selected, repositories.size() - 1)).optString("default_branch", "main"));
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> setConnectionStatus("Could not list repositories: " + safeMessage(error), Color.rgb(255, 130, 110)));
            }
        });
    }

    private String sessionLogin() {
        try {
            String[] parts = sessionToken.split("\\.");
            JSONObject claims = new JSONObject(new String(Base64.decode(parts[0], Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING), StandardCharsets.UTF_8));
            return claims.optString("login", "GitHub user");
        } catch (Exception error) { return "GitHub user"; }
    }

    private void startJob() {
        if (sessionToken.isEmpty()) { show("Connect GitHub before starting a job."); return; }
        if (!jobsEnabled) { show("Agent jobs are disabled until the coordinator administrator verifies and enables billing caps."); return; }
        if (repositorySpinner.getSelectedItemPosition() < 0 || repositorySpinner.getSelectedItemPosition() >= repositories.size()) { show("Choose a GitHub repository first."); return; }
        String task = taskInput.getText().toString().trim();
        if (task.length() < 8 || task.length() > 5000) { show("Task description must contain 8–5,000 characters."); return; }
        if (!consentCheck.isChecked()) { show("Confirm per-run consent before private repository code is sent to NVIDIA."); return; }
        String baseRef = branchInput.getText().toString().trim();
        if (baseRef.isEmpty()) { show("Enter a base branch."); return; }
        JSONObject repo = repositories.get(repositorySpinner.getSelectedItemPosition());
        String fullName = repo.optString("full_name", "");
        if (fullName.isEmpty()) { show("Selected repository is invalid."); return; }

        JSONObject models = new JSONObject();
        JSONObject body = new JSONObject();
        try {
            models.put("planner", selected(plannerSpinner, "nvidia/nemotron-3-ultra-550b-a55b"));
            models.put("coder", selected(coderSpinner, "nvidia/nemotron-3.5-bolt-e4b"));
            models.put("reviewer", selected(reviewerSpinner, "moonshotai/kimi-k3.1-pro"));
            body.put("repository", fullName);
            body.put("base_ref", baseRef);
            body.put("task", task);
            body.put("models", models);
            body.put("consent_code", true);
            body.put("execute_commands", false);
            body.put("tests", false);
        } catch (JSONException error) { show("Could not prepare the agent request."); return; }

        final String base;
        try { base = coordinatorUrl(); }
        catch (Exception error) { show(error.getMessage()); return; }
        prefs.edit().putInt("repository_position", repositorySpinner.getSelectedItemPosition()).apply();
        startButton.setEnabled(false);
        setJobStatus("Submitting one patch-only job. No repository commands or tests will be run.");
        io.execute(() -> {
            try {
                JSONObject response = requestJson(base + "/api/jobs/start", "POST", body, sessionToken, "", 25000).json;
                String newId = response.optString("job_id", "");
                String ticket = response.optString("job_ticket", "");
                if (newId.isEmpty() || ticket.isEmpty()) throw new IllegalStateException("Coordinator returned an incomplete job response.");
                saveSecret("job_id", newId);
                saveSecret("job_ticket", ticket);
                runOnUiThread(() -> {
                    jobId = newId;
                    jobTicket = ticket;
                    patchResult = null;
                    latestPublication = null;
                    lastDownloadForJob = "";
                    resultView.setText("Job queued. Use Refresh job to check for its single patch and reviewer pass. Tests: Not run.");
                    setJobStatus("Job " + newId + " queued. GitHub Actions runner will make at most three model requests.");
                    consentCheck.setChecked(false);
                    updateJobControls();
                    startButton.setEnabled(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    setJobStatus("Could not start job: " + safeMessage(error));
                    startButton.setEnabled(true);
                });
            }
        });
    }

    private void refreshJob() {
        if (jobId.isEmpty() || jobTicket.isEmpty() || sessionToken.isEmpty()) {
            if (jobStatus != null) setJobStatus("No active job. Connect GitHub and start a patch-only job.");
            return;
        }
        final String base;
        try { base = coordinatorUrl(); }
        catch (Exception error) { setJobStatus(error.getMessage()); return; }
        refreshButton.setEnabled(false);
        io.execute(() -> {
            try {
                String path = base + "/api/jobs/" + jobId;
                JSONObject response = requestJson(path, "GET", null, sessionToken, jobTicket, 20000).json;
                String status = response.optString("status", "unknown");
                String runUrl = response.optString("html_url", "");
                runOnUiThread(() -> {
                    String text = "Status: " + status + "\nTests: Not run.";
                    if (!runUrl.isEmpty()) text += "\nGitHub Actions: " + runUrl;
                    setJobStatus(text);
                    if ("review-ready".equals(status) && response.optBoolean("artifact_ready")) {
                        downloadPatch(base);
                    } else if ("failed".equals(status)) {
                        approveButton.setVisibility(View.GONE);
                        resultView.setText("Patch generation failed. Repository commands/tests were not run. Check the linked GitHub Actions logs; the runner makes no automatic retry.");
                        updateJobControls();
                    }
                    refreshButton.setEnabled(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    setJobStatus("Status check failed: " + safeMessage(error));
                    refreshButton.setEnabled(true);
                });
            }
        });
    }

    private void downloadPatch(String base) {
        if (jobId.equals(lastDownloadForJob) && patchResult != null) return;
        lastDownloadForJob = jobId;
        resultView.setText("Downloading temporary patch artifact…");
        io.execute(() -> {
            try {
                JSONObject resultInfo = requestJson(base + "/api/jobs/" + jobId + "/result", "GET", null, sessionToken, jobTicket, 20000).json;
                String downloadUrl = resultInfo.optString("download_url", "");
                if (downloadUrl.isEmpty()) throw new IllegalStateException("Coordinator did not return an artifact download link.");
                JSONObject result = downloadArtifact(downloadUrl, "agent-result.json");
                if (result.optInt("schema", -1) != 1 ||
                    !jobId.equals(result.optString("job_id", "")) ||
                    !"not-run".equals(result.optString("tests", ""))) {
                    throw new IllegalStateException("Patch artifact does not match this job or its execution policy.");
                }
                if ("review-ready".equals(result.optString("status"))) {
                    JSONArray changes = result.optJSONArray("changes");
                    if (changes == null || changes.length() < 1 || changes.length() > 12) {
                        throw new IllegalStateException("Patch artifact does not contain a valid proposed diff.");
                    }
                }
                runOnUiThread(() -> {
                    patchResult = result;
                    renderPatchResult(result);
                    updateJobControls();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    lastDownloadForJob = "";
                    resultView.setText("Could not download the patch artifact: " + safeMessage(error) + "\n\nArtifacts expire after 24 hours. Tests: Not run.");
                });
            }
        });
    }

    private JSONObject downloadArtifact(String urlValue, String expectedEntry) throws Exception {
        URL url = new URL(urlValue);
        if (!"https".equalsIgnoreCase(url.getProtocol())) throw new IllegalStateException("Artifact link must use HTTPS.");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(25000);
        connection.setRequestMethod("GET");
        try {
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new IllegalStateException("Artifact download failed (HTTP " + status + ").");
            byte[] zipBytes = readLimited(connection.getInputStream(), MAX_ARTIFACT_BYTES);
            java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zipBytes));
            try {
                java.util.zip.ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.isDirectory()) continue;
                    if (!expectedEntry.equals(entry.getName()) && !entry.getName().endsWith("/" + expectedEntry)) continue;
                    byte[] jsonBytes = readLimited(zip, 750 * 1024);
                    return new JSONObject(new String(jsonBytes, StandardCharsets.UTF_8));
                }
            } finally { zip.close(); }
            throw new IllegalStateException("The GitHub artifact did not contain agent-result.json.");
        } finally { connection.disconnect(); }
    }

    private void renderPatchResult(JSONObject result) {
        String status = result.optString("status", "unknown");
        if (!"review-ready".equals(status)) {
            setJobStatus("Patch status: " + status + "\nTests: Not run.");
            resultView.setText("No reviewable patch was produced.\n\n" + result.optString("error", "The runner did not produce a patch.") + "\n\nTests: Not run.");
            return;
        }
        StringBuilder text = new StringBuilder();
        text.append("SUMMARY\n").append(result.optString("summary", "Proposed patch")).append("\n\n");
        text.append("PLANNER\n").append(result.optString("plan", "No plan returned.")).append("\n\n");
        JSONObject review = result.optJSONObject("review");
        text.append("REVIEWER FEEDBACK\n");
        text.append(review == null ? "Reviewer feedback unavailable." : review.optString("summary", "No reviewer summary.")).append("\n");
        JSONArray findings = review == null ? null : review.optJSONArray("findings");
        if (findings != null) {
            for (int i = 0; i < findings.length(); i++) {
                JSONObject finding = findings.optJSONObject(i);
                if (finding == null) continue;
                text.append("- [").append(finding.optString("severity", "info").toUpperCase()).append("] ")
                    .append(finding.optString("title", ""));
                String file = finding.optString("file", "");
                if (!file.isEmpty()) text.append(" (" ).append(file).append(")");
                text.append(": ").append(finding.optString("details", "")).append("\n");
            }
        }
        text.append("\nPROPOSED DIFF\n");
        JSONArray changes = result.optJSONArray("changes");
        if (changes != null) {
            for (int i = 0; i < changes.length(); i++) {
                JSONObject change = changes.optJSONObject(i);
                if (change == null) continue;
                text.append("\n--- ").append(change.optString("action", "change").toUpperCase()).append(" ")
                    .append(change.optString("path", "unknown")).append(" ---\n");
                text.append(change.optString("diff", "(diff unavailable)")).append("\n");
                if (text.length() >= MAX_VISIBLE_DIFF_CHARS) {
                    text.setLength(MAX_VISIBLE_DIFF_CHARS);
                    text.append("\n\n[Diff display truncated. The complete patch remains in the temporary GitHub artifact.]\n");
                    break;
                }
            }
        }
        text.append("\n\nTests: Not run. No repository commands, tests, builds, or package installation were executed.\n");
        text.append("\nApproving will create a separate draft pull request on a new branch. It will not merge anything.");
        resultView.setText(text.toString());
        setJobStatus("Patch and one reviewer pass are ready. Inspect the full diff and feedback before approving. Tests: Not run.");
        approveButton.setVisibility(View.VISIBLE);
        rejectButton.setVisibility(View.VISIBLE);
    }

    private void confirmApproval() {
        if (patchResult == null || !"review-ready".equals(patchResult.optString("status"))) {
            show("Download and review the complete patch before approval.");
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("Approve this patch?")
            .setMessage("This explicit approval will give a separate publisher a repository-scoped write token, create a new branch, and open a draft pull request. It will not merge. Tests were not run. Continue?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Approve & open draft PR", (dialog, which) -> approveJob())
            .show();
    }

    private void approveJob() {
        final String base;
        try { base = coordinatorUrl(); }
        catch (Exception error) { show(error.getMessage()); return; }
        JSONObject empty = new JSONObject();
        approveButton.setEnabled(false);
        io.execute(() -> {
            try {
                JSONObject response = requestJson(base + "/api/jobs/" + jobId + "/approve", "POST", empty, sessionToken, jobTicket, 25000).json;
                runOnUiThread(() -> {
                    setJobStatus(response.optString("message", "Approval accepted; publisher queued.") + "\nTests: Not run.");
                    resultView.setText(resultView.getText() + "\n\nApproval sent. No merge will occur. Use Check PR status after the publisher finishes.");
                    approveButton.setVisibility(View.GONE);
                    approveButton.setEnabled(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    setJobStatus("Approval failed: " + safeMessage(error));
                    approveButton.setEnabled(true);
                });
            }
        });
    }

    private void confirmReject() {
        new AlertDialog.Builder(this)
            .setTitle("Reject and delete patch?")
            .setMessage("This cancels a still-running patch job and deletes its result artifact when available. It does not push any branch.")
            .setNegativeButton("Keep reviewing", null)
            .setPositiveButton("Reject and delete", (dialog, which) -> rejectJob())
            .show();
    }

    private void rejectJob() {
        final String base;
        try { base = coordinatorUrl(); }
        catch (Exception error) { show(error.getMessage()); return; }
        io.execute(() -> {
            try {
                JSONObject response = requestJson(base + "/api/jobs/" + jobId + "/reject", "POST", new JSONObject(), sessionToken, jobTicket, 25000).json;
                runOnUiThread(() -> {
                    setJobStatus("Job rejected. Patch artifact deleted: " + response.optBoolean("artifact_deleted") + ".");
                    clearJob();
                });
            } catch (Exception error) { runOnUiThread(() -> setJobStatus("Could not reject job: " + safeMessage(error))); }
        });
    }

    private void clearJob() {
        jobId = "";
        jobTicket = "";
        patchResult = null;
        latestPublication = null;
        lastDownloadForJob = "";
        securePrefs.edit().remove("job_id").remove("job_ticket").apply();
        resultView.setText("Diff and reviewer feedback will appear here when the patch is ready.");
        updateJobControls();
    }

    private void checkPublication() {
        if (jobId.isEmpty() || jobTicket.isEmpty()) { show("There is no approved job to check."); return; }
        final String base;
        try { base = coordinatorUrl(); }
        catch (Exception error) { show(error.getMessage()); return; }
        publicationButton.setEnabled(false);
        io.execute(() -> {
            try {
                JSONObject response = requestJson(base + "/api/jobs/" + jobId + "/publication", "GET", null, sessionToken, jobTicket, 20000).json;
                String download = response.optString("download_url", "");
                JSONObject publication = download.isEmpty() ? response : downloadArtifact(download, "publication.json");
                runOnUiThread(() -> {
                    latestPublication = publication;
                    String status = publication.optString("status", response.optString("status", "unknown"));
                    String message;
                    if ("pull-request-opened".equals(status)) {
                        message = "Draft PR created: " + publication.optString("pull_request_url", "(URL unavailable)") + "\nNo merge occurred. Tests: Not run.";
                        resultView.setText(resultView.getText() + "\n\nPUBLICATION\n" + message);
                    } else if ("failed".equals(status)) {
                        message = "Publisher failed: " + publication.optString("error", "Check the linked GitHub Actions workflow.");
                    } else {
                        message = "Publisher status: " + status + ". Refresh again after its GitHub Actions run finishes.";
                    }
                    setJobStatus(message);
                    publicationButton.setEnabled(true);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    setJobStatus("Could not check publication: " + safeMessage(error));
                    publicationButton.setEnabled(true);
                });
            }
        });
    }

    private void updateJobControls() {
        if (refreshButton != null) refreshButton.setEnabled(!jobId.isEmpty() && !jobTicket.isEmpty());
        if (publicationButton != null) publicationButton.setEnabled(!jobId.isEmpty() && !jobTicket.isEmpty());
        if (startButton != null) startButton.setEnabled(jobsEnabled && !sessionToken.isEmpty());
        boolean ready = patchResult != null && "review-ready".equals(patchResult.optString("status"));
        if (approveButton != null && !ready) approveButton.setVisibility(View.GONE);
        if (rejectButton != null && !ready) rejectButton.setVisibility(View.GONE);
    }

    private Response requestJson(String url, String method, JSONObject body, String session, String ticket, int timeout) throws Exception {
        URL parsed = new URL(url);
        if (!"https".equalsIgnoreCase(parsed.getProtocol())) throw new IllegalArgumentException("Coordinator requests must use HTTPS.");
        HttpURLConnection connection = (HttpURLConnection) parsed.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(timeout);
        connection.setReadTimeout(timeout);
        connection.setRequestMethod(method);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Cache-Control", "no-store");
        if (session != null && !session.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + session);
        if (ticket != null && !ticket.isEmpty()) connection.setRequestProperty("X-Agent-Job-Ticket", ticket);
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            OutputStream out = connection.getOutputStream();
            try { out.write(bytes); } finally { out.close(); }
        }
        try {
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            byte[] data = input == null ? new byte[0] : readLimited(input, 1024 * 1024);
            if (input != null) input.close();
            JSONObject json;
            try { json = data.length == 0 ? new JSONObject() : new JSONObject(new String(data, StandardCharsets.UTF_8)); }
            catch (JSONException error) { throw new IllegalStateException("Coordinator returned invalid JSON."); }
            if (status < 200 || status >= 300) {
                throw new ApiException(status, json);
            }
            return new Response(status, json);
        } finally { connection.disconnect(); }
    }

    private byte[] readLimited(InputStream input, int maximum) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > maximum) throw new IllegalStateException("Response exceeds the configured size limit.");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static final class ApiException extends Exception {
        final int status;
        final JSONObject body;
        ApiException(int status, JSONObject body) {
            super(body.optString("error", "Coordinator request failed (HTTP " + status + ")."));
            this.status = status;
            this.body = body;
        }
    }

    private static final class Response {
        final int status;
        final JSONObject json;
        Response(int status, JSONObject json) { this.status = status; this.json = json; }
    }

    private void setConnectionStatus(String value, int color) {
        if (connectionStatus == null) return;
        connectionStatus.setText(value);
        connectionStatus.setTextColor(color);
    }

    private void setJobStatus(String value) {
        if (jobStatus != null) jobStatus.setText(value);
    }

    private void show(String message) {
        new AlertDialog.Builder(this).setMessage(message == null ? "Request failed." : message)
            .setPositiveButton("OK", null).show();
    }

    private String safeMessage(Exception error) {
        String value = error == null ? "Request failed." : error.getMessage();
        if (value == null || value.trim().isEmpty()) return "Request failed.";
        return value.length() > 600 ? value.substring(0, 600) : value;
    }

    private void section(LinearLayout parent, String title) {
        TextView view = label(title, 15, CYAN, true);
        view.setPadding(0, dp(18), 0, dp(6));
        parent.addView(view);
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private EditText edit(String hint, int lines) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setHintTextColor(Color.rgb(145, 160, 178));
        input.setTextColor(Color.WHITE);
        input.setTextSize(14);
        input.setMinLines(lines);
        input.setPadding(dp(12), dp(9), dp(12), dp(9));
        input.setBackground(rounded(PANEL, 8, Color.rgb(55, 76, 98)));
        return input;
    }

    private Spinner spinner() {
        Spinner spinner = new Spinner(this);
        spinner.setBackground(rounded(PANEL, 8, Color.rgb(55, 76, 98)));
        return spinner;
    }

    private Button button(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setBackground(rounded(Color.rgb(0, 100, 116), 9, Color.rgb(0, 165, 180)));
        return button;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable rounded(int fill, int radius, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private void saveSecret(String name, String value) throws Exception {
        SecretKey key = secretKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        String stored = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "." +
            Base64.encodeToString(encrypted, Base64.NO_WRAP);
        securePrefs.edit().putString(name, stored).apply();
    }

    private String readSecret(String name) {
        String value = securePrefs.getString(name, "");
        if (value.isEmpty()) return "";
        try {
            String[] parts = value.split("\\.", 2);
            if (parts.length != 2) return "";
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] encrypted = Base64.decode(parts[1], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (Exception error) {
            securePrefs.edit().remove(name).apply();
            return "";
        }
    }

    private SecretKey secretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            return ((SecretKey) keyStore.getKey(KEY_ALIAS, null));
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build());
        return generator.generateKey();
    }
}
