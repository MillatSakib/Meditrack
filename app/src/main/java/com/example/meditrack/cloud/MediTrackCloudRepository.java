package com.example.meditrack.cloud;

import android.util.Log;

import com.example.meditrack.DatabaseHelper;

import java.io.IOException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import javax.net.ssl.SSLHandshakeException;

/**
 * Domain repository communicating directly with MongoDB Atlas ("meditrack" database).
 * Supports users (with hashed credentials & Medical ID), medicines (multi-slot & meal tags),
 * prescriptions, dose_logs, vitals, appointments, and water_logs.
 */
public class MediTrackCloudRepository {

    private static final String TAG = "MediTrackCloud";
    private static final String CLOCK_SYNC_ERROR_MESSAGE =
            "Device date & time is out of sync (SSL certificate check failed). "
                    + "Please sync your device clock and try again.";

    private static MediTrackCloudRepository instance;
    private final MongoWireClient client;

    public static synchronized MediTrackCloudRepository getInstance() {
        if (instance == null) {
            instance = new MediTrackCloudRepository(
                    new MongoWireClient(MongoConfig.CONNECTION_URI, MongoConfig.DATABASE_NAME)
            );
        }
        return instance;
    }

    public MediTrackCloudRepository(MongoWireClient client) {
        this.client = client;
    }

    public void resetConnection() {
        client.closeQuietly();
    }

    public static class CloudUser {
        public final String cloudId;
        public final String name;
        public final String email;
        public final String passwordHash;
        public final String emergencyContact;
        public final String bloodGroup;
        public final String allergies;
        public final String chronicConditions;
        public final boolean caregiverAlertsEnabled;
        public final int age;
        public final String gender;
        public final int heightFt;
        public final int heightIn;
        public final long updatedAt;

        public CloudUser(String cloudId, String name, String email,
                         String passwordHash, String emergencyContact,
                         String bloodGroup, String allergies, String chronicConditions,
                         boolean caregiverAlertsEnabled, long updatedAt) {
            this(cloudId, name, email, passwordHash, emergencyContact, bloodGroup,
                    allergies, chronicConditions, caregiverAlertsEnabled, 0, "", 0, 0, updatedAt);
        }

        public CloudUser(String cloudId, String name, String email,
                         String passwordHash, String emergencyContact,
                         String bloodGroup, String allergies, String chronicConditions,
                         boolean caregiverAlertsEnabled, int age, String gender, long updatedAt) {
            this(cloudId, name, email, passwordHash, emergencyContact, bloodGroup,
                    allergies, chronicConditions, caregiverAlertsEnabled, age, gender, 0, 0, updatedAt);
        }

        public CloudUser(String cloudId, String name, String email,
                         String passwordHash, String emergencyContact,
                         String bloodGroup, String allergies, String chronicConditions,
                         boolean caregiverAlertsEnabled, int age, String gender,
                         int heightFt, int heightIn, long updatedAt) {
            this.cloudId = cloudId;
            this.name = name;
            this.email = email;
            this.passwordHash = passwordHash;
            this.emergencyContact = emergencyContact;
            this.bloodGroup = bloodGroup != null ? bloodGroup : "";
            this.allergies = allergies != null ? allergies : "";
            this.chronicConditions = chronicConditions != null ? chronicConditions : "";
            this.caregiverAlertsEnabled = caregiverAlertsEnabled;
            this.age = Math.max(0, age);
            this.gender = gender != null ? gender : "";
            this.heightFt = Math.max(0, heightFt);
            this.heightIn = Math.max(0, Math.min(11, heightIn));
            this.updatedAt = updatedAt;
        }
    }

    public static class AuthResult {
        public final boolean success;
        public final boolean isNetworkError;
        public final CloudUser user;
        public final String errorMessage;

        private AuthResult(boolean success, boolean isNetworkError, CloudUser user, String errorMessage) {
            this.success = success;
            this.isNetworkError = isNetworkError;
            this.user = user;
            this.errorMessage = errorMessage;
        }

