package com.example.meditrack.cloud;

import com.example.meditrack.BuildConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * MongoDB Atlas connection configuration for MediTrack.
 * Credentials are injected at build time from the gitignored `.env` file via {@link BuildConfig}.
 */
public final class MongoConfig {

    public static final String CONNECTION_URI = BuildConfig.MONGODB_URI;

    public static final String DATABASE_NAME =
            (BuildConfig.MONGODB_DATABASE != null && !BuildConfig.MONGODB_DATABASE.trim().isEmpty())
                    ? BuildConfig.MONGODB_DATABASE.trim()
                    : "meditrack";

    // Collections inside the MediTrack database
    public static final String COLLECTION_USERS = "users";
    public static final String COLLECTION_MEDICINES = "medicines";
    public static final String COLLECTION_PRESCRIPTIONS = "prescriptions";
    public static final String COLLECTION_DOSE_LOGS = "dose_logs";
    public static final String COLLECTION_VITALS = "vitals";
    public static final String COLLECTION_APPOINTMENTS = "appointments";
    public static final String COLLECTION_WATER_LOGS = "water_logs";
    public static final String COLLECTION_AI_CHAT_MESSAGES = "ai_chat_messages";
    public static final String COLLECTION_AI_SUMMARIES = "ai_conversation_summaries";

    // Optional fallback seed hosts configured via MONGODB_FALLBACK_HOSTS in `.env`
    public static final List<String> FALLBACK_SEED_HOSTS = parseHosts(BuildConfig.MONGODB_FALLBACK_HOSTS);

    public static final String DEFAULT_AUTH_SOURCE = "admin";

    private MongoConfig() {
    }

    private static List<String> parseHosts(String rawHosts) {
        if (rawHosts == null || rawHosts.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>();
        for (String h : rawHosts.split(",")) {
            String trimmed = h.trim();
            if (!trimmed.isEmpty()) {
                list.add(trimmed);
            }
        }
        return Collections.unmodifiableList(list);
    }
}
