package com.example.meditrack.util;

import android.content.Context;

import com.example.meditrack.DatabaseHelper;
import com.example.meditrack.cloud.CloudflareConfig;
import com.example.meditrack.cloud.NetworkUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dual-layer Attention-Weighted Medical Conversation Memory:
 * 1. Pinned High-Attention Clinical Facts (allergies, red-flag symptoms, abnormal vitals,
 *    chronic conditions, active medication changes, prescription findings) scored by clinical
 *    salience [0.0..1.0]. Facts with score >= 0.80 are permanently pinned so critical safety
 *    information is NEVER evicted as the conversation grows across 10s or 100s of turns.
 * 2. Rolling Full-Conversation Narrative Summary updated after every completed turn and synced
 *    to SQLite + MongoDB Atlas for seamless cross-device continuity.
 */
public final class AiMedicalMemoryEngine {

    public static final int MAX_RECENT_TURNS_IN_CONTEXT = 10;
    public static final int MAX_RECENT_MESSAGES_IN_CONTEXT = MAX_RECENT_TURNS_IN_CONTEXT * 2;
    public static final double PIN_ATTENTION_THRESHOLD = 0.80;
    private static final int MAX_TOTAL_FACT_SLOTS = 32;
    private static final int MAX_NARRATIVE_CHARS = 1600;

    public static final String CAT_ALLERGY = "allergy";
    public static final String CAT_RED_FLAG = "red_flag_symptom";
    public static final String CAT_VITAL_ALERT = "vital_alert";
    public static final String CAT_CONDITION = "condition";
    public static final String CAT_MEDICATION = "medication";
    public static final String CAT_PRESCRIPTION = "prescription_plan";
    public static final String CAT_DEMOGRAPHICS = "demographics";
    public static final String CAT_GENERAL = "general";

    public static class ClinicalFact {
        public final String fact;
        public final String category;
        public double attentionScore;
        public int mentionCount;
        public boolean pinned;
        public long updatedAt;

        public ClinicalFact(String fact, String category, double attentionScore,
                            int mentionCount, boolean pinned, long updatedAt) {
            this.fact = fact != null ? fact.trim() : "";
            this.category = category != null && !category.trim().isEmpty() ? category.trim() : CAT_GENERAL;
            this.attentionScore = clampScore(attentionScore);
            this.mentionCount = Math.max(1, mentionCount);
            this.pinned = pinned || isSafetyCriticalCategory(this.category) || this.attentionScore >= PIN_ATTENTION_THRESHOLD;
            this.updatedAt = updatedAt > 0 ? updatedAt : System.currentTimeMillis();
        }
    }

    public static class MemoryUpdateResult {
        public final String rollingSummary;
        public final String pinnedFactsJson;
        public final int turnCount;
        public final boolean usedCloudSummarizer;

        public MemoryUpdateResult(String rollingSummary, String pinnedFactsJson,
                                  int turnCount, boolean usedCloudSummarizer) {
            this.rollingSummary = rollingSummary != null ? rollingSummary : "";
            this.pinnedFactsJson = pinnedFactsJson != null ? pinnedFactsJson : "[]";
            this.turnCount = turnCount;
            this.usedCloudSummarizer = usedCloudSummarizer;
        }
    }

    private AiMedicalMemoryEngine() {
    }

    public static boolean isSafetyCriticalCategory(String category) {
        return CAT_ALLERGY.equals(category)
                || CAT_RED_FLAG.equals(category)
                || CAT_VITAL_ALERT.equals(category)
                || CAT_CONDITION.equals(category)
                || CAT_MEDICATION.equals(category);
    }

    public static double baseWeightForCategory(String category) {
        if (CAT_ALLERGY.equals(category)) return 1.00;
        if (CAT_RED_FLAG.equals(category)) return 0.96;
        if (CAT_VITAL_ALERT.equals(category)) return 0.94;
        if (CAT_CONDITION.equals(category)) return 0.92;
        if (CAT_MEDICATION.equals(category)) return 0.88;
        if (CAT_PRESCRIPTION.equals(category)) return 0.85;
        if (CAT_DEMOGRAPHICS.equals(category)) return 0.82;
        return 0.55;
    }

