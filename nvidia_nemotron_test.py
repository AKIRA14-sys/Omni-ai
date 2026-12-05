
#!/usr/bin/env python3
"""Adds a dedicated NVIDIA Nemotron streaming test to the existing Java app."""

from pathlib import Path

ROOT = Path(__file__).resolve().parent
JAVA = ROOT / (
    "generated_project/app/src/main/java/"
    "com/aicodingagent/app/MainActivity.java"
)

MARKER = "OMNI_NEMOTRON_STREAM_TEST_V1"
CURRENT_MARKER = "OMNI_NVIDIA_MODEL_STREAM_TEST_V2"


def replace_once(source, old, new, label):
    count = source.count(old)
    if count != 1:
        raise RuntimeError(
            f"Safe update stopped at {label}: "
            f"expected one match, found {count}"
        )
    return source.replace(old, new, 1)


def main():
    if not JAVA.is_file():
        raise RuntimeError(
            "MainActivity.java not found. "
            "Run the existing project generation first."
        )

    source = JAVA.read_text(encoding="utf-8")

    if CURRENT_MARKER in source:
        print("NVIDIA model streaming test is already installed.")
        return

    if MARKER in source:
        print("Nemotron streaming test is already installed.")
        return

    source = replace_once(
        source,
        "    private TextView status, output, currentFileLabel, projectLabel;",
        "    private TextView status, output, currentFileLabel, projectLabel;\n"
        "    // " + MARKER + "\n"
        "    private EditText nemotronPrompt;\n"
        "    private TextView nemotronOutput;\n"
        "    private Button nemotronButton;",
        "Nemotron test fields"
    )

    ui = '''
        section("NVIDIA NEMOTRON — CONNECTION TEST");

        page.addView(text(
            "Testing nvidia/nemotron-3-ultra-550b-a55b. "
            + "The response appears as the model generates it.",
            12
        ));

        nemotronPrompt = edit(
            "Ask Nemotron a question or give it a coding task...", 4);
        page.addView(nemotronPrompt);

        nemotronButton = button("Test Nemotron (Streaming)");
        page.addView(nemotronButton);
        nemotronButton.setOnClickListener(v ->
            testNemotronStreaming(nemotronPrompt.getText().toString()));

        nemotronOutput = text(
            "Nemotron's streaming response will appear here.", 13);
        nemotronOutput.setTextIsSelectable(true);
        page.addView(nemotronOutput);

'''

    source = replace_once(
        source,
        '        section("OMNI AI TEAM CHAT");',
        ui + '        section("OMNI AI TEAM CHAT");',
        "Nemotron test interface"
    )

    method = r'''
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

                // IMPORTANT:
                // The Python SDK's extra_body is only a client-side helper.
                // For direct Java HTTP requests, send this parameter at
                // the top level of the JSON request body.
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
                    "Authorization", "Bearer " + key);

                connection.setRequestProperty(
                    "Content-Type", "application/json");

                connection.setRequestProperty(
                    "Accept", "text/event-stream");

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
                            StandardCharsets.UTF_8))) {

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

                        // Display answer text only.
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
                    show("Nemotron finished responding."));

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

'''

    source = replace_once(
        source,
        "    private JSONObject requestJson(String address, String key, JSONObject body)",
        method + "    private JSONObject requestJson(String address, String key, JSONObject body)",
        "Nemotron streaming method"
    )

    JAVA.write_text(source, encoding="utf-8")

    gradle = ROOT / "generated_project/app/build.gradle"

    if gradle.is_file():
        gradle_text = gradle.read_text(encoding="utf-8")
        gradle_text = gradle_text.replace(
            "versionCode 4", "versionCode 5"
        )
        gradle_text = gradle_text.replace(
            "versionName '1.3'", "versionName '1.4'"
        )
        gradle.write_text(gradle_text, encoding="utf-8")

    print("Nemotron streaming test installed.")
    print("Model: nvidia/nemotron-3-ultra-550b-a55b")
    print("API key is read from encrypted app settings.")
    print("Existing workspace and AI team features are preserved.")


if __name__ == "__main__":
    main()
