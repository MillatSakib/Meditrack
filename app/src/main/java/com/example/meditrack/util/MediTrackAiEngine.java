package com.example.meditrack.util;

import android.content.Context;
import android.util.Log;

import com.example.meditrack.DatabaseHelper;
import com.example.meditrack.cloud.CloudflareConfig;
import com.example.meditrack.cloud.ImageEncodingHelper;
import com.example.meditrack.cloud.NetworkUtils;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hybrid AI Talking Health Agent engine powered by Cloudflare Workers AI (@cf/google/gemma-4-26b-a4b-it)
 * with thinking mode explicitly disabled (chat_template_kwargs.enable_thinking = false),
 * full multi-round OpenAI-compatible tool calling against MediTrack records, and automatic
 * on-device offline health guidance fallback.
 */
public final class MediTrackAiEngine {

    private static final String TAG = "MediTrackAI";
    private static final int TIMEOUT_MS = 30_000;
    private static final int MAX_TOOL_ROUNDS = 12;
    private static final int MAX_HISTORY_MESSAGES = AiMedicalMemoryEngine.MAX_RECENT_MESSAGES_IN_CONTEXT;

    private MediTrackAiEngine() {
    }

    public interface HttpTransport {
        HttpResponse postJson(String url, String bearerToken, String jsonBody) throws IOException;
    }

    public interface SseChunkCallback {
        void onEventData(String data) throws JSONException, IOException;
    }

    public interface StreamingHttpTransport {
        HttpResponse postJsonStream(String url, String bearerToken, String jsonBody, SseChunkCallback callback)
                throws IOException, JSONException;
    }

    public interface StreamListener {
        void onStatusUpdate(String statusText);
        void onContentDelta(String partialFullText);
    }

    public static class HttpResponse {
        public final int statusCode;
        public final String body;

        public HttpResponse(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body != null ? body : "";
        }
    }

    public static class PatientContext {
        public final String name;
        public final int age;
        public final String gender;
        public final int heightFt;
        public final int heightIn;
        public final String bloodGroup;
        public final String allergies;
        public final String chronicConditions;
        public final List<DatabaseHelper.MedicineRecord> medicines;
        public final List<String[]> prescriptions;
        public final List<DatabaseHelper.VitalRecord> vitals;
        public final AdherenceStatsCalculator.AdherenceStats adherence;
        public final DatabaseHelper.WaterLogRecord waterLog;
        public final List<DatabaseHelper.AppointmentRecord> appointments;

        public PatientContext(String name, int age, String gender, String bloodGroup,
                              String allergies, String chronicConditions,
                              List<DatabaseHelper.MedicineRecord> medicines,
                              List<String[]> prescriptions,
                              List<DatabaseHelper.VitalRecord> vitals,
                              AdherenceStatsCalculator.AdherenceStats adherence,
                              DatabaseHelper.WaterLogRecord waterLog,
                              List<DatabaseHelper.AppointmentRecord> appointments) {
            this(name, age, gender, 0, 0, bloodGroup, allergies, chronicConditions,
                    medicines, prescriptions, vitals, adherence, waterLog, appointments);
        }

        public PatientContext(String name, int age, String gender, int heightFt, int heightIn,
                              String bloodGroup, String allergies, String chronicConditions,
                              List<DatabaseHelper.MedicineRecord> medicines,
                              List<String[]> prescriptions,
                              List<DatabaseHelper.VitalRecord> vitals,
                              AdherenceStatsCalculator.AdherenceStats adherence,
                              DatabaseHelper.WaterLogRecord waterLog,
                              List<DatabaseHelper.AppointmentRecord> appointments) {
            this.name = name != null && !name.trim().isEmpty() ? name.trim() : "User";
            this.age = Math.max(0, age);
            this.gender = gender != null ? gender.trim() : "";
            this.heightFt = Math.max(0, heightFt);
            this.heightIn = Math.max(0, Math.min(11, heightIn));
            this.bloodGroup = bloodGroup != null ? bloodGroup.trim() : "";
            this.allergies = allergies != null ? allergies.trim() : "";
            this.chronicConditions = chronicConditions != null ? chronicConditions.trim() : "";
            this.medicines = medicines != null ? medicines : new ArrayList<>();
            this.prescriptions = prescriptions != null ? prescriptions : new ArrayList<>();
            this.vitals = vitals != null ? vitals : new ArrayList<>();
            this.adherence = adherence;
            this.waterLog = waterLog;
            this.appointments = appointments != null ? appointments : new ArrayList<>();
        }

        public String getFormattedHeight() {
            if (heightFt <= 0 && heightIn <= 0) return "";
            return heightFt + " ft " + heightIn + " in";
        }

        public boolean needsBasicDemographics() {
            return age <= 0 || gender.isEmpty();
        }
    }

    public static class ProfileUpdate {
        public final Integer age;
        public final String gender;
        public final Integer heightFt;
        public final Integer heightIn;
        public final String allergies;
        public final String bloodGroup;

        public ProfileUpdate(Integer age, String gender) {
            this(age, gender, null, null, null, null);
        }

        public ProfileUpdate(Integer age, String gender, Integer heightFt, Integer heightIn,
                             String allergies, String bloodGroup) {
            this.age = age;
            this.gender = gender;
            this.heightFt = heightFt;
            this.heightIn = heightIn;
            this.allergies = allergies;
            this.bloodGroup = bloodGroup;
        }

        public boolean hasChanges() {
            return age != null
                    || (gender != null && !gender.isEmpty())
                    || heightFt != null
                    || heightIn != null
                    || (allergies != null && !allergies.isEmpty())
                    || (bloodGroup != null && !bloodGroup.isEmpty());
        }
    }

    public static class AiReply {
        public final String text;
        public final boolean usedCloudAi;
        public final boolean dataMutated;
        public final List<String> toolsExecuted;
        public final String cloudError;
        public final boolean rolledBack;
        public final List<String> verifiedActions;

        public AiReply(String text, boolean usedCloudAi, boolean dataMutated,
                       List<String> toolsExecuted, String cloudError) {
            this(text, usedCloudAi, dataMutated, toolsExecuted, cloudError, false, Collections.emptyList());
        }

        public AiReply(String text, boolean usedCloudAi, boolean dataMutated,
                       List<String> toolsExecuted, String cloudError,
                       boolean rolledBack, List<String> verifiedActions) {
            this.text = text;
            this.usedCloudAi = usedCloudAi;
            this.dataMutated = dataMutated;
            this.toolsExecuted = toolsExecuted != null ? toolsExecuted : Collections.emptyList();
            this.cloudError = cloudError;
            this.rolledBack = rolledBack;
            this.verifiedActions = verifiedActions != null ? verifiedActions : Collections.emptyList();
        }
    }

