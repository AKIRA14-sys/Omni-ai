import unittest
from pathlib import Path

import generate_project
import nvidia_nemotron_test

ROOT = Path(__file__).resolve().parents[1]


class SafePatchTests(unittest.TestCase):
    def test_generator_replace_once_requires_one_anchor(self):
        self.assertEqual(
            generate_project.replace_once("before anchor after", "anchor", "patched", "fixture"),
            "before patched after",
        )
        with self.assertRaises(RuntimeError):
            generate_project.replace_once("no match", "anchor", "patched", "fixture")
        with self.assertRaises(RuntimeError):
            generate_project.replace_once("anchor anchor", "anchor", "patched", "fixture")

    def test_nemotron_installer_replace_once_requires_one_anchor(self):
        self.assertEqual(
            nvidia_nemotron_test.replace_once("left right", "right", "done", "fixture"),
            "left done",
        )
        with self.assertRaises(RuntimeError):
            nvidia_nemotron_test.replace_once("missing", "right", "done", "fixture")
        with self.assertRaises(RuntimeError):
            nvidia_nemotron_test.replace_once("right right", "right", "done", "fixture")


class RepositoryContractTests(unittest.TestCase):
    def test_workflow_does_not_interpolate_branch_into_shell(self):
        workflow = (ROOT / ".github/workflows/build-android.yml").read_text()
        self.assertIn("TARGET_BRANCH: ${{ inputs.target_branch }}", workflow)
        self.assertIn('--base "$TARGET_BRANCH"', workflow)
        self.assertIn('git check-ref-format --branch "$TARGET_BRANCH"', workflow)
        self.assertNotIn('--base "${{ inputs.target_branch }}"', workflow)
        self.assertIn("permissions:\n  contents: read", workflow)
        self.assertIn("pull_request:", workflow)

    def test_manifest_disables_backup_and_cleartext(self):
        manifest = (ROOT / "generated_project/app/src/main/AndroidManifest.xml").read_text()
        self.assertIn('android:allowBackup="false"', manifest)
        self.assertIn('android:usesCleartextTraffic="false"', manifest)

    def test_agent_mode_is_opt_in_patch_only_and_requires_approval(self):
        agent_activity = (
            ROOT
            / "generated_project/app/src/main/java/com/aicodingagent/app/AgentModeActivity.java"
        ).read_text()
        home_activity = (
            ROOT
            / "generated_project/app/src/main/java/com/aicodingagent/app/ChatHomeActivity.java"
        ).read_text()
        manifest = (ROOT / "generated_project/app/src/main/AndroidManifest.xml").read_text()
        start_route = (ROOT / "api/jobs/start.js").read_text()
        publisher = (ROOT / "runner-template/coordinator/runner/publish-runner.mjs").read_text()
        patch_workflow = (ROOT / "runner-template/.github/workflows/agent-patch.yml").read_text()
        env_example = (ROOT / ".env.example").read_text()

        self.assertIn("For this run, I consent", agent_activity)
        self.assertIn("createCodeChallenge(verifier)", agent_activity)
        self.assertIn('"code_verifier"', agent_activity)
        self.assertIn('body.put("tests", false)', agent_activity)
        self.assertIn('body.put("execute_commands", false)', agent_activity)
        self.assertIn('new Intent(ChatHomeActivity.this, AgentModeActivity.class)', home_activity)
        self.assertIn('android:name=".AgentModeActivity"', manifest)
        self.assertIn('android:scheme="com.aicodingagent.app"', manifest)
        self.assertIn('process.env.AGENT_JOBS_ENABLED !== "true"', start_route)
        self.assertIn("AGENT_JOBS_ENABLED=false", env_example)
        self.assertIn("draft: true", publisher)
        self.assertIn("Tests: Not run", publisher)
        self.assertIn("retention-days: 1", patch_workflow)
        self.assertIn("actions/checkout", patch_workflow)
        self.assertIn("MAX_VISIBLE_DIFF_CHARS = 800000", agent_activity)
        self.assertNotIn("git clone", patch_workflow)

    def test_nvidia_catalog_registers_models_and_request_options(self):
        catalog = (
            ROOT
            / "generated_project/app/src/main/java/com/aicodingagent/app/NvidiaModelCatalog.java"
        ).read_text()
        chat_activity = (
            ROOT
            / "generated_project/app/src/main/java/com/aicodingagent/app/ChatHomeActivity.java"
        ).read_text()
        main_activity = (
            ROOT
            / "generated_project/app/src/main/java/com/aicodingagent/app/MainActivity.java"
        ).read_text()
        service = (
            ROOT
            / "generated_project/app/src/main/java/com/aicodingagent/app/OmniGenerationService.java"
        ).read_text()

        for model_id in (
            "nvidia/nemotron-3.5-bolt-e4b",
            "moonshotai/kimi-k3.1-pro",
            "poolside/laguna-xs-2.1",
            "minimaxai/minimax-m3.1-flash",
        ):
            self.assertIn(model_id, catalog)

        self.assertIn('"enable_thinking"', catalog)
        self.assertIn('"reasoning_effort", "low"', catalog)
        self.assertIn('"skip_special_tokens", false', catalog)
        self.assertIn("AutoCompleteTextView model", chat_activity)
        self.assertIn("modelTestSpinner", main_activity)
        self.assertIn("NvidiaModelCatalog.applyRequestOptions(", service)

    def test_expected_runtime_fixes_are_present(self):
        main_activity = (
            ROOT / "generated_project/app/src/main/java/com/aicodingagent/app/MainActivity.java"
        ).read_text()
        chat_activity = (
            ROOT / "generated_project/app/src/main/java/com/aicodingagent/app/ChatHomeActivity.java"
        ).read_text()
        service = (
            ROOT / "generated_project/app/src/main/java/com/aicodingagent/app/OmniGenerationService.java"
        ).read_text()

        self.assertIn("DocumentsContract.getTreeDocumentId(folderUri)", main_activity)
        self.assertIn("undoLastSavedChange()", main_activity)
        self.assertIn("buildUnifiedDiff(", main_activity)
        self.assertIn("restoreSavedProposal()", main_activity)
        self.assertIn("readHistoryTail(", main_activity)
        self.assertIn('"undo_after_sha256"', main_activity)
        self.assertIn("pendingAiAvailable", main_activity)
        self.assertIn("encryptChatHistory(", chat_activity)
        self.assertIn("chooseProjectAttachments()", chat_activity)
        self.assertIn('".omni-chat-history.txt".equals(childName)', chat_activity)
        self.assertIn('"stopped".equals(state)', chat_activity)
        self.assertIn("enqueueRequest(", service)
        self.assertIn('saveStateForConversation(id, "queued"', service)
        self.assertIn("encryptGenerationValue(", service)
        self.assertIn("decryptPrivateText(", service)
        self.assertIn("ACTION_CANCEL_QUEUED", chat_activity)
        self.assertIn('intent.getStringExtra("model_id")', service)
        self.assertIn("activeModel = model", service)
        self.assertIn('button("Reject AI Proposal")', main_activity)
        self.assertIn("rejectAiProposal()", main_activity)
        self.assertIn('"active_conversation_id"', service)
        self.assertIn('remove("active_conversation_id")', service)
        self.assertIn("progressFlushed", service)
        self.assertIn("lastAnyRunningRendered", chat_activity)


if __name__ == "__main__":
    unittest.main()