        public static AuthResult ok(CloudUser user) {
            return new AuthResult(true, false, user, null);
        }

        public static AuthResult invalidCredentials() {
            return new AuthResult(false, false, null, "Invalid email or password");
        }

        public static AuthResult networkError(String msg) {
            return new AuthResult(false, true, null, msg);
        }
    }

    public static class RegisterResult {
        public final boolean success;
        public final boolean emailExists;
        public final CloudUser user;
        public final String errorMessage;

        private RegisterResult(boolean success, boolean emailExists, CloudUser user, String errorMessage) {
            this.success = success;
            this.emailExists = emailExists;
            this.user = user;
            this.errorMessage = errorMessage;
        }

        public static RegisterResult ok(CloudUser user) {
            return new RegisterResult(true, false, user, null);
        }

        public static RegisterResult emailExists() {
            return new RegisterResult(false, true, null, "This email is already registered");
        }

        public static RegisterResult error(String msg) {
            return new RegisterResult(false, false, null, msg);
        }
    }

    public static class ChangePasswordResult {
        public final boolean success;
        public final String newPasswordHash;
        public final long updatedAt;
        public final String errorMessage;

        private ChangePasswordResult(boolean success, String newPasswordHash, long updatedAt, String errorMessage) {
            this.success = success;
            this.newPasswordHash = newPasswordHash;
            this.updatedAt = updatedAt;
            this.errorMessage = errorMessage;
        }

        public static ChangePasswordResult ok(String newHash, long updatedAt) {
            return new ChangePasswordResult(true, newHash, updatedAt, null);
        }

        public static ChangePasswordResult error(String msg) {
            return new ChangePasswordResult(false, null, 0L, msg);
        }
    }

