# Omni AI

Omni AI is an Android coding assistant with a chat interface, a private on-device project workspace, an optional NVIDIA API connection, and an opt-in patch-only Agent Mode. It supports project-file attachments, encrypted conversation history, an encrypted generation queue, retry/stop controls, and diff-reviewed workspace edits. The Android app is in `generated_project/`; `generate_project.py` and `nvidia_nemotron_test.py` are incremental source-update scripts, not a clean-room project generator or test runner.

## Build

Requirements:

- JDK 17
- Android SDK platform 35 and build-tools 35.0.0

From the repository root:

```sh
cd generated_project
./gradlew --no-daemon assembleDebug
```

The debug APK is written to `generated_project/app/build/outputs/apk/debug/app-debug.apk`.

## Run checks

```sh
python3 -m py_compile generate_project.py nvidia_nemotron_test.py
python3 -m unittest discover -s tests -v
npm test
```

The GitHub Actions workflow also builds the debug APK on pushes to `main` and pull requests, and supports a manual build or generation operation.

## NVIDIA API key and data

The NVIDIA API key is encrypted with Android Keystore and stored in app-private preferences. Chat prompts—and any project files explicitly attached to a prompt—are sent to NVIDIA's API when submitted. Chat history, temporary generation checkpoints, and up to three queued requests are encrypted at rest with Android Keystore. Turning off saved chat history erases saved conversations and transient generation state after pending requests are stopped or cancelled. Android backup is disabled; deleting the app removes its app-private workspace and local history.

Do not commit API keys or other credentials. Omni AI uses NVIDIA's OpenAI-compatible `https://integrate.api.nvidia.com/v1/chat/completions` endpoint. Built-in model suggestions are:

- `nvidia/nemotron-3-ultra-550b-a55b` (default)
- `nvidia/nemotron-3.5-bolt-e4b`
- `moonshotai/kimi-k3.1-pro`
- `poolside/laguna-xs-2.1`
- `minimaxai/minimax-m3.1-flash`

Choose one in Chat Settings; the workspace also has a streaming test selector and NVIDIA model discovery. The app adds the model-specific request options shown in NVIDIA's examples where applicable. A suggestion is not a guarantee that the model is enabled for your API key or currently free; check NVIDIA's catalog and account limits. The chat client currently sends text and selected text/code files only: the Kimi image URL example and function-tool execution are not wired into the app.

## Workspace and project files

Projects are kept under the app's private storage. Phone-file access uses Android's Storage Access Framework and only applies to user-selected locations. Imported files are limited to 1 MB. Review AI-generated changes before saving them.

## Agent Mode

The Android Agent Mode screen connects to an optional Vercel coordinator and GitHub App. It creates one planner/coder/reviewer pass in a private GitHub Actions runner, shows the proposed diff and reviewer feedback, and labels tests **Not run**. Private-code-to-NVIDIA consent is required for every run. A separate scoped publisher runs only after explicit in-app approval, creates a branch and draft pull request, and never auto-merges.

Agent Mode is **disabled by default and is not deployed/configured**. No production coordinator URL, GitHub App credentials, NVIDIA billing settings, or Vercel/GitHub hard spending limits are verified. Do not enable jobs until the Vercel and GitHub limits/overages and NVIDIA model pricing have been checked. Agent job/artifact retention is designed for 24 hours with GitHub Actions artifacts only; no database is used. See [docs/agent-mode.md](docs/agent-mode.md) for deployment prerequisites, security boundaries, retention, billing gates, and setup.
