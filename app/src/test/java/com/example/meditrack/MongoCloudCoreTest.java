package com.example.meditrack;

import com.example.meditrack.cloud.Base64Codec;
import com.example.meditrack.cloud.BsonCodec;
import com.example.meditrack.cloud.BsonDoc;
import com.example.meditrack.cloud.CloudflareConfig;
import com.example.meditrack.cloud.ImageEncodingHelper;
import com.example.meditrack.cloud.MediTrackCloudRepository;
import com.example.meditrack.cloud.MongoConfig;
import com.example.meditrack.cloud.MongoWireClient;
import com.example.meditrack.cloud.PasswordHasher;
import com.example.meditrack.util.AdherenceStatsCalculator;
import com.example.meditrack.util.AgentTurnTransaction;
import com.example.meditrack.util.AiMedicalMemoryEngine;
import com.example.meditrack.util.AiToolExecutor;
import com.example.meditrack.util.MarkdownFormatter;
import com.example.meditrack.util.MediTrackAiEngine;
import com.example.meditrack.util.MedicineSafetyChecker;
import com.example.meditrack.util.PrescriptionOcrParser;
import com.example.meditrack.util.VitalClassifier;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Locale;
import java.util.UUID;

import javax.net.ssl.SSLHandshakeException;

import static org.junit.Assert.*;

/**
 * Comprehensive unit + live MongoDB Atlas ("meditrack") end-to-end tests covering:
 * - Crypto / PBKDF2-HMAC-SHA256 hashing / BSON codec
 * - Medicine Safety Checker (allergies + cross-families + duplicates)
 * - Prescription OCR Parser
 * - Vital Classifier (BP, Sugar, Heart Rate, Temp, Weight)
 * - Adherence Stats & Streak Calculator
 * - Live Atlas CRUD across ALL 7 collections + cloud login + cloud password change
 */
public class MongoCloudCoreTest {

    @Test
    public void base64RoundTrip() {
        byte[] sample = "MediTrack MongoDB Atlas Sync 123!@#".getBytes(StandardCharsets.UTF_8);
        String encoded = Base64Codec.encode(sample);
        assertArrayEquals(sample, Base64Codec.decode(encoded));
    }

    @Test
    public void passwordHashAndVerify() {
        String hash1 = PasswordHasher.hashPassword("SecretPass123!");
        String hash2 = PasswordHasher.hashPassword("SecretPass123!");

        assertTrue(PasswordHasher.isHashed(hash1));
        assertNotEquals(hash1, hash2);
        assertFalse(hash1.contains("SecretPass123!"));

        assertTrue(PasswordHasher.verifyPassword("SecretPass123!", hash1));
        assertTrue(PasswordHasher.verifyPassword("SecretPass123!", hash2));
        assertFalse(PasswordHasher.verifyPassword("WrongPass", hash1));
        assertFalse(PasswordHasher.verifyPassword("SecretPass123!", "SecretPass123!"));
    }