    private static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.US);
    }

    // ==================== AUTHENTICATION & USERS ====================

    public RegisterResult registerUser(String name, String email, String plainPassword, String emergencyContact) {
        return registerUser(name, email, plainPassword, emergencyContact, 0, "");
    }

    public RegisterResult registerUser(String name, String email, String plainPassword,
                                       String emergencyContact, int age, String gender) {
        String normEmail = normalizeEmail(email);
        try {
            client.ensureIndexes();

            BsonDoc existing = client.findOne(
                    MongoConfig.COLLECTION_USERS,
                    new BsonDoc("email", normEmail)
            );
            if (existing != null) {
                return RegisterResult.emailExists();
            }

            String cloudId = UUID.randomUUID().toString();
            String passwordHash = PasswordHasher.hashPassword(plainPassword);
            long now = System.currentTimeMillis();
            String safeEmergency = emergencyContact != null ? emergencyContact.trim() : "";
            int safeAge = Math.max(0, age);
            String safeGender = gender != null ? gender.trim() : "";

            BsonDoc doc = new BsonDoc()
                    .put("_id", cloudId)
                    .put("name", name.trim())
                    .put("email", normEmail)
                    .put("password_hash", passwordHash)
                    .put("emergency_contact", safeEmergency)
                    .put("blood_group", "")
                    .put("allergies", "")
                    .put("chronic_conditions", "")
                    .put("caregiver_alerts_enabled", false)
                    .put("age", safeAge)
                    .put("gender", safeGender)
                    .put("height_ft", 0)
                    .put("height_in", 0)
                    .put("created_at", now)
                    .put("updated_at", now);

            client.insertOne(MongoConfig.COLLECTION_USERS, doc);
            return RegisterResult.ok(new CloudUser(
                    cloudId, name.trim(), normEmail, passwordHash, safeEmergency,
                    "", "", "", false, safeAge, safeGender, 0, 0, now));
        } catch (MongoWireClient.MongoCommandException mce) {
            if (mce.code == 11000) return RegisterResult.emailExists();
            return RegisterResult.error("Cloud database error: " + mce.getMessage());
        } catch (IOException ioe) {
            return RegisterResult.error(formatConnectionError(
                    "registerUser", ioe, "Unable to reach MongoDB Atlas: " + ioe.getMessage()));
        }
    }

    public AuthResult authenticateUserFromCloud(String email, String plainPassword) {
        String normEmail = normalizeEmail(email);
        try {
            BsonDoc doc = client.findOne(
                    MongoConfig.COLLECTION_USERS,
                    new BsonDoc("email", normEmail)
            );
            if (doc == null) return AuthResult.invalidCredentials();

            String storedHash = doc.getString("password_hash");
            if (!PasswordHasher.verifyPassword(plainPassword, storedHash)) {
                return AuthResult.invalidCredentials();
            }

            return AuthResult.ok(docToCloudUser(doc));
        } catch (IOException ioe) {
            return AuthResult.networkError(formatConnectionError(
                    "authenticateUserFromCloud",
                    ioe,
                    "Unable to connect to cloud database. Please check your internet connection."));
        }
    }

    public ChangePasswordResult changePasswordInCloud(String cloudId, String currentPlainPassword,
                                                      String newPlainPassword) {
        try {
            BsonDoc doc = client.findOne(MongoConfig.COLLECTION_USERS, new BsonDoc("_id", cloudId));
            if (doc == null) {
                return ChangePasswordResult.error("User account not found in cloud.");
            }
            String storedHash = doc.getString("password_hash");
            if (!PasswordHasher.verifyPassword(currentPlainPassword, storedHash)) {
                return ChangePasswordResult.error("Current password is incorrect.");
            }
            String newHash = PasswordHasher.hashPassword(newPlainPassword);
            long now = System.currentTimeMillis();
            BsonDoc updateFields = new BsonDoc()
                    .put("password_hash", newHash)
                    .put("updated_at", now);
            client.updateOne(MongoConfig.COLLECTION_USERS, new BsonDoc("_id", cloudId), updateFields);
            return ChangePasswordResult.ok(newHash, now);
        } catch (IOException ioe) {
            return ChangePasswordResult.error(formatConnectionError(
                    "changePasswordInCloud", ioe, "Cloud connection failed: " + ioe.getMessage()));
        }
    }

    public static boolean isCertificateDateError(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 16) {
            if (current instanceof CertificateNotYetValidException
                    || current instanceof CertificateExpiredException) {
                return true;
            }
            if (current instanceof CertPathValidatorException
                    || current instanceof SSLHandshakeException) {
                String msg = current.getMessage();
                if (msg != null) {
                    String lower = msg.toLowerCase(Locale.US);
                    if (lower.contains("timestamp check failed")
                            || lower.contains("not yet valid")
                            || lower.contains("not valid until")
                            || lower.contains("certificate expired")) {
                        return true;
                    }
                }
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return false;
    }

    public static String formatConnectionError(String operation, Throwable error, String defaultMessage) {
        try {
            Log.w(TAG, operation + " failed", error);
        } catch (Throwable ignored) {
            // android.util.Log is unmocked in local JVM unit tests
        }
        if (isCertificateDateError(error)) {
            return CLOCK_SYNC_ERROR_MESSAGE;
        }
        return defaultMessage;
    }

    public BsonDoc getUserByCloudId(String cloudId) throws IOException {
        return client.findOne(MongoConfig.COLLECTION_USERS, new BsonDoc("_id", cloudId));
    }

    public void updateUserProfile(DatabaseHelper.UserRecord user) throws IOException {
        if (user == null || user.cloudId == null || user.cloudId.isEmpty()) return;
        client.ensureIndexes();
        BsonDoc fields = new BsonDoc()
                .put("name", user.name != null ? user.name : "")
                .put("email", normalizeEmail(user.email))
                .put("emergency_contact", user.emergencyContact != null ? user.emergencyContact : "")
                .put("blood_group", user.bloodGroup != null ? user.bloodGroup : "")
                .put("allergies", user.allergies != null ? user.allergies : "")
                .put("chronic_conditions", user.chronicConditions != null ? user.chronicConditions : "")
                .put("caregiver_alerts_enabled", user.caregiverAlertsEnabled)
                .put("age", Math.max(0, user.age))
                .put("gender", user.gender != null ? user.gender : "")
                .put("height_ft", Math.max(0, user.heightFt))
                .put("height_in", Math.max(0, Math.min(11, user.heightIn)))
                .put("updated_at", user.updatedAt);
        if (user.passwordHash != null && PasswordHasher.isHashed(user.passwordHash)) {
            fields.put("password_hash", user.passwordHash);
        }
        client.upsertOne(MongoConfig.COLLECTION_USERS, new BsonDoc("_id", user.cloudId), fields);
    }

    private static CloudUser docToCloudUser(BsonDoc doc) {
        return new CloudUser(
                doc.getString("_id"),
                doc.getString("name", ""),
                doc.getString("email", ""),
                doc.getString("password_hash", ""),
                doc.getString("emergency_contact", ""),
                doc.getString("blood_group", ""),
                doc.getString("allergies", ""),
                doc.getString("chronic_conditions", ""),
                doc.getBoolean("caregiver_alerts_enabled", false),
                doc.getInt("age", 0),
                doc.getString("gender", ""),
                doc.getInt("height_ft", 0),
                doc.getInt("height_in", 0),
                doc.getLong("updated_at", System.currentTimeMillis())
        );
    }

    // ==================== MEDICINES ====================

    public void upsertMedicine(DatabaseHelper.MedicineRecord med, String userCloudId) throws IOException {
        String uid = (med.userCloudId != null && !med.userCloudId.isEmpty()) ? med.userCloudId : userCloudId;
        BsonDoc fields = new BsonDoc()
                .put("user_id", uid)
                .put("med_name", med.medName != null ? med.medName : "")
                .put("dosage", med.dosage != null ? med.dosage : "")
                .put("timing", med.timing != null ? med.timing : "")
                .put("frequency", med.frequency != null ? med.frequency : "")
                .put("days_left", med.daysLeft)
                .put("status", med.status != null ? med.status : "Pending")
                .put("meal_timing", med.mealTiming != null ? med.mealTiming : "Anytime")
                .put("morning_time", med.morningTime != null ? med.morningTime : "")
                .put("afternoon_time", med.afternoonTime != null ? med.afternoonTime : "")
                .put("night_time", med.nightTime != null ? med.nightTime : "")
                .put("last_taken_date", med.lastTakenDate != null ? med.lastTakenDate : "")
                .put("updated_at", med.updatedAt);

        client.upsertOne(MongoConfig.COLLECTION_MEDICINES, new BsonDoc("_id", med.cloudId), fields);
    }

    public void deleteMedicine(String cloudId) throws IOException {
        client.deleteOne(MongoConfig.COLLECTION_MEDICINES, new BsonDoc("_id", cloudId));
    }

    public List<BsonDoc> getMedicinesByUser(String userCloudId) throws IOException {
        return client.findAll(
                MongoConfig.COLLECTION_MEDICINES,
                new BsonDoc("user_id", userCloudId),
                new BsonDoc("updated_at", -1)
        );
    }

    // ==================== PRESCRIPTIONS ====================

    public void upsertPrescription(DatabaseHelper.PrescriptionRecord rx, String userCloudId) throws IOException {
        String uid = (rx.userCloudId != null && !rx.userCloudId.isEmpty()) ? rx.userCloudId : userCloudId;
        BsonDoc fields = new BsonDoc()
                .put("user_id", uid)
                .put("doctor_name", rx.doctorName != null ? rx.doctorName : "")
                .put("diagnosis", rx.diagnosis != null ? rx.diagnosis : "")
                .put("date", rx.date != null ? rx.date : "")
                .put("details", rx.details != null ? rx.details : "")
                .put("image_uri", rx.imageUri != null ? rx.imageUri : "")
                .put("image_base64", rx.imageBase64 != null ? rx.imageBase64 : "")
                .put("updated_at", rx.updatedAt);

        client.upsertOne(MongoConfig.COLLECTION_PRESCRIPTIONS, new BsonDoc("_id", rx.cloudId), fields);
    }

    public void deletePrescription(String cloudId) throws IOException {
        client.deleteOne(MongoConfig.COLLECTION_PRESCRIPTIONS, new BsonDoc("_id", cloudId));
    }

    public List<BsonDoc> getPrescriptionsByUser(String userCloudId) throws IOException {
        return client.findAll(
                MongoConfig.COLLECTION_PRESCRIPTIONS,
                new BsonDoc("user_id", userCloudId),
                new BsonDoc("updated_at", -1)
        );
    }

    // ==================== DOSE LOGS ====================

    public void upsertDoseLog(DatabaseHelper.DoseLogRecord log, String userCloudId) throws IOException {
        String uid = (log.userCloudId != null && !log.userCloudId.isEmpty()) ? log.userCloudId : userCloudId;
        BsonDoc fields = new BsonDoc()
                .put("user_id", uid)
                .put("med_cloud_id", log.medCloudId != null ? log.medCloudId : "")
                .put("med_name", log.medName != null ? log.medName : "")
                .put("dosage", log.dosage != null ? log.dosage : "")
                .put("log_date", log.logDate != null ? log.logDate : "")
                .put("slot", log.slot != null ? log.slot : "Daily")
                .put("status", log.status != null ? log.status : "Taken")
                .put("logged_at", log.loggedAt)
                .put("updated_at", log.updatedAt);

        client.upsertOne(MongoConfig.COLLECTION_DOSE_LOGS, new BsonDoc("_id", log.cloudId), fields);
    }

    public List<BsonDoc> getDoseLogsByUser(String userCloudId) throws IOException {
        return client.findAll(
                MongoConfig.COLLECTION_DOSE_LOGS,
                new BsonDoc("user_id", userCloudId),
                new BsonDoc("logged_at", -1)
        );
    }

    // ==================== VITALS ====================

    public void upsertVital(DatabaseHelper.VitalRecord v, String userCloudId) throws IOException {
        String uid = (v.userCloudId != null && !v.userCloudId.isEmpty()) ? v.userCloudId : userCloudId;
        BsonDoc fields = new BsonDoc()
                .put("user_id", uid)
                .put("vital_type", v.vitalType)
                .put("value_primary", v.valuePrimary)
                .put("value_secondary", v.valueSecondary)
                .put("unit", v.unit != null ? v.unit : "")
                .put("status_label", v.statusLabel != null ? v.statusLabel : "Normal")
                .put("notes", v.notes != null ? v.notes : "")
                .put("recorded_at", v.recordedAt)
                .put("updated_at", v.updatedAt);

        client.upsertOne(MongoConfig.COLLECTION_VITALS, new BsonDoc("_id", v.cloudId), fields);
    }

    public void deleteVital(String cloudId) throws IOException {
        client.deleteOne(MongoConfig.COLLECTION_VITALS, new BsonDoc("_id", cloudId));
    }

    public List<BsonDoc> getVitalsByUser(String userCloudId) throws IOException {
        return client.findAll(
                MongoConfig.COLLECTION_VITALS,
                new BsonDoc("user_id", userCloudId),
                new BsonDoc("recorded_at", -1)
        );
    }

    // ==================== APPOINTMENTS ====================

    public void upsertAppointment(DatabaseHelper.AppointmentRecord a, String userCloudId) throws IOException {
        String uid = (a.userCloudId != null && !a.userCloudId.isEmpty()) ? a.userCloudId : userCloudId;
        BsonDoc fields = new BsonDoc()
                .put("user_id", uid)
                .put("doctor_name", a.doctorName != null ? a.doctorName : "")
                .put("hospital", a.hospital != null ? a.hospital : "")
                .put("specialty", a.specialty != null ? a.specialty : "")
                .put("appointment_time", a.appointmentTime)
                .put("notes", a.notes != null ? a.notes : "")
                .put("status", a.status != null ? a.status : "Upcoming")
                .put("updated_at", a.updatedAt);

        client.upsertOne(MongoConfig.COLLECTION_APPOINTMENTS, new BsonDoc("_id", a.cloudId), fields);
    }

    public void deleteAppointment(String cloudId) throws IOException {
        client.deleteOne(MongoConfig.COLLECTION_APPOINTMENTS, new BsonDoc("_id", cloudId));
    }

    public List<BsonDoc> getAppointmentsByUser(String userCloudId) throws IOException {
        return client.findAll(
                MongoConfig.COLLECTION_APPOINTMENTS,
                new BsonDoc("user_id", userCloudId),
                new BsonDoc("appointment_time", 1)
        );
    }

    // ==================== WATER LOGS ====================

    public void upsertWaterLog(DatabaseHelper.WaterLogRecord w, String userCloudId) throws IOException {
        String uid = (w.userCloudId != null && !w.userCloudId.isEmpty()) ? w.userCloudId : userCloudId;
        BsonDoc fields = new BsonDoc()
                .put("user_id", uid)
                .put("log_date", w.logDate)
                .put("glasses", w.glasses)
                .put("goal", w.goal)
                .put("updated_at", w.updatedAt);

        client.upsertOne(MongoConfig.COLLECTION_WATER_LOGS, new BsonDoc("_id", w.cloudId), fields);
    }

    public List<BsonDoc> getWaterLogsByUser(String userCloudId) throws IOException {
        return client.findAll(
                MongoConfig.COLLECTION_WATER_LOGS,
                new BsonDoc("user_id", userCloudId),
                new BsonDoc("log_date", -1)
        );
    }

    // ==================== AI CHAT MESSAGES ====================

    public void upsertAiChatMessage(DatabaseHelper.AiChatMessageRecord msg, String userCloudId) throws IOException {
        String uid = (msg.userCloudId != null && !msg.userCloudId.isEmpty()) ? msg.userCloudId : userCloudId;
        BsonDoc fields = new BsonDoc()
                .put("user_id", uid)
                .put("role", msg.role != null ? msg.role : "user")
                .put("message_text", msg.messageText != null ? msg.messageText : "")
                .put("is_cloud_ai", msg.isCloudAi)
                .put("image_base64", msg.imageBase64 != null ? msg.imageBase64 : "")
                .put("created_at", msg.createdAt)
                .put("updated_at", msg.updatedAt);

        client.upsertOne(MongoConfig.COLLECTION_AI_CHAT_MESSAGES, new BsonDoc("_id", msg.cloudId), fields);
    }

    public void deleteAiChatMessage(String cloudId) throws IOException {
        client.deleteOne(MongoConfig.COLLECTION_AI_CHAT_MESSAGES, new BsonDoc("_id", cloudId));
    }

    public List<BsonDoc> getAiChatMessagesByUser(String userCloudId) throws IOException {
        return client.findAll(
                MongoConfig.COLLECTION_AI_CHAT_MESSAGES,
                new BsonDoc("user_id", userCloudId),
                new BsonDoc("created_at", 1)
        );
    }

    // ==================== AI CONVERSATION SUMMARIES ====================

    public void upsertAiSummary(DatabaseHelper.AiConversationSummaryRecord summary, String userCloudId)
            throws IOException {
        String uid = (summary.userCloudId != null && !summary.userCloudId.isEmpty())
                ? summary.userCloudId : userCloudId;
        BsonDoc fields = new BsonDoc()
                .put("user_id", uid)
                .put("rolling_summary", summary.rollingSummary != null ? summary.rollingSummary : "")
                .put("pinned_facts_json", summary.pinnedFactsJson != null ? summary.pinnedFactsJson : "[]")
                .put("turn_count", summary.turnCount)
                .put("updated_at", summary.updatedAt);

        client.upsertOne(MongoConfig.COLLECTION_AI_SUMMARIES, new BsonDoc("_id", summary.cloudId), fields);
    }

    public List<BsonDoc> getAiSummariesByUser(String userCloudId) throws IOException {
        return client.findAll(
                MongoConfig.COLLECTION_AI_SUMMARIES,
                new BsonDoc("user_id", userCloudId),
                new BsonDoc("updated_at", -1)
        );
    }
}