    private static final HttpTransport DEFAULT_TRANSPORT = (urlStr, bearerToken, jsonBody) -> {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);

            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            return new HttpResponse(code, readAll(stream));
        } finally {
            if (conn != null) conn.disconnect();
        }
    };

    public static final StreamingHttpTransport DEFAULT_STREAM_TRANSPORT = (urlStr, bearerToken, jsonBody, callback) -> {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(90_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "text/event-stream, application/json");
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);

            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return new HttpResponse(code, readAll(conn.getErrorStream()));
            }

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                StringBuilder nonSseBody = null;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith(":")) {
                        continue;
                    }
                    if (trimmed.startsWith("data:")) {
                        String payload = trimmed.substring(5).trim();
                        if ("[DONE]".equals(payload)) {
                            break;
                        }
                        if (!payload.isEmpty() && callback != null) {
                            callback.onEventData(payload);
                        }
                    } else {
                        if (nonSseBody == null) {
                            nonSseBody = new StringBuilder();
                        }
                        nonSseBody.append(line).append('\n');
                    }
                }
                return new HttpResponse(code, nonSseBody != null ? nonSseBody.toString().trim() : "");
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    };

    public static PatientContext loadPatientContext(Context context, int userId) {
        DatabaseHelper db = DatabaseHelper.getInstance(context);
        DatabaseHelper.UserRecord user = db.getUserRecord(userId);
        List<DatabaseHelper.MedicineRecord> meds = db.getMedicineRecordsByUser(userId);
        List<String[]> rx = db.getPrescriptionListByUser(userId);
        List<DatabaseHelper.VitalRecord> vitals = db.getVitalsByUser(userId, null);
        List<DatabaseHelper.DoseLogRecord> logs = db.getDoseLogsLastNDays(userId, 30);
        AdherenceStatsCalculator.AdherenceStats stats = AdherenceStatsCalculator.compute(logs, meds.size());
        DatabaseHelper.WaterLogRecord water = db.getTodayWaterLog(userId);
        List<DatabaseHelper.AppointmentRecord> appts = db.getAppointmentsByUser(userId);

        if (user == null) {
            return new PatientContext("User", 0, "", 0, 0, "", "", "", meds, rx, vitals, stats, water, appts);
        }
        return new PatientContext(
                user.name, user.age, user.gender, user.heightFt, user.heightIn, user.bloodGroup,
                user.allergies, user.chronicConditions,
                meds, rx, vitals, stats, water, appts
        );
    }

    /**
     * Detects natural-language age, gender, height (ft/in), blood group, and allergy statements
     * so patient profile data is never lost even if the user only states it conversationally.
     */
    public static ProfileUpdate extractBasicProfileUpdate(String message) {
        if (message == null || message.trim().isEmpty()) {
            return null;
        }
        String lower = message.toLowerCase(Locale.US);
        Integer foundAge = null;
        String foundGender = null;
        Integer foundHeightFt = null;
        Integer foundHeightIn = null;
        String foundAllergies = null;
        String foundBloodGroup = null;

        Pattern agePattern = Pattern.compile(
                "(?:age|boyos|boish|bosor|years?\\s*old|yr)\\s*(?:is|holo|hobe|:|=)?\\s*(\\d{1,3})"
                        + "|(\\d{1,3})\\s*(?:years?\\s*old|yrs?|bochor|bosor)");
        Matcher m = agePattern.matcher(lower);
        if (m.find()) {
            String numStr = m.group(1) != null ? m.group(1) : m.group(2);
            try {
                int parsed = Integer.parseInt(numStr);
                if (parsed >= 1 && parsed <= 120) {
                    foundAge = parsed;
                }
            } catch (NumberFormatException ignored) {
            }
        }

        if (lower.matches(".*\\b(male|man|boy|chele|purush)\\b.*")) {
            foundGender = "Male";
        } else if (lower.matches(".*\\b(female|woman|girl|meye|mohila|nari)\\b.*")) {
            foundGender = "Female";
        } else if (lower.matches(".*\\b(other|non-binary|nonbinary)\\b.*")) {
            foundGender = "Other";
        }

        // Height: e.g. "5 ft 8 in", "5 feet 8 inches", "5'8\"", "height 5 foot 7"
        Pattern heightPattern = Pattern.compile(
                "(?:height|lomba|uccota)?\\s*\\b([1-8])\\s*(?:'|ft|feet|foot)\\s*(?:(\\d{1,2})\\s*(?:\"|in|inch|inches)?)?");
        Matcher hm = heightPattern.matcher(lower);
        if (hm.find()) {
            try {
                int ft = Integer.parseInt(hm.group(1));
                int in = (hm.group(2) != null && !hm.group(2).isEmpty()) ? Integer.parseInt(hm.group(2)) : 0;
                if (ft >= 1 && ft <= 8 && in >= 0 && in <= 11) {
                    foundHeightFt = ft;
                    foundHeightIn = in;
                }
            } catch (NumberFormatException ignored) {
            }
        }

        // Allergies: "Amar aspirin allergy ache" or "I am allergic to Penicillin"
        foundAllergies = extractAllergyNames(message);

        // Blood group: e.g. "blood group O+", "B+"
        Matcher bgm = Pattern.compile(
                "(?:blood\\s*group|blood\\s*type|rokter\\s*group)\\s*(?:is|holo|:)?\\s*(ab[+-]|[abo][+-])",
                Pattern.CASE_INSENSITIVE).matcher(message);
        if (bgm.find()) {
            foundBloodGroup = bgm.group(1).toUpperCase(Locale.US);
        }

        ProfileUpdate update = new ProfileUpdate(
                foundAge, foundGender, foundHeightFt, foundHeightIn, foundAllergies, foundBloodGroup);
        return update.hasChanges() ? update : null;
    }

    private static String extractAllergyNames(String message) {
        if (message == null || message.trim().isEmpty()) return null;
        String lower = message.toLowerCase(Locale.US);
        if (lower.contains("no allergy") || lower.contains("no drug allergy") || lower.contains("allergy nai")) {
            return null;
        }
        java.util.LinkedHashSet<String> found = new java.util.LinkedHashSet<>();

        // Pattern 1: "Amar aspirin allergy ache", "penicillin allergy", "sulfa elergy"
        Matcher m1 = Pattern.compile(
                "(?:^|[,.!?]|\\bamar\\b|\\bmy\\b|\\bhave\\b|\\bwith\\b)\\s*"
                        + "([a-zA-Z][a-zA-Z0-9-]{2,22}(?:\\s+[a-zA-Z0-9-]{2,18})?)\\s+"
                        + "(?:drug\\s+)?(?:allergy|allergies|elergy|elergi)\\b",
                Pattern.CASE_INSENSITIVE).matcher(message);
        while (m1.find()) {
            String candidate = cleanAllergyCandidate(m1.group(1));
            if (!candidate.isEmpty()) found.add(candidate);
        }

        // Pattern 2: "allergic to Penicillin", "allergy to Aspirin, Sulfa", "allergic to Penicillin and Aspirin"
        Matcher m2 = Pattern.compile(
                "(?:allergic\\s+to|allergy\\s+(?:to|from|of|:))\\s+"
                        + "([a-zA-Z][a-zA-Z0-9,\\s-]{2,48}?)(?=\\s+(?:ar|but|with|symptom|ache)|[.!?]|$)",
                Pattern.CASE_INSENSITIVE).matcher(message);
        while (m2.find()) {
            for (String part : m2.group(1).split("\\s*(?:,|\\band\\b)\\s*")) {
                String candidate = cleanAllergyCandidate(part);
                if (!candidate.isEmpty()) found.add(candidate);
            }
        }

        if (found.isEmpty()) return null;
        return joinStrings(", ", new ArrayList<>(found));
    }

    private static String cleanAllergyCandidate(String raw) {
        if (raw == null) return "";
        String s = raw.trim()
                .replaceAll("^(?i)(?:i\\s+have|amar|my|a|an|the|any|some|severe|mild|drug|food|medicine)\\s+", "")
                .trim();
        String lower = s.toLowerCase(Locale.US);
        if (s.length() < 3
                || lower.equals("no") || lower.equals("any") || lower.equals("drug")
                || lower.equals("your") || lower.equals("profile") || lower.equals("my")) {
            return "";
        }
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    public static String buildInitialGreeting(PatientContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Hello ").append(ctx.name).append("! I am your MediTrack AI Health Agent.\n\n");
        sb.append("I can read and update your profile");
        if (ctx.age > 0 || !ctx.gender.isEmpty()) {
            sb.append(" (");
            if (ctx.age > 0) sb.append(ctx.age).append(" yrs");
            if (ctx.age > 0 && !ctx.gender.isEmpty()) sb.append(", ");
            if (!ctx.gender.isEmpty()) sb.append(ctx.gender);
            sb.append(")");
        }
        sb.append(", ").append(ctx.medicines.size()).append(" active medicine(s), ")
                .append(ctx.prescriptions.size()).append(" prescription(s), and ")
                .append(ctx.vitals.size()).append(" vital reading(s) to give personalized health suggestions.");

        if (ctx.needsBasicDemographics()) {
            sb.append("\n\nTip: Your Age or Gender is not set yet. Tell me (e.g., \"My age is 24, Male\") or tap \"Update Info\" above so I can tailor advice better.");
        } else {
            sb.append("\n\nTap the Mic to talk to me, or choose a topic below!");
        }
        return sb.toString();
    }

    public static HttpTransport getDefaultTransport() {
        return DEFAULT_TRANSPORT;
    }

    /**
     * Converts up to the last 10 persisted user-assistant conversation turns (20 messages)
     * from SQLite into OpenAI chat history entries, compacting older attached images cleanly.
     */
    public static List<JSONObject> buildHistoryFromRecords(List<DatabaseHelper.AiChatMessageRecord> records) {
        List<JSONObject> out = new ArrayList<>();
        if (records == null || records.isEmpty()) return out;
        int start = Math.max(0, records.size() - MAX_HISTORY_MESSAGES);
        for (int i = start; i < records.size(); i++) {
            DatabaseHelper.AiChatMessageRecord r = records.get(i);
            String role = "assistant".equalsIgnoreCase(r.role) ? "assistant" : "user";
            String text = safe(r.messageText).trim();
            int imgCount = Math.max(
                    ImageEncodingHelper.deserializeStringList(r.imageUri).size(),
                    ImageEncodingHelper.deserializeStringList(r.imageBase64).size());
            if ("user".equals(role) && imgCount > 0) {
                String prefix = imgCount > 1
                        ? "[User uploaded " + imgCount + " medical images]"
                        : "[User uploaded a medical image]";
                text = text.isEmpty() ? prefix : prefix + " " + text;
            }
            if (text.isEmpty()) continue;
            try {
                out.add(new JSONObject().put("role", role).put("content", text));
            } catch (JSONException ignored) {
            }
        }
        return out;
    }

    /**
     * Generates a reply using Cloudflare Workers AI (@cf/google/gemma-4-26b-a4b-it with thinking off
     * and full tool calling) when Account ID, API Token, and internet are available; otherwise falls
     * back cleanly to the built-in offline health engine.
     */
    public static AiReply generateReply(Context appContext, int userId, PatientContext patient,
                                        String userQuery, List<JSONObject> conversationHistory) {
        return generateReply(appContext, userId, patient, userQuery, (List<String>) null, conversationHistory, null);
    }

    /**
     * Streaming + multimodal overload supporting optional JPEG Base64 image upload, persistent
     * attention-weighted rolling medical summary, last-10-turn context, and live SSE UI updates.
     */
    public static AiReply generateReply(Context appContext, int userId, PatientContext patient,
                                        String userQuery, String imageBase64,
                                        List<JSONObject> conversationHistory,
                                        StreamListener listener) {
        List<String> images = (imageBase64 != null && !imageBase64.trim().isEmpty())
                ? Collections.singletonList(imageBase64.trim())
                : Collections.emptyList();
        return generateReply(appContext, userId, patient, userQuery, images, conversationHistory, listener);
    }

    /**
     * Streaming + multi-image multimodal overload supporting multiple JPEG Base64 uploads in one turn.
     */
    public static AiReply generateReply(Context appContext, int userId, PatientContext patient,
                                        String userQuery, List<String> imageBase64List,
                                        List<JSONObject> conversationHistory,
                                        StreamListener listener) {
        String accountId = AppPreferencesHelper.getCloudflareAccountId(appContext);
        String apiToken = AppPreferencesHelper.getCloudflareApiToken(appContext);
        AiToolExecutor.ToolDataStore store = new AiToolExecutor.AndroidToolDataStore(appContext, userId);
        DatabaseHelper.AiConversationSummaryRecord summaryRec =
                DatabaseHelper.getInstance(appContext).getAiConversationSummary(userId);

        if (!accountId.isEmpty() && !apiToken.isEmpty() && NetworkUtils.isOnline(appContext)) {
            try {
                AiReply cloudReply = callCloudflareGemmaWithToolsStream(
                        DEFAULT_STREAM_TRANSPORT,
                        accountId,
                        apiToken,
                        store,
                        patient,
                        userQuery,
                        imageBase64List,
                        conversationHistory,
                        summaryRec,
                        listener
                );
                // Safety net: if user shared allergy, height, age, gender, or blood group and LLM missed tool call, persist it!
                if (!cloudReply.toolsExecuted.contains("update_patient_info")) {
                    ProfileUpdate missed = extractBasicProfileUpdate(userQuery);
                    if (missed != null && missed.hasChanges()) {
                        AiToolExecutor.ExecutionOutcome outcome = applyProfileUpdateViaTool(store, missed);
                        if (outcome.mutatedData) {
                            List<String> toolsWithProfile = new ArrayList<>(cloudReply.toolsExecuted);
                            toolsWithProfile.add("update_patient_info");
                            return new AiReply(cloudReply.text, true, true, toolsWithProfile, cloudReply.cloudError);
                        }
                    }
                }
                return cloudReply;
            } catch (Exception e) {
                try {
                    Log.w(TAG, "Cloudflare AI request failed, using offline fallback", e);
                } catch (Throwable ignored) {
                }
                AiReply fallback = runOfflineTurn(store, patient, userQuery);
                return new AiReply(fallback.text, false, fallback.dataMutated,
                        fallback.toolsExecuted, e.getMessage());
            }
        }

        return runOfflineTurn(store, patient, userQuery);
    }

    private static AiToolExecutor.ExecutionOutcome applyProfileUpdateViaTool(AiToolExecutor.ToolDataStore store,
                                                                              ProfileUpdate u) {
        JSONObject args = new JSONObject();
        try {
            if (u.age != null) args.put("age", u.age);
            if (u.gender != null) args.put("gender", u.gender);
            if (u.heightFt != null) args.put("height_ft", u.heightFt);
            if (u.heightIn != null) args.put("height_in", u.heightIn);
            if (u.allergies != null) args.put("allergies", u.allergies);
            if (u.bloodGroup != null) args.put("blood_group", u.bloodGroup);
        } catch (JSONException ignored) {
        }
        return AiToolExecutor.executeTool(store, "update_patient_info", args);
    }

    private static AiReply runOfflineTurn(AiToolExecutor.ToolDataStore store,
                                          PatientContext patient, String userQuery) {
        boolean mutated = false;
        List<String> tools = new ArrayList<>();
        ProfileUpdate profileUpdate = extractBasicProfileUpdate(userQuery);
        PatientContext effectiveCtx = patient;

        if (profileUpdate != null) {
            AiToolExecutor.ExecutionOutcome outcome = applyProfileUpdateViaTool(store, profileUpdate);
            mutated = outcome.mutatedData;
            if (mutated) {
                tools.add("update_patient_info");
                DatabaseHelper.UserRecord updated = store.getUser();
                if (updated != null) {
                    effectiveCtx = new PatientContext(
                            updated.name, updated.age, updated.gender, updated.heightFt, updated.heightIn,
                            updated.bloodGroup, updated.allergies, updated.chronicConditions,
                            patient.medicines, patient.prescriptions, patient.vitals,
                            patient.adherence, patient.waterLog, patient.appointments
                    );
                }
            }
        }

        String advice = generateOfflineHealthAdvice(effectiveCtx, userQuery);
        if (mutated) {
            advice = "Saved your basic info ("
                    + (effectiveCtx.age > 0 ? "Age: " + effectiveCtx.age : "")
                    + (effectiveCtx.age > 0 && !effectiveCtx.gender.isEmpty() ? ", " : "")
                    + (!effectiveCtx.gender.isEmpty() ? "Gender: " + effectiveCtx.gender : "")
                    + ").\n\n" + advice;
        }
        return new AiReply(advice, false, mutated, tools, null);
    }

    /**
     * Executes a full multi-round Cloudflare Workers AI chat completion request against
     * @cf/google/gemma-4-26b-a4b-it with thinking mode OFF (enable_thinking: false) and
     * automatic tool-call execution + result feedback.
     */
    public static AiReply callCloudflareGemmaWithTools(HttpTransport transport,
                                                     String accountId,
                                                     String apiToken,
                                                     AiToolExecutor.ToolDataStore store,
                                                     PatientContext patient,
                                                     String userQuery,
                                                     List<JSONObject> conversationHistory)
            throws IOException, JSONException {
        if (conversationHistory == null) {
            conversationHistory = new ArrayList<>();
        }

        // Snapshot history before appending so failed network turns don't corrupt state
        int originalHistorySize = conversationHistory.size();
        boolean anyMutation = false;
        List<String> executedTools = new ArrayList<>();

        try {
            conversationHistory.add(new JSONObject()
                    .put("role", "user")
                    .put("content", userQuery));

            String url = CloudflareConfig.buildChatCompletionsUrl(accountId);
            JSONArray toolDefs = AiToolExecutor.buildToolDefinitions();

            for (int round = 0; round <= MAX_TOOL_ROUNDS; round++) {
                boolean allowMoreTools = round < MAX_TOOL_ROUNDS;
                JSONArray messagesPayload = new JSONArray();
                messagesPayload.put(new JSONObject()
                        .put("role", "system")
                        .put("content", buildSystemInstruction(patient, userQuery)));
                for (JSONObject msg : conversationHistory) {
                    messagesPayload.put(msg);
                }

                JSONObject requestBody = buildCloudflareRequestBody(
                        messagesPayload,
                        toolDefs,
                        allowMoreTools ? "auto" : "none"
                );

                HttpResponse resp = transport.postJson(url, apiToken, requestBody.toString());
                if (resp.statusCode < 200 || resp.statusCode >= 300) {
                    throw new IOException("Cloudflare Workers AI HTTP " + resp.statusCode + ": " + resp.body);
                }

                JSONObject root = new JSONObject(resp.body);
                if (root.has("success") && !root.optBoolean("success", true)) {
                    throw new IOException("Cloudflare API error: " + root.optString("errors", resp.body));
                }

                // Support both direct OpenAI format and {"result": {...}} envelope
                JSONObject envelope = root.has("choices") ? root : root.optJSONObject("result");
                if (envelope == null) {
                    envelope = root;
                }

                JSONArray choices = envelope.optJSONArray("choices");
                if (choices == null || choices.length() == 0) {
                    // Fallback for native text-only {"response": "..."} output
                    String directText = stripThinkingTags(envelope.optString("response", ""));
                    if (!directText.isEmpty()) {
                        conversationHistory.add(new JSONObject()
                                .put("role", "assistant")
                                .put("content", directText));
                        trimHistory(conversationHistory);
                        return new AiReply(directText, true, anyMutation, executedTools, null);
                    }
                    throw new IOException("Cloudflare AI returned no choices");
                }

                JSONObject firstChoice = choices.getJSONObject(0);
                JSONObject assistantMsg = firstChoice.optJSONObject("message");
                if (assistantMsg == null) {
                    throw new IOException("Cloudflare AI response missing message object");
                }

                JSONArray toolCalls = extractNormalizedToolCalls(assistantMsg);
                if (toolCalls != null && toolCalls.length() > 0 && allowMoreTools) {
                    // Preserve exact assistant tool_calls turn in conversation history
                    JSONObject recordedAssistant = new JSONObject()
                            .put("role", "assistant")
                            .put("tool_calls", toolCalls);
                    String rawContent = assistantMsg.isNull("content") ? null : assistantMsg.optString("content", null);
                    if (rawContent != null && !rawContent.trim().isEmpty()) {
                        recordedAssistant.put("content", stripThinkingTags(rawContent));
                    } else {
                        recordedAssistant.put("content", JSONObject.NULL);
                    }
                    conversationHistory.add(recordedAssistant);

                    for (int i = 0; i < toolCalls.length(); i++) {
                        JSONObject call = toolCalls.getJSONObject(i);
                        String callId = call.optString("id", "call_" + round + "_" + i);
                        JSONObject fn = call.getJSONObject("function");
                        String toolName = fn.getString("name");
                        Object rawArgs = fn.has("arguments") ? fn.get("arguments") : "{}";

                        AiToolExecutor.ExecutionOutcome outcome =
                                AiToolExecutor.executeTool(store, toolName, rawArgs);
                        executedTools.add(toolName);
                        if (outcome.mutatedData) {
                            anyMutation = true;
                        }

                        conversationHistory.add(new JSONObject()
                                .put("role", "tool")
                                .put("tool_call_id", callId)
                                .put("content", outcome.jsonOutput));
                    }
                    continue;
                }

                String finalContent = assistantMsg.isNull("content")
                        ? ""
                        : stripThinkingTags(assistantMsg.optString("content", ""));
                if (finalContent.isEmpty()) {
                    throw new IOException("Cloudflare AI returned an empty response");
                }

                conversationHistory.add(new JSONObject()
                        .put("role", "assistant")
                        .put("content", finalContent));
                trimHistory(conversationHistory);
                return new AiReply(finalContent, true, anyMutation, executedTools, null);
            }

            throw new IOException("Exceeded maximum tool-calling rounds");
        } catch (IOException | JSONException ex) {
            while (conversationHistory.size() > originalHistorySize) {
                conversationHistory.remove(conversationHistory.size() - 1);
            }
            throw ex;
        }
    }

    /**
     * Builds the request payload for Cloudflare Workers AI /ai/v1/chat/completions
     * using @cf/google/gemma-4-26b-a4b-it with thinking explicitly disabled.
     */
    public static JSONObject buildCloudflareRequestBody(JSONArray messages,
                                                       JSONArray tools,
                                                       String toolChoice) throws JSONException {
        return buildCloudflareRequestBody(messages, tools, toolChoice, false);
    }

    public static JSONObject buildCloudflareRequestBody(JSONArray messages,
                                                       JSONArray tools,
                                                       String toolChoice,
                                                       boolean stream) throws JSONException {
        JSONObject body = new JSONObject();
        body.put("model", CloudflareConfig.MODEL_ID);
        body.put("messages", messages);
        body.put("temperature", 0.4);
        body.put("max_completion_tokens", 1024);
        body.put("stream", stream);

        // Explicitly disable Gemma 4 thinking/reasoning mode per Cloudflare Workers AI schema
        body.put("chat_template_kwargs", new JSONObject()
                .put("enable_thinking", false));

        if (tools != null && tools.length() > 0) {
            body.put("tools", tools);
            body.put("tool_choice", toolChoice != null ? toolChoice : "auto");
            body.put("parallel_tool_calls", true);
        }
        return body;
    }

    private static class ToolCallAccumulator {
        String id = "";
        String type = "function";
        final StringBuilder nameBuf = new StringBuilder();
        final StringBuilder argsBuf = new StringBuilder();
    }

    /**
     * Streaming + multimodal variant of Cloudflare Gemma 4 26B tool-calling engine.
     * Supports live SSE token streaming, incremental delta tool_calls accumulation,
     * Base64 image attachments, and non-SSE fallback JSON envelopes.
     */
    public static AiReply callCloudflareGemmaWithToolsStream(StreamingHttpTransport streamTransport,
                                                           String accountId,
                                                           String apiToken,
                                                           AiToolExecutor.ToolDataStore store,
                                                           PatientContext patient,
                                                           String userQuery,
                                                           String imageBase64,
                                                           List<JSONObject> conversationHistory,
                                                           StreamListener listener)
            throws IOException, JSONException {
        List<String> images = (imageBase64 != null && !imageBase64.trim().isEmpty())
                ? Collections.singletonList(imageBase64.trim())
                : Collections.emptyList();
        return callCloudflareGemmaWithToolsStream(streamTransport, accountId, apiToken, store, patient,
                userQuery, images, conversationHistory, null, listener);
    }

    public static AiReply callCloudflareGemmaWithToolsStream(StreamingHttpTransport streamTransport,
                                                           String accountId,
                                                           String apiToken,
                                                           AiToolExecutor.ToolDataStore store,
                                                           PatientContext patient,
                                                           String userQuery,
                                                           List<String> imageBase64List,
                                                           List<JSONObject> conversationHistory,
                                                           DatabaseHelper.AiConversationSummaryRecord summaryRec,
                                                           StreamListener listener)
            throws IOException, JSONException {
        if (conversationHistory == null) {
            conversationHistory = new ArrayList<>();
        }

        List<String> validImages = normalizeImageBase64List(imageBase64List);
        int imageCount = validImages.size();
        boolean hasImage = imageCount > 0;
        String effectivePrompt = (userQuery != null && !userQuery.trim().isEmpty())
                ? userQuery.trim()
                : (imageCount > 1
                ? "Please inspect all " + imageCount + " uploaded medical images, explain all findings, and compare with my MediTrack records."
                : "Please inspect this uploaded medical image, explain its findings, and compare with my MediTrack records.");

        int originalHistorySize = conversationHistory.size();
        boolean anyMutation = false;
        List<String> executedTools = new ArrayList<>();
        AgentTurnTransaction tx = new AgentTurnTransaction();
        boolean attemptedActionAuditRecovery = false;
        boolean lastRoundSafetyBlockedOrRolledBack = false;
        String lastToolErrorReason = "";
        store.setDeferSync(true);

        try {
            JSONObject userMsg = buildUserMessage(effectivePrompt, validImages);
            int userMsgIndex = conversationHistory.size();
            conversationHistory.add(userMsg);

            String url = CloudflareConfig.buildChatCompletionsUrl(accountId);
            JSONArray toolDefs = AiToolExecutor.buildToolDefinitions();

            if (listener != null) {
                String statusMsg = imageCount > 1
                        ? "Analyzing " + imageCount + " uploaded photos…"
                        : (hasImage ? "Analyzing uploaded photo…" : "Thinking…");
                listener.onStatusUpdate(statusMsg);
            }

            for (int round = 0; round <= MAX_TOOL_ROUNDS; round++) {
                boolean allowMoreTools = round < MAX_TOOL_ROUNDS;
                JSONArray messagesPayload = new JSONArray();
                messagesPayload.put(new JSONObject()
                        .put("role", "system")
                        .put("content", buildSystemInstruction(patient, effectivePrompt, summaryRec)));
                for (JSONObject msg : conversationHistory) {
                    messagesPayload.put(msg);
                }

                JSONObject requestBody = buildCloudflareRequestBody(
                        messagesPayload,
                        toolDefs,
                        allowMoreTools ? "auto" : "none",
                        true
                );

                final StringBuilder streamedContent = new StringBuilder();
                final TreeMap<Integer, ToolCallAccumulator> accMap = new TreeMap<>();
                final Map<String, Integer> tcIdToKey = new HashMap<>();
                final Map<Integer, Integer> tcWireIndexToKey = new HashMap<>();
                final int[] tcNextKey = {0};
                final boolean hidePartialStream = !attemptedActionAuditRecovery && allowMoreTools;

                HttpResponse resp = streamTransport.postJsonStream(url, apiToken, requestBody.toString(), payload -> {
                    JSONObject chunk = new JSONObject(payload);
                    if (chunk.has("error") && !chunk.isNull("error")) {
                        throw new IOException("Cloudflare AI stream error: " + chunk.optString("error"));
                    }
                    if (chunk.has("success") && !chunk.optBoolean("success", true)) {
                        throw new IOException("Cloudflare API error: " + chunk.optString("errors", payload));
                    }
                    JSONObject envelope = chunk.has("choices") ? chunk : chunk.optJSONObject("result");
                    if (envelope == null) envelope = chunk;
                    JSONArray choices = envelope.optJSONArray("choices");
                    if (choices == null || choices.length() == 0) {
                        return;
                    }
                    JSONObject firstChoice = choices.getJSONObject(0);
                    JSONObject delta = firstChoice.optJSONObject("delta");
                    if (delta == null) {
                        delta = firstChoice.optJSONObject("message");
                    }
                    if (delta == null) return;

                    if (delta.has("tool_calls") && !delta.isNull("tool_calls")) {
                        JSONArray tcArr = delta.getJSONArray("tool_calls");
                        for (int i = 0; i < tcArr.length(); i++) {
                            JSONObject tc = tcArr.getJSONObject(i);
                            String idPart = (tc.has("id") && !tc.isNull("id")) ? tc.optString("id", "").trim() : "";
                            boolean hasWireIdx = tc.has("index") && !tc.isNull("index");
                            int wireIdx = hasWireIdx ? tc.optInt("index", i) : i;

                            Integer key = null;
                            if (!idPart.isEmpty()) {
                                key = tcIdToKey.get(idPart);
                                if (key == null) {
                                    key = tcNextKey[0]++;
                                    tcIdToKey.put(idPart, key);
                                }
                                tcWireIndexToKey.put(wireIdx, key);
                            } else {
                                key = tcWireIndexToKey.get(wireIdx);
                                if (key == null) {
                                    key = tcNextKey[0]++;
                                    tcWireIndexToKey.put(wireIdx, key);
                                }
                            }

                            ToolCallAccumulator acc = accMap.get(key);
                            if (acc == null) {
                                acc = new ToolCallAccumulator();
                                accMap.put(key, acc);
                            }
                            if (!idPart.isEmpty()) {
                                acc.id = idPart;
                            }
                            if (tc.has("type") && !tc.isNull("type")) {
                                String typePart = tc.getString("type");
                                if (!typePart.isEmpty()) acc.type = typePart;
                            }
                            JSONObject fn = tc.optJSONObject("function");
                            if (fn != null) {
                                if (fn.has("name") && !fn.isNull("name")) {
                                    String nPart = fn.getString("name");
                                    // Avoid duplicating identical non-incremental name repeats on broken streams
                                    if (!nPart.isEmpty() && !nPart.equals(acc.nameBuf.toString())) {
                                        acc.nameBuf.append(nPart);
                                    }
                                }
                                if (fn.has("arguments") && !fn.isNull("arguments")) {
                                    acc.argsBuf.append(fn.getString("arguments"));
                                }
                            }
                        }
                    }

                    if (delta.has("content") && !delta.isNull("content")) {
                        String token = delta.getString("content");
                        if (!token.isEmpty()) {
                            streamedContent.append(token);
                            if (listener != null && accMap.isEmpty()) {
                                String visible = stripPartialThinkingForDisplay(streamedContent.toString());
                                if (!visible.isEmpty() && (!hidePartialStream || !looksLikeClaimedAction(visible))) {
                                    listener.onContentDelta(visible);
                                }
                            }
                        }
                    }
                });

                if (resp.statusCode < 200 || resp.statusCode >= 300) {
                    throw new IOException("Cloudflare Workers AI HTTP " + resp.statusCode + ": " + resp.body);
                }

                // Fallback if endpoint returned a full non-SSE JSON body despite stream=true
                JSONArray assembledToolCalls = null;
                String finalContent = null;
                if (!resp.body.isEmpty() && streamedContent.length() == 0 && accMap.isEmpty()) {
                    JSONObject root = new JSONObject(resp.body);
                    if (root.has("success") && !root.optBoolean("success", true)) {
                        throw new IOException("Cloudflare API error: " + root.optString("errors", resp.body));
                    }
                    JSONObject envelope = root.has("choices") ? root : root.optJSONObject("result");
                    if (envelope == null) envelope = root;
                    JSONArray choices = envelope.optJSONArray("choices");
                    if (choices != null && choices.length() > 0) {
                        JSONObject assistantMsg = choices.getJSONObject(0).optJSONObject("message");
                        if (assistantMsg != null) {
                            assembledToolCalls = extractNormalizedToolCalls(assistantMsg);
                            if (!assistantMsg.isNull("content")) {
                                finalContent = stripThinkingTags(assistantMsg.optString("content", ""));
                            }
                        }
                    } else {
                        finalContent = stripThinkingTags(envelope.optString("response", ""));
                    }
                } else {
                    if (!accMap.isEmpty()) {
                        assembledToolCalls = new JSONArray();
                        int fallbackIdx = 0;
                        for (ToolCallAccumulator acc : accMap.values()) {
                            String name = acc.nameBuf.toString().trim();
                            if (name.isEmpty()) continue;
                            String callId = !acc.id.isEmpty() ? acc.id : "call_" + round + "_" + fallbackIdx;
                            String args = normalizeToolArgsJsonString(acc.argsBuf.toString());
                            assembledToolCalls.put(new JSONObject()
                                    .put("id", callId)
                                    .put("type", "function")
                                    .put("function", new JSONObject()
                                            .put("name", name)
                                            .put("arguments", args)));
                            fallbackIdx++;
                        }
                        if (assembledToolCalls.length() == 0) {
                            assembledToolCalls = null;
                        }
                    }
                    finalContent = stripThinkingTags(streamedContent.toString());
                }

                if (assembledToolCalls != null && assembledToolCalls.length() > 0 && allowMoreTools) {
                    JSONObject recordedAssistant = new JSONObject()
                            .put("role", "assistant")
                            .put("tool_calls", assembledToolCalls);
                    if (finalContent != null && !finalContent.isEmpty()) {
                        recordedAssistant.put("content", finalContent);
                    } else {
                        recordedAssistant.put("content", JSONObject.NULL);
                    }
                    conversationHistory.add(recordedAssistant);

                    List<String> roundToolLabels = new ArrayList<>();
                    for (int i = 0; i < assembledToolCalls.length(); i++) {
                        String tName = assembledToolCalls.getJSONObject(i).getJSONObject("function").getString("name");
                        roundToolLabels.add(friendlyToolStatusLabel(tName));
                    }
                    if (listener != null && !roundToolLabels.isEmpty()) {
                        listener.onStatusUpdate(joinStrings(", ", roundToolLabels) + "…");
                    }

                    for (int i = 0; i < assembledToolCalls.length(); i++) {
                        JSONObject call = assembledToolCalls.getJSONObject(i);
                        String callId = call.optString("id", "call_" + round + "_" + i);
                        JSONObject fn = call.getJSONObject("function");
                        String toolName = fn.getString("name");
                        Object rawArgs = fn.has("arguments") ? fn.get("arguments") : "{}";

                        AiToolExecutor.ExecutionOutcome outcome =
                                AiToolExecutor.executeTool(store, toolName, rawArgs, tx);
                        executedTools.add(toolName);
                        if (outcome.mutatedData) {
                            anyMutation = true;
                            lastRoundSafetyBlockedOrRolledBack = false;
                            lastToolErrorReason = "";
                        }
                        if (outcome.rolledBack || outcome.safetyBlocked) {
                            lastRoundSafetyBlockedOrRolledBack = true;
                            try {
                                JSONObject errObj = new JSONObject(outcome.jsonOutput);
                                String errMsg = errObj.optString("error", "");
                                if (!errMsg.isEmpty()) {
                                    lastToolErrorReason = errMsg;
                                }
                            } catch (Exception ignored) {
                            }
                        }

                        conversationHistory.add(new JSONObject()
                                .put("role", "tool")
                                .put("tool_call_id", callId)
                                .put("content", outcome.jsonOutput));
                    }
                    continue;
                }

                if (finalContent == null || finalContent.isEmpty()) {
                    throw new IOException("Cloudflare AI returned an empty response");
                }

                // Anti-hallucination verification audit: if the model claims it saved/added/updated/deleted
                // records while ZERO verified mutations occurred, inject a recovery tool round BEFORE replying!
                if (!attemptedActionAuditRecovery && allowMoreTools
                        && tx.isEmpty() && looksLikeClaimedAction(finalContent)) {
                    attemptedActionAuditRecovery = true;
                    if (listener != null) {
                        listener.onStatusUpdate("Verifying and executing requested actions…");
                    }
                    conversationHistory.add(new JSONObject()
                            .put("role", "assistant")
                            .put("content", finalContent));
                    conversationHistory.add(new JSONObject()
                            .put("role", "user")
                            .put("content", "[SYSTEM VERIFICATION AUDIT FAILURE] Your previous response claimed changes were saved in MediTrack, "
                                    + "but database verification found ZERO records added, updated, deleted, or scheduled! "
                                    + "You MUST call the real MediTrack tool(s) right now (`add_medicine`, `update_medicine`, `delete_medicine`, "
                                    + "`add_prescription`, `log_health_vital`, `add_appointment`, `update_patient_info`, `mark_medicine_status`, etc.) "
                                    + "to execute ALL changes requested by the user — or if impossible/blocked, state honestly that nothing was saved."));
                    continue;
                }

                boolean isBanglaReply = isBengaliOrBanglish(effectivePrompt);

                // Compact historical multimodal base64 images so subsequent turns stay fast
                if (hasImage && userMsgIndex < conversationHistory.size()) {
                    String compactPrefix = imageCount > 1
                            ? "[User attached " + imageCount + " medical images] "
                            : "[User attached a medical image] ";
                    conversationHistory.set(userMsgIndex, new JSONObject()
                            .put("role", "user")
                            .put("content", compactPrefix + effectivePrompt));
                }

                // Run end-of-turn DB verification + critical safety audit + automatic LIFO rollback
                boolean finalMutated = false;
                boolean rolledBack = false;
                List<String> verifiedList = Collections.emptyList();

                if (!tx.isEmpty()) {
                    if (listener != null) {
                        listener.onStatusUpdate("Verifying database & safety…");
                    }
                    AgentTurnTransaction.VerificationReport report = tx.verify(store);
                    if (!report.passed) {
                        boolean rollbackSucceeded = tx.rollbackAll(store);
                        rolledBack = true;
                        finalMutated = false;
                        finalContent = buildRollbackReplyMessage(isBanglaReply, report.failureReason, rollbackSucceeded);
                    } else {
                        finalMutated = true;
                        verifiedList = report.verifiedSummaries;
                        store.commitDeferredSync();
                        finalContent = appendVerificationReceipt(finalContent, isBanglaReply, report.verifiedSummaries);
                    }
                } else {
                    if (lastRoundSafetyBlockedOrRolledBack) {
                        rolledBack = true;
                        if (looksLikeClaimedAction(finalContent)) {
                            finalContent = buildRollbackReplyMessage(isBanglaReply, lastToolErrorReason, true);
                        }
                    } else if (looksLikeClaimedAction(finalContent)) {
                        rolledBack = true;
                        finalContent = buildUnverifiedClaimWarning(isBanglaReply);
                    } else {
                        store.commitDeferredSync();
                    }
                }

                conversationHistory.add(new JSONObject()
                        .put("role", "assistant")
                        .put("content", finalContent));
                trimHistory(conversationHistory);
                if (listener != null) {
                    listener.onContentDelta(finalContent);
                }
                return new AiReply(finalContent, true, finalMutated, executedTools, null, rolledBack, verifiedList);
            }

            throw new IOException("Exceeded maximum tool-calling rounds");
        } catch (IOException | JSONException ex) {
            tx.rollbackAll(store);
            store.setDeferSync(false);
            while (conversationHistory.size() > originalHistorySize) {
                conversationHistory.remove(conversationHistory.size() - 1);
            }
            throw ex;
        } finally {
            store.setDeferSync(false);
        }
    }

    public static JSONObject buildUserMessage(String text, String imageBase64) throws JSONException {
        List<String> single = (imageBase64 != null && !imageBase64.trim().isEmpty())
                ? Collections.singletonList(imageBase64.trim())
                : Collections.emptyList();
        return buildUserMessage(text, single);
    }

    /**
     * Builds an OpenAI-compatible user message supporting zero, one, or multiple Base64/data-URI images.
     */
    public static JSONObject buildUserMessage(String text, List<String> imageBase64List) throws JSONException {
        String safeText = text != null ? text : "";
        List<String> validImages = normalizeImageBase64List(imageBase64List);
        if (validImages.isEmpty()) {
            return new JSONObject()
                    .put("role", "user")
                    .put("content", safeText);
        }
        JSONArray parts = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", safeText));
        for (String trimmedImg : validImages) {
            String dataUrl = trimmedImg.startsWith("data:")
                    ? trimmedImg
                    : "data:image/jpeg;base64," + trimmedImg;
            parts.put(new JSONObject()
                    .put("type", "image_url")
                    .put("image_url", new JSONObject()
                            .put("url", dataUrl)
                            .put("detail", "auto")));
        }
        return new JSONObject()
                .put("role", "user")
                .put("content", parts);
    }

    private static List<String> normalizeImageBase64List(List<String> rawImages) {
        if (rawImages == null || rawImages.isEmpty()) return Collections.emptyList();
        List<String> clean = new ArrayList<>();
        for (String item : rawImages) {
            if (item != null && !item.trim().isEmpty()) {
                clean.add(item.trim());
            }
        }
        return clean;
    }

    private static String friendlyToolStatusLabel(String toolName) {
        if ("get_medications".equals(toolName)) return "Checking medicines";
        if ("add_medicine".equals(toolName)) return "Adding medicines & alarms";
        if ("update_medicine".equals(toolName)) return "Updating medicine schedule";
        if ("delete_medicine".equals(toolName)) return "Removing medicine";
        if ("mark_medicine_status".equals(toolName)) return "Updating medicine status";
        if ("check_medicine_safety".equals(toolName)) return "Checking allergy safety";
        if ("get_prescriptions".equals(toolName)) return "Reading prescriptions";
        if ("add_prescription".equals(toolName)) return "Saving prescription";
        if ("update_prescription".equals(toolName)) return "Updating prescription";
        if ("delete_prescription".equals(toolName)) return "Removing prescription";
        if ("get_health_vitals".equals(toolName)) return "Analyzing vitals";
        if ("log_health_vital".equals(toolName)) return "Saving vital reading";
        if ("delete_vital".equals(toolName)) return "Removing vital reading";
        if ("update_patient_info".equals(toolName)) return "Updating profile";
        if ("get_patient_profile".equals(toolName)) return "Loading profile";
        if ("log_water_intake".equals(toolName)) return "Logging water intake";
        if ("get_water_and_appointments".equals(toolName)) return "Checking schedule";
        if ("add_appointment".equals(toolName)) return "Scheduling appointment";
        if ("update_appointment_status".equals(toolName)) return "Updating appointment";
        if ("delete_appointment".equals(toolName)) return "Cancelling appointment";
        if ("get_adherence_and_emergency_summary".equals(toolName)) return "Checking adherence & SOS";
        if ("update_app_settings".equals(toolName)) return "Updating app settings";
        if ("verify_recent_changes".equals(toolName)) return "Verifying changes";
        return "Checking records";
    }

    private static final Pattern CLAIMED_ACTION_EN = Pattern.compile(
            "\\b(?:successfully added|i have added|i've added|i added|have been added|"
                    + "added (?:all|the|these|your|it)|saved to your|successfully saved|i have saved|"
                    + "i saved|updated your|successfully updated|i have updated|i updated|"
                    + "deleted|removed|marked .*? as|logged (?:your|the)|scheduled (?:your|an)|"
                    + "alarms? (?:are |have been )?set)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CLAIMED_ACTION_BN = Pattern.compile(
            "(?:যুক্ত করে দিয়েছি|যুক্ত করেছি|যোগ করে দিয়েছি|যোগ করেছি|সেভ করে দিয়েছি|সেভ করেছি|"
                    + "সংরক্ষণ করেছি|সংরক্ষণ করে দিয়েছি|সংরক্ষিত হয়েছে|যুক্ত হয়েছে|"
                    + "আপডেট করে দিয়েছি|আপডেট করেছি|ডিলিট করেছি|মুছে ফেলেছি|"
                    + "শিডিউল করেছি|রিমাইন্ডার সেট করেছি|লগ করেছি|পরিবর্তন করেছি)"
    );

    private static final Pattern NEGATION_OR_QUESTION_MODIFIER = Pattern.compile(
            "(?:হয়নি|করিনি|পারিনি|যায়নি|নেই|করা সম্ভব হয়নি|করতে চান|যোগ করব|যুক্ত করব|"
                    + "not added|not saved|couldn't|could not|failed|unable to|no changes|"
                    + "rolled back|would you like|shall i|do you want me to|\\?\\s*$)",
            Pattern.CASE_INSENSITIVE
    );

    /**
     * Detects whether a draft assistant response asserts that database/alarm changes were
     * completed, used by the verification gate to catch unexecuted hallucinated claims.
     */
    public static boolean looksLikeClaimedAction(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String t = text.trim();
        if (NEGATION_OR_QUESTION_MODIFIER.matcher(t).find()) {
            return false;
        }
        return CLAIMED_ACTION_EN.matcher(t).find() || CLAIMED_ACTION_BN.matcher(t).find();
    }

    private static String appendVerificationReceipt(String content, boolean bangla, List<String> actions) {
        if (actions == null || actions.isEmpty()) return content;
        if (bangla) {
            return content + "\n\n**যাচাইকৃত (Verified):** ডাটাবেসে " + actions.size()
                    + "টি কাজ সফলভাবে সংরক্ষণ ও যাচাই করা হয়েছে।";
        }
        return content + "\n\n**Verified:** " + actions.size()
                + " action(s) saved and verified in MediTrack.";
    }

    private static String buildRollbackReplyMessage(boolean bangla, String reason, boolean rollbackSucceeded) {
        String safeReason = reason != null && !reason.trim().isEmpty() ? reason.trim() : "Verification failed";
        if (bangla) {
            return "**সুরক্ষা ও যাচাইকরণ সতর্কতা (Verification Failed • Rollback)**\n\n"
                    + "অনুরোধকৃত কাজটি যাচাইকরণের সময় সমস্যার কারণে সম্পন্ন করা যায়নি:\n"
                    + "- **কারণ:** " + safeReason + "\n\n"
                    + (rollbackSucceeded
                    ? "সতর্কতামূলক নিরাপত্তার জন্য এই ধাপের সব পরিবর্তন সম্পূর্ণভাবে **রোলব্যাক (Rollback)** করা হয়েছে এবং আপনার আগের রেকর্ড অক্ষত আছে। নিশ্চিত হলে বা সঠিক তথ্য দিলে আমি আবার চেষ্টা করব।"
                    : "কিছু পরিবর্তন রোলব্যাক করার চেষ্টা করা হয়েছে—দয়া করে আপনার তালিকা একবার যাচাই করে নিন।");
        }
        return "**Safety & Verification Alert (Rolled Back)**\n\n"
                + "Your requested change did not pass verification:\n"
                + "- **Reason:** " + safeReason + "\n\n"
                + (rollbackSucceeded
                ? "For clinical safety, all changes from this step have been cleanly **rolled back** so your existing MediTrack records remain unchanged. Please confirm or clarify to proceed."
                : "Rollback attempted — please verify your active MediTrack records.");
    }

    private static String buildUnverifiedClaimWarning(boolean bangla) {
        if (bangla) {
            return "**যাচাইকরণ সতর্কতা (Verification Failed)**\n\n"
                    + "ডাটাবেস যাচাই করে দেখা গেছে কোনো ওষুধ বা তথ্য এখনো সংরক্ষিত হয়নি। "
                    + "কোন ওষুধ বা তথ্য যোগ বা পরিবর্তন করতে হবে তা স্পষ্টভাবে বললে (যেমন ওষুধের নাম, মাত্রা ও সময়), আমি সাথে সাথে টুল চালিয়ে সংরক্ষণ ও যাচাই করে দেব।";
        }
        return "**Verification Alert**\n\n"
                + "Database verification confirmed that no changes were actually saved in MediTrack for this turn. "
                + "Please confirm the exact medicine names, dosages, or record details you want saved so I can execute and verify them properly.";
    }

    /**
     * Normalizes OpenAI tool_calls (or legacy function_call) so arguments are always stored
     * as JSON-encoded strings and every call has a valid id and type="function".
     */
    /**
     * Ensures assistant tool call function.arguments sent back to Cloudflare Workers AI is always
     * valid JSON, avoiding HTTP 400 rejection on slightly malformed streamed arguments.
     */
    private static String normalizeToolArgsJsonString(String raw) {
        if (raw == null) return "{}";
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) return "{}";
        try {
            return new JSONObject(trimmed).toString();
        } catch (JSONException ignored) {
            // Try salvaging first balanced {...} if model appended trailing noise or a second JSON block
            int start = trimmed.indexOf('{');
            if (start >= 0) {
                int depth = 0;
                boolean inStr = false;
                boolean esc = false;
                for (int i = start; i < trimmed.length(); i++) {
                    char c = trimmed.charAt(i);
                    if (esc) {
                        esc = false;
                        continue;
                    }
                    if (c == '\\') {
                        esc = true;
                        continue;
                    }
                    if (c == '"') {
                        inStr = !inStr;
                        continue;
                    }
                    if (!inStr) {
                        if (c == '{') depth++;
                        else if (c == '}') {
                            depth--;
                            if (depth == 0) {
                                String candidate = trimmed.substring(start, i + 1);
                                try {
                                    return new JSONObject(candidate).toString();
                                } catch (JSONException ignored2) {
                                }
                                break;
                            }
                        }
                    }
                }
            }
            return "{}";
        }
    }

    private static JSONArray extractNormalizedToolCalls(JSONObject assistantMsg) throws JSONException {
        JSONArray rawCalls = assistantMsg.optJSONArray("tool_calls");
        if (rawCalls != null && rawCalls.length() > 0) {
            JSONArray normalized = new JSONArray();
            for (int i = 0; i < rawCalls.length(); i++) {
                JSONObject item = rawCalls.getJSONObject(i);
                String id = item.optString("id", "").trim();
                if (id.isEmpty()) id = "call_" + i;

                JSONObject fn = item.optJSONObject("function");
                if (fn == null) continue;
                String name = fn.optString("name", "").trim();
                if (name.isEmpty()) continue;

                Object rawArgs = fn.has("arguments") ? fn.get("arguments") : "{}";
                String argsStr = (rawArgs instanceof JSONObject)
                        ? rawArgs.toString()
                        : normalizeToolArgsJsonString(rawArgs == null || rawArgs == JSONObject.NULL ? "{}" : String.valueOf(rawArgs));

                normalized.put(new JSONObject()
                        .put("id", id)
                        .put("type", "function")
                        .put("function", new JSONObject()
                                .put("name", name)
                                .put("arguments", argsStr)));
            }
            return normalized;
        }

        // Legacy function_call fallback
        JSONObject legacyFn = assistantMsg.optJSONObject("function_call");
        if (legacyFn != null && !legacyFn.optString("name", "").trim().isEmpty()) {
            Object rawArgs = legacyFn.has("arguments") ? legacyFn.get("arguments") : "{}";
            String argsStr = (rawArgs instanceof JSONObject) ? rawArgs.toString() : String.valueOf(rawArgs);
            return new JSONArray().put(new JSONObject()
                    .put("id", "call_legacy_0")
                    .put("type", "function")
                    .put("function", new JSONObject()
                            .put("name", legacyFn.getString("name").trim())
                            .put("arguments", argsStr)));
        }
        return null;
    }

    private static void trimHistory(List<JSONObject> history) {
        while (history.size() > MAX_HISTORY_MESSAGES) {
            history.remove(0);
            // Keep history aligned cleanly on a user boundary without orphaned tool/assistant turns
            while (!history.isEmpty() && !"user".equals(history.get(0).optString("role"))) {
                history.remove(0);
            }
        }
    }

    /**
     * Strips any stray model thought tags defensively and trims whitespace.
     */
    public static String stripThinkingTags(String text) {
        if (text == null) return "";
        String cleaned = text
                .replaceAll("(?s)<\\|thought\\|>.*?<\\|thought\\|>", "")
                .replaceAll("(?s)<thought>.*?</thought>", "")
                .replaceAll("(?s)<thinking>.*?</thinking>", "")
                .replaceAll("(?s)<think>.*?</think>", "")
                .trim();
        return cleaned;
    }

    private static String stripPartialThinkingForDisplay(String text) {
        String cleaned = stripThinkingTags(text);
        cleaned = cleaned
                .replaceAll("(?s)<\\|thought\\|>.*$", "")
                .replaceAll("(?s)<thought>.*$", "")
                .replaceAll("(?s)<thinking>.*$", "")
                .replaceAll("(?s)<think>.*$", "")
                .trim();
        return cleaned;
    }

    public static boolean containsBengaliScript(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u0980' && c <= '\u09FF') {
                return true;
            }
        }
        return false;
    }

    private static final Pattern BANGLISH_WORDS = Pattern.compile(
            "\\b(?:kemon|acho|achen|bhalo|valo|amar|apnar|apni|tumi|tomar|tumar|ami|"
                    + "boyos|bosor|bochor|korbo|korte|koro|korche|khabo|khete|ki|"
                    + "keno|kobe|kothay|kivabe|koto|osud|oushod|osudh|daktar|ekhon|"
                    + "ektu|ache|nai|hobe|hoyeche|bolo|bolte|bolun|dao|den|niye|"
                    + "shoho|thakbe|dekhe|dekhao|khub|kintu|ebong|eta|seta|onek|"
                    + "kono|kotha|dhonnobad|shastho|rog|jori|matha|betha|pet)\\b",
            Pattern.CASE_INSENSITIVE
    );

    public static boolean isBengaliOrBanglish(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        if (containsBengaliScript(text)) return true;
        return BANGLISH_WORDS.matcher(text).find();
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    public static String buildSystemInstruction(PatientContext ctx) {
        return buildSystemInstruction(ctx, null, null);
    }

    public static String buildSystemInstruction(PatientContext ctx, String latestUserQuery) {
        return buildSystemInstruction(ctx, latestUserQuery, null);
    }

    public static String buildSystemInstruction(PatientContext ctx,
                                                String latestUserQuery,
                                                DatabaseHelper.AiConversationSummaryRecord summaryRec) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are MediTrack AI, an autonomous, safety-verified MediTrack Health Agent (NOT just a Q&A chatbot) inside the MediTrack Android app.\n");
        sb.append("You have FULL control over the user panel via your tools: adding/updating/deleting medicines & alarms (`add_medicine` supports batch arrays `medicines:[...]`, `update_medicine`, `delete_medicine`, `mark_medicine_status`), checking allergies/interactions (`check_medicine_safety`), managing prescriptions (`add_prescription`, `update_prescription`, `delete_prescription`), logging/deleting vitals (`log_health_vital`, `delete_vital`), scheduling/updating/cancelling appointments & reminders (`add_appointment`, `update_appointment_status`, `delete_appointment`), water intake (`log_water_intake`), full profile & emergency/caregiver Medical ID (`update_patient_info`), adherence/emergency summaries (`get_adherence_and_emergency_summary`), app settings (`update_app_settings` for language/dark mode/voice), and DB audit (`verify_recent_changes`).\n\n");
        sb.append("Rules:\n");
        sb.append("1. STRICT PER-TURN LANGUAGE RULE: NEVER write Banglish (Bengali words transliterated in English/Latin letters). ALWAYS match ONLY the language of the user's LATEST message, ignoring earlier turns' language: (a) if the LATEST message is in Bengali script OR Banglish/romanized Bengali (e.g. 'kemon acho', 'ha dao', 'amar boyos', 'ki korbo'), reply strictly in natural standard Bengali Unicode script (bn-BD); (b) if the LATEST message is in English, reply strictly in pure natural English.\n");
        sb.append("2. Keep answers clear, direct, and concise (under 240 words unless detailed breakdown is asked). Use clean **bold** labels and `- ` bullets.\n");
        sb.append("3. AUTONOMOUS EXECUTION & SHORT CONFIRMATIONS: When the user asks you to perform ANY action OR replies with a confirmation like 'Ha dao', 'Yes', 'Add them', 'Kore dao' for items previously discussed/extracted (such as a list of prescription medicines), you MUST IMMEDIATELY execute the actual tool call(s) (e.g., `add_medicine` with `medicines: [...]` for all listed items with dosage, slots, meal timing, and duration days). NEVER say you added/updated/deleted/scheduled anything unless your tool call returned `\"verified\": true`!\n");
        sb.append("4. CRITICAL SAFETY & ROLLBACK: Whenever a tool returns `\"safety_blocked\": true` or `\"rolled_back\": true` (e.g., drug allergy conflict or failed verification), NEVER tell the user the save succeeded — report the exact safety alert / rollback reason and ask confirmation before setting `confirm_safety_override=true`. Warn clearly if `warnings` notes same-ingredient overlap (e.g., paracetamol across Napa and Napadol).\n");
        sb.append("5. PROFILE & DEMOGRAPHICS: Whenever the user states age, gender, height (ft/in), blood group, allergy, chronic condition, emergency contact, or caregiver alert preference, IMMEDIATELY call `update_patient_info` before replying.\n");
        sb.append("6. MULTIMODAL IMAGES: When the user attaches one or more images (prescriptions, lab reports, medicine packs), inspect ALL attached images carefully, extract every medicine/dose/instruction, check safety against allergies/active medicines, and offer or execute adding them immediately if requested.\n\n");

        if (latestUserQuery != null && !latestUserQuery.trim().isEmpty()) {
            sb.append("=== ACTIVE TURN LANGUAGE DIRECTIVE ===\n");
            if (isBengaliOrBanglish(latestUserQuery)) {
                sb.append("The user's latest message is Bengali/Banglish -> You MUST reply ONLY in natural standard Bengali Unicode script (bn-BD). Do NOT use Latin/Banglish.\n\n");
            } else {
                sb.append("The user's latest message is English -> You MUST reply ONLY in natural standard English, even if older chat history turns were in Bengali.\n\n");
            }
        }

        sb.append("=== CURRENT PATIENT SNAPSHOT ===\n");
        sb.append("Name: ").append(ctx.name).append("\n");
        sb.append("Age: ").append(ctx.age > 0 ? ctx.age + " years" : "Not provided").append("\n");
        sb.append("Gender: ").append(!ctx.gender.isEmpty() ? ctx.gender : "Not provided").append("\n");
        sb.append("Height: ").append(!ctx.getFormattedHeight().isEmpty() ? ctx.getFormattedHeight() : "Not provided").append("\n");
        sb.append("Blood Group: ").append(!ctx.bloodGroup.isEmpty() ? ctx.bloodGroup : "Not set").append("\n");
        sb.append("Drug Allergies: ").append(!ctx.allergies.isEmpty() ? ctx.allergies : "None recorded").append("\n");
        sb.append("Chronic Conditions: ").append(!ctx.chronicConditions.isEmpty() ? ctx.chronicConditions : "None recorded").append("\n");

        if (ctx.adherence != null) {
            sb.append("30-Day Adherence: ").append(ctx.adherence.adherencePercent30d)
                    .append("%, Streak: ").append(ctx.adherence.streakDays)
                    .append(" days, Taken: ").append(ctx.adherence.totalTaken30d)
                    .append(", Missed: ").append(ctx.adherence.totalMissed30d).append("\n");
        }
        if (ctx.waterLog != null) {
            sb.append("Today's Water Intake: ").append(ctx.waterLog.glasses)
                    .append("/").append(ctx.waterLog.goal).append(" glasses\n");
        }

        sb.append("\nActive Medicines (").append(ctx.medicines.size()).append("):\n");
        if (ctx.medicines.isEmpty()) {
            sb.append("- None scheduled\n");
        } else {
            for (DatabaseHelper.MedicineRecord m : ctx.medicines) {
                sb.append("- ").append(m.medName).append(" (").append(m.dosage).append("), ")
                        .append(m.frequency).append(", ").append(m.mealTiming)
                        .append(", Times: ").append(m.timing)
                        .append(", Days Left: ").append(m.daysLeft)
                        .append(", Today: ").append(m.status).append("\n");
            }
        }

        sb.append("\nPrescriptions (").append(ctx.prescriptions.size()).append("):\n");
        if (ctx.prescriptions.isEmpty()) {
            sb.append("- None saved\n");
        } else {
            int limit = Math.min(5, ctx.prescriptions.size());
            for (int i = 0; i < limit; i++) {
                String[] rx = ctx.prescriptions.get(i);
                sb.append("- Dr. ").append(safe(rx[1])).append(" | Diagnosis: ").append(safe(rx[2]))
                        .append(" | Date: ").append(safe(rx[3]))
                        .append(" | Details: ").append(safe(rx[4]).replace("\n", "; ")).append("\n");
            }
        }

        sb.append("\nLatest Vitals:\n");
        Map<String, DatabaseHelper.VitalRecord> latestByType = getLatestVitalsByType(ctx.vitals);
        if (latestByType.isEmpty()) {
            sb.append("- No vitals recorded yet\n");
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("dd MMM hh:mm a", Locale.US);
            for (DatabaseHelper.VitalRecord v : latestByType.values()) {
                String val = VitalClassifier.TYPE_BP.equalsIgnoreCase(v.vitalType)
                        ? String.format(Locale.US, "%.0f/%.0f %s", v.valuePrimary, v.valueSecondary, v.unit)
                        : String.format(Locale.US, "%.1f %s", v.valuePrimary, v.unit);
                sb.append("- ").append(v.vitalType).append(": ").append(val)
                        .append(" (").append(v.statusLabel).append(") at ")
                        .append(fmt.format(new Date(v.recordedAt))).append("\n");
            }
        }

        String memoryBlock = AiMedicalMemoryEngine.buildMemoryPromptSection(summaryRec);
        if (!memoryBlock.isEmpty()) {
            sb.append(memoryBlock);
        }
        return sb.toString();
    }

    /**
     * Built-in context-aware health advisor that runs 100% offline using the patient's
     * personal info, prescriptions, medicines, vitals, adherence, and hydration records.
     */
    public static String generateOfflineHealthAdvice(PatientContext ctx, String query) {
        String q = query != null ? query.trim().toLowerCase(Locale.US) : "";

        if (containsAny(q, "checkup", "summary", "overview", "obostha", "kemon", "report", "full health", "analyze my health")) {
            return buildFullHealthCheckup(ctx);
        }
        if (containsAny(q, "prescription", "rx", "doctor", "diagnosis", "chikitsha")) {
            return buildPrescriptionAdvice(ctx);
        }
        if (containsAny(q, "medicine", "meds", "oshudh", "osudh", "tablet", "capsule", "dose", "allergy", "refill", "side effect")) {
            return buildMedicineAdvice(ctx);
        }
        if (containsAny(q, "vital", "bp", "pressure", "sugar", "glucose", "diabetes", "heart", "pulse", "temp", "fever", "jor", "weight", "ojon")) {
            return buildVitalsAdvice(ctx);
        }
        if (containsAny(q, "diet", "food", "khabar", "eat", "water", "pani", "hydration", "exercise", "sleep", "ghum", "lifestyle", "tip", "advice", "suggestion", "poramorso")) {
            return buildLifestyleAndDietAdvice(ctx);
        }
        if (containsAny(q, "profile", "info", "age", "boyos", "gender", "blood", "who am i", "amar info")) {
            return buildProfileSummary(ctx);
        }
        if (containsAny(q, "appointment", "visit", "chamber")) {
            return buildAppointmentAdvice(ctx);
        }
        if (containsAny(q, "hi", "hello", "hey", "salam", "assalam", "namaskar")) {
            return "Hello " + ctx.name + "! " + buildQuickHighlight(ctx)
                    + "\n\nAsk me about your medicines, prescriptions, blood pressure/sugar vitals, or personalized diet & health tips.";
        }

        return buildFullHealthCheckup(ctx);
    }

    private static String buildFullHealthCheckup(PatientContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Health Summary for ").append(ctx.name);
        if (ctx.age > 0 || !ctx.gender.isEmpty()) {
            sb.append(" (");
            if (ctx.age > 0) sb.append(ctx.age).append(" yrs");
            if (ctx.age > 0 && !ctx.gender.isEmpty()) sb.append(", ");
            if (!ctx.gender.isEmpty()) sb.append(ctx.gender);
            sb.append(")");
        }
        sb.append(":\n\n");

        int pendingCount = 0;
        List<String> refillMeds = new ArrayList<>();
        for (DatabaseHelper.MedicineRecord m : ctx.medicines) {
            if (!"Taken".equalsIgnoreCase(m.status)) pendingCount++;
            if (m.daysLeft <= 2) refillMeds.add(m.medName + " (" + m.daysLeft + "d left)");
        }
        sb.append("1. Medications: You have ").append(ctx.medicines.size()).append(" active medicine(s)");
        if (!ctx.medicines.isEmpty()) {
            sb.append(", ").append(pendingCount).append(" pending today");
        }
        if (ctx.adherence != null) {
            sb.append(". 30-day adherence is ").append(ctx.adherence.adherencePercent30d)
                    .append("% with a ").append(ctx.adherence.streakDays).append("-day streak.");
        } else {
            sb.append(".");
        }
        if (!refillMeds.isEmpty()) {
            sb.append(" Refill alert: ").append(joinList(refillMeds)).append(".");
        }

        Map<String, DatabaseHelper.VitalRecord> latest = getLatestVitalsByType(ctx.vitals);
        sb.append("\n\n2. Vitals Status: ");
        if (latest.isEmpty()) {
            sb.append("No vitals logged yet. Recording your BP, blood sugar, or temperature regularly helps me detect trends early.");
        } else {
            List<String> alerts = new ArrayList<>();
            List<String> normals = new ArrayList<>();
            for (DatabaseHelper.VitalRecord v : latest.values()) {
                String val = VitalClassifier.TYPE_BP.equalsIgnoreCase(v.vitalType)
                        ? String.format(Locale.US, "%.0f/%.0f %s", v.valuePrimary, v.valueSecondary, v.unit)
                        : String.format(Locale.US, "%.1f %s", v.valuePrimary, v.unit);
                String entry = v.vitalType + " " + val + " (" + v.statusLabel + ")";
                if (VitalClassifier.isAlertStatus(v.statusLabel) || "Elevated".equalsIgnoreCase(v.statusLabel)) {
                    alerts.add(entry);
                } else {
                    normals.add(entry);
                }
            }
            if (!alerts.isEmpty()) {
                sb.append("Needs attention: ").append(joinList(alerts)).append(".");
            }
            if (!normals.isEmpty()) {
                if (!alerts.isEmpty()) sb.append(" ");
                sb.append("Normal readings: ").append(joinList(normals)).append(".");
            }
        }

        sb.append("\n\n3. Prescriptions & Conditions: ");
        if (!ctx.chronicConditions.isEmpty()) {
            sb.append("Tracked conditions: ").append(ctx.chronicConditions).append(". ");
        }
        if (!ctx.prescriptions.isEmpty()) {
            String[] latestRx = ctx.prescriptions.get(0);
            sb.append("Latest prescription from Dr. ").append(safe(latestRx[1]))
                    .append(" for ").append(safe(latestRx[2])).append(".");
        } else {
            sb.append("No prescriptions uploaded yet.");
        }

        sb.append("\n\n4. Personalized Suggestion: ");
        appendAgeGenderSuggestion(sb, ctx);
        if (ctx.waterLog != null && ctx.waterLog.glasses < ctx.waterLog.goal) {
            sb.append(" You have had ").append(ctx.waterLog.glasses).append(" of ")
                    .append(ctx.waterLog.goal).append(" glasses of water today — try to drink ")
                    .append(ctx.waterLog.goal - ctx.waterLog.glasses).append(" more glass(es).");
        }
        sb.append("\n\nNote: This guidance is based on your MediTrack records. Please consult your doctor before changing any medication.");
        return sb.toString();
    }

    private static String buildMedicineAdvice(PatientContext ctx) {
        if (ctx.medicines.isEmpty()) {
            return ctx.name + ", you currently have no active medicines scheduled in MediTrack. "
                    + "Add your medicines from the dashboard so I can track meal timing, refill alerts, and allergy safety.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Medication Guidance for ").append(ctx.name).append(":\n\n");
        List<String> pending = new ArrayList<>();
        List<String> allergyWarnings = new ArrayList<>();
        List<String> refills = new ArrayList<>();

        for (DatabaseHelper.MedicineRecord m : ctx.medicines) {
            sb.append("- ").append(m.medName).append(" (").append(m.dosage).append("): ")
                    .append(m.mealTiming).append(" | ").append(m.timing)
                    .append(" | Today: ").append(m.status).append("\n");
            if (!"Taken".equalsIgnoreCase(m.status)) {
                pending.add(m.medName);
            }
            if (m.daysLeft <= 2) {
                refills.add(m.medName + " (" + m.daysLeft + " days left)");
            }
            MedicineSafetyChecker.SafetyResult safety = MedicineSafetyChecker.checkSafety(
                    m.medName, ctx.allergies, null, null);
            if (safety.allergyConflict) {
                allergyWarnings.add(m.medName + " (matches allergy: " + safety.matchedAllergy + ")");
            }
        }

        if (!pending.isEmpty()) {
            sb.append("\nPending today: ").append(joinList(pending)).append(". Follow the meal timing strictly to avoid stomach upset or reduced absorption.");
        } else {
            sb.append("\nGreat job! You have taken all scheduled medicines for today.");
        }
        if (!refills.isEmpty()) {
            sb.append("\nRefill reminder: ").append(joinList(refills)).append(" should be restocked soon.");
        }
        if (!allergyWarnings.isEmpty()) {
            sb.append("\nAllergy alert: ").append(joinList(allergyWarnings)).append(" — please verify with your doctor immediately.");
        }
        return sb.toString();
    }

    private static String buildPrescriptionAdvice(PatientContext ctx) {
        if (ctx.prescriptions.isEmpty()) {
            return "You haven't saved any prescriptions yet, " + ctx.name
                    + ". Open Prescriptions and scan or upload your doctor's prescription so I can review your diagnosis and treatment plan.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Prescription Review (").append(ctx.prescriptions.size()).append(" saved):\n\n");
        int count = Math.min(3, ctx.prescriptions.size());
        for (int i = 0; i < count; i++) {
            String[] rx = ctx.prescriptions.get(i);
            sb.append(i + 1).append(". Dr. ").append(safe(rx[1]))
                    .append(" (").append(safe(rx[3])).append(")\n")
                    .append("   Diagnosis: ").append(safe(rx[2])).append("\n")
                    .append("   Notes/Meds: ").append(safe(rx[4]).replace("\n", ", ")).append("\n\n");
        }
        sb.append("Advice: Make sure every medicine listed on your latest prescription has an active reminder set, ");
        if (!ctx.allergies.isEmpty()) {
            sb.append("and double-check none conflict with your recorded allergies (").append(ctx.allergies).append(").");
        } else {
            sb.append("and record any drug allergies in your Profile for automatic safety checks.");
        }
        return sb.toString();
    }

    private static String buildVitalsAdvice(PatientContext ctx) {
        Map<String, DatabaseHelper.VitalRecord> latest = getLatestVitalsByType(ctx.vitals);
        if (latest.isEmpty()) {
            return ctx.name + ", no health vitals are recorded yet. Go to Health Vitals to log your Blood Pressure, Blood Sugar, Heart Rate, Temperature, or Weight, and I will analyze your risk level.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Vitals Analysis for ").append(ctx.name).append(":\n\n");
        for (DatabaseHelper.VitalRecord v : latest.values()) {
            String val = VitalClassifier.TYPE_BP.equalsIgnoreCase(v.vitalType)
                    ? String.format(Locale.US, "%.0f/%.0f %s", v.valuePrimary, v.valueSecondary, v.unit)
                    : String.format(Locale.US, "%.1f %s", v.valuePrimary, v.unit);
            sb.append("- ").append(v.vitalType).append(": ").append(val)
                    .append(" -> ").append(v.statusLabel).append("\n");
        }

        sb.append("\nRecommendations:\n");
        DatabaseHelper.VitalRecord bp = latest.get(VitalClassifier.TYPE_BP);
        if (bp != null && (VitalClassifier.isAlertStatus(bp.statusLabel) || "Elevated".equalsIgnoreCase(bp.statusLabel))) {
            sb.append("- Your BP is ").append(bp.statusLabel)
                    .append(". Reduce excess salt, avoid stress/caffeine, take BP medicines on time, and recheck after 15 minutes of rest.\n");
        }
        DatabaseHelper.VitalRecord sugar = latest.get(VitalClassifier.TYPE_SUGAR);
        if (sugar != null && (VitalClassifier.isAlertStatus(sugar.statusLabel) || "Elevated".equalsIgnoreCase(sugar.statusLabel))) {
            sb.append("- Your Blood Sugar is ").append(sugar.statusLabel)
                    .append(". Limit sugary drinks and refined carbs, walk 20-30 minutes daily, and share this trend with your physician.\n");
        }
        DatabaseHelper.VitalRecord temp = latest.get(VitalClassifier.TYPE_TEMP);
        if (temp != null && "Fever".equalsIgnoreCase(temp.statusLabel)) {
            sb.append("- Fever detected (").append(String.format(Locale.US, "%.1f°F", temp.valuePrimary))
                    .append("). Stay well hydrated, rest, and seek medical care if fever lasts over 2-3 days.\n");
        }
        if (bp == null && sugar == null && temp == null) {
            sb.append("- Keep logging regularly so we can spot changes early.");
        }
        return sb.toString().trim();
    }

    private static String buildLifestyleAndDietAdvice(PatientContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Personalized Health & Lifestyle Suggestions for ").append(ctx.name).append(":\n\n");
        appendAgeGenderSuggestion(sb, ctx);

        String condLower = ctx.chronicConditions.toLowerCase(Locale.US);
        if (condLower.contains("diabet") || condLower.contains("sugar")) {
            sb.append("\n- Diabetes Care: Choose high-fiber foods (vegetables, oats, whole grains), eat smaller balanced meals on time, and check blood glucose regularly.");
        }
        if (condLower.contains("hypertension") || condLower.contains("pressure") || condLower.contains("bp")) {
            sb.append("\n- BP Care: Follow a low-sodium diet, include potassium-rich foods (banana, spinach), and do 30 minutes of brisk walking daily.");
        }
        if (condLower.contains("asthma")) {
            sb.append("\n- Asthma Care: Avoid dust, smoke, and sudden cold air; keep your reliever inhaler accessible at all times.");
        }

        if (ctx.waterLog != null) {
            sb.append("\n- Hydration: Today's water intake is ").append(ctx.waterLog.glasses)
                    .append("/").append(ctx.waterLog.goal).append(" glasses. Consistent hydration supports medicine absorption and kidney health.");
        }
        sb.append("\n- Sleep & Routine: Aim for 7-8 hours of quality sleep and take doses at fixed times daily.");
        return sb.toString();
    }

    private static void appendAgeGenderSuggestion(StringBuilder sb, PatientContext ctx) {
        if (ctx.age <= 0 && ctx.gender.isEmpty()) {
            sb.append("Share your age and gender (e.g., \"My age is 25, Male\") or update your Profile so I can tailor age- and gender-specific wellness advice.");
            return;
        }
        if (ctx.age > 0 && ctx.age < 18) {
            sb.append("At age ").append(ctx.age).append(", prioritize balanced nutrition, protein, calcium, outdoor activity, and strictly weight/age-appropriate dosing verified by a guardian or pediatrician.");
        } else if (ctx.age >= 18 && ctx.age < 40) {
            sb.append("In your ").append(ctx.age).append("s, build strong preventive habits: regular sleep, 150 min/week exercise, hydration, and annual blood pressure/glucose screening.");
        } else if (ctx.age >= 40 && ctx.age < 60) {
            sb.append("At age ").append(ctx.age).append(", routine monitoring of blood pressure, blood sugar, lipid profile, and heart health is key alongside consistent medication adherence.");
        } else if (ctx.age >= 60) {
            sb.append("At age ").append(ctx.age).append(", focus on gentle daily movement, bone/calcium & Vitamin D support, fall-safe routines, and keeping caregiver alerts active.");
        }

        if ("Female".equalsIgnoreCase(ctx.gender)) {
            sb.append(" For women's wellness, maintain adequate iron, calcium, and folate intake, and always inform your doctor if pregnant or nursing before starting new medicines.");
        } else if ("Male".equalsIgnoreCase(ctx.gender)) {
            sb.append(" For men's wellness, keep cardiovascular fitness, waist/weight control, and regular blood pressure checks in focus.");
        }
    }

    private static String buildProfileSummary(PatientContext ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Your Basic & Medical Profile:\n");
        sb.append("- Name: ").append(ctx.name).append("\n");
        sb.append("- Age: ").append(ctx.age > 0 ? ctx.age + " years" : "Not set").append("\n");
        sb.append("- Gender: ").append(!ctx.gender.isEmpty() ? ctx.gender : "Not set").append("\n");
        sb.append("- Blood Group: ").append(!ctx.bloodGroup.isEmpty() ? ctx.bloodGroup : "Not set").append("\n");
        sb.append("- Allergies: ").append(!ctx.allergies.isEmpty() ? ctx.allergies : "None recorded").append("\n");
        sb.append("- Chronic Conditions: ").append(!ctx.chronicConditions.isEmpty() ? ctx.chronicConditions : "None recorded").append("\n\n");
        sb.append("You can update your age or gender anytime by telling me (for example: \"My age is 26, Male\") or tapping \"Update Info\".");
        return sb.toString();
    }

    private static String buildAppointmentAdvice(PatientContext ctx) {
        List<String> upcoming = new ArrayList<>();
        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM, hh:mm a", Locale.US);
        for (DatabaseHelper.AppointmentRecord a : ctx.appointments) {
            if ("Upcoming".equalsIgnoreCase(a.status)) {
                upcoming.add("Dr. " + a.doctorName + " on " + fmt.format(new Date(a.appointmentTime)));
            }
        }
        if (upcoming.isEmpty()) {
            return "You have no upcoming doctor appointments scheduled. Remember to export your PDF Health Report from History & PDF before your next visit.";
        }
        return "Upcoming Appointments:\n- " + joinStrings("\n- ", upcoming)
                + "\n\nTip: Export your 30-day Adherence & Vitals PDF report from History & PDF to show your doctor.";
    }

    private static String buildQuickHighlight(PatientContext ctx) {
        int pending = 0;
        for (DatabaseHelper.MedicineRecord m : ctx.medicines) {
            if (!"Taken".equalsIgnoreCase(m.status)) pending++;
        }
        if (ctx.medicines.isEmpty() && ctx.vitals.isEmpty()) {
            return "Your health records are ready whenever you add medicines, prescriptions, or vitals.";
        }
        return "Today you have " + pending + " pending medicine(s) and "
                + (ctx.waterLog != null ? ctx.waterLog.glasses + "/" + ctx.waterLog.goal : "0/8")
                + " glasses of water logged.";
    }

    private static Map<String, DatabaseHelper.VitalRecord> getLatestVitalsByType(List<DatabaseHelper.VitalRecord> vitals) {
        Map<String, DatabaseHelper.VitalRecord> map = new LinkedHashMap<>();
        for (DatabaseHelper.VitalRecord v : vitals) {
            if (!map.containsKey(v.vitalType)) {
                map.put(v.vitalType, v);
            }
        }
        return map;
    }

    /**
     * Cleans emojis and formatting marks so Android TextToSpeech reads replies naturally.
     */
    public static String toSpeakableText(String raw) {
        if (raw == null) return "";
        return raw
                .replaceAll("[\\p{So}\\p{Cn}]", " ")
                .replace("->", " is ")
                .replace("•", ", ")
                .replace("*", "")
                .replace("#", "")
                .replace("`", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) {
            if (haystack.contains(n)) return true;
        }
        return false;
    }

    private static String safe(String s) {
        return s != null ? s : "";
    }

    private static String joinList(List<String> items) {
        return joinStrings(", ", items);
    }

    private static String joinStrings(String delimiter, List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(delimiter);
            sb.append(items.get(i));
        }
        return sb.toString();
    }
}