    public static List<ClinicalFact> parseFactsJson(String json) {
        List<ClinicalFact> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String fact = o.optString("fact", "").trim();
                if (fact.isEmpty()) continue;
                out.add(new ClinicalFact(
                        fact,
                        o.optString("category", CAT_GENERAL),
                        o.optDouble("attention_score", 0.70),
                        o.optInt("mention_count", 1),
                        o.optBoolean("pinned", false),
                        o.optLong("updated_at", 0L)
                ));
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    public static String serializeFactsJson(List<ClinicalFact> facts) {
        JSONArray arr = new JSONArray();
        if (facts != null) {
            for (ClinicalFact f : facts) {
                if (f.fact.isEmpty()) continue;
                try {
                    arr.put(new JSONObject()
                            .put("fact", f.fact)
                            .put("category", f.category)
                            .put("attention_score", Math.round(f.attentionScore * 100.0) / 100.0)
                            .put("mention_count", f.mentionCount)
                            .put("pinned", f.pinned)
                            .put("updated_at", f.updatedAt));
                } catch (JSONException ignored) {
                }
            }
        }
        return arr.toString();
    }

    /**
     * Merges incoming clinical facts into existing pinned memory using attention reinforcement:
     * - Duplicate/overlapping facts reinforce mention_count and elevate attention_score.
     * - Pinned safety facts (score >= 0.80 or safety-critical category) are NEVER evicted
     *   even when total conversation turns exceed MAX_TOTAL_FACT_SLOTS.
     */
    public static List<ClinicalFact> mergeFactsWithAttention(List<ClinicalFact> existing,
                                                             List<ClinicalFact> incoming) {
        Map<String, ClinicalFact> merged = new LinkedHashMap<>();
        if (existing != null) {
            for (ClinicalFact f : existing) {
                if (f.fact.isEmpty()) continue;
                merged.put(normalizeFactKey(f.category, f.fact), new ClinicalFact(
                        f.fact, f.category, f.attentionScore, f.mentionCount, f.pinned, f.updatedAt));
            }
        }

        long now = System.currentTimeMillis();
        if (incoming != null) {
            for (ClinicalFact inc : incoming) {
                if (inc.fact.isEmpty()) continue;
                String key = normalizeFactKey(inc.category, inc.fact);
                ClinicalFact prev = merged.get(key);
                if (prev == null) {
                    // Check token-overlap similarity so slightly rephrased duplicate facts reinforce cleanly
                    String fuzzyKey = findOverlappingKey(merged, inc);
                    if (fuzzyKey != null) {
                        prev = merged.get(fuzzyKey);
                        key = fuzzyKey;
                    }
                }
                if (prev != null) {
                    prev.mentionCount += 1;
                    prev.attentionScore = clampScore(Math.max(prev.attentionScore, inc.attentionScore) + 0.03);
                    prev.pinned = prev.pinned || inc.pinned || prev.attentionScore >= PIN_ATTENTION_THRESHOLD;
                    prev.updatedAt = now;
                } else {
                    double scored = clampScore(Math.max(inc.attentionScore, baseWeightForCategory(inc.category)));
                    merged.put(key, new ClinicalFact(
                            inc.fact, inc.category, scored, inc.mentionCount,
                            inc.pinned || scored >= PIN_ATTENTION_THRESHOLD, now));
                }
            }
        }

        List<ClinicalFact> list = new ArrayList<>(merged.values());
        Collections.sort(list, (a, b) -> {
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            int cmp = Double.compare(b.attentionScore, a.attentionScore);
            if (cmp != 0) return cmp;
            return Long.compare(b.updatedAt, a.updatedAt);
        });

        // Never drop pinned facts; trim only trailing unpinned low-attention items if oversized
        if (list.size() > MAX_TOTAL_FACT_SLOTS) {
            List<ClinicalFact> retained = new ArrayList<>();
            for (ClinicalFact f : list) {
                if (f.pinned || retained.size() < MAX_TOTAL_FACT_SLOTS) {
                    retained.add(f);
                }
            }
            return retained;
        }
        return list;
    }

    /**
     * Deterministic high-recall clinical salience extractor guaranteeing allergies, red flags,
     * high/low vitals, chronic diagnoses, medications, and demographics are immediately captured.
     */
    public static List<ClinicalFact> extractDeterministicClinicalFacts(String userMessage,
                                                                     String assistantReply,
                                                                     boolean imageAttached) {
        List<ClinicalFact> facts = new ArrayList<>();
        long now = System.currentTimeMillis();
        extractClausesIntoFacts(userMessage, true, facts, now);
        extractClausesIntoFacts(assistantReply, false, facts, now);

        // Catch basic demographics from user statement
        MediTrackAiEngine.ProfileUpdate demo = MediTrackAiEngine.extractBasicProfileUpdate(userMessage);
        if (demo != null && demo.hasChanges()) {
            StringBuilder d = new StringBuilder("Patient info shared: ");
            if (demo.age != null) d.append("Age ").append(demo.age).append(" yrs");
            if (demo.age != null && demo.gender != null) d.append(", ");
            if (demo.gender != null) d.append("Gender ").append(demo.gender);
            facts.add(new ClinicalFact(d.toString(), CAT_DEMOGRAPHICS, 0.84, 1, true, now));
        }

        if (imageAttached && userMessage != null && !userMessage.trim().isEmpty()) {
            String snippet = userMessage.trim();
            if (snippet.length() > 100) snippet = snippet.substring(0, 97) + "...";
            facts.add(new ClinicalFact("Uploaded medical image query: " + snippet, CAT_PRESCRIPTION, 0.85, 1, true, now));
        }

        return facts;
    }

    private static void extractClausesIntoFacts(String sourceText,
                                                boolean isUser,
                                                List<ClinicalFact> out,
                                                long now) {
        if (sourceText == null || sourceText.trim().isEmpty()) return;
        // Split sentences/clauses cleanly while keeping decimal readings like 25.5 mmol/L intact
        String[] rawParts = sourceText.split("(?<=[!?\\u0964])|\\n|(?<!\\d)\\.(?!\\d)");
        for (String rawClause : rawParts) {
            String trimmed = rawClause.trim();
            if (trimmed.length() < 4) continue;
            boolean endsWithQuestion = trimmed.endsWith("?");
            String clause = trimmed.replaceAll("[!?\\u0964]+$", "").trim();
            if (clause.length() < 4) continue;
            if (clause.length() > 160) clause = clause.substring(0, 157) + "...";
            String lower = clause.toLowerCase(Locale.US);

            if (!isUser && (endsWithQuestion
                    || containsAny(lower, "if you", "if your", "should you", "consult a doctor",
                    "seek urgent", "\u09AF\u09A6\u09BF ", "\u09B9\u09A4\u09C7 \u09AA\u09BE\u09B0\u09C7",
                    "no recorded drug allerg", "none recorded", "allergies: none"))) {
                continue;
            }

            if (containsAny(lower, "allergy", "allergic", "elergy", "elergi", "penicillin", "anaphylax",
                    "\u098F\u09B2\u09BE\u09B0\u09CD\u099C\u09BF",
                    "\u0985\u09CD\u09AF\u09BE\u09B2\u09BE\u09B0\u09CD\u099C\u09BF",
                    "\u09AA\u09C7\u09A8\u09BF\u09B8\u09BF\u09B2\u09BF\u09A8")) {
                if (!lower.contains("no recorded drug allerg") && !lower.contains("none recorded")
                        && !lower.contains("allergies: none")) {
                    out.add(new ClinicalFact(clause, CAT_ALLERGY, 1.00, 1, true, now));
                }
            }
            if (containsAny(lower, "chest pain", "shortness of breath", "difficulty breathing", "faint",
                    "dizzy", "dizziness", "bleeding", "unconscious", "blurry", "numbness", "severe pain",
                    "buk byatha", "shash koshto", "matha ghora",
                    "\u09B6\u09CD\u09AC\u09BE\u09B8\u0995\u09B7\u09CD\u099F",
                    "\u09AC\u09C1\u0995\u09C7 \u09AC\u09CD\u09AF\u09A5\u09BE",
                    "\u09AE\u09BE\u09A5\u09BE \u0998\u09CB\u09B0\u09BE",
                    "\u09A4\u09C0\u09AC\u09CD\u09B0")) {
                out.add(new ClinicalFact(clause, CAT_RED_FLAG, 0.96, 1, true, now));
            }
            if (containsAny(lower, "blood sugar", "glucose", "bp ", "blood pressure", "hypertension",
                    "hypotension", "mmol/l", "mmhg", "fever", "101", "102", "103", "104", "high)", "(high",
                    "(low",
                    "\u09AC\u09CD\u09B2\u09BE\u09A1 \u09B8\u09C1\u0997\u09BE\u09B0",
                    "\u09AA\u09CD\u09B0\u09C7\u09B8\u09BE\u09B0",
                    "\u099C\u09CD\u09AC\u09B0")) {
                out.add(new ClinicalFact(clause, CAT_VITAL_ALERT, 0.94, 1, true, now));
            }
            if (containsAny(lower, "diabetes", "asthma", "kidney", "renal", "liver", "heart disease",
                    "cardiac", "thyroid", "pregnant", "pregnancy",
                    "\u09A1\u09BE\u09DF\u09BE\u09AC\u09C7\u099F\u09BF\u09B8",
                    "\u09B9\u09BE\u0981\u09AA\u09BE\u09A8\u09BF",
                    "\u0995\u09BF\u09A1\u09A8\u09BF")) {
                out.add(new ClinicalFact(clause, CAT_CONDITION, 0.92, 1, true, now));
            }
            if (containsAny(lower, "mg", "tablet", "capsule", "syrup", "insulin", "antibiotic",
                    "metformin", "amoxicillin", "paracetamol", "napa", "amlodipine", "losartan",
                    "omeprazole", "seclo", "dose", "dosage",
                    "\u099F\u09CD\u09AF\u09BE\u09AC\u09B2\u09C7\u099F",
                    "\u0993\u09B7\u09C1\u09A7",
                    "\u09A1\u09CB\u099C",
                    "\u09B8\u09C7\u09AC\u09A8")) {
                out.add(new ClinicalFact(clause, CAT_MEDICATION, 0.88, 1, true, now));
            }
        }
    }

    /**
     * Updates both the Attention-Pinned Clinical Facts and Rolling Full-Conversation Summary
     * after every completed turn. Uses Cloudflare Gemma 4 (thinking off) when online and falls back
     * seamlessly to deterministic medical merging when offline.
     */
    public static MemoryUpdateResult updateMemoryAfterTurn(Context appContext,
                                                             MediTrackAiEngine.PatientContext patient,
                                                             DatabaseHelper.AiConversationSummaryRecord existingSummary,
                                                             String userMessage,
                                                             String assistantReply,
                                                             boolean imageAttached) {
        String accountId = appContext != null ? AppPreferencesHelper.getCloudflareAccountId(appContext) : "";
        String apiToken = appContext != null ? AppPreferencesHelper.getCloudflareApiToken(appContext) : "";
        boolean canCallCloud = appContext != null
                && !accountId.isEmpty()
                && !apiToken.isEmpty()
                && NetworkUtils.isOnline(appContext);

        return updateMemoryAfterTurn(
                canCallCloud ? MediTrackAiEngine.getDefaultTransport() : null,
                accountId,
                apiToken,
                patient,
                existingSummary,
                userMessage,
                assistantReply,
                imageAttached
        );
    }

    public static MemoryUpdateResult updateMemoryAfterTurn(MediTrackAiEngine.HttpTransport transport,
                                                             String accountId,
                                                             String apiToken,
                                                             MediTrackAiEngine.PatientContext patient,
                                                             DatabaseHelper.AiConversationSummaryRecord existingSummary,
                                                             String userMessage,
                                                             String assistantReply,
                                                             boolean imageAttached) {
        int prevTurns = existingSummary != null ? existingSummary.turnCount : 0;
        int nextTurns = prevTurns + 1;
        String prevRolling = existingSummary != null ? existingSummary.rollingSummary : "";
        List<ClinicalFact> existingFacts = parseFactsJson(
                existingSummary != null ? existingSummary.pinnedFactsJson : "[]");

        // Layer 1: Deterministic high-recall extraction ALWAYS runs so safety facts cannot be missed
        List<ClinicalFact> deterministicFacts = extractDeterministicClinicalFacts(
                userMessage, assistantReply, imageAttached);
        List<ClinicalFact> mergedFacts = mergeFactsWithAttention(existingFacts, deterministicFacts);

        if (transport != null && accountId != null && !accountId.isEmpty()
                && apiToken != null && !apiToken.isEmpty()) {
            try {
                MemoryUpdateResult cloudUpdated = callCloudAttentionSummarizer(
                        transport, accountId, apiToken, patient,
                        prevRolling, mergedFacts, userMessage, assistantReply, imageAttached, nextTurns);
                if (cloudUpdated != null) {
                    return cloudUpdated;
                }
            } catch (Exception ignored) {
                // Fall through cleanly to deterministic rolling summary update
            }
        }

        String fallbackNarrative = buildDeterministicRollingSummary(prevRolling, userMessage, assistantReply, nextTurns);
        return new MemoryUpdateResult(fallbackNarrative, serializeFactsJson(mergedFacts), nextTurns, false);
    }

    private static MemoryUpdateResult callCloudAttentionSummarizer(MediTrackAiEngine.HttpTransport transport,
                                                                   String accountId,
                                                                   String apiToken,
                                                                   MediTrackAiEngine.PatientContext patient,
                                                                   String prevRolling,
                                                                   List<ClinicalFact> currentPinnedFacts,
                                                                   String userMessage,
                                                                   String assistantReply,
                                                                   boolean imageAttached,
                                                                   int nextTurnCount) throws Exception {
        StringBuilder sys = new StringBuilder();
        sys.append("You are MediTrack's Clinical Attention Memory & Summarizer.\n");
        sys.append("Update the patient's persistent rolling conversation summary AND extract any critical medical facts with attention weights [0.00 - 1.00].\n");
        sys.append("CRITICAL MEDICAL SAFETY RULE: Previously pinned critical facts (allergies, red-flag symptoms, high/low vitals, diagnoses, active drug interactions, doctor/prescription changes) MUST NEVER be forgotten as the conversation grows.\n");
        sys.append("Return ONLY valid JSON matching:\n");
        sys.append("{\"rolling_summary\": \"concise cumulative English clinical summary of ALL turns 1..N (max 190 words)\", ");
        sys.append("\"critical_facts\": [{\"fact\": \"short specific medical fact\", \"category\": \"allergy|red_flag_symptom|vital_alert|condition|medication|prescription_plan|demographics\", \"attention_score\": 0.95}]}");

        StringBuilder userPayload = new StringBuilder();
        if (patient != null) {
            userPayload.append("Patient: ").append(patient.name)
                    .append(", Allergies: ").append(patient.allergies.isEmpty() ? "None" : patient.allergies)
                    .append(", Conditions: ").append(patient.chronicConditions.isEmpty() ? "None" : patient.chronicConditions)
                    .append("\n");
        }
        userPayload.append("Turn #").append(nextTurnCount).append("\n");
        userPayload.append("Existing Pinned Facts:\n");
        if (currentPinnedFacts.isEmpty()) {
            userPayload.append("- None yet\n");
        } else {
            int cap = Math.min(20, currentPinnedFacts.size());
            for (int i = 0; i < cap; i++) {
                ClinicalFact cf = currentPinnedFacts.get(i);
                userPayload.append("- [").append(cf.category).append(" | attn=")
                        .append(String.format(Locale.US, "%.2f", cf.attentionScore)).append("] ")
                        .append(cf.fact).append("\n");
            }
        }
        userPayload.append("\nPrevious Full Summary:\n")
                .append(prevRolling.isEmpty() ? "(First conversation turn)" : prevRolling)
                .append("\n\nLatest Turn:\nUser")
                .append(imageAttached ? " [attached photo]" : "")
                .append(": ").append(userMessage != null ? userMessage : "")
                .append("\nAssistant: ").append(assistantReply != null ? assistantReply : "");

        JSONArray msgs = new JSONArray()
                .put(new JSONObject().put("role", "system").put("content", sys.toString()))
                .put(new JSONObject().put("role", "user").put("content", userPayload.toString()));

        JSONObject body = new JSONObject()
                .put("model", CloudflareConfig.MODEL_ID)
                .put("messages", msgs)
                .put("temperature", 0.2)
                .put("max_completion_tokens", 512)
                .put("stream", false)
                .put("chat_template_kwargs", new JSONObject().put("enable_thinking", false));

        MediTrackAiEngine.HttpResponse resp = transport.postJson(
                CloudflareConfig.buildChatCompletionsUrl(accountId), apiToken, body.toString());
        if (resp.statusCode < 200 || resp.statusCode >= 300) {
            return null;
        }

        JSONObject root = new JSONObject(resp.body);
        JSONObject envelope = root.has("choices") ? root : root.optJSONObject("result");
        if (envelope == null) envelope = root;
        JSONArray choices = envelope.optJSONArray("choices");
        String rawText = "";
        if (choices != null && choices.length() > 0) {
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg != null && !msg.isNull("content")) {
                rawText = MediTrackAiEngine.stripThinkingTags(msg.optString("content", ""));
            }
        }
        if (rawText.isEmpty()) return null;

        JSONObject parsed = extractJsonObject(rawText);
        if (parsed == null) return null;

        String nextRolling = parsed.optString("rolling_summary", "").trim();
        if (nextRolling.isEmpty()) {
            nextRolling = buildDeterministicRollingSummary(prevRolling, userMessage, assistantReply, nextTurnCount);
        } else if (nextRolling.length() > MAX_NARRATIVE_CHARS) {
            nextRolling = nextRolling.substring(0, MAX_NARRATIVE_CHARS - 3) + "...";
        }

        List<ClinicalFact> llmFacts = new ArrayList<>();
        JSONArray arr = parsed.optJSONArray("critical_facts");
        long now = System.currentTimeMillis();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String fact = item.optString("fact", "").trim();
                if (fact.isEmpty()) continue;
                String cat = normalizeCategory(item.optString("category", CAT_GENERAL));
                double score = item.optDouble("attention_score", baseWeightForCategory(cat));
                llmFacts.add(new ClinicalFact(fact, cat, score, 1, score >= PIN_ATTENTION_THRESHOLD, now));
            }
        }

        // Crucially: merge INTO currentPinnedFacts so NO previously pinned fact can be dropped!
        List<ClinicalFact> finalFacts = mergeFactsWithAttention(currentPinnedFacts, llmFacts);
        return new MemoryUpdateResult(nextRolling, serializeFactsJson(finalFacts), nextTurnCount, true);
    }

    public static String buildMemoryPromptSection(DatabaseHelper.AiConversationSummaryRecord summaryRec) {
        if (summaryRec == null) return "";
        List<ClinicalFact> facts = parseFactsJson(summaryRec.pinnedFactsJson);
        String rolling = summaryRec.rollingSummary != null ? summaryRec.rollingSummary.trim() : "";

        if (facts.isEmpty() && rolling.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        if (!facts.isEmpty()) {
            sb.append("\n=== PINNED HIGH-ATTENTION CLINICAL MEMORY (SALIENT FACTS — NEVER IGNORE) ===\n");
            int limit = Math.min(20, facts.size());
            for (int i = 0; i < limit; i++) {
                ClinicalFact f = facts.get(i);
                sb.append("- [").append(f.category.toUpperCase(Locale.US))
                        .append(" | attn=").append(String.format(Locale.US, "%.2f", f.attentionScore))
                        .append(f.pinned ? " | PINNED" : "")
                        .append("] ").append(f.fact).append("\n");
            }
        }

        if (!rolling.isEmpty()) {
            sb.append("\n=== FULL CONVERSATION ROLLING SUMMARY (")
                    .append(summaryRec.turnCount).append(" turn(s) covered) ===\n")
                    .append(rolling).append("\n");
        }
        return sb.toString();
    }

    public static String buildDeterministicRollingSummary(String prevRolling,
                                                          String userMsg,
                                                          String assistantMsg,
                                                          int turnCount) {
        String u = compressSnippet(userMsg, 110);
        String a = compressSnippet(assistantMsg, 150);
        String entry = "Turn " + turnCount + ": User asked [" + u + "] -> Agent answered [" + a + "].";
        String combined = (prevRolling != null && !prevRolling.trim().isEmpty())
                ? prevRolling.trim() + " " + entry
                : entry;
        if (combined.length() <= MAX_NARRATIVE_CHARS) {
            return combined;
        }
        // Keep earliest baseline + latest tail when deterministic narrative buffer hits max length
        int headLen = 360;
        int tailLen = MAX_NARRATIVE_CHARS - headLen - 8;
        return combined.substring(0, headLen) + " ... "
                + combined.substring(combined.length() - tailLen);
    }

    private static String compressSnippet(String s, int maxLen) {
        if (s == null) return "";
        String cleaned = s.replaceAll("\\s+", " ").trim();
        if (cleaned.length() <= maxLen) return cleaned;
        return cleaned.substring(0, Math.max(0, maxLen - 3)) + "...";
    }

    private static JSONObject extractJsonObject(String raw) {
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            try {
                return new JSONObject(raw.substring(start, end + 1));
            } catch (JSONException ignored) {
            }
        }
        return null;
    }

    private static String normalizeFactKey(String cat, String fact) {
        String normFact = fact.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9\\u0980-\\u09ff]+", " ")
                .trim();
        return cat + "::" + normFact;
    }

    private static String findOverlappingKey(Map<String, ClinicalFact> existing, ClinicalFact candidate) {
        String normNew = candidate.fact.toLowerCase(Locale.US).replaceAll("[^a-z0-9\\u0980-\\u09ff]+", " ").trim();
        if (normNew.length() < 6) return null;
        for (Map.Entry<String, ClinicalFact> e : existing.entrySet()) {
            if (!e.getValue().category.equals(candidate.category)) continue;
            String normOld = e.getValue().fact.toLowerCase(Locale.US)
                    .replaceAll("[^a-z0-9\\u0980-\\u09ff]+", " ").trim();
            if (normOld.contains(normNew) || normNew.contains(normOld)) {
                return e.getKey();
            }
        }
        return null;
    }

    private static String normalizeCategory(String raw) {
        String c = raw != null ? raw.trim().toLowerCase(Locale.US) : "";
        if (c.contains("allerg")) return CAT_ALLERGY;
        if (c.contains("red") || c.contains("symptom")) return CAT_RED_FLAG;
        if (c.contains("vital")) return CAT_VITAL_ALERT;
        if (c.contains("cond") || c.contains("diag")) return CAT_CONDITION;
        if (c.contains("med") || c.contains("drug")) return CAT_MEDICATION;
        if (c.contains("presc") || c.contains("plan") || c.contains("rx")) return CAT_PRESCRIPTION;
        if (c.contains("demo") || c.contains("profile") || c.contains("age")) return CAT_DEMOGRAPHICS;
        return CAT_GENERAL;
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private static double clampScore(double score) {
        return Math.max(0.0, Math.min(1.0, score));
    }
}
