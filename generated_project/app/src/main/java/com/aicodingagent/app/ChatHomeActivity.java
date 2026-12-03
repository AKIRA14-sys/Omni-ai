

package com.aicodingagent.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.UnderlineSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.*;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.*;

public class ChatHomeActivity extends Activity {

    private static final String SECURE_PREF = "omni_secure";
    private static final String CHAT_PREF = "omni_chat_data";
    private static final String GEN_PREF = "omni_generation";
    private static final String KEY_ALIAS = "omni_nvidia_key";

    private static final int CYAN = Color.rgb(0, 205, 220);
    private static final int BG = Color.rgb(8, 14, 25);
    private static final int PANEL = Color.rgb(17, 27, 43);
    private static final int USER_BUBBLE = Color.rgb(0, 76, 88);

    private LinearLayout root, messages, composerPanel;
    private ScrollView messageScroll;
    private EditText composer;
    private TextView titleView, statusView;

    private SharedPreferences chatPrefs, generationPrefs;
    private JSONArray conversations = new JSONArray();
    private JSONObject activeConversation;

    private String activeId = "";
    private boolean generationRunning = false;
    private boolean keyboardWasVisible = false;

    private BroadcastReceiver generationReceiver;
    private ViewTreeObserver.OnGlobalLayoutListener keyboardListener;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);

        chatPrefs = getSharedPreferences(CHAT_PREF, MODE_PRIVATE);
        generationPrefs = getSharedPreferences(GEN_PREF, MODE_PRIVATE);

        loadConversations();

        if (state != null) {
            activeId = state.getString("active_id", "");
        }

        if (activeId.isEmpty() || findConversation(activeId) == null) {
            if (conversations.length() > 0) {
                JSONObject first = conversations.optJSONObject(0);
                if (first != null) {
                    activeId = first.optString("id", "");
                }
            }
        }

        if (activeId.isEmpty()) {
            createConversation();
        }

        activeConversation = findConversation(activeId);

        // Keep resize enabled for older Android versions.
        getWindow().setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE |
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        );

        // Draw edge-to-edge on Android 11+ and handle keyboard insets ourselves.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        }

        buildInterface();
        installKeyboardHandling();
        requestNotificationPermissionIfNeeded();
        reconcileBackgroundResult();
        registerGenerationReceiver();
        renderMessages();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        out.putString("active_id", activeId);
        super.onSaveInstanceState(out);
    }

    @Override
    protected void onResume() {
        super.onResume();
        reconcileBackgroundResult();

        if (messages != null) {
            renderMessages();
        }
    }

    @Override
    protected void onDestroy() {
        if (generationReceiver != null) {
            try {
                unregisterReceiver(generationReceiver);
            } catch (Exception ignored) {}
        }

        if (root != null && keyboardListener != null) {
            root.getViewTreeObserver()
                .removeOnGlobalLayoutListener(keyboardListener);
        }

        super.onDestroy();
    }

    /*
     * KEYBOARD FIX
     *
     * Android 11+:
     * Read the actual IME inset and add bottom padding to the root.
     * This moves the composer above the keyboard.
     *
     * Older Android:
     * Use adjustResize and detect keyboard visibility.
     */
    private void installKeyboardHandling() {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {

            root.setOnApplyWindowInsetsListener((view, windowInsets) -> {

                android.graphics.Insets systemBars =
                    windowInsets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                    );

                android.graphics.Insets ime =
                    windowInsets.getInsets(
                        android.view.WindowInsets.Type.ime()
                    );

                boolean keyboardVisible =
                    windowInsets.isVisible(
                        android.view.WindowInsets.Type.ime()
                    );

                int bottomInset = Math.max(
                    systemBars.bottom,
                    ime.bottom
                );

                // Keep content clear of the status bar and keyboard.
                root.setPadding(
                    systemBars.left,
                    systemBars.top,
                    systemBars.right,
                    bottomInset
                );

                // Scroll to the newest message when the keyboard opens.
                if (keyboardVisible && !keyboardWasVisible) {
                    messageScroll.post(() ->
                        messageScroll.fullScroll(View.FOCUS_DOWN)
                    );
                }

                keyboardWasVisible = keyboardVisible;

                return windowInsets;
            });

            root.requestApplyInsets();

        } else {

            keyboardListener = () -> {

                if (root == null || messageScroll == null) {
                    return;
                }

                android.graphics.Rect visible =
                    new android.graphics.Rect();

                root.getWindowVisibleDisplayFrame(visible);

                int totalHeight = root.getRootView().getHeight();
                int hiddenHeight = totalHeight - visible.bottom;

                boolean keyboardVisible = hiddenHeight > dp(160);

                if (keyboardVisible && !keyboardWasVisible) {
                    messageScroll.post(() ->
                        messageScroll.fullScroll(View.FOCUS_DOWN)
                    );
                }

                keyboardWasVisible = keyboardVisible;
            };

            root.getViewTreeObserver()
                .addOnGlobalLayoutListener(keyboardListener);
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {

            requestPermissions(
                new String[]{Manifest.permission.POST_NOTIFICATIONS},
                7401
            );
        }
    }

    private void registerGenerationReceiver() {

        generationReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {

                if (intent == null ||
                    !activeId.equals(
                        intent.getStringExtra("conversation_id")
                    )) {
                    return;
                }

                reconcileBackgroundResult();
                renderMessages();
            }
        };

        IntentFilter filter =
            new IntentFilter(OmniGenerationService.ACTION_UPDATE);

        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                generationReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED
            );
        } else {
            registerReceiver(generationReceiver, filter);
        }
    }

    private void buildInterface() {

        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setFocusableInTouchMode(true);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(12), dp(8), dp(12), dp(8));
        top.setBackgroundColor(BG);

        Button history = smallButton("☰");
        history.setOnClickListener(v -> showHistory());
        top.addView(
            history,
            new LinearLayout.LayoutParams(dp(44), dp(44))
        );

        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setPadding(dp(10), 0, 0, 0);

        titleView = label("Omni AI", 18, Color.WHITE, true);
        brand.addView(titleView);
        brand.addView(label("Nemotron 3 Ultra", 11, CYAN, false));

        top.addView(
            brand,
            new LinearLayout.LayoutParams(0, -2, 1)
        );

        Button newChat = smallButton("+");
        newChat.setOnClickListener(v -> {
            createConversation();
            activeConversation = findConversation(activeId);
            renderMessages();
        });

        top.addView(
            newChat,
            new LinearLayout.LayoutParams(dp(44), dp(44))
        );

        Button settings = smallButton("⚙");
        settings.setOnClickListener(v -> showSettings());

        top.addView(
            settings,
            new LinearLayout.LayoutParams(dp(44), dp(44))
        );

        root.addView(top);

        View divider = new View(this);
        divider.setBackgroundColor(Color.rgb(37, 53, 70));

        root.addView(
            divider,
            new LinearLayout.LayoutParams(-1, dp(1))
        );

        messageScroll = new ScrollView(this);
        messageScroll.setFillViewport(true);
        messageScroll.setClipToPadding(false);
        messageScroll.setVerticalScrollBarEnabled(true);

        messages = new LinearLayout(this);
        messages.setOrientation(LinearLayout.VERTICAL);
        messages.setPadding(dp(14), dp(16), dp(14), dp(22));

        messageScroll.addView(
            messages,
            new ScrollView.LayoutParams(-1, -2)
        );

        root.addView(
            messageScroll,
            new LinearLayout.LayoutParams(-1, 0, 1)
        );

        statusView = label("Ready", 11, Color.LTGRAY, false);
        statusView.setPadding(dp(16), dp(4), dp(16), dp(4));
        root.addView(statusView);

        composerPanel = new LinearLayout(this);
        composerPanel.setOrientation(LinearLayout.VERTICAL);
        composerPanel.setPadding(dp(12), dp(8), dp(12), dp(10));
        composerPanel.setBackgroundColor(BG);

        LinearLayout inputCard = new LinearLayout(this);
        inputCard.setGravity(Gravity.BOTTOM | Gravity.CENTER_VERTICAL);
        inputCard.setPadding(dp(10), dp(5), dp(6), dp(5));
        inputCard.setBackground(
            rounded(PANEL, 24, Color.rgb(50, 68, 87))
        );

        composer = new EditText(this);
        composer.setTextColor(Color.WHITE);
        composer.setHintTextColor(Color.rgb(155, 169, 185));
        composer.setHint("Message Omni AI...");
        composer.setTextSize(15);
        composer.setMinLines(1);
        composer.setMaxLines(6);

        composer.setInputType(
            InputType.TYPE_CLASS_TEXT |
            InputType.TYPE_TEXT_FLAG_MULTI_LINE |
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        );

        composer.setPadding(dp(8), dp(8), dp(8), dp(8));
        composer.setBackgroundColor(Color.TRANSPARENT);
        composer.setGravity(Gravity.CENTER_VERTICAL);

        composer.setImeOptions(
            android.view.inputmethod.EditorInfo.IME_ACTION_NONE
        );

        inputCard.addView(
            composer,
            new LinearLayout.LayoutParams(0, -2, 1)
        );

        Button send = smallButton("↑");
        send.setTextColor(Color.BLACK);
        send.setBackground(rounded(CYAN, 22, CYAN));
        send.setOnClickListener(v -> sendMessage());

        inputCard.addView(
            send,
            new LinearLayout.LayoutParams(dp(44), dp(44))
        );

        composerPanel.addView(inputCard);

        LinearLayout bottomActions = new LinearLayout(this);
        bottomActions.setGravity(Gravity.CENTER_VERTICAL);

        Button workspace = smallButton("⌘  Coding workspace");
        workspace.setTextSize(12);
        workspace.setOnClickListener(v -> openWorkspace());
        bottomActions.addView(workspace);

        bottomActions.addView(
            label(
                "  Your NVIDIA key stays on this device",
                10,
                Color.GRAY,
                false
            )
        );

        composerPanel.addView(bottomActions);
        root.addView(composerPanel);

        setContentView(root);
    }

    private void renderMessages() {

        if (messages == null) return;

        messages.removeAllViews();

        activeConversation = findConversation(activeId);

        if (activeConversation == null) {
            createConversation();
            activeConversation = findConversation(activeId);
        }

        titleView.setText(
            activeConversation.optString("title", "New chat")
        );

        JSONArray list =
            activeConversation.optJSONArray("messages");

        if (list == null || list.length() == 0) {

            LinearLayout welcome = new LinearLayout(this);
            welcome.setOrientation(LinearLayout.VERTICAL);
            welcome.setGravity(Gravity.CENTER);
            welcome.setPadding(dp(18), dp(80), dp(18), dp(30));

            TextView mark = label("◈", 42, CYAN, true);
            mark.setGravity(Gravity.CENTER);
            welcome.addView(mark);

            TextView heading = label(
                "What can I help you build?",
                22,
                Color.WHITE,
                true
            );
            heading.setGravity(Gravity.CENTER);
            welcome.addView(heading);

            TextView sub = label(
                "Ask a question, write code, debug an error, or work on a project.",
                14,
                Color.LTGRAY,
                false
            );
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(dp(12), dp(8), dp(12), dp(12));
            welcome.addView(sub);

            messages.addView(welcome);

        } else {

            for (int i = 0; i < list.length(); i++) {

                JSONObject item = list.optJSONObject(i);
                if (item == null) continue;

                addMessageView(
                    item.optString("role", "assistant"),
                    item.optString("content", "")
                );
            }
        }

        messageScroll.post(() ->
            messageScroll.fullScroll(View.FOCUS_DOWN)
        );

        String state =
            generationPrefs.getString("status_" + activeId, "");

        generationRunning = "running".equals(state);

        statusView.setText(
            generationRunning
                ? "Generating in background…"
                : "Ready"
        );
    }

    private void addMessageView(String role, String content) {

        boolean user = "user".equals(role);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(user ? Gravity.END : Gravity.START);
        outer.setPadding(0, dp(7), 0, dp(7));

        TextView who = label(
            user ? "You" : "OMNI AI",
            11,
            user ? CYAN : Color.LTGRAY,
            true
        );

        who.setPadding(dp(4), 0, dp(4), dp(5));
        outer.addView(who);

        LinearLayout bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(13), dp(10), dp(13), dp(10));

        bubble.setBackground(
            rounded(
                user ? USER_BUBBLE : PANEL,
                16,
                user ? USER_BUBBLE : Color.rgb(38, 53, 70)
            )
        );

        int maxBubbleWidth = (int)(
            getResources().getDisplayMetrics().widthPixels * 0.91f
        );

        outer.addView(
            bubble,
            new LinearLayout.LayoutParams(maxBubbleWidth, -2)
        );

        if (user) {

            TextView body = label(content, 15, Color.WHITE, false);
            body.setTextIsSelectable(true);
            body.setLineSpacing(dp(2), 1.05f);
            bubble.addView(body);

        } else {
            renderAssistantContent(bubble, content);
        }

        messages.addView(
            outer,
            new LinearLayout.LayoutParams(-1, -2)
        );
    }

    private void renderAssistantContent(
        LinearLayout target,
        String text
    ) {

        if (text == null) text = "";

        String[] lines = text.split("\\n", -1);

        StringBuilder prose = new StringBuilder();
        StringBuilder code = null;
        String language = "";

        for (String line : lines) {

            if (line.trim().startsWith("```")) {

                if (code == null) {

                    if (prose.length() > 0) {
                        addProse(target, prose.toString().trim());
                        prose.setLength(0);
                    }

                    code = new StringBuilder();
                    language = line.trim().substring(3).trim();

                } else {

                    addCodeBlock(target, code.toString(), language);
                    code = null;
                    language = "";
                }

            } else if (code != null) {

                if (code.length() > 0) code.append('\n');
                code.append(line);

            } else {

                if (prose.length() > 0) prose.append('\n');
                prose.append(line);
            }
        }

        if (code != null) {
            addCodeBlock(target, code.toString(), language);
        }

        if (prose.length() > 0) {
            addProse(target, prose.toString().trim());
        }

        if (text.trim().isEmpty()) {
            target.addView(
                label("Thinking…", 14, Color.LTGRAY, false)
            );
        }
    }

    private void addProse(LinearLayout target, String text) {

        if (text == null || text.trim().isEmpty()) return;

        String[] lines = text.split("\\n", -1);

        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);

        for (String original : lines) {

            String line = original.trim();

            if (line.isEmpty()) {
                group.addView(
                    label("", 6, Color.WHITE, false)
                );
                continue;
            }

            if (line.matches("^([-*_])\\1\\1+\\s*$")) {

                View rule = new View(this);
                rule.setBackgroundColor(Color.rgb(70, 91, 111));

                LinearLayout.LayoutParams ruleParams =
                    new LinearLayout.LayoutParams(-1, dp(1));

                ruleParams.topMargin = dp(7);
                ruleParams.bottomMargin = dp(7);

                group.addView(rule, ruleParams);
                continue;
            }

            int headingLevel = 0;

            while (headingLevel < line.length() &&
                   headingLevel < 6 &&
                   line.charAt(headingLevel) == '#') {
                headingLevel++;
            }

            if (headingLevel > 0 &&
                headingLevel < line.length() &&
                Character.isWhitespace(line.charAt(headingLevel))) {

                line = line.substring(headingLevel).trim();

                TextView heading = new TextView(this);
                heading.setText(markdownSpans(line));
                heading.setTextColor(Color.WHITE);

                heading.setTextSize(
                    headingLevel == 1 ? 21 :
                    headingLevel == 2 ? 19 :
                    headingLevel == 3 ? 17 : 16
                );

                heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                heading.setPadding(0, dp(5), 0, dp(5));
                heading.setTextIsSelectable(true);

                group.addView(heading);
                continue;
            }

            boolean bullet =
                line.startsWith("- ") ||
                line.startsWith("* ") ||
                line.startsWith("+ ");

            boolean numbered =
                line.matches("^\\d+[.)]\\s+.*");

            if (bullet || numbered) {

                String item = bullet
                    ? line.substring(2).trim()
                    : line.replaceFirst("^\\d+[.)]\\s+", "");

                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.TOP);
                row.setPadding(dp(3), dp(2), 0, dp(2));

                TextView marker = label(
                    bullet
                        ? "•"
                        : line.substring(0, line.indexOf(' ')),
                    15,
                    CYAN,
                    true
                );

                marker.setMinWidth(dp(24));
                row.addView(marker);

                TextView body = new TextView(this);
                body.setText(markdownSpans(item));
                body.setTextColor(Color.rgb(235, 241, 247));
                body.setTextSize(15);
                body.setTextIsSelectable(true);

                row.addView(
                    body,
                    new LinearLayout.LayoutParams(0, -2, 1)
                );

                group.addView(row);
                continue;
            }

            TextView body = new TextView(this);
            body.setText(markdownSpans(line));
            body.setTextColor(Color.rgb(235, 241, 247));
            body.setTextSize(15);
            body.setLineSpacing(dp(2), 1.08f);
            body.setTextIsSelectable(true);

            group.addView(body);
        }

        target.addView(group);
    }

    private SpannableString markdownSpans(String source) {

        SpannableString out = new SpannableString(source);

        applyMarkdownPattern(
            out,
            "`([^`]+)`",
            1,
            new BackgroundColorSpan(Color.rgb(35, 48, 64)),
            new ForegroundColorSpan(CYAN)
        );

        applyMarkdownPattern(
            out,
            "\\*\\*(.+?)\\*\\*",
            1,
            new StyleSpan(Typeface.BOLD)
        );

        applyMarkdownPattern(
            out,
            "__(.+?)__",
            1,
            new StyleSpan(Typeface.BOLD)
        );

        applyMarkdownPattern(
            out,
            "(?<!\\*)\\*([^*]+)\\*(?!\\*)",
            1,
            new StyleSpan(Typeface.ITALIC)
        );

        applyMarkdownPattern(
            out,
            "(?<!_)_([^_]+)_(?!_)",
            1,
            new StyleSpan(Typeface.ITALIC)
        );

        applyMarkdownPattern(
            out,
            "~~(.+?)~~",
            1,
            new android.text.style.StrikethroughSpan()
        );

        return out;
    }

    private void applyMarkdownPattern(
        SpannableString text,
        String regex,
        int group,
        Object... spans
    ) {

        java.util.regex.Matcher matcher =
            java.util.regex.Pattern.compile(regex).matcher(text);

        while (matcher.find()) {

            int start = matcher.start(group);
            int end = matcher.end(group);

            if (start < end) {

                for (Object span : spans) {

                    text.setSpan(
                        span instanceof android.text.style.CharacterStyle
                            ? cloneSpan(span)
                            : span,
                        start,
                        end,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    );
                }
            }

            text.setSpan(
                new ForegroundColorSpan(Color.TRANSPARENT),
                matcher.start(),
                start,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            );

            text.setSpan(
                new ForegroundColorSpan(Color.TRANSPARENT),
                end,
                matcher.end(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            );
        }
    }

    private Object cloneSpan(Object span) {

        if (span instanceof ForegroundColorSpan) {
            return new ForegroundColorSpan(
                ((ForegroundColorSpan) span).getForegroundColor()
            );
        }

        if (span instanceof BackgroundColorSpan) {
            return new BackgroundColorSpan(
                ((BackgroundColorSpan) span).getBackgroundColor()
            );
        }

        if (span instanceof StyleSpan) {
            return new StyleSpan(
                ((StyleSpan) span).getStyle()
            );
        }

        if (span instanceof UnderlineSpan) {
            return new UnderlineSpan();
        }

        if (span instanceof android.text.style.StrikethroughSpan) {
            return new android.text.style.StrikethroughSpan();
        }

        return span;
    }

    private void addCodeBlock(
        LinearLayout target,
        String source,
        String language
    ) {

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(9), dp(7), dp(9), dp(9));

        card.setBackground(
            rounded(
                Color.rgb(5, 10, 18),
                12,
                Color.rgb(49, 69, 88)
            )
        );

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView lang = label(
            language.isEmpty()
                ? "CODE"
                : language.toUpperCase(Locale.US),
            10,
            CYAN,
            true
        );

        head.addView(
            lang,
            new LinearLayout.LayoutParams(0, -2, 1)
        );

        Button copy = smallButton("Copy code");
        copy.setTextSize(11);

        copy.setOnClickListener(v -> {

            android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);

            if (clipboard != null) {

                clipboard.setPrimaryClip(
                    ClipData.newPlainText("code", source)
                );

                Toast.makeText(
                    this,
                    "Code copied",
                    Toast.LENGTH_SHORT
                ).show();
            }
        });

        head.addView(copy);
        card.addView(head);

        HorizontalScrollView horizontal =
            new HorizontalScrollView(this);

        horizontal.setFillViewport(false);
        horizontal.setHorizontalScrollBarEnabled(true);

        TextView code = new TextView(this);
        code.setText(
            CodeSyntaxHighlighter.highlight(source, language)
        );

        code.setTextSize(12);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextIsSelectable(true);
        code.setPadding(dp(5), dp(10), dp(12), dp(8));
        code.setHorizontallyScrolling(true);

        horizontal.addView(
            code,
            new HorizontalScrollView.LayoutParams(-2, -2)
        );

        LinearLayout.LayoutParams codeParams =
            new LinearLayout.LayoutParams(-1, -2);

        codeParams.topMargin = dp(8);

        card.addView(horizontal, codeParams);

        LinearLayout.LayoutParams cardParams =
            new LinearLayout.LayoutParams(-1, -2);

        cardParams.topMargin = dp(9);

        target.addView(card, cardParams);
    }

    private void sendMessage() {

        String prompt = composer.getText().toString().trim();

        if (prompt.isEmpty()) return;

        if (generationRunning) {
            Toast.makeText(
                this,
                "Wait for the current response to finish.",
                Toast.LENGTH_SHORT
            ).show();
            return;
        }

        if (getEncryptedKey().isEmpty()) {
            showSettings();

            Toast.makeText(
                this,
                "Add your NVIDIA API key in Settings first.",
                Toast.LENGTH_LONG
            ).show();

            return;
        }

        JSONArray list =
            activeConversation.optJSONArray("messages");

        if (list == null) {
            list = new JSONArray();
        }

        list.put(
            putSafe(
                putSafe(new JSONObject(), "role", "user"),
                "content",
                prompt
            )
        );

        list.put(
            putSafe(
                putSafe(new JSONObject(), "role", "assistant"),
                "content",
                ""
            )
        );

        activeConversation = putMessages(activeConversation, list);

        if (list.length() == 2 &&
            "New chat".equals(
                activeConversation.optString("title")
            )) {

            activeConversation =
                putString(
                    activeConversation,
                    "title",
                    makeTitle(prompt)
                );
        }

        saveConversations();
        composer.setText("");

        ((InputMethodManager)
            getSystemService(INPUT_METHOD_SERVICE))
            .hideSoftInputFromWindow(
                composer.getWindowToken(),
                0
            );

        renderMessages();
        startGeneration(list);
    }

    private void startGeneration(JSONArray history) {

        Intent service =
            new Intent(this, OmniGenerationService.class);

        service.setAction(OmniGenerationService.ACTION_START);
        service.putExtra("conversation_id", activeId);

        JSONArray apiMessages = new JSONArray();

        apiMessages.put(
            putSafe(
                putSafe(new JSONObject(), "role", "system"),
                "content",
                "You are Omni AI, a helpful expert assistant with strong software engineering skills. " +
                "Use standard Markdown formatting naturally. Use #, ## and ### for headings; " +
                "**bold** and *italic* for emphasis; - for bullet lists; numbered lists when useful; " +
                "--- for horizontal separators; and fenced code blocks with the correct language label. " +
                "Keep code inside fenced code blocks. When asked for complete files, provide complete usable files. " +
                "Never claim you changed files on the device unless you actually did."
            )
        );

        for (int i = 0; i < history.length() - 1; i++) {

            JSONObject m = history.optJSONObject(i);
            if (m == null) continue;

            String role = m.optString("role", "");
            String content = m.optString("content", "");

            if (("user".equals(role) || "assistant".equals(role)) &&
                !content.isEmpty()) {

                apiMessages.put(
                    putSafe(
                        putSafe(new JSONObject(), "role", role),
                        "content",
                        content
                    )
                );
            }
        }

        service.putExtra("messages_json", apiMessages.toString());

        try {

            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(service);
            } else {
                startService(service);
            }

            generationRunning = true;

            generationPrefs.edit()
                .putString("status_" + activeId, "running")
                .apply();

            statusView.setText(
                "Generating… You can leave the app; generation will continue."
            );

        } catch (Exception e) {

            generationRunning = false;

            Toast.makeText(
                this,
                "Could not start background generation: " + e.getMessage(),
                Toast.LENGTH_LONG
            ).show();
        }
    }

    private void reconcileBackgroundResult() {

        if (activeId.isEmpty() || activeConversation == null) {
            return;
        }

        String state =
            generationPrefs.getString("status_" + activeId, "");

        String result =
            generationPrefs.getString("result_" + activeId, null);

        String partial =
            generationPrefs.getString("partial_" + activeId, null);

        JSONArray list =
            activeConversation.optJSONArray("messages");

        if (list == null || list.length() == 0) return;

        int last = list.length() - 1;

        JSONObject lastMessage = list.optJSONObject(last);

        if (lastMessage == null ||
            !"assistant".equals(
                lastMessage.optString("role")
            )) {
            return;
        }

        if (result != null &&
            !result.isEmpty() &&
            "complete".equals(state)) {

            lastMessage =
                putString(lastMessage, "content", result);

            list = replaceAt(list, last, lastMessage);

            activeConversation =
                putMessages(activeConversation, list);

            saveConversations();
            generationRunning = false;

        } else if (partial != null && "running".equals(state)) {

            lastMessage =
                putString(lastMessage, "content", partial);

            list = replaceAt(list, last, lastMessage);

            activeConversation =
                putMessages(activeConversation, list);

            generationRunning = true;

        } else if ("error".equals(state)) {

            String error = generationPrefs.getString(
                "error_" + activeId,
                "Generation failed."
            );

            lastMessage =
                putString(lastMessage, "content", error);

            list = replaceAt(list, last, lastMessage);

            activeConversation =
                putMessages(activeConversation, list);

            saveConversations();
            generationRunning = false;

        } else {

            generationRunning = "running".equals(state);
        }
    }

    private void showHistory() {

        if (conversations.length() == 0) {
            Toast.makeText(
                this,
                "No saved conversations yet.",
                Toast.LENGTH_SHORT
            ).show();
            return;
        }

        ArrayList<String> names = new ArrayList<>();
        ArrayList<String> ids = new ArrayList<>();

        for (int i = 0; i < conversations.length(); i++) {

            JSONObject c = conversations.optJSONObject(i);
            if (c == null) continue;

            ids.add(c.optString("id"));
            names.add(c.optString("title", "New chat"));
        }

        new AlertDialog.Builder(this)
            .setTitle("Conversation history")
            .setItems(
                names.toArray(new String[0]),
                (d, which) -> {

                    activeId = ids.get(which);
                    activeConversation = findConversation(activeId);

                    reconcileBackgroundResult();
                    renderMessages();
                    showConversationActions();
                }
            )
            .setPositiveButton("New chat", (d, w) -> {

                createConversation();
                activeConversation = findConversation(activeId);
                renderMessages();
            })
            .setNegativeButton("Close", null)
            .show();
    }

    private void showConversationActions() {

        String[] options = {
            "Rename conversation",
            "Delete conversation",
            "Cancel"
        };

        new AlertDialog.Builder(this)
            .setTitle("Manage conversation")
            .setItems(options, (d, which) -> {

                if (which == 0) {
                    renameConversation();
                } else if (which == 1) {
                    deleteConversation();
                }
            })
            .show();
    }

    private void renameConversation() {

        EditText input = new EditText(this);
        input.setText(activeConversation.optString("title", ""));

        new AlertDialog.Builder(this)
            .setTitle("Rename chat")
            .setView(input)
            .setPositiveButton("Save", (d, w) -> {

                String name = input.getText().toString().trim();

                if (!name.isEmpty()) {

                    activeConversation =
                        putString(activeConversation, "title", name);

                    replaceConversation(activeConversation);
                    saveConversations();
                    renderMessages();
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void deleteConversation() {

        if (generationRunning) {

            Toast.makeText(
                this,
                "Wait until this response finishes before deleting this chat.",
                Toast.LENGTH_LONG
            ).show();

            return;
        }

        JSONArray next = new JSONArray();

        for (int i = 0; i < conversations.length(); i++) {

            JSONObject c = conversations.optJSONObject(i);

            if (c != null &&
                !activeId.equals(c.optString("id"))) {
                next.put(c);
            }
        }

        conversations = next;

        generationPrefs.edit()
            .remove("status_" + activeId)
            .remove("partial_" + activeId)
            .remove("result_" + activeId)
            .remove("error_" + activeId)
            .apply();

        activeId = "";

        if (conversations.length() == 0) {
            createConversation();
        } else {
            activeId =
                conversations.optJSONObject(0).optString("id");
        }

        activeConversation = findConversation(activeId);

        saveConversations();
        renderMessages();
    }

    private void showSettings() {

        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(18), dp(8), dp(18), dp(8));
        box.setOrientation(LinearLayout.VERTICAL);

        box.addView(
            label(
                "NVIDIA API key (stored encrypted on this device)",
                13,
                Color.LTGRAY,
                false
            )
        );

        EditText key = new EditText(this);
        key.setSingleLine(true);

        key.setInputType(
            InputType.TYPE_CLASS_TEXT |
            InputType.TYPE_TEXT_VARIATION_PASSWORD
        );

        key.setHint(
            getEncryptedKey().isEmpty()
                ? "Paste NVIDIA API key"
                : "A key is already saved"
        );

        key.setTextColor(Color.WHITE);
        key.setHintTextColor(Color.GRAY);

        box.addView(key);

        new AlertDialog.Builder(this)
            .setTitle("Settings · NVIDIA Nemotron")
            .setView(box)
            .setPositiveButton("Save key", (d, w) -> {

                String value = key.getText().toString().trim();

                if (!value.isEmpty()) {

                    try {

                        saveEncryptedKey(value);

                        Toast.makeText(
                            this,
                            "NVIDIA key saved securely.",
                            Toast.LENGTH_SHORT
                        ).show();

                    } catch (Exception e) {

                        Toast.makeText(
                            this,
                            "Could not save key: " + e.getMessage(),
                            Toast.LENGTH_LONG
                        ).show();
                    }
                }
            })
            .setNeutralButton("Remove key", (d, w) -> {

                getSharedPreferences(SECURE_PREF, MODE_PRIVATE)
                    .edit()
                    .remove("key")
                    .apply();

                Toast.makeText(
                    this,
                    "NVIDIA key removed.",
                    Toast.LENGTH_SHORT
                ).show();
            })
            .setNegativeButton("Close", null)
            .show();
    }

    private void openWorkspace() {

        try {
            startActivity(
                new Intent(this, MainActivity.class)
            );

        } catch (Exception e) {

            Toast.makeText(
                this,
                "Workspace could not open: " + e.getMessage(),
                Toast.LENGTH_LONG
            ).show();
        }
    }

    private void loadConversations() {

        try {

            conversations = new JSONArray(
                chatPrefs.getString("conversations", "[]")
            );

        } catch (Exception e) {

            conversations = new JSONArray();
        }
    }

    private void saveConversations() {

        chatPrefs.edit()
            .putString("conversations", conversations.toString())
            .apply();
    }

    private void createConversation() {

        activeId = UUID.randomUUID().toString();
        activeConversation = new JSONObject();

        activeConversation =
            putString(activeConversation, "id", activeId);

        activeConversation =
            putString(activeConversation, "title", "New chat");

        activeConversation =
            putMessages(activeConversation, new JSONArray());

        activeConversation =
            putString(
                activeConversation,
                "updated",
                String.valueOf(System.currentTimeMillis())
            );

        conversations =
            prepend(conversations, activeConversation);

        saveConversations();
    }

    private JSONObject findConversation(String id) {

        for (int i = 0; i < conversations.length(); i++) {

            JSONObject c = conversations.optJSONObject(i);

            if (c != null && id.equals(c.optString("id"))) {
                return c;
            }
        }

        return null;
    }

    private void replaceConversation(JSONObject updated) {

        JSONArray next = new JSONArray();

        for (int i = 0; i < conversations.length(); i++) {

            JSONObject c = conversations.optJSONObject(i);

            if (c != null) {

                next.put(
                    updated.optString("id").equals(c.optString("id"))
                        ? updated
                        : c
                );
            }
        }

        conversations = next;
    }

    private JSONArray prepend(JSONArray array, JSONObject item) {

        JSONArray result = new JSONArray();
        result.put(item);

        for (int i = 0; i < array.length(); i++) {
            result.put(array.opt(i));
        }

        return result;
    }

    private JSONArray replaceAt(
        JSONArray array,
        int index,
        JSONObject value
    ) {

        JSONArray out = new JSONArray();

        for (int i = 0; i < array.length(); i++) {
            out.put(i == index ? value : array.opt(i));
        }

        return out;
    }

    private JSONObject putString(
        JSONObject obj,
        String key,
        String value
    ) {

        try {
            obj.put(key, value);
        } catch (Exception ignored) {}

        return obj;
    }

    private JSONObject putMessages(
        JSONObject obj,
        JSONArray value
    ) {

        try {
            obj.put("messages", value);
        } catch (Exception ignored) {}

        return obj;
    }

    private String makeTitle(String prompt) {

        String clean = prompt.replace('\n', ' ').trim();

        return clean.length() > 34
            ? clean.substring(0, 34) + "…"
            : clean;
    }

    private int dp(float value) {

        return (int)(
            value *
            getResources().getDisplayMetrics().density +
            0.5f
        );
    }

    private TextView label(
        String text,
        int size,
        int color,
        boolean bold
    ) {

        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);

        if (bold) {
            t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }

        return t;
    }

    private Button smallButton(String text) {

        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(6), 0, dp(6), 0);

        b.setBackground(
            rounded(PANEL, 14, Color.rgb(48, 67, 87))
        );

        return b;
    }

    private GradientDrawable rounded(
        int color,
        int radius,
        int stroke
    ) {

        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        d.setStroke(dp(1), stroke);

        return d;
    }

    private SecretKey getSecretKey() throws Exception {

        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);

        if (ks.containsAlias(KEY_ALIAS)) {
            return (SecretKey) ks.getKey(KEY_ALIAS, null);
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

    private String getEncryptedKey() {

        try {

            String stored = getSharedPreferences(
                SECURE_PREF,
                MODE_PRIVATE
            ).getString("key", "");

            if (stored.isEmpty()) return "";

            String[] parts = stored.split(":", 2);

            if (parts.length != 2) return "";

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

    private void saveEncryptedKey(String value) throws Exception {

        Cipher cipher =
            Cipher.getInstance("AES/GCM/NoPadding");

        cipher.init(
            Cipher.ENCRYPT_MODE,
            getSecretKey()
        );

        byte[] encrypted = cipher.doFinal(
            value.getBytes(StandardCharsets.UTF_8)
        );

        String stored =
            Base64.encodeToString(
                cipher.getIV(),
                Base64.NO_WRAP
            ) +
            ":" +
            Base64.encodeToString(
                encrypted,
                Base64.NO_WRAP
            );

        getSharedPreferences(SECURE_PREF, MODE_PRIVATE)
            .edit()
            .putString("key", stored)
            .apply();
    }

    private static JSONObject putSafe(
        JSONObject obj,
        String key,
        String value
    ) {

        try {
            obj.put(key, value);
        } catch (Exception ignored) {}

        return obj;
    }
}
