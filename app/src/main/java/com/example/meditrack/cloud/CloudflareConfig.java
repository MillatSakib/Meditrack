package com.example.meditrack.cloud;

import com.example.meditrack.BuildConfig;

/**
 * Cloudflare Workers AI configuration for MediTrack AI Talking Health Agent.
 * Credentials are loaded at build time from the local `.env` file via {@link BuildConfig},
 * or can be overridden at runtime from the AI Settings dialog inside the app.
 */
public final class CloudflareConfig {

    public static final String DEFAULT_ACCOUNT_ID = BuildConfig.CLOUDFLARE_ACCOUNT_ID;
    public static final String DEFAULT_API_TOKEN = BuildConfig.CLOUDFLARE_API_TOKEN;

    public static final String MODEL_ID = "@cf/google/gemma-4-26b-a4b-it";
    public static final String CHAT_COMPLETIONS_URL_TEMPLATE =
            "https://api.cloudflare.com/client/v4/accounts/%s/ai/v1/chat/completions";

    private CloudflareConfig() {
    }

    public static String buildChatCompletionsUrl(String accountId) {
        return String.format(CHAT_COMPLETIONS_URL_TEMPLATE, accountId != null ? accountId.trim() : "");
    }
}