    @Test
    public void bsonEncodeDecodeRoundTrip() throws Exception {
        BsonDoc original = new BsonDoc()
                .put("_id", "uuid-123")
                .put("name", "Sohan")
                .put("count", 42)
                .put("timestamp", 1733730000000L)
                .put("active", true)
                .put("score", 98.5)
                .put("nested", new BsonDoc("k", "v"))
                .put("tags", Arrays.asList("Morning", "Night"))
                .put("bin", new BsonDoc.BsonBinary((byte) 0, new byte[]{1, 2, 3, 4}))
                .put("empty", null);

        BsonDoc decoded = BsonCodec.decode(BsonCodec.encode(original));
        assertEquals("uuid-123", decoded.getString("_id"));
        assertEquals(42, decoded.getInt("count", -1));
        assertEquals(1733730000000L, decoded.getLong("timestamp", -1));
        assertTrue(decoded.getBoolean("active", false));
        assertEquals("v", decoded.getDoc("nested").getString("k"));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, decoded.getBinary("bin").data);
    }

    @Test
    public void medicineSafetyCheckerDetectsAllergyFamiliesAndDuplicates() {
        List<String> active = Arrays.asList("Napa Extra", "Seclo 20mg");

        // Penicillin allergy catches Amoxicillin cross-reactivity
        MedicineSafetyChecker.SafetyResult penAlert =
                MedicineSafetyChecker.checkSafety("Amoxicillin 500mg", "Penicillin, Sulfa", active, null);
        assertTrue(penAlert.allergyConflict);
        assertFalse(penAlert.duplicateConflict);

        // Duplicate medicine detection
        MedicineSafetyChecker.SafetyResult dupAlert =
                MedicineSafetyChecker.checkSafety("napa extra", "", active, null);
        assertTrue(dupAlert.duplicateConflict);
        assertFalse(dupAlert.allergyConflict);

        // Editing the same medicine shouldn't flag itself as duplicate
        MedicineSafetyChecker.SafetyResult selfEdit =
                MedicineSafetyChecker.checkSafety("Napa Extra", "", active, "Napa Extra");
        assertFalse(selfEdit.hasWarning());
    }

    @Test
    public void prescriptionOcrParserExtractsFields() {
        String sampleOcr = "Prof. Dr. Kamal Uddin\nMBBS, FCPS\nDiagnosis: Acute Viral Fever\nRx:\nTab. Napa Extra 500mg 1+0+1 (5 days)\nCap. Seclo 20mg 1+0+1 before meal";
        PrescriptionOcrParser.ParsedPrescription parsed = PrescriptionOcrParser.parse(sampleOcr);
        assertEquals("Kamal Uddin", parsed.doctorName);
        assertEquals("Acute Viral Fever", parsed.diagnosis);
        assertTrue(parsed.details.contains("Napa Extra"));
    }

    @Test
    public void vitalClassifierEvaluatesClinicalRanges() {
        assertEquals("Normal", VitalClassifier.classify(VitalClassifier.TYPE_BP, 118, 76));
        assertEquals("High", VitalClassifier.classify(VitalClassifier.TYPE_BP, 150, 95));
        assertEquals("Normal", VitalClassifier.classify(VitalClassifier.TYPE_SUGAR, 5.6, 0));
        assertEquals("High", VitalClassifier.classify(VitalClassifier.TYPE_SUGAR, 12.4, 0));
        assertEquals("Fever", VitalClassifier.classify(VitalClassifier.TYPE_TEMP, 101.2, 0));
        assertTrue(VitalClassifier.isAlertStatus("Fever"));
    }

    @Test
    public void adherenceStatsComputesStreakAndPercentages() {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        Calendar cal = Calendar.getInstance();
        String today = fmt.format(cal.getTime());
        cal.add(Calendar.DAY_OF_YEAR, -1);
        String yesterday = fmt.format(cal.getTime());

        List<DatabaseHelper.DoseLogRecord> logs = Arrays.asList(
                new DatabaseHelper.DoseLogRecord(1, "l1", 1, "u1", "m1", "Napa", "500mg", today, "Morning", "Taken", 1L, 1L, 0),
                new DatabaseHelper.DoseLogRecord(2, "l2", 1, "u1", "m1", "Napa", "500mg", yesterday, "Morning", "Taken", 1L, 1L, 0)
        );
        AdherenceStatsCalculator.AdherenceStats stats = AdherenceStatsCalculator.compute(logs, 1);
        assertEquals(2, stats.streakDays);
        assertEquals(100, stats.adherencePercent30d);
        assertEquals(100, stats.last7DayPercents[6]);
    }

    @Test
    public void certificateDateSkewErrorIsDetectedClearly() {
        CertificateNotYetValidException root =
                new CertificateNotYetValidException("Certificate not valid until Wed Dec 09 2026");
        SSLHandshakeException handshake = new SSLHandshakeException("Chain validation failed");
        handshake.initCause(root);
        IOException wrapped = new IOException("Could not connect to MongoDB Atlas primary", handshake);

        assertTrue(MediTrackCloudRepository.isCertificateDateError(wrapped));
        assertTrue(MediTrackCloudRepository.isCertificateDateError(new CertificateExpiredException("expired")));
        assertFalse(MediTrackCloudRepository.isCertificateDateError(new IOException("Connection reset")));

        String formatted = MediTrackCloudRepository.formatConnectionError(
                "authenticateUserFromCloud", wrapped, "default msg");
        assertTrue(formatted.contains("date & time"));
        assertEquals("default msg", MediTrackCloudRepository.formatConnectionError(
                "authenticateUserFromCloud", new IOException("timeout"), "default msg"));
    }

    @Test
    public void aiAgentExtractsDemographicsAndGeneratesPersonalizedAdvice() {
        MediTrackAiEngine.ProfileUpdate parsed =
                MediTrackAiEngine.extractBasicProfileUpdate("Amar boyos 25, gender male");
        assertNotNull(parsed);
        assertEquals(Integer.valueOf(25), parsed.age);
        assertEquals("Male", parsed.gender);

        MediTrackAiEngine.ProfileUpdate parsed2 =
                MediTrackAiEngine.extractBasicProfileUpdate("I am 34 years old female");
        assertNotNull(parsed2);
        assertEquals(Integer.valueOf(34), parsed2.age);
        assertEquals("Female", parsed2.gender);

        long now = System.currentTimeMillis();
        List<DatabaseHelper.MedicineRecord> meds = Arrays.asList(
                new DatabaseHelper.MedicineRecord(
                        1, "m1", 1, "u1", "Napa Extra", "500mg", "08:00 AM", "Morning",
                        2, "Pending", "After Meal", "08:00 AM", "", "", "", now, 0)
        );
        List<String[]> rxs = java.util.Collections.singletonList(
                new String[]{"1", "Dr. Rahman", "Mild Fever", "2026-12-10", "Napa Extra 1+0+1", "", ""}
        );
        List<DatabaseHelper.VitalRecord> vitals = Arrays.asList(
                new DatabaseHelper.VitalRecord(
                        1, "v1", 1, "u1", VitalClassifier.TYPE_BP, 145, 92, "mmHg", "High", "", now, now, 0)
        );
        AdherenceStatsCalculator.AdherenceStats stats = new AdherenceStatsCalculator.AdherenceStats(3, 9, 1, 90);
        DatabaseHelper.WaterLogRecord water = new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", 4, 8, now, 0);

        MediTrackAiEngine.PatientContext ctx = new MediTrackAiEngine.PatientContext(
                "Sakib", 25, "Male", "O+", "Penicillin", "Hypertension",
                meds, rxs, vitals, stats, water, null
        );

        String checkup = MediTrackAiEngine.generateOfflineHealthAdvice(ctx, "Full health checkup");
        assertTrue(checkup.contains("Sakib"));
        assertTrue(checkup.contains("25 yrs"));
        assertTrue(checkup.contains("Male"));
        assertTrue(checkup.contains("High"));
        assertTrue(checkup.contains("Dr. Rahman"));

        String rxAdvice = MediTrackAiEngine.generateOfflineHealthAdvice(ctx, "Review my prescription");
        assertTrue(rxAdvice.contains("Mild Fever"));

        String speakable = MediTrackAiEngine.toSpeakableText("💊 Hello **Sakib** -> BP 145/92");
        assertFalse(speakable.contains("**"));
        assertTrue(speakable.contains("Sakib is BP 145/92"));
    }

    @Test
    public void cloudflareGemmaRequestEnforcesNoThinkingAndToolSchemas() throws Exception {
        JSONArray tools = AiToolExecutor.buildToolDefinitions();
        assertEquals(23, tools.length());

        List<String> toolNames = new ArrayList<>();
        for (int i = 0; i < tools.length(); i++) {
            JSONObject tool = tools.getJSONObject(i);
            assertEquals("function", tool.getString("type"));
            JSONObject fn = tool.getJSONObject("function");
            toolNames.add(fn.getString("name"));
            assertEquals("object", fn.getJSONObject("parameters").getString("type"));
        }
        assertTrue(toolNames.contains("get_patient_profile"));
        assertTrue(toolNames.contains("update_patient_info"));
        assertTrue(toolNames.contains("add_medicine"));
        assertTrue(toolNames.contains("update_medicine"));
        assertTrue(toolNames.contains("delete_medicine"));
        assertTrue(toolNames.contains("mark_medicine_status"));
        assertTrue(toolNames.contains("check_medicine_safety"));
        assertTrue(toolNames.contains("add_prescription"));
        assertTrue(toolNames.contains("log_health_vital"));
        assertTrue(toolNames.contains("add_appointment"));
        assertTrue(toolNames.contains("log_water_intake"));
        assertTrue(toolNames.contains("update_app_settings"));
        assertTrue(toolNames.contains("verify_recent_changes"));

        JSONArray msgs = new JSONArray().put(new JSONObject().put("role", "user").put("content", "Hello"));
        JSONObject reqBody = MediTrackAiEngine.buildCloudflareRequestBody(msgs, tools, "auto");
        assertEquals(CloudflareConfig.MODEL_ID, reqBody.getString("model"));
        assertEquals("@cf/google/gemma-4-26b-a4b-it", reqBody.getString("model"));
        assertFalse(reqBody.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"));
        assertTrue(reqBody.getBoolean("parallel_tool_calls"));
        assertEquals("auto", reqBody.getString("tool_choice"));
        assertEquals(23, reqBody.getJSONArray("tools").length());

        String cleaned = MediTrackAiEngine.stripThinkingTags("<thought>secret chain</thought>Take rest.<thinking>more</thinking>");
        assertEquals("Take rest.", cleaned);
    }

    @Test
    public void cloudflareGemmaMultiRoundToolCallingExecutesToolsCorrectly() throws Exception {
        long now = System.currentTimeMillis();
        final DatabaseHelper.UserRecord[] userBox = {
                new DatabaseHelper.UserRecord(
                        1, "u1", "Sakib", "sakib@example.com", "hash", "",
                        "O+", "Penicillin", "Hypertension", false, 0, "", now, 0)
        };
        final List<DatabaseHelper.MedicineRecord> medList = new ArrayList<>();
        medList.add(new DatabaseHelper.MedicineRecord(
                10, "m10", 1, "u1", "Napa Extra", "500mg", "08:00 AM", "Morning",
                2, "Pending", "After Meal", "08:00 AM", "", "", "", now, 0));
        final List<String[]> rxList = Collections.singletonList(
                new String[]{"1", "Dr. Rahman", "Mild Fever", "2026-12-10", "Napa Extra 1+0+1", "", ""}
        );
        final List<DatabaseHelper.VitalRecord> vitalList = new ArrayList<>();
        final DatabaseHelper.WaterLogRecord[] waterBox = {
                new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", 2, 8, now, 0)
        };

        AiToolExecutor.ToolDataStore store = new AiToolExecutor.ToolDataStore() {
            @Override
            public DatabaseHelper.UserRecord getUser() {
                return userBox[0];
            }

            @Override
            public boolean updatePatientInfo(String name, Integer age, String gender,
                                             String bloodGroup, String allergies, String chronicConditions) {
                DatabaseHelper.UserRecord cur = userBox[0];
                userBox[0] = new DatabaseHelper.UserRecord(
                        cur.localId, cur.cloudId,
                        name != null && !name.isEmpty() ? name : cur.name,
                        cur.email, cur.passwordHash, cur.emergencyContact,
                        bloodGroup != null ? bloodGroup : cur.bloodGroup,
                        allergies != null ? allergies : cur.allergies,
                        chronicConditions != null ? chronicConditions : cur.chronicConditions,
                        cur.caregiverAlertsEnabled,
                        age != null ? age : cur.age,
                        gender != null ? gender : cur.gender,
                        System.currentTimeMillis(), 1);
                return true;
            }

            @Override
            public List<DatabaseHelper.MedicineRecord> getMedicines() {
                return medList;
            }

            @Override
            public DatabaseHelper.MedicineRecord markMedicineTaken(int medId, String slot) {
                for (int i = 0; i < medList.size(); i++) {
                    DatabaseHelper.MedicineRecord m = medList.get(i);
                    if (m.localId == medId) {
                        DatabaseHelper.MedicineRecord updated = new DatabaseHelper.MedicineRecord(
                                m.localId, m.cloudId, m.localUserId, m.userCloudId,
                                m.medName, m.dosage, m.timing, m.frequency,
                                Math.max(0, m.daysLeft - 1), "Taken",
                                slot != null ? slot : m.mealTiming,
                                m.morningTime, m.afternoonTime, m.nightTime,
                                "2026-12-11", System.currentTimeMillis(), 1);
                        medList.set(i, updated);
                        return updated;
                    }
                }
                return null;
            }

            @Override
            public void markMedicinePending(int medId) {
                // Not used in this test
            }

            @Override
            public List<String[]> getPrescriptions() {
                return rxList;
            }

            @Override
            public List<DatabaseHelper.VitalRecord> getVitals(String vitalType) {
                return vitalList;
            }

            @Override
            public DatabaseHelper.VitalRecord insertVital(String vitalType, double primary, double secondary,
                                                          String unit, String statusLabel, String notes) {
                DatabaseHelper.VitalRecord rec = new DatabaseHelper.VitalRecord(
                        vitalList.size() + 1, "v" + (vitalList.size() + 1), 1, "u1",
                        vitalType, primary, secondary, unit, statusLabel, notes, now, now, 1);
                vitalList.add(rec);
                return rec;
            }

            @Override
            public List<DatabaseHelper.DoseLogRecord> getDoseLogs30d() {
                return Collections.emptyList();
            }

            @Override
            public DatabaseHelper.WaterLogRecord getTodayWater() {
                return waterBox[0];
            }

            @Override
            public DatabaseHelper.WaterLogRecord saveTodayWater(int glasses, int goal) {
                waterBox[0] = new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", glasses, goal, now, 1);
                return waterBox[0];
            }

            @Override
            public List<DatabaseHelper.AppointmentRecord> getAppointments() {
                return Collections.emptyList();
            }
        };

        AtomicInteger roundCounter = new AtomicInteger(0);
        MediTrackAiEngine.HttpTransport mockTransport = (url, bearer, jsonBody) -> {
            try {
                assertEquals("https://api.cloudflare.com/client/v4/accounts/acc_123/ai/v1/chat/completions", url);
                assertEquals("tok_secret", bearer);

                JSONObject req = new JSONObject(jsonBody);
                assertEquals("@cf/google/gemma-4-26b-a4b-it", req.getString("model"));
                assertFalse(req.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"));

                JSONArray sentMessages = req.getJSONArray("messages");
                int round = roundCounter.getAndIncrement();

                if (round == 0) {
                    // Model requests 2 tools in parallel (one JSON-string args, one JSON-object args)
                    JSONArray calls = new JSONArray()
                            .put(new JSONObject()
                                    .put("id", "call_1")
                                    .put("type", "function")
                                    .put("function", new JSONObject()
                                            .put("name", "update_patient_info")
                                            .put("arguments", "{\"age\":25,\"gender\":\"Male\"}")))
                            .put(new JSONObject()
                                    .put("id", "call_2")
                                    .put("type", "function")
                                    .put("function", new JSONObject()
                                            .put("name", "check_medicine_safety")
                                            .put("arguments", new JSONObject().put("medicine_name", "Amoxicillin"))));
                    JSONObject resp = new JSONObject().put("choices", new JSONArray().put(
                            new JSONObject().put("message", new JSONObject()
                                    .put("role", "assistant")
                                    .put("content", JSONObject.NULL)
                                    .put("tool_calls", calls))));
                    return new MediTrackAiEngine.HttpResponse(200, resp.toString());
                } else if (round == 1) {
                    // Verify previous tool outputs were appended with role=tool & matching tool_call_id
                    boolean sawCall1 = false;
                    boolean sawCall2 = false;
                    for (int i = 0; i < sentMessages.length(); i++) {
                        JSONObject m = sentMessages.getJSONObject(i);
                        if ("tool".equals(m.optString("role"))) {
                            if ("call_1".equals(m.optString("tool_call_id"))) {
                                sawCall1 = true;
                                assertTrue(m.getString("content").contains("\"age\":25"));
                            }
                            if ("call_2".equals(m.optString("tool_call_id"))) {
                                sawCall2 = true;
                                assertTrue(m.getString("content").contains("Penicillin"));
                            }
                        }
                    }
                    assertTrue(sawCall1);
                    assertTrue(sawCall2);

                    JSONArray calls2 = new JSONArray()
                            .put(new JSONObject()
                                    .put("id", "call_3")
                                    .put("type", "function")
                                    .put("function", new JSONObject()
                                            .put("name", "mark_medicine_status")
                                            .put("arguments", "{\"medicine_name\":\"Napa Extra\",\"status\":\"taken\"}")))
                            .put(new JSONObject()
                                    .put("id", "call_4")
                                    .put("type", "function")
                                    .put("function", new JSONObject()
                                            .put("name", "log_health_vital")
                                            .put("arguments", "{\"vital_type\":\"BP\",\"value_primary\":145,\"value_secondary\":92,\"notes\":\"Morning\"}")))
                            .put(new JSONObject()
                                    .put("id", "call_5")
                                    .put("type", "function")
                                    .put("function", new JSONObject()
                                            .put("name", "log_water_intake")
                                            .put("arguments", "{\"glasses_to_add\":2}")));
                    JSONObject resp = new JSONObject().put("choices", new JSONArray().put(
                            new JSONObject().put("message", new JSONObject()
                                    .put("role", "assistant")
                                    .put("tool_calls", calls2))));
                    return new MediTrackAiEngine.HttpResponse(200, resp.toString());
                } else {
                    // Final round: verify mutations were returned and answer the user
                    boolean sawCall4 = false;
                    for (int i = 0; i < sentMessages.length(); i++) {
                        JSONObject m = sentMessages.getJSONObject(i);
                        if ("tool".equals(m.optString("role")) && "call_4".equals(m.optString("tool_call_id"))) {
                            sawCall4 = true;
                            assertTrue(m.getString("content").contains("High"));
                        }
                    }
                    assertTrue(sawCall4);

                    JSONObject resp = new JSONObject().put("choices", new JSONArray().put(
                            new JSONObject().put("message", new JSONObject()
                                    .put("role", "assistant")
                                    .put("content", "<thought>done</thought>Updated your profile (25 Male), marked Napa Extra taken, logged BP 145/92, added 2 glasses of water, and flagged Penicillin allergy risk for Amoxicillin."))));
                    return new MediTrackAiEngine.HttpResponse(200, resp.toString());
                }
            } catch (org.json.JSONException e) {
                throw new IOException("Mock transport JSON error", e);
            }
        };

        MediTrackAiEngine.PatientContext ctx = new MediTrackAiEngine.PatientContext(
                "Sakib", 0, "", "O+", "Penicillin", "Hypertension",
                medList, rxList, vitalList,
                new AdherenceStatsCalculator.AdherenceStats(0, 0, 1, 0),
                waterBox[0], Collections.emptyList());

        List<JSONObject> history = new ArrayList<>();
        MediTrackAiEngine.AiReply reply = MediTrackAiEngine.callCloudflareGemmaWithTools(
                mockTransport, "acc_123", "tok_secret", store, ctx,
                "Ami 25 boyoshi Male. Can I take Amoxicillin? Also mark Napa Extra taken, log my BP 145/92, and add 2 glasses of water.",
                history);

        assertTrue(reply.usedCloudAi);
        assertTrue(reply.dataMutated);
        assertNull(reply.cloudError);
        assertEquals(3, roundCounter.get());
        assertEquals(5, reply.toolsExecuted.size());
        assertFalse(reply.text.contains("<thought>"));
        assertTrue(reply.text.contains("Amoxicillin"));

        // Verify persistent state mutations in ToolDataStore
        assertEquals(25, userBox[0].age);
        assertEquals("Male", userBox[0].gender);
        assertEquals("Taken", medList.get(0).status);
        assertEquals(1, vitalList.size());
        assertEquals("High", vitalList.get(0).statusLabel);
        assertEquals(4, waterBox[0].glasses);
        assertEquals(9, history.size());
        assertEquals("user", history.get(0).getString("role"));
        assertEquals("assistant", history.get(history.size() - 1).getString("role"));
    }

    @Test
    public void cloudflareGemmaStreamingSseHandlesToolCallsTokensAndVision() throws Exception {
        long now = System.currentTimeMillis();
        final DatabaseHelper.UserRecord user = new DatabaseHelper.UserRecord(
                1, "u1", "Sakib", "sakib@example.com", "hash", "",
                "O+", "Penicillin", "", false, 25, "Male", now, 0);
        final DatabaseHelper.WaterLogRecord[] waterBox = {
                new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", 3, 8, now, 0)
        };
        AiToolExecutor.ToolDataStore store = new AiToolExecutor.ToolDataStore() {
            @Override public DatabaseHelper.UserRecord getUser() { return user; }
            @Override public boolean updatePatientInfo(String n, Integer a, String g, String b, String al, String c) { return false; }
            @Override public List<DatabaseHelper.MedicineRecord> getMedicines() { return Collections.emptyList(); }
            @Override public DatabaseHelper.MedicineRecord markMedicineTaken(int id, String slot) { return null; }
            @Override public void markMedicinePending(int id) {}
            @Override public List<String[]> getPrescriptions() { return Collections.emptyList(); }
            @Override public List<DatabaseHelper.VitalRecord> getVitals(String t) { return Collections.emptyList(); }
            @Override public DatabaseHelper.VitalRecord insertVital(String t, double p, double s, String u, String l, String n) { return null; }
            @Override public List<DatabaseHelper.DoseLogRecord> getDoseLogs30d() { return Collections.emptyList(); }
            @Override public DatabaseHelper.WaterLogRecord getTodayWater() { return waterBox[0]; }
            @Override public DatabaseHelper.WaterLogRecord saveTodayWater(int g, int goal) {
                waterBox[0] = new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", g, goal, now, 1);
                return waterBox[0];
            }
            @Override public List<DatabaseHelper.AppointmentRecord> getAppointments() { return Collections.emptyList(); }
        };

        MediTrackAiEngine.PatientContext ctx = new MediTrackAiEngine.PatientContext(
                "Sakib", 25, "Male", "O+", "Penicillin", "",
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                new AdherenceStatsCalculator.AdherenceStats(0, 0, 0, 0),
                waterBox[0], Collections.emptyList());

        // Verify strict Bangla vs English prompt & script detection
        String sysPrompt = MediTrackAiEngine.buildSystemInstruction(ctx);
        assertTrue(sysPrompt.contains("NEVER write Banglish"));
        assertTrue(MediTrackAiEngine.containsBengaliScript("\u0986\u09AE\u09BF \u09AD\u09BE\u09B2\u09CB \u0986\u099B\u09BF"));
        assertFalse(MediTrackAiEngine.containsBengaliScript("Ami bhalo achi"));
        assertTrue(MediTrackAiEngine.isBengaliOrBanglish("Kemon acho?"));
        assertFalse(MediTrackAiEngine.isBengaliOrBanglish("What is my blood sugar reading?"));
        assertTrue(MediTrackAiEngine.buildSystemInstruction(ctx, "Kemon acho?").contains("standard Bengali Unicode script"));
        assertTrue(MediTrackAiEngine.buildSystemInstruction(ctx, "What is my blood sugar reading?").contains("standard English"));

        AtomicInteger roundCounter = new AtomicInteger(0);
        final List<String> streamedSnapshots = new ArrayList<>();
        final List<String> statusUpdates = new ArrayList<>();

        MediTrackAiEngine.StreamingHttpTransport mockStreamTransport = (url, bearer, jsonBody, callback) -> {
            JSONObject req = new JSONObject(jsonBody);
            assertTrue(req.getBoolean("stream"));
            assertFalse(req.getJSONObject("chat_template_kwargs").getBoolean("enable_thinking"));

            int round = roundCounter.getAndIncrement();
            if (round == 0) {
                // Verify multimodal user payload includes image_url data URI
                JSONArray msgs = req.getJSONArray("messages");
                JSONObject userMsg = msgs.getJSONObject(msgs.length() - 1);
                assertTrue(userMsg.get("content") instanceof JSONArray);
                JSONArray parts = userMsg.getJSONArray("content");
                assertEquals("image_url", parts.getJSONObject(1).getString("type"));
                assertEquals("data:image/jpeg;base64,QUJDRA==",
                        parts.getJSONObject(1).getJSONObject("image_url").getString("url"));

                // Emit Cloudflare SSE tool_call delta chunks (including JSON null id/name like real CF output!)
                callback.onEventData("{\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"\"}}]}");
                callback.onEventData("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_w\",\"type\":\"function\",\"function\":{\"name\":\"log_water_intake\",\"arguments\":\"\"}}]}}]}");
                callback.onEventData("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":null,\"type\":\"function\",\"function\":{\"name\":null,\"arguments\":\"{\\\"glasses_to_add\\\":1}\"}}]}}]}");
                return new MediTrackAiEngine.HttpResponse(200, "");
            } else {
                // Stream text tokens one-by-one
                callback.onEventData("{\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"Photo \"}}]}");
                callback.onEventData("{\"choices\":[{\"delta\":{\"content\":\"analyzed, \"}}]}");
                callback.onEventData("{\"choices\":[{\"delta\":{\"content\":\"water logged!\"}}]}");
                return new MediTrackAiEngine.HttpResponse(200, "");
            }
        };

        List<JSONObject> history = new ArrayList<>();
        MediTrackAiEngine.AiReply reply = MediTrackAiEngine.callCloudflareGemmaWithToolsStream(
                mockStreamTransport, "acc_123", "tok_secret", store, ctx,
                "Check this bottle and log 1 glass of water", "QUJDRA==",
                history,
                new MediTrackAiEngine.StreamListener() {
                    @Override public void onStatusUpdate(String statusText) { statusUpdates.add(statusText); }
                    @Override public void onContentDelta(String partialFullText) { streamedSnapshots.add(partialFullText); }
                });

        assertTrue(reply.usedCloudAi);
        assertTrue(reply.dataMutated);
        assertEquals(4, waterBox[0].glasses);
        assertTrue(reply.text.startsWith("Photo analyzed, water logged!"));
        assertTrue(reply.text.contains("Verified:"));
        assertTrue(streamedSnapshots.size() >= 3);
        assertTrue(statusUpdates.size() >= 2);
        // Verify giant base64 image was compacted out of persistent conversationHistory
        assertFalse(history.get(0).get("content") instanceof JSONArray);
        assertFalse(history.get(0).getString("content").contains("QUJDRA=="));
    }

    @Test
    public void attentionWeightedMedicalMemoryNeverLosesCriticalFacts() throws Exception {
        long now = System.currentTimeMillis();
        MediTrackAiEngine.PatientContext ctx = new MediTrackAiEngine.PatientContext(
                "Sakib", 25, "Male", "O+", "Penicillin", "Diabetes",
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                new AdherenceStatsCalculator.AdherenceStats(0, 0, 0, 0), null, Collections.emptyList());

        // Turn 1 mentions a critical drug allergy + red-flag chest pain + abnormal blood sugar
        DatabaseHelper.AiConversationSummaryRecord summary =
                new DatabaseHelper.AiConversationSummaryRecord(1, "s1", 1, "u1", "", "[]", 0, now, 0);

        AiMedicalMemoryEngine.MemoryUpdateResult turn1 = AiMedicalMemoryEngine.updateMemoryAfterTurn(
                null, "", "", ctx, summary,
                "I have severe Penicillin allergy and had chest pain with Blood Sugar 25.5 mmol/L yesterday.",
                "Noted your Penicillin allergy and high blood sugar 25.5 mmol/L. Please seek urgent medical care for chest pain.",
                false
        );
        assertEquals(1, turn1.turnCount);
        summary = new DatabaseHelper.AiConversationSummaryRecord(
                1, "s1", 1, "u1", turn1.rollingSummary, turn1.pinnedFactsJson, turn1.turnCount, now, 1);

        // Mock LLM summarizer that intentionally tries to omit older allergy/chest-pain details after 40 filler turns
        MediTrackAiEngine.HttpTransport forgetfulSummarizer = (url, bearer, jsonBody) -> {
            try {
                JSONObject resp = new JSONObject().put("choices", new JSONArray().put(
                        new JSONObject().put("message", new JSONObject()
                                .put("role", "assistant")
                                .put("content", new JSONObject()
                                        .put("rolling_summary", "User chatted about hydration and general wellness in later turns.")
                                        .put("critical_facts", new JSONArray()
                                                .put(new JSONObject()
                                                        .put("fact", "Drinks 6 glasses of water")
                                                        .put("category", "general")
                                                        .put("attention_score", 0.55)))
                                        .toString()))));
                return new MediTrackAiEngine.HttpResponse(200, resp.toString());
            } catch (org.json.JSONException e) {
                throw new IOException(e);
            }
        };

        for (int turn = 2; turn <= 41; turn++) {
            MediTrackAiEngine.HttpTransport transportForTurn = (turn == 41) ? forgetfulSummarizer : null;
            AiMedicalMemoryEngine.MemoryUpdateResult next = AiMedicalMemoryEngine.updateMemoryAfterTurn(
                    transportForTurn, "acc", "tok", ctx, summary,
                    "Turn " + turn + " small talk about weather and drinking a glass of water.",
                    "Glad to hear you are staying hydrated!",
                    false
            );
            summary = new DatabaseHelper.AiConversationSummaryRecord(
                    1, "s1", 1, "u1", next.rollingSummary, next.pinnedFactsJson, next.turnCount, now + turn, 1);
        }

        assertEquals(41, summary.turnCount);
        String promptWithMemory = MediTrackAiEngine.buildSystemInstruction(ctx, "What medicines should I avoid?", summary);
        assertTrue(promptWithMemory.contains("PINNED HIGH-ATTENTION CLINICAL MEMORY"));
        assertTrue(promptWithMemory.contains("FULL CONVERSATION ROLLING SUMMARY (41 turn(s) covered)"));
        // Turn 1 safety-critical allergy, red-flag symptom, and extreme vital MUST STILL BE PINNED after 41 turns!
        assertTrue(promptWithMemory.contains("Penicillin"));
        assertTrue(promptWithMemory.contains("chest pain"));
        assertTrue(promptWithMemory.contains("25.5 mmol/L"));

        // Verify last-10 conversations context cap (30 DB messages -> 20 messages = last 10 turns)
        List<DatabaseHelper.AiChatMessageRecord> thirtyMsgs = new ArrayList<>();
        for (int t = 1; t <= 15; t++) {
            thirtyMsgs.add(new DatabaseHelper.AiChatMessageRecord(
                    t * 2 - 1, "c" + t + "u", 1, "u1", "user", "User turn " + t, false, "", "", t * 100L, t * 100L, 0));
            thirtyMsgs.add(new DatabaseHelper.AiChatMessageRecord(
                    t * 2, "c" + t + "a", 1, "u1", "assistant", "Bot turn " + t, true, "", "", t * 100L + 1, t * 100L + 1, 0));
        }
        List<JSONObject> recent = MediTrackAiEngine.buildHistoryFromRecords(thirtyMsgs);
        assertEquals(20, recent.size());
        assertEquals("User turn 6", recent.get(0).getString("content"));
        assertEquals("Bot turn 15", recent.get(19).getString("content"));
    }

    @Test
    public void heightAllergyExtractionCsvMergeAndMarkdownWorkCorrectly() throws Exception {
        MediTrackAiEngine.ProfileUpdate parsed1 = MediTrackAiEngine.extractBasicProfileUpdate(
                "Amar aspirin allergy ache ar height 5 ft 8 in, blood group B+");
        assertNotNull(parsed1);
        assertEquals("Aspirin", parsed1.allergies);
        assertEquals(Integer.valueOf(5), parsed1.heightFt);
        assertEquals(Integer.valueOf(8), parsed1.heightIn);
        assertEquals("B+", parsed1.bloodGroup);

        MediTrackAiEngine.ProfileUpdate parsed2 = MediTrackAiEngine.extractBasicProfileUpdate(
                "I am 5'10\" tall and allergic to Penicillin, Sulfa");
        assertNotNull(parsed2);
        assertEquals(Integer.valueOf(5), parsed2.heightFt);
        assertEquals(Integer.valueOf(10), parsed2.heightIn);
        assertTrue(parsed2.allergies.contains("Penicillin"));
        assertTrue(parsed2.allergies.contains("Sulfa"));

        // Ensure CSV merge appends new allergy cleanly without wiping previous allergies
        assertEquals("Penicillin, Aspirin", AiToolExecutor.mergeCsvValues("Penicillin", "Aspirin"));
        assertEquals("Penicillin, Aspirin", AiToolExecutor.mergeCsvValues("Penicillin, Aspirin", "aspirin"));

        // Verify ToolDataStore height + BMI + merged allergy execution
        long now = System.currentTimeMillis();
        final DatabaseHelper.UserRecord[] userBox = {
                new DatabaseHelper.UserRecord(
                        1, "u1", "Sakib", "sakib@example.com", "hash", "",
                        "B+", "Penicillin", "", false, 25, "Male", 0, 0, now, 0)
        };
        final List<DatabaseHelper.VitalRecord> weights = Collections.singletonList(
                new DatabaseHelper.VitalRecord(1, "w1", 1, "u1", VitalClassifier.TYPE_WEIGHT, 72.0, 0, "kg", "Recorded", "", now, now, 0));

        AiToolExecutor.ToolDataStore store = new AiToolExecutor.ToolDataStore() {
            @Override public DatabaseHelper.UserRecord getUser() { return userBox[0]; }
            @Override public boolean updatePatientInfo(String n, Integer a, String g, String b, String al, String c) {
                return updatePatientInfoWithHeight(n, a, g, null, null, b, al, c);
            }
            @Override public boolean updatePatientInfoWithHeight(String n, Integer a, String g, Integer ft, Integer in,
                                                                 String b, String al, String c) {
                DatabaseHelper.UserRecord cur = userBox[0];
                userBox[0] = new DatabaseHelper.UserRecord(
                        cur.localId, cur.cloudId, n != null ? n : cur.name, cur.email, cur.passwordHash,
                        cur.emergencyContact, b != null ? b : cur.bloodGroup, al != null ? al : cur.allergies,
                        c != null ? c : cur.chronicConditions, cur.caregiverAlertsEnabled,
                        a != null ? a : cur.age, g != null ? g : cur.gender,
                        ft != null ? ft : cur.heightFt, in != null ? in : cur.heightIn, now, 1);
                return true;
            }
            @Override public List<DatabaseHelper.MedicineRecord> getMedicines() { return Collections.emptyList(); }
            @Override public DatabaseHelper.MedicineRecord markMedicineTaken(int id, String slot) { return null; }
            @Override public void markMedicinePending(int id) {}
            @Override public List<String[]> getPrescriptions() { return Collections.emptyList(); }
            @Override public List<DatabaseHelper.VitalRecord> getVitals(String t) { return weights; }
            @Override public DatabaseHelper.VitalRecord insertVital(String t, double p, double s, String u, String l, String n) { return null; }
            @Override public List<DatabaseHelper.DoseLogRecord> getDoseLogs30d() { return Collections.emptyList(); }
            @Override public DatabaseHelper.WaterLogRecord getTodayWater() { return null; }
            @Override public DatabaseHelper.WaterLogRecord saveTodayWater(int g, int goal) { return null; }
            @Override public List<DatabaseHelper.AppointmentRecord> getAppointments() { return Collections.emptyList(); }
        };

        AiToolExecutor.ExecutionOutcome out = AiToolExecutor.executeTool(
                store, "update_patient_info",
                new JSONObject().put("height_ft", 5).put("height_in", 8).put("allergies", "Aspirin"));
        assertTrue(out.mutatedData);
        assertEquals(5, userBox[0].heightFt);
        assertEquals(8, userBox[0].heightIn);
        assertEquals("Penicillin, Aspirin", userBox[0].allergies);
        assertTrue(out.jsonOutput.contains("\"height_formatted\":\"5 ft 8 in\""));
        assertTrue(out.jsonOutput.contains("\"bmi\":"));

        String plainMd = MarkdownFormatter.toPlainText("### Personal Profile\n**Age**: 25\n- Napa *Extra*");
        assertFalse(plainMd.contains("**"));
        assertFalse(plainMd.contains("###"));
        assertTrue(plainMd.contains("• Napa Extra"));
    }

    @Test
    public void multiImageSerializationHistoryAndAiPayloadWorkCorrectly() throws Exception {
        // 1. Serialize / deserialize 0, 1, and multiple images cleanly & backward-compatibly
        assertEquals("", ImageEncodingHelper.serializeStringList(Collections.emptyList()));
        assertTrue(ImageEncodingHelper.deserializeStringList("").isEmpty());

        String singleSerialized = ImageEncodingHelper.serializeStringList(Collections.singletonList("file:///a.jpg"));
        assertEquals("file:///a.jpg", singleSerialized);
        assertEquals(Collections.singletonList("file:///a.jpg"),
                ImageEncodingHelper.deserializeStringList(singleSerialized));

        List<String> multi = Arrays.asList("file:///p1.jpg", "file:///p2.jpg", "file:///p3.jpg");
        String multiSerialized = ImageEncodingHelper.serializeStringList(multi);
        assertTrue(multiSerialized.startsWith("["));
        assertEquals(multi, ImageEncodingHelper.deserializeStringList(multiSerialized));
        assertEquals("ai_msg1", ImageEncodingHelper.cacheIdForIndex("msg1", 0, 1));
        assertEquals("ai_msg1_1", ImageEncodingHelper.cacheIdForIndex("msg1", 1, 3));

        // 2. Database history builder preserves image count for multi-image turns
        long now = System.currentTimeMillis();
        List<DatabaseHelper.AiChatMessageRecord> dbMsgs = Arrays.asList(
                new DatabaseHelper.AiChatMessageRecord(
                        1, "c1", 1, "u1", "user", "Compare these pages",
                        false, multiSerialized, "", now, now, 1),
                new DatabaseHelper.AiChatMessageRecord(
                        2, "c2", 1, "u1", "assistant", "Reviewed all 3 pages.",
                        true, "", "", now + 1, now + 1, 1)
        );
        List<JSONObject> builtHistory = MediTrackAiEngine.buildHistoryFromRecords(dbMsgs);
        assertEquals(2, builtHistory.size());
        assertTrue(builtHistory.get(0).getString("content").startsWith("[User uploaded 3 medical images]"));

        // 3. Multi-image request payload sends ALL image_url blocks & compacts afterward
        MediTrackAiEngine.PatientContext ctx = new MediTrackAiEngine.PatientContext(
                "Sakib", 25, "Male", 5, 11, "B+", "Penicillin", "",
                Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                new AdherenceStatsCalculator.AdherenceStats(0, 0, 0, 0),
                null, Collections.emptyList());
        AiToolExecutor.ToolDataStore store = new AiToolExecutor.ToolDataStore() {
            @Override public DatabaseHelper.UserRecord getUser() { return null; }
            @Override public boolean updatePatientInfo(String n, Integer a, String g, String b, String al, String c) { return false; }
            @Override public List<DatabaseHelper.MedicineRecord> getMedicines() { return Collections.emptyList(); }
            @Override public DatabaseHelper.MedicineRecord markMedicineTaken(int id, String slot) { return null; }
            @Override public void markMedicinePending(int id) {}
            @Override public List<String[]> getPrescriptions() { return Collections.emptyList(); }
            @Override public List<DatabaseHelper.VitalRecord> getVitals(String t) { return Collections.emptyList(); }
            @Override public DatabaseHelper.VitalRecord insertVital(String t, double p, double s, String u, String l, String n) { return null; }
            @Override public List<DatabaseHelper.DoseLogRecord> getDoseLogs30d() { return Collections.emptyList(); }
            @Override public DatabaseHelper.WaterLogRecord getTodayWater() { return null; }
            @Override public DatabaseHelper.WaterLogRecord saveTodayWater(int g, int goal) { return null; }
            @Override public List<DatabaseHelper.AppointmentRecord> getAppointments() { return Collections.emptyList(); }
        };

        List<String> statusSeen = new ArrayList<>();
        MediTrackAiEngine.StreamingHttpTransport transport = (url, bearer, jsonBody, callback) -> {
            JSONObject req = new JSONObject(jsonBody);
            JSONArray msgs = req.getJSONArray("messages");
            JSONObject userMsg = msgs.getJSONObject(msgs.length() - 1);
            JSONArray parts = userMsg.getJSONArray("content");
            assertEquals(3, parts.length());
            assertEquals("text", parts.getJSONObject(0).getString("type"));
            assertEquals("image_url", parts.getJSONObject(1).getString("type"));
            assertEquals("data:image/jpeg;base64,SU1HMTE=",
                    parts.getJSONObject(1).getJSONObject("image_url").getString("url"));
            assertEquals("image_url", parts.getJSONObject(2).getString("type"));
            assertEquals("data:image/jpeg;base64,SU1HMjI=",
                    parts.getJSONObject(2).getJSONObject("image_url").getString("url"));

            callback.onEventData("{\"choices\":[{\"delta\":{\"content\":\"Both photos reviewed.\"}}]}");
            return new MediTrackAiEngine.HttpResponse(200, "");
        };

        List<JSONObject> conv = new ArrayList<>();
        MediTrackAiEngine.AiReply reply = MediTrackAiEngine.callCloudflareGemmaWithToolsStream(
                transport, "acc_1", "tok_1", store, ctx,
                "Analyze these two reports",
                Arrays.asList("SU1HMTE=", "SU1HMjI="),
                conv,
                null,
                new MediTrackAiEngine.StreamListener() {
                    @Override public void onStatusUpdate(String statusText) { statusSeen.add(statusText); }
                    @Override public void onContentDelta(String partialFullText) {}
                });

        assertEquals("Both photos reviewed.", reply.text);
        assertEquals("Analyzing 2 uploaded photos…", statusSeen.get(0));
        assertTrue(conv.get(0).getString("content").startsWith("[User attached 2 medical images]"));
    }

    private AiToolExecutor.ToolDataStore createFullStatefulMockStore(
            final DatabaseHelper.UserRecord[] userBox,
            final List<DatabaseHelper.MedicineRecord> meds,
            final List<DatabaseHelper.PrescriptionRecord> rxs,
            final List<DatabaseHelper.VitalRecord> vitals,
            final List<DatabaseHelper.AppointmentRecord> appts,
            final DatabaseHelper.WaterLogRecord[] waterBox,
            final AtomicBoolean syncCommittedFlag) {
        final AtomicInteger idGen = new AtomicInteger(100);
        final String[] langBox = {"en"};
        final boolean[] darkBox = {false};
        final boolean[] voiceBox = {true};
        final boolean[] deferBox = {false};

        return new AiToolExecutor.ToolDataStore() {
            @Override public void setDeferSync(boolean defer) { deferBox[0] = defer; }
            @Override public void commitDeferredSync() { deferBox[0] = false; if (syncCommittedFlag != null) syncCommittedFlag.set(true); }
            @Override public DatabaseHelper.UserRecord getUser() { return userBox[0]; }
            @Override public boolean updatePatientInfo(String n, Integer a, String g, String b, String al, String c) {
                return updatePatientInfoWithHeight(n, a, g, null, null, b, al, c);
            }
            @Override public boolean updatePatientInfoWithHeight(String n, Integer a, String g, Integer ft, Integer in, String b, String al, String c) {
                DatabaseHelper.UserRecord cur = userBox[0];
                userBox[0] = new DatabaseHelper.UserRecord(
                        cur.localId, cur.cloudId, n != null ? n : cur.name, cur.email, cur.passwordHash,
                        cur.emergencyContact, b != null ? b : cur.bloodGroup, al != null ? al : cur.allergies,
                        c != null ? c : cur.chronicConditions, cur.caregiverAlertsEnabled,
                        a != null ? a : cur.age, g != null ? g : cur.gender,
                        ft != null ? ft : cur.heightFt, in != null ? in : cur.heightIn, System.currentTimeMillis(), 1);
                return true;
            }
            @Override public boolean updateEmergencyAndCaregiver(String ec, Boolean ca) {
                DatabaseHelper.UserRecord cur = userBox[0];
                userBox[0] = new DatabaseHelper.UserRecord(
                        cur.localId, cur.cloudId, cur.name, cur.email, cur.passwordHash,
                        ec != null ? ec : cur.emergencyContact, cur.bloodGroup, cur.allergies,
                        cur.chronicConditions, ca != null ? ca : cur.caregiverAlertsEnabled,
                        cur.age, cur.gender, cur.heightFt, cur.heightIn, System.currentTimeMillis(), 1);
                return true;
            }
            @Override public boolean restoreUser(DatabaseHelper.UserRecord snapshot) { userBox[0] = snapshot; return true; }
            @Override public List<DatabaseHelper.MedicineRecord> getMedicines() { return new ArrayList<>(meds); }
            @Override public DatabaseHelper.MedicineRecord insertMedicine(String name, String dosage, String timing, String freq, int days, String meal, String mT, String aT, String nT) {
                int id = idGen.getAndIncrement();
                DatabaseHelper.MedicineRecord rec = new DatabaseHelper.MedicineRecord(
                        id, "m-" + id, 1, "u1", name, dosage, timing, freq, days, "Pending", meal, mT, aT, nT, "", System.currentTimeMillis(), 1);
                meds.add(rec);
                return rec;
            }
            @Override public DatabaseHelper.MedicineRecord updateMedicine(int medId, String name, String dosage, String timing, String freq, int days, String meal, String mT, String aT, String nT) {
                for (int i = 0; i < meds.size(); i++) {
                    if (meds.get(i).localId == medId) {
                        DatabaseHelper.MedicineRecord prev = meds.get(i);
                        DatabaseHelper.MedicineRecord next = new DatabaseHelper.MedicineRecord(
                                prev.localId, prev.cloudId, 1, "u1", name, dosage, timing, freq, days, prev.status, meal, mT, aT, nT, prev.lastTakenDate, System.currentTimeMillis(), 1);
                        meds.set(i, next);
                        return next;
                    }
                }
                return null;
            }
            @Override public boolean deleteMedicine(int medId) {
                return meds.removeIf(m -> m.localId == medId);
            }
            @Override public boolean restoreMedicine(DatabaseHelper.MedicineRecord pre, int medId, boolean wasNew) {
                meds.removeIf(m -> m.localId == medId);
                if (!wasNew && pre != null) meds.add(pre);
                return true;
            }
            @Override public DatabaseHelper.MedicineRecord markMedicineTaken(int id, String slot) {
                for (int i = 0; i < meds.size(); i++) {
                    DatabaseHelper.MedicineRecord m = meds.get(i);
                    if (m.localId == id) {
                        DatabaseHelper.MedicineRecord next = new DatabaseHelper.MedicineRecord(
                                m.localId, m.cloudId, 1, "u1", m.medName, m.dosage, m.timing, m.frequency,
                                Math.max(0, m.daysLeft - 1), "Taken", m.mealTiming, m.morningTime, m.afternoonTime, m.nightTime, "2026-12-11", System.currentTimeMillis(), 1);
                        meds.set(i, next);
                        return next;
                    }
                }
                return null;
            }
            @Override public void markMedicinePending(int id) {
                for (int i = 0; i < meds.size(); i++) {
                    DatabaseHelper.MedicineRecord m = meds.get(i);
                    if (m.localId == id) {
                        meds.set(i, new DatabaseHelper.MedicineRecord(
                                m.localId, m.cloudId, 1, "u1", m.medName, m.dosage, m.timing, m.frequency,
                                m.daysLeft, "Pending", m.mealTiming, m.morningTime, m.afternoonTime, m.nightTime, m.lastTakenDate, System.currentTimeMillis(), 1));
                    }
                }
            }
            @Override public List<String[]> getPrescriptions() { return Collections.emptyList(); }
            @Override public List<DatabaseHelper.PrescriptionRecord> getPrescriptionRecords() { return new ArrayList<>(rxs); }
            @Override public DatabaseHelper.PrescriptionRecord insertPrescription(String doc, String diag, String date, String details) {
                int id = idGen.getAndIncrement();
                DatabaseHelper.PrescriptionRecord r = new DatabaseHelper.PrescriptionRecord(
                        id, "rx-" + id, 1, "u1", doc, diag, date, details, "", "", System.currentTimeMillis(), 1);
                rxs.add(r);
                return r;
            }
            @Override public DatabaseHelper.PrescriptionRecord updatePrescription(int rxId, String doc, String diag, String date, String details) {
                for (int i = 0; i < rxs.size(); i++) {
                    if (rxs.get(i).localId == rxId) {
                        DatabaseHelper.PrescriptionRecord p = rxs.get(i);
                        DatabaseHelper.PrescriptionRecord n = new DatabaseHelper.PrescriptionRecord(
                                rxId, p.cloudId, 1, "u1", doc, diag, date, details, p.imageUri, p.imageBase64, System.currentTimeMillis(), 1);
                        rxs.set(i, n);
                        return n;
                    }
                }
                return null;
            }
            @Override public boolean deletePrescription(int rxId) { return rxs.removeIf(r -> r.localId == rxId); }
            @Override public boolean restorePrescription(DatabaseHelper.PrescriptionRecord pre, int rxId, boolean wasNew) {
                rxs.removeIf(r -> r.localId == rxId);
                if (!wasNew && pre != null) rxs.add(pre);
                return true;
            }
            @Override public List<DatabaseHelper.VitalRecord> getVitals(String t) {
                if (t == null || t.isEmpty()) return new ArrayList<>(vitals);
                List<DatabaseHelper.VitalRecord> out = new ArrayList<>();
                for (DatabaseHelper.VitalRecord v : vitals) if (t.equalsIgnoreCase(v.vitalType)) out.add(v);
                return out;
            }
            @Override public DatabaseHelper.VitalRecord insertVital(String t, double p, double s, String u, String l, String n) {
                int id = idGen.getAndIncrement();
                DatabaseHelper.VitalRecord v = new DatabaseHelper.VitalRecord(id, "v-" + id, 1, "u1", t, p, s, u, l, n, System.currentTimeMillis(), System.currentTimeMillis(), 1);
                vitals.add(0, v);
                return v;
            }
            @Override public boolean deleteVital(int vitalId) { return vitals.removeIf(v -> v.localId == vitalId); }
            @Override public boolean restoreVital(DatabaseHelper.VitalRecord pre, int vitalId, boolean wasNew) {
                vitals.removeIf(v -> v.localId == vitalId);
                if (!wasNew && pre != null) vitals.add(pre);
                return true;
            }
            @Override public List<DatabaseHelper.DoseLogRecord> getDoseLogs30d() { return Collections.emptyList(); }
            @Override public DatabaseHelper.WaterLogRecord getTodayWater() { return waterBox[0]; }
            @Override public DatabaseHelper.WaterLogRecord saveTodayWater(int g, int goal) {
                waterBox[0] = new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", g, goal, System.currentTimeMillis(), 1);
                return waterBox[0];
            }
            @Override public boolean restoreWater(DatabaseHelper.WaterLogRecord pre) { waterBox[0] = pre; return true; }
            @Override public List<DatabaseHelper.AppointmentRecord> getAppointments() { return new ArrayList<>(appts); }
            @Override public DatabaseHelper.AppointmentRecord insertAppointment(String doc, String hosp, String spec, long timeMs, String notes) {
                int id = idGen.getAndIncrement();
                DatabaseHelper.AppointmentRecord a = new DatabaseHelper.AppointmentRecord(id, "ap-" + id, 1, "u1", doc, hosp, spec, timeMs, notes, "Upcoming", System.currentTimeMillis(), 1);
                appts.add(a);
                return a;
            }
            @Override public DatabaseHelper.AppointmentRecord updateAppointment(int apptId, String doc, String hosp, String spec, long timeMs, String notes, String status) {
                for (int i = 0; i < appts.size(); i++) {
                    if (appts.get(i).localId == apptId) {
                        DatabaseHelper.AppointmentRecord a = new DatabaseHelper.AppointmentRecord(apptId, appts.get(i).cloudId, 1, "u1", doc, hosp, spec, timeMs, notes, status, System.currentTimeMillis(), 1);
                        appts.set(i, a);
                        return a;
                    }
                }
                return null;
            }
            @Override public boolean deleteAppointment(int apptId) { return appts.removeIf(a -> a.localId == apptId); }
            @Override public boolean restoreAppointment(DatabaseHelper.AppointmentRecord pre, int apptId, boolean wasNew) {
                appts.removeIf(a -> a.localId == apptId);
                if (!wasNew && pre != null) appts.add(pre);
                return true;
            }
            @Override public JSONObject getAppSettings() {
                JSONObject o = new JSONObject();
                try { o.put("language", langBox[0]).put("dark_mode", darkBox[0]).put("ai_voice_enabled", voiceBox[0]); } catch (Exception ignored) {}
                return o;
            }
            @Override public JSONObject updateAppSettings(String lang, Boolean dark, Boolean voice) {
                if (lang != null) langBox[0] = lang;
                if (dark != null) darkBox[0] = dark;
                if (voice != null) voiceBox[0] = voice;
                return getAppSettings();
            }
        };
    }

    @Test
    public void fullAgentToolsAddUpdateDeleteAndVerifyAllUserPanelActions() throws Exception {
        long now = System.currentTimeMillis();
        final DatabaseHelper.UserRecord[] userBox = {
                new DatabaseHelper.UserRecord(1, "u1", "Sakib", "sakib@example.com", "h", "01700000000",
                        "B+", "", "", true, 25, "Male", 5, 11, now, 0)
        };
        final List<DatabaseHelper.MedicineRecord> meds = new ArrayList<>();
        meds.add(new DatabaseHelper.MedicineRecord(1, "m1", 1, "u1", "Napa", "500mg",
                "08:00 AM • 02:00 PM • 09:00 PM", "Morning, Afternoon, Night", 5, "Pending",
                "After Meal", "08:00 AM", "02:00 PM", "09:00 PM", "", now, 0));
        final List<DatabaseHelper.PrescriptionRecord> rxs = new ArrayList<>();
        final List<DatabaseHelper.VitalRecord> vitals = new ArrayList<>();
        final List<DatabaseHelper.AppointmentRecord> appts = new ArrayList<>();
        final DatabaseHelper.WaterLogRecord[] waterBox = {
                new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", 2, 8, now, 0)
        };
        AiToolExecutor.ToolDataStore store = createFullStatefulMockStore(
                userBox, meds, rxs, vitals, appts, waterBox, null);

        // 1. Batch add all 6 prescription medicines including Napadol (warns about active Napa paracetamol overlap)
        JSONArray batch = new JSONArray()
                .put(new JSONObject().put("name", "Evaren 135").put("dosage", "135mg").put("morning", true).put("night", true).put("meal_timing", "After Meal").put("duration_days", 15))
                .put(new JSONObject().put("name", "Amit 10").put("dosage", "10mg").put("morning", true).put("night", true).put("duration_days", 14))
                .put(new JSONObject().put("name", "Nexdex 30").put("dosage", "30mg").put("morning", true).put("meal_timing", "Before Meal").put("duration_days", 30))
                .put(new JSONObject().put("name", "Vergon").put("dosage", "1 tab").put("morning", true).put("night", true).put("duration_days", 10))
                .put(new JSONObject().put("name", "Napadol").put("dosage", "1 tab").put("morning", true).put("night", true).put("meal_timing", "After Meal").put("duration_days", 7))
                .put(new JSONObject().put("name", "Marion Plus").put("dosage", "1 tab").put("morning", true).put("night", true).put("duration_days", 15));

        AiToolExecutor.ExecutionOutcome batchOut = AiToolExecutor.executeTool(
                store, "add_medicine", new JSONObject().put("medicines", batch));
        assertTrue(batchOut.mutatedData);
        JSONObject batchJson = new JSONObject(batchOut.jsonOutput);
        assertTrue(batchJson.getBoolean("verified"));
        assertEquals(6, batchJson.getInt("added_count"));
        assertEquals(7, meds.size());
        assertTrue(batchJson.getJSONArray("warnings").toString().toLowerCase(Locale.US).contains("paracetamol"));

        // 2. Update & Delete medicine
        AiToolExecutor.ExecutionOutcome updMed = AiToolExecutor.executeTool(
                store, "update_medicine", new JSONObject().put("medicine_name", "Vergon").put("dosage", "50mg").put("duration_days", 21));
        assertTrue(updMed.mutatedData);
        assertEquals(21, new JSONObject(updMed.jsonOutput).getJSONObject("medicine").getInt("days_left"));

        AiToolExecutor.ExecutionOutcome delMed = AiToolExecutor.executeTool(
                store, "delete_medicine", new JSONObject().put("medicine_name", "Vergon"));
        assertTrue(delMed.mutatedData);
        assertEquals(6, meds.size());

        // 3. Prescriptions CRUD
        AiToolExecutor.ExecutionOutcome addRx = AiToolExecutor.executeTool(
                store, "add_prescription", new JSONObject().put("doctor_name", "Dr. Rahman").put("diagnosis", "Vertigo").put("details", "Evaren, Vergon"));
        assertTrue(addRx.mutatedData);
        int rxId = new JSONObject(addRx.jsonOutput).getInt("id");
        assertTrue(AiToolExecutor.executeTool(store, "update_prescription",
                new JSONObject().put("prescription_id", rxId).put("diagnosis", "Migraine & Vertigo")).mutatedData);
        assertEquals("Migraine & Vertigo", rxs.get(0).diagnosis);
        assertTrue(AiToolExecutor.executeTool(store, "delete_prescription",
                new JSONObject().put("prescription_id", rxId)).mutatedData);
        assertTrue(rxs.isEmpty());

        // 4. Vitals plausibility validation + delete
        AiToolExecutor.ExecutionOutcome badTemp = AiToolExecutor.executeTool(
                store, "log_health_vital", new JSONObject().put("vital_type", "Temperature").put("value_primary", 38.0));
        assertFalse(badTemp.mutatedData);
        assertTrue(badTemp.jsonOutput.contains("convert"));
        AiToolExecutor.ExecutionOutcome goodTemp = AiToolExecutor.executeTool(
                store, "log_health_vital", new JSONObject().put("vital_type", "Temperature").put("value_primary", 100.4));
        assertTrue(goodTemp.mutatedData);
        assertTrue(AiToolExecutor.executeTool(store, "delete_vital",
                new JSONObject().put("vital_type", "Temperature")).mutatedData);
        assertTrue(vitals.isEmpty());

        // 5. Appointments + flexible date parser + CRUD
        assertTrue(AiToolExecutor.parseAppointmentTimestamp("tomorrow 10:30 AM", now) > now);
        AiToolExecutor.ExecutionOutcome addAppt = AiToolExecutor.executeTool(
                store, "add_appointment", new JSONObject().put("doctor_name", "Dr. Hasan").put("hospital", "Square").put("date_time", "2026-12-20 10:30 AM"));
        assertTrue(addAppt.mutatedData);
        int apptId = new JSONObject(addAppt.jsonOutput).getInt("id");
        assertTrue(AiToolExecutor.executeTool(store, "update_appointment_status",
                new JSONObject().put("appointment_id", apptId).put("status", "Completed")).mutatedData);
        assertEquals("Completed", appts.get(0).status);
        assertTrue(AiToolExecutor.executeTool(store, "delete_appointment",
                new JSONObject().put("appointment_id", apptId)).mutatedData);
        assertTrue(appts.isEmpty());

        // 6. Emergency / Caregiver, Adherence Summary, and App Settings
        AiToolExecutor.ExecutionOutcome profUpd = AiToolExecutor.executeTool(
                store, "update_patient_info", new JSONObject().put("emergency_contact", "01811111111").put("caregiver_alerts_enabled", false));
        assertTrue(profUpd.mutatedData);
        assertEquals("01811111111", userBox[0].emergencyContact);
        assertFalse(userBox[0].caregiverAlertsEnabled);

        AiToolExecutor.ExecutionOutcome setOut = AiToolExecutor.executeTool(
                store, "update_app_settings", new JSONObject().put("language", "bn").put("dark_mode", true).put("ai_voice_enabled", false));
        assertTrue(setOut.mutatedData);
        assertEquals("bn", store.getAppSettings().getString("language"));
        assertTrue(store.getAppSettings().getBoolean("dark_mode"));
        assertTrue(new JSONObject(AiToolExecutor.executeTool(store, "get_adherence_and_emergency_summary", new JSONObject()).jsonOutput).has("emergency_contact"));
    }

    @Test
    public void criticalAllergyBlockAndEndToEndTurnVerificationRollback() throws Exception {
        long now = System.currentTimeMillis();
        final DatabaseHelper.UserRecord[] userBox = {
                new DatabaseHelper.UserRecord(1, "u1", "Sakib", "sakib@example.com", "h", "",
                        "O+", "Penicillin", "", false, 25, "Male", 5, 11, now, 0)
        };
        final List<DatabaseHelper.MedicineRecord> meds = new ArrayList<>();
        final List<DatabaseHelper.PrescriptionRecord> rxs = new ArrayList<>();
        final List<DatabaseHelper.VitalRecord> vitals = new ArrayList<>();
        final List<DatabaseHelper.AppointmentRecord> appts = new ArrayList<>();
        final DatabaseHelper.WaterLogRecord[] waterBox = {
                new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", 0, 8, now, 0)
        };
        final AtomicBoolean syncCommitted = new AtomicBoolean(false);
        AiToolExecutor.ToolDataStore store = createFullStatefulMockStore(
                userBox, meds, rxs, vitals, appts, waterBox, syncCommitted);

        // 1. Batch fails on 2nd item (Amoxicillin conflicts with Penicillin allergy) -> 1st item MUST roll back!
        AgentTurnTransaction batchTx = new AgentTurnTransaction();
        JSONArray unsafeBatch = new JSONArray()
                .put(new JSONObject().put("name", "Evaren 135").put("dosage", "135mg"))
                .put(new JSONObject().put("name", "Amoxicillin").put("dosage", "500mg"));
        AiToolExecutor.ExecutionOutcome unsafeOut = AiToolExecutor.executeTool(
                store, "add_medicine", new JSONObject().put("medicines", unsafeBatch), batchTx);
        assertFalse(unsafeOut.mutatedData);
        assertTrue(unsafeOut.safetyBlocked);
        assertTrue(unsafeOut.rolledBack);
        assertTrue(meds.isEmpty());
        assertTrue(batchTx.isEmpty());

        // 2. Anti-hallucination verification audit: model claims "যুক্ত করে দিয়েছি" without calling tools -> forced recovery executes tool!
        MediTrackAiEngine.PatientContext ctx = new MediTrackAiEngine.PatientContext(
                "Sakib", 25, "Male", 5, 11, "O+", "Penicillin", "",
                meds, Collections.emptyList(), vitals,
                new AdherenceStatsCalculator.AdherenceStats(0, 0, 0, 0), waterBox[0], appts);
        AtomicInteger callSeq = new AtomicInteger(0);
        MediTrackAiEngine.StreamingHttpTransport hallucinationRecoveryTransport = (url, bearer, body, cb) -> {
            int n = callSeq.getAndIncrement();
            if (n == 0) {
                // LLM lies without calling add_medicine!
                cb.onEventData("{\"choices\":[{\"delta\":{\"content\":\"আমি নতুন ওষুধ Evaren 135 সফলভাবে যুক্ত করে দিয়েছি।\"}}]}");
            } else if (n == 1) {
                // Verification audit catches ZERO DB mutations and triggers recovery round!
                JSONObject req = new JSONObject(body);
                String msgsStr = req.getJSONArray("messages").toString();
                assertTrue(msgsStr.contains("SYSTEM VERIFICATION AUDIT FAILURE"));
                cb.onEventData("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_fix\",\"type\":\"function\",\"function\":{\"name\":\"add_medicine\",\"arguments\":\"{\\\"name\\\":\\\"Evaren 135\\\",\\\"dosage\\\":\\\"135mg\\\",\\\"morning\\\":true}\"}}]}}]}");
            } else {
                cb.onEventData("{\"choices\":[{\"delta\":{\"content\":\"Evaren 135 সফলভাবে যুক্ত করা হয়েছে।\"}}]}");
            }
            return new MediTrackAiEngine.HttpResponse(200, "");
        };
        userBox[0] = new DatabaseHelper.UserRecord(1, "u1", "Sakib", "sakib@example.com", "h", "",
                "O+", "", "", false, 25, "Male", 5, 11, now, 0);
        List<JSONObject> conv = new ArrayList<>();
        AiToolExecutor.ToolDataStore recoveryStore = store;
        MediTrackAiEngine.AiReply recoveryReply = MediTrackAiEngine.callCloudflareGemmaWithToolsStream(
                hallucinationRecoveryTransport, "acc", "tok", recoveryStore, ctx,
                "Ha dao", Collections.emptyList(), conv, null, null);
        assertTrue(recoveryReply.dataMutated);
        assertFalse(recoveryReply.rolledBack);
        assertEquals(1, meds.size());
        assertEquals("Evaren 135", meds.get(0).medName);
        assertTrue(syncCommitted.get());
        assertTrue(recoveryReply.text.contains("যাচাইকৃত"));

        // 3. Post-turn safety verification + automatic LIFO rollback across multiple tools:
        //    Model inserts Amoxicillin AND updates allergies="Penicillin" in same turn -> final check FAILS and rolls back BOTH!
        meds.clear();
        syncCommitted.set(false);
        AtomicInteger rbSeq = new AtomicInteger(0);
        MediTrackAiEngine.StreamingHttpTransport rollbackTransport = (url, bearer, body, cb) -> {
            int n = rbSeq.getAndIncrement();
            if (n == 0) {
                cb.onEventData("{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"c1\",\"type\":\"function\",\"function\":{\"name\":\"add_medicine\",\"arguments\":\"{\\\"name\\\":\\\"Amoxicillin\\\",\\\"dosage\\\":\\\"500mg\\\"}\"}},{\"index\":1,\"id\":\"c2\",\"type\":\"function\",\"function\":{\"name\":\"update_patient_info\",\"arguments\":\"{\\\"allergies\\\":\\\"Penicillin\\\"}\"}}]}}]}");
            } else {
                cb.onEventData("{\"choices\":[{\"delta\":{\"content\":\"Done.\"}}]}");
            }
            return new MediTrackAiEngine.HttpResponse(200, "");
        };
        MediTrackAiEngine.AiReply rbReply = MediTrackAiEngine.callCloudflareGemmaWithToolsStream(
                rollbackTransport, "acc", "tok", store, ctx,
                "Add Amoxicillin and record Penicillin allergy", Collections.emptyList(), new ArrayList<>(), null, null);
        assertTrue(rbReply.rolledBack);
        assertFalse(rbReply.dataMutated);
        assertFalse(syncCommitted.get());
        assertTrue("Rollback must remove Amoxicillin", meds.isEmpty());
        assertEquals("Rollback must restore original empty allergies", "", userBox[0].allergies);
        assertTrue(rbReply.text.contains("Rolled Back"));
    }

    @Test
    public void liveCloudflare23ToolSchemaAndAutonomousBatchAddMedicineFlow() throws Exception {
        Assume.assumeFalse("Skipping live Cloudflare test when .env CLOUDFLARE_API_TOKEN is empty",
                CloudflareConfig.DEFAULT_ACCOUNT_ID.isEmpty() || CloudflareConfig.DEFAULT_API_TOKEN.isEmpty());
        long now = System.currentTimeMillis();
        final DatabaseHelper.UserRecord[] userBox = {
                new DatabaseHelper.UserRecord(1, "u1", "Sakib", "sakib@example.com", "h", "",
                        "B+", "", "", true, 25, "Male", 5, 11, now, 0)
        };
        final List<DatabaseHelper.MedicineRecord> meds = new ArrayList<>();
        meds.add(new DatabaseHelper.MedicineRecord(1, "m1", 1, "u1", "Napa", "500mg",
                "08:00 AM • 02:00 PM • 09:00 PM", "Morning, Afternoon, Night", 5, "Pending",
                "After Meal", "08:00 AM", "02:00 PM", "09:00 PM", "", now, 0));
        final List<DatabaseHelper.PrescriptionRecord> rxs = new ArrayList<>();
        final List<DatabaseHelper.VitalRecord> vitals = new ArrayList<>();
        final List<DatabaseHelper.AppointmentRecord> appts = new ArrayList<>();
        final DatabaseHelper.WaterLogRecord[] waterBox = {
                new DatabaseHelper.WaterLogRecord(1, "w1", 1, "u1", "2026-12-11", 0, 8, now, 0)
        };
        final AtomicBoolean syncCommitted = new AtomicBoolean(false);
        AiToolExecutor.ToolDataStore store = createFullStatefulMockStore(
                userBox, meds, rxs, vitals, appts, waterBox, syncCommitted);

        MediTrackAiEngine.PatientContext ctx = new MediTrackAiEngine.PatientContext(
                "Sakib", 25, "Male", 5, 11, "B+", "", "",
                meds, Collections.emptyList(), vitals,
                new AdherenceStatsCalculator.AdherenceStats(0, 0, 0, 0), waterBox[0], appts);

        List<JSONObject> conv = new ArrayList<>();
        conv.add(new JSONObject().put("role", "user").put("content", "[User uploaded 2 medical images] Check my prescription"));
        conv.add(new JSONObject().put("role", "assistant").put("content",
                "আপনার প্রেসক্রিপশনে নিচের ওষুধগুলো পাওয়া গেছে:\n"
                        + "- Evaren 135: দিনে ২ বার (সকাল ও রাত), খাবারের পর, ১৫ দিন\n"
                        + "- Amit 10: দিনে ২ বার (সকাল ও রাত), ১৪ দিন\n"
                        + "- Nexdex 30: দিনে ১ বার (সকালে), খাবারের আগে, ৩০ দিন\n"
                        + "- Vergon: দিনে ২ বার (সকাল ও রাত), ১০ দিন\n"
                        + "- Napadol: দিনে ২ বার (সকাল ও রাত), খাবারের পর, ৭ দিন\n"
                        + "- Marion Plus: দিনে ২ বার (সকাল ও রাত), ১৫ দিন\n"
                        + "আমি কি এই ৬টি ওষুধ আপনার শিডিউলে যুক্ত করব?"));

        MediTrackAiEngine.AiReply reply = MediTrackAiEngine.callCloudflareGemmaWithToolsStream(
                MediTrackAiEngine.DEFAULT_STREAM_TRANSPORT,
                CloudflareConfig.DEFAULT_ACCOUNT_ID,
                CloudflareConfig.DEFAULT_API_TOKEN,
                store,
                ctx,
                "Ha dao",
                Collections.emptyList(),
                conv,
                null,
                null
        );

        System.out.println("LIVE CF EXECUTED TOOLS: " + reply.toolsExecuted);
        System.out.println("LIVE CF MED COUNT: " + meds.size());
        System.out.println("LIVE CF REPLY:\n" + reply.text);

        assertTrue("Expected Cloudflare AI to mutate medications via add_medicine", reply.dataMutated);
        assertFalse("Expected valid prescription addition not to roll back", reply.rolledBack);
        assertTrue(reply.toolsExecuted.contains("add_medicine"));
        assertTrue("All 6 medicines + active Napa should now be stored (expected >= 7, got " + meds.size() + ")",
                meds.size() >= 7);
        assertTrue(syncCommitted.get());
        assertTrue(reply.text.contains("যাচাইকৃত"));
    }

    @Test
    public void liveAtlasAll7CollectionsAndChangePasswordFlow() throws Exception {
        Assume.assumeFalse("Skipping live Atlas test when .env MONGODB_URI is empty",
                MongoConfig.CONNECTION_URI.isEmpty());
        MongoWireClient client = new MongoWireClient(
                MongoConfig.CONNECTION_URI,
                MongoConfig.DATABASE_NAME
        );
        MediTrackCloudRepository repo = new MediTrackCloudRepository(client);

        String uniqueEmail = "meditrack_v4_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String medId = "med-" + UUID.randomUUID();
        String rxId = "rx-" + UUID.randomUUID();
        String logId = "log-" + UUID.randomUUID();
        String vitalId = "vital-" + UUID.randomUUID();
        String apptId = "appt-" + UUID.randomUUID();
        String chatMsgId = "chat-" + UUID.randomUUID();
        String waterId = null;
        String summaryId = null;
        String userId = null;

        try {
            assertTrue(client.ping());

            // 1. Register + hashed password check
            MediTrackCloudRepository.RegisterResult reg = repo.registerUser(
                    "V4 Patient", uniqueEmail, "InitialPass@1", "+8801711111111");
            assertTrue(reg.errorMessage, reg.success);
            userId = reg.user.cloudId;
            waterId = userId + "_2026-12-09";
            summaryId = "aisum_" + userId;

            // 2. Change password in Atlas (verifies old hash, stores new PBKDF2 hash)
            MediTrackCloudRepository.ChangePasswordResult pwdRes =
                    repo.changePasswordInCloud(userId, "InitialPass@1", "NewSecurePass@2");
            assertTrue(pwdRes.errorMessage, pwdRes.success);
            assertTrue(PasswordHasher.isHashed(pwdRes.newPasswordHash));

            assertFalse(repo.authenticateUserFromCloud(uniqueEmail, "InitialPass@1").success);
            assertTrue(repo.authenticateUserFromCloud(uniqueEmail, "NewSecurePass@2").success);

            long now = System.currentTimeMillis();

            // 3. Update Medical ID, demographics, height (ft/in) & Caregiver alert in users
            DatabaseHelper.UserRecord medIdUser = new DatabaseHelper.UserRecord(
                    1, userId, "V4 Patient", uniqueEmail, pwdRes.newPasswordHash,
                    "+8801711111111", "O+", "Penicillin", "Asthma", true, 24, "Male", 5, 8, now + 100, 1);
            repo.updateUserProfile(medIdUser);
            BsonDoc loadedUser = repo.getUserByCloudId(userId);
            assertEquals("O+", loadedUser.getString("blood_group"));
            assertEquals("Penicillin", loadedUser.getString("allergies"));
            assertEquals(24, loadedUser.getInt("age", 0));
            assertEquals("Male", loadedUser.getString("gender"));
            assertEquals(5, loadedUser.getInt("height_ft", 0));
            assertEquals(8, loadedUser.getInt("height_in", 0));
            assertTrue(loadedUser.getBoolean("caregiver_alerts_enabled", false));

            // 4. Medicine with multi-slot times & meal timing
            DatabaseHelper.MedicineRecord med = new DatabaseHelper.MedicineRecord(
                    1, medId, 1, userId, "Napa Extra", "500mg", "08:00 AM • 09:00 PM",
                    "Morning, Night", 5, "Pending", "After Meal",
                    "08:00 AM", "", "09:00 PM", "", now, 1);
            repo.upsertMedicine(med, userId);
            List<BsonDoc> meds = repo.getMedicinesByUser(userId);
            assertEquals(1, meds.size());
            assertEquals("After Meal", meds.get(0).getString("meal_timing"));
            assertEquals("09:00 PM", meds.get(0).getString("night_time"));

            // 5. Prescription
            DatabaseHelper.PrescriptionRecord rx = new DatabaseHelper.PrescriptionRecord(
                    1, rxId, 1, userId, "Dr. Hasan", "Fever", "2026-12-09", "Napa 1+0+1", "", "", now, 1);
            repo.upsertPrescription(rx, userId);
            assertEquals(1, repo.getPrescriptionsByUser(userId).size());

            // 6. Dose Log
            DatabaseHelper.DoseLogRecord log = new DatabaseHelper.DoseLogRecord(
                    1, logId, 1, userId, medId, "Napa Extra", "500mg", "2026-12-09", "Morning", "Taken", now, now, 1);
            repo.upsertDoseLog(log, userId);
            assertEquals(1, repo.getDoseLogsByUser(userId).size());

            // 7. Vital
            DatabaseHelper.VitalRecord vital = new DatabaseHelper.VitalRecord(
                    1, vitalId, 1, userId, "BP", 120, 80, "mmHg", "Elevated", "Morning", now, now, 1);
            repo.upsertVital(vital, userId);
            assertEquals(1, repo.getVitalsByUser(userId).size());

            // 8. Appointment
            DatabaseHelper.AppointmentRecord appt = new DatabaseHelper.AppointmentRecord(
                    1, apptId, 1, userId, "Dr. Karim", "Square Hospital", "Medicine", now + 86400000L, "Bring report", "Upcoming", now, 1);
            repo.upsertAppointment(appt, userId);
            assertEquals(1, repo.getAppointmentsByUser(userId).size());

            // 9. Water Log
            DatabaseHelper.WaterLogRecord water = new DatabaseHelper.WaterLogRecord(
                    1, waterId, 1, userId, "2026-12-09", 6, 8, now, 1);
            repo.upsertWaterLog(water, userId);
            List<BsonDoc> waters = repo.getWaterLogsByUser(userId);
            assertEquals(1, waters.size());
            assertEquals(6, waters.get(0).getInt("glasses", 0));

            // 10. AI Chat Message
            DatabaseHelper.AiChatMessageRecord chatMsg = new DatabaseHelper.AiChatMessageRecord(
                    1, chatMsgId, 1, userId, "user", "Check my Penicillin allergy", false, "", "", now, now, 1);
            repo.upsertAiChatMessage(chatMsg, userId);
            List<BsonDoc> cloudChats = repo.getAiChatMessagesByUser(userId);
            assertEquals(1, cloudChats.size());
            assertEquals("Check my Penicillin allergy", cloudChats.get(0).getString("message_text"));

            // 11. AI Conversation Summary + Attention Facts
            DatabaseHelper.AiConversationSummaryRecord aiSum = new DatabaseHelper.AiConversationSummaryRecord(
                    1, summaryId, 1, userId, "Turn 1: Allergy check discussed.",
                    "[{\"fact\":\"Penicillin allergy\",\"category\":\"allergy\",\"attention_score\":1.0,\"pinned\":true}]",
                    1, now, 1);
            repo.upsertAiSummary(aiSum, userId);
            List<BsonDoc> cloudSums = repo.getAiSummariesByUser(userId);
            assertEquals(1, cloudSums.size());
            assertEquals(1, cloudSums.get(0).getInt("turn_count", 0));
            assertTrue(cloudSums.get(0).getString("pinned_facts_json").contains("Penicillin allergy"));
        } finally {
            try {
                client.deleteOne(MongoConfig.COLLECTION_MEDICINES, new BsonDoc("_id", medId));
                client.deleteOne(MongoConfig.COLLECTION_PRESCRIPTIONS, new BsonDoc("_id", rxId));
                client.deleteOne(MongoConfig.COLLECTION_DOSE_LOGS, new BsonDoc("_id", logId));
                client.deleteOne(MongoConfig.COLLECTION_VITALS, new BsonDoc("_id", vitalId));
                client.deleteOne(MongoConfig.COLLECTION_APPOINTMENTS, new BsonDoc("_id", apptId));
                client.deleteOne(MongoConfig.COLLECTION_AI_CHAT_MESSAGES, new BsonDoc("_id", chatMsgId));
                if (summaryId != null) client.deleteOne(MongoConfig.COLLECTION_AI_SUMMARIES, new BsonDoc("_id", summaryId));
                if (waterId != null) client.deleteOne(MongoConfig.COLLECTION_WATER_LOGS, new BsonDoc("_id", waterId));
                if (userId != null) client.deleteOne(MongoConfig.COLLECTION_USERS, new BsonDoc("_id", userId));
            } catch (Exception ignored) {
            }
            client.closeQuietly();
        }
    }
}
