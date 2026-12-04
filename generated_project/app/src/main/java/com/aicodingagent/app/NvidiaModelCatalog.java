package com.aicodingagent.app;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Shared NVIDIA model IDs and the request options used by Omni AI. */
final class NvidiaModelCatalog {
    static final String API_BASE =
        "https://integrate.api.nvidia.com/v1";
    static final String CHAT_COMPLETIONS_ENDPOINT =
        API_BASE + "/chat/completions";

    static final String NEMOTRON_3_ULTRA =
        "nvidia/nemotron-3-ultra-550b-a55b";
    static final String NEMOTRON_3_5_BOLT_E4B =
        "nvidia/nemotron-3.5-bolt-e4b";
    static final String KIMI_K3_1_PRO =
        "moonshotai/kimi-k3.1-pro";
    static final String POOLSIDE_LAGUNA_XS_2_1 =
        "poolside/laguna-xs-2.1";
    static final String MINIMAX_M3_1_FLASH =
        "minimaxai/minimax-m3.1-flash";

    private NvidiaModelCatalog() {}

    /**
     * Returns known model IDs as suggestions. NVIDIA account access and
     * pricing still need to be verified by the user.
     */
    static List<String> knownModelIds() {
        ArrayList<String> ids = new ArrayList<>();
        ids.add(NEMOTRON_3_ULTRA);
        ids.add(NEMOTRON_3_5_BOLT_E4B);
        ids.add(KIMI_K3_1_PRO);
        ids.add(POOLSIDE_LAGUNA_XS_2_1);
        ids.add(MINIMAX_M3_1_FLASH);
        return ids;
    }

    static void appendKnownModelIds(List<String> modelIds) {
        if (modelIds == null) return;
        for (String id : knownModelIds()) {
            if (!modelIds.contains(id)) modelIds.add(id);
        }
    }

    static String displayName(String modelId) {
        if (NEMOTRON_3_ULTRA.equals(modelId)) return "Nemotron 3 Ultra";
        if (NEMOTRON_3_5_BOLT_E4B.equals(modelId)) return "Nemotron 3.5 Bolt E4B";
        if (KIMI_K3_1_PRO.equals(modelId)) return "Kimi K3.1 Pro";
        if (POOLSIDE_LAGUNA_XS_2_1.equals(modelId)) return "Poolside Laguna XS 2.1";
        if (MINIMAX_M3_1_FLASH.equals(modelId)) return "MiniMax M3.1 Flash";
        return modelId == null || modelId.trim().isEmpty()
            ? "NVIDIA model"
            : modelId;
    }

    /** Adds only options shown for the selected model in NVIDIA's examples. */
    static void applyRequestOptions(
        JSONObject body,
        String modelId,
        int maxTokens
    ) throws JSONException {
        if (body == null || modelId == null) return;

        if (NEMOTRON_3_ULTRA.equals(modelId)) {
            body.put("reasoning_effort", "high");
            body.put(
                "reasoning_budget",
                Math.min(16384, Math.max(256, maxTokens / 2))
            );
            body.put(
                "chat_template_kwargs",
                new JSONObject().put("force_nonempty_content", true)
            );
        } else if (NEMOTRON_3_5_BOLT_E4B.equals(modelId)) {
            body.put("top_p", 0.95);
            body.put("seed", 42);
            body.put(
                "chat_template_kwargs",
                new JSONObject().put("enable_thinking", true)
            );
            body.put("skip_special_tokens", false);
            // Tool execution is intentionally not enabled: this chat client
            // does not yet expose a tool registry or function executor.
        } else if (KIMI_K3_1_PRO.equals(modelId)) {
            body.put("seed", 0);
            body.put("reasoning_effort", "low");
        } else if (POOLSIDE_LAGUNA_XS_2_1.equals(modelId)) {
            body.put("top_p", 0.95);
        } else if (MINIMAX_M3_1_FLASH.equals(modelId)) {
            body.put("seed", 0);
            body.put("top_p", 0.95);
        }
    }
}
