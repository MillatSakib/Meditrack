package com.example.meditrack.util;

import android.content.Context;

import com.example.meditrack.AlarmHelper;
import com.example.meditrack.DatabaseHelper;
import com.example.meditrack.cloud.SyncManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Full-agent OpenAI/Cloudflare-compatible JSON tool suite covering every action in the
 * MediTrack user panel: Profile/Medical ID, Medicines & Alarms (add/update/delete/mark/safety),
 * Prescriptions, Health Vitals, Doctor Appointments & Reminders, Daily Water, Adherence/Emergency
 * summary, and App Settings, with strict validation, read-back verification, and LIFO rollback.
 */
public final class AiToolExecutor {

    private AiToolExecutor() {
    }

    public interface ToolDataStore {
        DatabaseHelper.UserRecord getUser();

        boolean updatePatientInfo(String name, Integer age, String gender,
                                  String bloodGroup, String allergies, String chronicConditions);

        default boolean updatePatientInfoWithHeight(String name, Integer age, String gender,
                                                    Integer heightFt, Integer heightIn,
                                                    String bloodGroup, String allergies,
                                                    String chronicConditions) {
            return updatePatientInfo(name, age, gender, bloodGroup, allergies, chronicConditions);
        }

        default boolean updateEmergencyAndCaregiver(String emergencyContact, Boolean caregiverAlertsEnabled) {
            return false;
        }

        default boolean restoreUser(DatabaseHelper.UserRecord snapshot) {
            if (snapshot == null) return false;
            return updatePatientInfoWithHeight(
                    snapshot.name, snapshot.age, snapshot.gender,
                    snapshot.heightFt, snapshot.heightIn,
                    snapshot.bloodGroup, snapshot.allergies, snapshot.chronicConditions);
        }

        List<DatabaseHelper.MedicineRecord> getMedicines();

        DatabaseHelper.MedicineRecord markMedicineTaken(int medId, String slot);

        void markMedicinePending(int medId);

        default DatabaseHelper.MedicineRecord insertMedicine(String medName, String dosage, String timing,
                                                             String frequency, int daysLeft, String mealTiming,
                                                             String morningTime, String afternoonTime,
                                                             String nightTime) {
            return null;
        }

        default DatabaseHelper.MedicineRecord updateMedicine(int medId, String medName, String dosage, String timing,
                                                             String frequency, int daysLeft, String mealTiming,
                                                             String morningTime, String afternoonTime,
                                                             String nightTime) {
            return null;
        }

        default boolean deleteMedicine(int medId) {
            return false;
        }

        default boolean restoreMedicine(DatabaseHelper.MedicineRecord preState, int medId, boolean wasNewInsert) {
            return false;
        }

        default void restoreDoseLogOnRollback(String medCloudId, long sinceTs) {
        }

        List<String[]> getPrescriptions();

        default List<DatabaseHelper.PrescriptionRecord> getPrescriptionRecords() {
            List<String[]> raw = getPrescriptions();
            List<DatabaseHelper.PrescriptionRecord> out = new ArrayList<>();
            if (raw == null) return out;
            for (String[] rx : raw) {
                int id = 0;
                try {
                    id = Integer.parseInt(rx[0]);
                } catch (Exception ignored) {
                }
                out.add(new DatabaseHelper.PrescriptionRecord(
                        id, "", 0, "",
                        rx.length > 1 ? rx[1] : "",
                        rx.length > 2 ? rx[2] : "",
                        rx.length > 3 ? rx[3] : "",
                        rx.length > 4 ? rx[4] : "",
                        rx.length > 5 ? rx[5] : "",
                        rx.length > 6 ? rx[6] : "",
                        0L, 0
                ));
            }
            return out;
        }

        default DatabaseHelper.PrescriptionRecord insertPrescription(String doctorName, String diagnosis,
                                                                     String date, String details) {
            return null;
        }

        default DatabaseHelper.PrescriptionRecord updatePrescription(int rxId, String doctorName, String diagnosis,
                                                                     String date, String details) {
            return null;
        }

        default boolean deletePrescription(int rxId) {
            return false;
        }

        default boolean restorePrescription(DatabaseHelper.PrescriptionRecord preState, int rxId, boolean wasNewInsert) {
            return false;
        }

        List<DatabaseHelper.VitalRecord> getVitals(String vitalType);

        DatabaseHelper.VitalRecord insertVital(String vitalType, double primary, double secondary,
                                               String unit, String statusLabel, String notes);

        default boolean deleteVital(int vitalId) {
            return false;
        }

        default boolean restoreVital(DatabaseHelper.VitalRecord preState, int vitalId, boolean wasNewInsert) {
            return false;
        }

        List<DatabaseHelper.DoseLogRecord> getDoseLogs30d();

        DatabaseHelper.WaterLogRecord getTodayWater();

        DatabaseHelper.WaterLogRecord saveTodayWater(int glasses, int goal);

        default boolean restoreWater(DatabaseHelper.WaterLogRecord preState) {
            if (preState == null) return false;
            return saveTodayWater(preState.glasses, preState.goal) != null;
        }

        List<DatabaseHelper.AppointmentRecord> getAppointments();

        default DatabaseHelper.AppointmentRecord insertAppointment(String doctorName, String hospital,
                                                                   String specialty, long appointmentTimeMs,
                                                                   String notes) {
            return null;
        }

        default DatabaseHelper.AppointmentRecord updateAppointment(int apptId, String doctorName, String hospital,
                                                                   String specialty, long appointmentTimeMs,
                                                                   String notes, String status) {
            return null;
        }

        default boolean deleteAppointment(int apptId) {
            return false;
        }

        default boolean restoreAppointment(DatabaseHelper.AppointmentRecord preState, int apptId, boolean wasNewInsert) {
            return false;
        }

        default JSONObject getAppSettings() {
            return new JSONObject();
        }

        default JSONObject updateAppSettings(String language, Boolean darkMode, Boolean aiVoiceEnabled) {
            return new JSONObject();
        }

        default void setDeferSync(boolean defer) {
        }

        default void commitDeferredSync() {
        }
    }

    public static class AndroidToolDataStore implements ToolDataStore {
        private final Context appContext;
        private final DatabaseHelper db;
        private final int userId;
        private boolean deferSync = false;

        public AndroidToolDataStore(Context context, int userId) {
            this.appContext = context.getApplicationContext();
            this.db = DatabaseHelper.getInstance(this.appContext);
            this.userId = userId;
        }

        @Override
        public void setDeferSync(boolean defer) {
            this.deferSync = defer;
        }

        @Override
        public void commitDeferredSync() {
            this.deferSync = false;
            SyncManager.getInstance(appContext).syncCurrentUserAsync();
        }

        private void triggerSyncIfAllowed() {
            if (!deferSync) {
                SyncManager.getInstance(appContext).syncCurrentUserAsync();
            }
        }

        @Override
        public DatabaseHelper.UserRecord getUser() {
            return db.getUserRecord(userId);
        }

        @Override
        public boolean updatePatientInfo(String name, Integer age, String gender,
                                         String bloodGroup, String allergies, String chronicConditions) {
            return updatePatientInfoWithHeight(
                    name, age, gender, null, null, bloodGroup, allergies, chronicConditions);
        }

        @Override
        public boolean updatePatientInfoWithHeight(String name, Integer age, String gender,
                                                   Integer heightFt, Integer heightIn,
                                                   String bloodGroup, String allergies,
                                                   String chronicConditions) {
            DatabaseHelper.UserRecord cur = db.getUserRecord(userId);
            if (cur == null) return false;

            String nextName = (name != null && !name.trim().isEmpty()) ? name.trim() : cur.name;
            int nextAge = age != null ? Math.max(0, age) : cur.age;
            String nextGender = gender != null ? gender.trim() : cur.gender;
            int nextHeightFt = heightFt != null ? Math.max(0, Math.min(8, heightFt)) : cur.heightFt;
            int nextHeightIn = heightIn != null ? Math.max(0, Math.min(11, heightIn)) : cur.heightIn;
            String nextBg = bloodGroup != null ? bloodGroup.trim() : cur.bloodGroup;
            String nextAllergies = allergies != null ? allergies.trim() : cur.allergies;
            String nextConditions = chronicConditions != null ? chronicConditions.trim() : cur.chronicConditions;

            int rows = db.updateUserMedicalProfile(
                    userId, nextName, cur.email, cur.emergencyContact,
                    nextBg, nextAllergies, nextConditions, cur.caregiverAlertsEnabled,
                    nextAge, nextGender, nextHeightFt, nextHeightIn
            );
            if (rows > 0) {
                if (!nextName.equals(cur.name)) {
                    appContext.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
                            .edit().putString(SyncManager.KEY_USER_NAME, nextName).apply();
                }
                triggerSyncIfAllowed();
                return true;
            }
            return false;
        }

        @Override
        public boolean updateEmergencyAndCaregiver(String emergencyContact, Boolean caregiverAlertsEnabled) {
            DatabaseHelper.UserRecord cur = db.getUserRecord(userId);
            if (cur == null) return false;
            String nextEmergency = emergencyContact != null ? emergencyContact.trim() : cur.emergencyContact;
            boolean nextCaregiver = caregiverAlertsEnabled != null ? caregiverAlertsEnabled : cur.caregiverAlertsEnabled;
            int rows = db.updateUserMedicalProfile(
                    userId, cur.name, cur.email, nextEmergency,
                    cur.bloodGroup, cur.allergies, cur.chronicConditions, nextCaregiver,
                    cur.age, cur.gender, cur.heightFt, cur.heightIn
            );
            if (rows > 0) {
                triggerSyncIfAllowed();
                return true;
            }
            return false;
        }

        @Override
        public boolean restoreUser(DatabaseHelper.UserRecord snapshot) {
            boolean ok = db.restoreUserRecord(snapshot);
            if (ok && snapshot != null) {
                appContext.getSharedPreferences(SyncManager.PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putString(SyncManager.KEY_USER_NAME, snapshot.name).apply();
            }
            return ok;
        }

        @Override
        public List<DatabaseHelper.MedicineRecord> getMedicines() {
            return db.getMedicineRecordsByUser(userId);
        }

        @Override
        public DatabaseHelper.MedicineRecord insertMedicine(String medName, String dosage, String timing,
                                                            String frequency, int daysLeft, String mealTiming,
                                                            String morningTime, String afternoonTime,
                                                            String nightTime) {
            long id = db.insertMedicine(userId, medName, dosage, timing, frequency, daysLeft,
                    mealTiming, morningTime, afternoonTime, nightTime);
            if (id <= 0) return null;
            DatabaseHelper.MedicineRecord saved = db.getMedicineRecordById((int) id);
            if (saved != null) {
                AlarmHelper.scheduleAllAlarmsForMedicine(appContext, saved);
                triggerSyncIfAllowed();
            }
            return saved;
        }

        @Override
        public DatabaseHelper.MedicineRecord updateMedicine(int medId, String medName, String dosage, String timing,
                                                            String frequency, int daysLeft, String mealTiming,
                                                            String morningTime, String afternoonTime,
                                                            String nightTime) {
            int rows = db.updateMedicine(medId, medName, dosage, timing, frequency, daysLeft,
                    mealTiming, morningTime, afternoonTime, nightTime);
            if (rows <= 0) return null;
            DatabaseHelper.MedicineRecord updated = db.getMedicineRecordById(medId);
            if (updated != null) {
                AlarmHelper.scheduleAllAlarmsForMedicine(appContext, updated);
                triggerSyncIfAllowed();
            }
            return updated;
        }

        @Override
        public boolean deleteMedicine(int medId) {
            AlarmHelper.cancelAllAlarmsForMedicine(appContext, medId);
            int rows = db.deleteMedicine(medId);
            if (rows > 0) {
                triggerSyncIfAllowed();
                return true;
            }
            return false;
        }

        @Override
        public boolean restoreMedicine(DatabaseHelper.MedicineRecord preState, int medId, boolean wasNewInsert) {
            AlarmHelper.cancelAllAlarmsForMedicine(appContext, medId);
            if (wasNewInsert) {
                return db.hardDeleteMedicineById(medId) > 0;
            }
            if (preState != null && db.restoreMedicineRecord(preState)) {
                AlarmHelper.scheduleAllAlarmsForMedicine(appContext, preState);
                return true;
            }
            return false;
        }

        @Override
        public void restoreDoseLogOnRollback(String medCloudId, long sinceTs) {
            db.hardDeleteDoseLogsSince(userId, medCloudId, sinceTs);
        }

        @Override
        public DatabaseHelper.MedicineRecord markMedicineTaken(int medId, String slot) {
            DatabaseHelper.MedicineRecord updated = db.markMedicineTaken(medId, slot);
            AlarmHelper.cancelMissedDoseCheck(appContext, medId);
            triggerSyncIfAllowed();
            return updated;
        }

        @Override
        public void markMedicinePending(int medId) {
            db.updateMedicineStatus(medId, "Pending");
            triggerSyncIfAllowed();
        }

        @Override
        public List<String[]> getPrescriptions() {
            return db.getPrescriptionListByUser(userId);
        }

        @Override
        public List<DatabaseHelper.PrescriptionRecord> getPrescriptionRecords() {
            return db.getPrescriptionRecordsByUser(userId);
        }

        @Override
        public DatabaseHelper.PrescriptionRecord insertPrescription(String doctorName, String diagnosis,
                                                                    String date, String details) {
            long id = db.insertPrescription(userId, doctorName, diagnosis, date, details, "", null);
            if (id <= 0) return null;
            triggerSyncIfAllowed();
            return db.getPrescriptionRecordById((int) id);
        }

        @Override
        public DatabaseHelper.PrescriptionRecord updatePrescription(int rxId, String doctorName, String diagnosis,
                                                                    String date, String details) {
            int rows = db.updatePrescription(rxId, doctorName, diagnosis, date, details);
            if (rows <= 0) return null;
            triggerSyncIfAllowed();
            return db.getPrescriptionRecordById(rxId);
        }

        @Override
        public boolean deletePrescription(int rxId) {
            int rows = db.deletePrescription(rxId);
            if (rows > 0) {
                triggerSyncIfAllowed();
                return true;
            }
            return false;
        }

        @Override
        public boolean restorePrescription(DatabaseHelper.PrescriptionRecord preState, int rxId, boolean wasNewInsert) {
            if (wasNewInsert) {
                return db.hardDeletePrescriptionById(rxId) > 0;
            }
            return preState != null && db.restorePrescriptionRecord(preState);
        }

        @Override
        public List<DatabaseHelper.VitalRecord> getVitals(String vitalType) {
            return db.getVitalsByUser(userId, vitalType);
        }

        @Override
        public DatabaseHelper.VitalRecord insertVital(String vitalType, double primary, double secondary,
                                                      String unit, String statusLabel, String notes) {
            long id = db.insertVital(userId, vitalType, primary, secondary, unit, statusLabel, notes);
            if (id <= 0) return null;
            triggerSyncIfAllowed();
            DatabaseHelper.VitalRecord r = db.getVitalRecordById((int) id);
            if (r != null) return r;
            return new DatabaseHelper.VitalRecord((int) id, "", userId, "", vitalType,
                    primary, secondary, unit, statusLabel, notes, System.currentTimeMillis(),
                    System.currentTimeMillis(), DatabaseHelper.SYNC_STATUS_PENDING_UPSERT);
        }

        @Override
        public boolean deleteVital(int vitalId) {
            int rows = db.deleteVital(vitalId);
            if (rows > 0) {
                triggerSyncIfAllowed();
                return true;
            }
            return false;
        }

        @Override
        public boolean restoreVital(DatabaseHelper.VitalRecord preState, int vitalId, boolean wasNewInsert) {
            if (wasNewInsert) {
                return db.hardDeleteVitalById(vitalId) > 0;
            }
            return preState != null && db.restoreVitalRecord(preState);
        }

        @Override
        public List<DatabaseHelper.DoseLogRecord> getDoseLogs30d() {
            return db.getDoseLogsLastNDays(userId, 30);
        }

        @Override
        public DatabaseHelper.WaterLogRecord getTodayWater() {
            return db.getTodayWaterLog(userId);
        }

        @Override
        public DatabaseHelper.WaterLogRecord saveTodayWater(int glasses, int goal) {
            DatabaseHelper.WaterLogRecord saved = db.saveTodayWaterLog(userId, glasses, goal);
            triggerSyncIfAllowed();
            return saved;
        }

        @Override
        public boolean restoreWater(DatabaseHelper.WaterLogRecord preState) {
            if (preState == null) return false;
            db.restoreWaterLogRecord(preState);
            return true;
        }

        @Override
        public List<DatabaseHelper.AppointmentRecord> getAppointments() {
            return db.getAppointmentsByUser(userId);
        }

        @Override
        public DatabaseHelper.AppointmentRecord insertAppointment(String doctorName, String hospital,
                                                                  String specialty, long appointmentTimeMs,
                                                                  String notes) {
            long id = db.insertAppointment(userId, doctorName, hospital, specialty, appointmentTimeMs, notes);
            if (id <= 0) return null;
            DatabaseHelper.AppointmentRecord rec = db.getAppointmentRecordById((int) id);
            if (rec != null) {
                AlarmHelper.scheduleAppointmentReminders(appContext, rec);
                triggerSyncIfAllowed();
            }
            return rec;
        }

        @Override
        public DatabaseHelper.AppointmentRecord updateAppointment(int apptId, String doctorName, String hospital,
                                                                  String specialty, long appointmentTimeMs,
                                                                  String notes, String status) {
            int rows = db.updateAppointment(apptId, doctorName, hospital, specialty, appointmentTimeMs, notes, status);
            if (rows <= 0) return null;
            DatabaseHelper.AppointmentRecord rec = db.getAppointmentRecordById(apptId);
            if (rec != null) {
                if ("Completed".equalsIgnoreCase(rec.status)) {
                    AlarmHelper.cancelAppointmentReminders(appContext, apptId);
                } else {
                    AlarmHelper.scheduleAppointmentReminders(appContext, rec);
                }
                triggerSyncIfAllowed();
            }
            return rec;
        }

        @Override
        public boolean deleteAppointment(int apptId) {
            AlarmHelper.cancelAppointmentReminders(appContext, apptId);
            int rows = db.deleteAppointment(apptId);
            if (rows > 0) {
                triggerSyncIfAllowed();
                return true;
            }
            return false;
        }

        @Override
        public boolean restoreAppointment(DatabaseHelper.AppointmentRecord preState, int apptId, boolean wasNewInsert) {
            AlarmHelper.cancelAppointmentReminders(appContext, apptId);
            if (wasNewInsert) {
                return db.hardDeleteAppointmentById(apptId) > 0;
            }
            if (preState != null && db.restoreAppointmentRecord(preState)) {
                AlarmHelper.scheduleAppointmentReminders(appContext, preState);
                return true;
            }
            return false;
        }

        @Override
        public JSONObject getAppSettings() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("language", AppPreferencesHelper.getLanguageCode(appContext));
                obj.put("dark_mode", AppPreferencesHelper.isDarkModeEnabled(appContext));
                obj.put("ai_voice_enabled", AppPreferencesHelper.isAiVoiceEnabled(appContext));
            } catch (JSONException ignored) {
            }
            return obj;
        }

        @Override
        public JSONObject updateAppSettings(String language, Boolean darkMode, Boolean aiVoiceEnabled) {
            if (language != null && !language.trim().isEmpty()) {
                AppPreferencesHelper.persistLanguageCodeOnly(appContext, language.trim());
            }
            if (darkMode != null) {
                AppPreferencesHelper.persistDarkModeOnly(appContext, darkMode);
            }
            if (aiVoiceEnabled != null) {
                AppPreferencesHelper.setAiVoiceEnabled(appContext, aiVoiceEnabled);
            }
            return getAppSettings();
        }
    }

    public static class ExecutionOutcome {
        public final String jsonOutput;
        public final boolean mutatedData;
        public final boolean rolledBack;
        public final boolean safetyBlocked;

        public ExecutionOutcome(String jsonOutput, boolean mutatedData) {
            this(jsonOutput, mutatedData, false, false);
        }

        public ExecutionOutcome(String jsonOutput, boolean mutatedData,
                                boolean rolledBack, boolean safetyBlocked) {
            this.jsonOutput = jsonOutput;
            this.mutatedData = mutatedData;
            this.rolledBack = rolledBack;
            this.safetyBlocked = safetyBlocked;
        }
    }

    public static JSONArray buildToolDefinitions() throws JSONException {
        JSONArray tools = new JSONArray();

        tools.put(tool(
                "get_patient_profile",
                "Get profile, height, BMI, allergies, conditions, emergency contact & caregiver alerts.",
                new JSONObject(), null
        ));

        tools.put(tool(
                "update_patient_info",
                "Update profile/Medical ID fields; allergies & conditions merge safely unless cleared with 'none'.",
                new JSONObject()
                        .put("name", prop("string", "Full name"))
                        .put("age", prop("integer", "Age 1..120"))
                        .put("gender", propEnum("string", "Gender", Arrays.asList("Male", "Female", "Other")))
                        .put("height_ft", prop("integer", "Feet 1..8"))
                        .put("height_in", prop("integer", "Inches 0..11"))
                        .put("blood_group", propEnum("string", "Blood group", Arrays.asList("A+", "A-", "B+", "B-", "AB+", "AB-", "O+", "O-")))
                        .put("allergies", prop("string", "Allergies or 'none'"))
                        .put("chronic_conditions", prop("string", "Conditions or 'none'"))
                        .put("emergency_contact", prop("string", "Emergency phone"))
                        .put("caregiver_alerts_enabled", prop("boolean", "Auto caregiver SMS alert")),
                null
        ));

        tools.put(tool(
                "get_medications",
                "Get active medicines, alarm slots, days left, status & 30d adherence.",
                new JSONObject(), null
        ));

        JSONObject singleMedProps = new JSONObject()
                .put("name", prop("string", "Medicine name"))
                .put("dosage", prop("string", "Dose e.g. 500mg"))
                .put("morning", prop("boolean", "Morning"))
                .put("afternoon", prop("boolean", "Afternoon"))
                .put("night", prop("boolean", "Night"))
                .put("morning_time", prop("string", "e.g. 08:00 AM"))
                .put("afternoon_time", prop("string", "e.g. 02:00 PM"))
                .put("night_time", prop("string", "e.g. 09:00 PM"))
                .put("meal_timing", propEnum("string", "Meal timing", Arrays.asList("Before Meal", "After Meal", "With Food", "Anytime")))
                .put("duration_days", prop("integer", "Days 1..365"));

        tools.put(tool(
                "add_medicine",
                "Add 1 or batch array (`medicines`) of medicines & set alarms; blocks & rolls back on allergy conflict.",
                new JSONObject()
                        .put("medicines", new JSONObject()
                                .put("type", "array")
                                .put("description", "Batch array of medicines")
                                .put("items", new JSONObject().put("type", "object").put("properties", singleMedProps)))
                        .put("name", prop("string", "Single name"))
                        .put("dosage", prop("string", "Single dose"))
                        .put("morning", prop("boolean", "Morning"))
                        .put("afternoon", prop("boolean", "Afternoon"))
                        .put("night", prop("boolean", "Night"))
                        .put("meal_timing", propEnum("string", "Meal timing", Arrays.asList("Before Meal", "After Meal", "With Food", "Anytime")))
                        .put("duration_days", prop("integer", "Days"))
                        .put("confirm_safety_override", prop("boolean", "True only if allergy override confirmed")),
                null
        ));

        tools.put(tool(
                "update_medicine",
                "Edit medicine name, dosage, slots/times, meal timing, or days left and reschedule alarms.",
                new JSONObject()
                        .put("medicine_id", prop("integer", "Medicine ID"))
                        .put("medicine_name", prop("string", "Current name"))
                        .put("new_name", prop("string", "New name"))
                        .put("dosage", prop("string", "Dosage"))
                        .put("morning", prop("boolean", "Morning"))
                        .put("afternoon", prop("boolean", "Afternoon"))
                        .put("night", prop("boolean", "Night"))
                        .put("morning_time", prop("string", "Morning time"))
                        .put("afternoon_time", prop("string", "Afternoon time"))
                        .put("night_time", prop("string", "Night time"))
                        .put("meal_timing", propEnum("string", "Meal timing", Arrays.asList("Before Meal", "After Meal", "With Food", "Anytime")))
                        .put("duration_days", prop("integer", "Days 1..365"))
                        .put("confirm_safety_override", prop("boolean", "True only if confirmed")),
                null
        ));

        tools.put(tool(
                "delete_medicine",
                "Remove medicine from schedule and cancel alarms.",
                new JSONObject()
                        .put("medicine_id", prop("integer", "Medicine ID"))
                        .put("medicine_name", prop("string", "Medicine name")),
                null
        ));

        tools.put(tool(
                "mark_medicine_status",
                "Mark medicine Taken or Pending today.",
                new JSONObject()
                        .put("medicine_name", prop("string", "Medicine name"))
                        .put("status", propEnum("string", "Status", Arrays.asList("Taken", "Pending")))
                        .put("slot", propEnum("string", "Slot", Arrays.asList("Morning", "Afternoon", "Night", "Daily"))),
                Arrays.asList("medicine_name", "status")
        ));

        tools.put(tool(
                "check_medicine_safety",
                "Check allergy cross-reactivity and active duplicate/family conflicts.",
                new JSONObject().put("medicine_name", prop("string", "Medicine name")),
                Arrays.asList("medicine_name")
        ));

        tools.put(tool(
                "get_prescriptions",
                "List saved prescriptions with ID, doctor, diagnosis, date & details.",
                new JSONObject().put("limit", prop("integer", "Max items")),
                null
        ));

        tools.put(tool(
                "add_prescription",
                "Save a prescription record.",
                new JSONObject()
                        .put("doctor_name", prop("string", "Doctor name"))
                        .put("diagnosis", prop("string", "Diagnosis"))
                        .put("date", prop("string", "yyyy-MM-dd"))
                        .put("details", prop("string", "Medicines & notes")),
                Arrays.asList("doctor_name", "diagnosis", "details")
        ));

        tools.put(tool(
                "update_prescription",
                "Update prescription by ID or match_doctor_name.",
                new JSONObject()
                        .put("prescription_id", prop("integer", "ID"))
                        .put("match_doctor_name", prop("string", "Doctor match"))
                        .put("doctor_name", prop("string", "Doctor"))
                        .put("diagnosis", prop("string", "Diagnosis"))
                        .put("date", prop("string", "yyyy-MM-dd"))
                        .put("details", prop("string", "Details")),
                null
        ));

        tools.put(tool(
                "delete_prescription",
                "Delete prescription by ID or doctor_name.",
                new JSONObject()
                        .put("prescription_id", prop("integer", "ID"))
                        .put("doctor_name", prop("string", "Doctor name")),
                null
        ));

        tools.put(tool(
                "get_health_vitals",
                "Fetch recorded vitals with IDs and status.",
                new JSONObject()
                        .put("vital_type", propEnum("string", "Type",
                                Arrays.asList("all", "BP", "Blood Sugar", "Heart Rate", "Temperature", "Weight")))
                        .put("limit", prop("integer", "Max items")),
                null
        ));

        tools.put(tool(
                "log_health_vital",
                "Log vital (BP mmHg, Sugar mmol/L, Heart Rate bpm, Temp F, Weight kg).",
                new JSONObject()
                        .put("vital_type", propEnum("string", "Type",
                                Arrays.asList("BP", "Blood Sugar", "Heart Rate", "Temperature", "Weight")))
                        .put("value_primary", prop("number", "Primary value"))
                        .put("value_secondary", prop("number", "BP diastolic"))
                        .put("notes", prop("string", "Note")),
                Arrays.asList("vital_type", "value_primary")
        ));

        tools.put(tool(
                "delete_vital",
                "Delete a vital by vital_id or latest of vital_type.",
                new JSONObject()
                        .put("vital_id", prop("integer", "Vital ID"))
                        .put("vital_type", propEnum("string", "Type",
                                Arrays.asList("BP", "Blood Sugar", "Heart Rate", "Temperature", "Weight"))),
                null
        ));

        tools.put(tool(
                "get_water_and_appointments",
                "Fetch today's water count and appointments with IDs.",
                new JSONObject(), null
        ));

        tools.put(tool(
                "add_appointment",
                "Schedule doctor appointment and set 24h & 2h reminders.",
                new JSONObject()
                        .put("doctor_name", prop("string", "Doctor"))
                        .put("hospital", prop("string", "Hospital"))
                        .put("specialty", prop("string", "Specialty"))
                        .put("date_time", prop("string", "yyyy-MM-dd HH:mm or tomorrow 10:00 AM"))
                        .put("notes", prop("string", "Notes")),
                Arrays.asList("doctor_name", "date_time")
        ));

        tools.put(tool(
                "update_appointment_status",
                "Update appointment status, date_time, hospital, or notes.",
                new JSONObject()
                        .put("appointment_id", prop("integer", "ID"))
                        .put("doctor_name", prop("string", "Doctor"))
                        .put("status", propEnum("string", "Status", Arrays.asList("Upcoming", "Completed")))
                        .put("date_time", prop("string", "New time"))
                        .put("hospital", prop("string", "Hospital"))
                        .put("notes", prop("string", "Notes")),
                null
        ));

        tools.put(tool(
                "delete_appointment",
                "Delete appointment and cancel reminders.",
                new JSONObject()
                        .put("appointment_id", prop("integer", "ID"))
                        .put("doctor_name", prop("string", "Doctor")),
                null
        ));

        tools.put(tool(
                "log_water_intake",
                "Update today's water glasses.",
                new JSONObject()
                        .put("glasses_to_add", prop("integer", "Glasses to add"))
                        .put("set_total_glasses", prop("integer", "Exact total 0..30")),
                null
        ));

        tools.put(tool(
                "get_adherence_and_emergency_summary",
                "Get 30d adherence, dose logs, emergency contact & caregiver alert status.",
                new JSONObject(), null
        ));

        tools.put(tool(
                "update_app_settings",
                "Update app language ('en'/'bn'), dark_mode, or ai_voice_enabled.",
                new JSONObject()
                        .put("language", propEnum("string", "Language", Arrays.asList("en", "bn")))
                        .put("dark_mode", prop("boolean", "Dark theme"))
                        .put("ai_voice_enabled", prop("boolean", "Voice reply")),
                null
        ));

        tools.put(tool(
                "verify_recent_changes",
                "Re-read database to verify current records and mutations.",
                new JSONObject(), null
        ));

        return tools;
    }

    private static JSONObject tool(String name, String description, JSONObject properties, List<String> required)
            throws JSONException {
        JSONObject params = new JSONObject()
                .put("type", "object")
                .put("properties", properties);
        if (required != null && !required.isEmpty()) {
            params.put("required", new JSONArray(required));
        }
        return new JSONObject()
                .put("type", "function")
                .put("function", new JSONObject()
                        .put("name", name)
                        .put("description", description)
                        .put("parameters", params));
    }

    private static JSONObject prop(String type, String description) throws JSONException {
        return new JSONObject().put("type", type).put("description", description);
    }

    private static JSONObject propEnum(String type, String description, List<String> values) throws JSONException {
        return new JSONObject()
                .put("type", type)
                .put("description", description)
                .put("enum", new JSONArray(values));
    }

    public static JSONObject parseArguments(Object rawArgs) throws JSONException {
        if (rawArgs == null || rawArgs == JSONObject.NULL) {
            return new JSONObject();
        }
        if (rawArgs instanceof JSONObject) {
            return (JSONObject) rawArgs;
        }
        String str = String.valueOf(rawArgs).trim();
        if (str.isEmpty() || "null".equalsIgnoreCase(str)) {
            return new JSONObject();
        }
        return new JSONObject(str);
    }

    public static ExecutionOutcome executeTool(ToolDataStore store, String toolName, Object rawArguments) {
        return executeTool(store, toolName, rawArguments, null);
    }

    public static ExecutionOutcome executeTool(ToolDataStore store, String toolName,
                                               Object rawArguments, AgentTurnTransaction tx) {
        try {
            JSONObject args = parseArguments(rawArguments);
            switch (toolName != null ? toolName : "") {
                case "get_patient_profile":
                    return new ExecutionOutcome(execGetProfile(store).toString(), false);
                case "update_patient_info":
                    return execUpdateProfile(store, args, tx);
                case "get_medications":
                    return new ExecutionOutcome(execGetMedications(store).toString(), false);
                case "add_medicine":
                    return execAddMedicine(store, args, tx);
                case "update_medicine":
                    return execUpdateMedicine(store, args, tx);
                case "delete_medicine":
                    return execDeleteMedicine(store, args, tx);
                case "mark_medicine_status":
                    return execMarkMedicineStatus(store, args, tx);
                case "check_medicine_safety":
                    return new ExecutionOutcome(execCheckSafety(store, args).toString(), false);
                case "get_prescriptions":
                    return new ExecutionOutcome(execGetPrescriptions(store, args).toString(), false);
                case "add_prescription":
                    return execAddPrescription(store, args, tx);
                case "update_prescription":
                    return execUpdatePrescription(store, args, tx);
                case "delete_prescription":
                    return execDeletePrescription(store, args, tx);
                case "get_health_vitals":
                    return new ExecutionOutcome(execGetVitals(store, args).toString(), false);
                case "log_health_vital":
                    return execLogVital(store, args, tx);
                case "delete_vital":
                    return execDeleteVital(store, args, tx);
                case "get_water_and_appointments":
                    return new ExecutionOutcome(execGetWaterAndAppointments(store).toString(), false);
                case "add_appointment":
                    return execAddAppointment(store, args, tx);
                case "update_appointment_status":
                    return execUpdateAppointment(store, args, tx);
                case "delete_appointment":
                    return execDeleteAppointment(store, args, tx);
                case "log_water_intake":
                    return execLogWater(store, args, tx);
                case "get_adherence_and_emergency_summary":
                    return new ExecutionOutcome(execGetAdherenceAndEmergency(store).toString(), false);
                case "update_app_settings":
                    return execUpdateAppSettings(store, args, tx);
                case "verify_recent_changes":
                    return new ExecutionOutcome(execVerifyRecentChanges(store, tx).toString(), false);
                default:
                    return new ExecutionOutcome(errorJson("Unknown tool: " + toolName), false);
            }
        } catch (JSONException je) {
            return new ExecutionOutcome(errorJson("Invalid arguments for tool '" + toolName + "': " + je.getMessage()), false);
        } catch (Exception e) {
            return new ExecutionOutcome(errorJson("Tool execution failed: " + e.getMessage()), false);
        }
    }

    // ==================== PROFILE & MEDICAL ID ====================

    private static JSONObject execGetProfile(ToolDataStore store) throws JSONException {
        DatabaseHelper.UserRecord u = store.getUser();
        if (u == null) {
            return new JSONObject().put("error", "User profile not found");
        }
        String heightStr = (u.heightFt > 0 || u.heightIn > 0)
                ? (u.heightFt + " ft " + u.heightIn + " in")
                : "Not set";
        JSONObject out = new JSONObject()
                .put("name", safe(u.name))
                .put("age", u.age > 0 ? u.age : JSONObject.NULL)
                .put("gender", !safe(u.gender).isEmpty() ? u.gender : "Not set")
                .put("height_ft", u.heightFt)
                .put("height_in", u.heightIn)
                .put("height_formatted", heightStr)
                .put("blood_group", !safe(u.bloodGroup).isEmpty() ? u.bloodGroup : "Not set")
                .put("allergies", !safe(u.allergies).isEmpty() ? u.allergies : "None recorded")
                .put("chronic_conditions", !safe(u.chronicConditions).isEmpty() ? u.chronicConditions : "None recorded")
                .put("emergency_contact", !safe(u.emergencyContact).isEmpty() ? u.emergencyContact : "Not set")
                .put("caregiver_alerts_enabled", u.caregiverAlertsEnabled);
        double bmi = computeBmi(store.getVitals(VitalClassifier.TYPE_WEIGHT), u.heightFt, u.heightIn);
        if (bmi > 0) {
            out.put("bmi", Math.round(bmi * 10.0) / 10.0);
        }
        return out;
    }

    private static double computeBmi(List<DatabaseHelper.VitalRecord> weights, int heightFt, int heightIn) {
        if ((heightFt <= 0 && heightIn <= 0) || weights == null || weights.isEmpty()) return 0;
        double kg = weights.get(0).valuePrimary;
        double meters = ((heightFt * 12.0) + heightIn) * 0.0254;
        if (kg <= 0 || meters <= 0.3) return 0;
        return kg / (meters * meters);
    }

    private static ExecutionOutcome execUpdateProfile(ToolDataStore store, JSONObject args,
                                                      AgentTurnTransaction tx) throws JSONException {
        DatabaseHelper.UserRecord cur = store.getUser();
        if (cur == null) {
            return new ExecutionOutcome(errorJson("User profile not found"), false);
        }

        String name = args.has("name") && !args.isNull("name") ? args.optString("name", "").trim() : null;
        Integer age = null;
        if (args.has("age") && !args.isNull("age")) {
            int parsedAge = args.optInt("age", -1);
            if (parsedAge < 1 || parsedAge > 120) {
                return new ExecutionOutcome(errorJson("Age must be between 1 and 120"), false);
            }
            age = parsedAge;
        }
        String gender = args.has("gender") && !args.isNull("gender") ? args.optString("gender", "").trim() : null;
        if (gender != null && !gender.isEmpty()) {
            if ("male".equalsIgnoreCase(gender)) gender = "Male";
            else if ("female".equalsIgnoreCase(gender)) gender = "Female";
            else if ("other".equalsIgnoreCase(gender)) gender = "Other";
        }
        Integer heightFt = null;
        if (args.has("height_ft") && !args.isNull("height_ft")) {
            int ft = args.optInt("height_ft", -1);
            if (ft < 1 || ft > 8) {
                return new ExecutionOutcome(errorJson("height_ft must be between 1 and 8"), false);
            }
            heightFt = ft;
        }
        Integer heightIn = null;
        if (args.has("height_in") && !args.isNull("height_in")) {
            int in = args.optInt("height_in", -1);
            if (in < 0 || in > 11) {
                return new ExecutionOutcome(errorJson("height_in must be between 0 and 11"), false);
            }
            heightIn = in;
        }
        String bloodGroup = args.has("blood_group") && !args.isNull("blood_group")
                ? args.optString("blood_group", "").trim() : null;
        String rawAllergies = args.has("allergies") && !args.isNull("allergies")
                ? args.optString("allergies", "").trim() : null;
        String rawConditions = args.has("chronic_conditions") && !args.isNull("chronic_conditions")
                ? args.optString("chronic_conditions", "").trim() : null;

        String mergedAllergies = rawAllergies != null ? mergeCsvValues(cur.allergies, rawAllergies) : null;
        String mergedConditions = rawConditions != null ? mergeCsvValues(cur.chronicConditions, rawConditions) : null;

        boolean hasProfileChange = name != null || age != null || gender != null || heightFt != null
                || heightIn != null || bloodGroup != null || mergedAllergies != null || mergedConditions != null;
        boolean updated = true;
        if (hasProfileChange) {
            updated = store.updatePatientInfoWithHeight(
                    name, age, gender, heightFt, heightIn, bloodGroup, mergedAllergies, mergedConditions);
        }

        String emergency = args.has("emergency_contact") && !args.isNull("emergency_contact")
                ? args.optString("emergency_contact", "").trim() : null;
        Boolean caregiver = args.has("caregiver_alerts_enabled") && !args.isNull("caregiver_alerts_enabled")
                ? args.optBoolean("caregiver_alerts_enabled", cur.caregiverAlertsEnabled) : null;
        if (updated && (emergency != null || caregiver != null)) {
            boolean ecOk = store.updateEmergencyAndCaregiver(emergency, caregiver);
            if (!ecOk) {
                store.restoreUser(cur);
                return new ExecutionOutcome(new JSONObject()
                        .put("verified", false)
                        .put("rolled_back", true)
                        .put("error", "Failed to save emergency contact / caregiver preference; rolled back").toString(),
                        false, true, false);
            }
        }

        DatabaseHelper.UserRecord after = store.getUser();
        boolean verified = updated && after != null;
        if (verified && tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.PROFILE_UPDATE, cur.localId, "Updated patient profile")
                    .preUser(cur)
                    .build());
        } else if (!verified) {
            store.restoreUser(cur);
        }

        JSONObject out = execGetProfile(store);
        out.put("updated", verified);
        out.put("verified", verified);
        return new ExecutionOutcome(out.toString(), verified, !verified, false);
    }

    public static String mergeCsvValues(String existingCsv, String incomingCsv) {
        if (incomingCsv == null) return safe(existingCsv);
        String trimIn = incomingCsv.trim();
        if ("none".equalsIgnoreCase(trimIn) || "clear".equalsIgnoreCase(trimIn) || "n/a".equalsIgnoreCase(trimIn)) {
            return "";
        }
        if ("none recorded".equalsIgnoreCase(trimIn) || "not set".equalsIgnoreCase(trimIn)) {
            return safe(existingCsv);
        }
        LinkedHashMap<String, String> items = new LinkedHashMap<>();
        addCsvTokens(items, existingCsv);
        addCsvTokens(items, trimIn);
        StringBuilder sb = new StringBuilder();
        for (String val : items.values()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(val);
        }
        return sb.toString();
    }

    private static void addCsvTokens(LinkedHashMap<String, String> map, String csv) {
        if (csv == null || csv.trim().isEmpty()) return;
        for (String token : csv.split("[,;\\n]")) {
            String t = token.trim();
            if (t.isEmpty() || "none".equalsIgnoreCase(t) || "none recorded".equalsIgnoreCase(t) || "n/a".equalsIgnoreCase(t)) {
                continue;
            }
            String key = t.toLowerCase(Locale.US);
            if (!map.containsKey(key)) {
                map.put(key, t);
            }
        }
    }

    // ==================== MEDICINES & ALARMS ====================

    private static JSONObject execGetMedications(ToolDataStore store) throws JSONException {
        List<DatabaseHelper.MedicineRecord> meds = store.getMedicines();
        List<DatabaseHelper.DoseLogRecord> logs = store.getDoseLogs30d();
        AdherenceStatsCalculator.AdherenceStats stats = AdherenceStatsCalculator.compute(logs, meds.size());

        JSONArray medArray = new JSONArray();
        for (DatabaseHelper.MedicineRecord m : meds) {
            medArray.put(medicineToJson(m));
        }

        return new JSONObject()
                .put("count", meds.size())
                .put("medications", medArray)
                .put("adherence_percent_30d", stats.adherencePercent30d)
                .put("streak_days", stats.streakDays)
                .put("total_taken_30d", stats.totalTaken30d)
                .put("total_missed_30d", stats.totalMissed30d);
    }

    private static JSONObject medicineToJson(DatabaseHelper.MedicineRecord m) throws JSONException {
        return new JSONObject()
                .put("id", m.localId)
                .put("name", safe(m.medName))
                .put("dosage", safe(m.dosage))
                .put("frequency", safe(m.frequency))
                .put("meal_timing", safe(m.mealTiming))
                .put("timing", safe(m.timing))
                .put("morning_time", safe(m.morningTime))
                .put("afternoon_time", safe(m.afternoonTime))
                .put("night_time", safe(m.nightTime))
                .put("days_left", m.daysLeft)
                .put("status", safe(m.status));
    }

    private static final class ParsedSchedule {
        final String frequency;
        final String displayTiming;
        final String morningTime;
        final String afternoonTime;
        final String nightTime;
        final String mealTiming;
        final int daysLeft;

        ParsedSchedule(String frequency, String displayTiming, String morningTime,
                       String afternoonTime, String nightTime, String mealTiming, int daysLeft) {
            this.frequency = frequency;
            this.displayTiming = displayTiming;
            this.morningTime = morningTime;
            this.afternoonTime = afternoonTime;
            this.nightTime = nightTime;
            this.mealTiming = mealTiming;
            this.daysLeft = daysLeft;
        }
    }

    private static ParsedSchedule parseMedicineSchedule(JSONObject obj, DatabaseHelper.MedicineRecord fallback) {
        boolean hasSlotFlags = obj.has("morning") || obj.has("afternoon") || obj.has("night") || obj.has("frequency");
        boolean morning;
        boolean afternoon;
        boolean night;

        if (hasSlotFlags) {
            morning = obj.optBoolean("morning", false);
            afternoon = obj.optBoolean("afternoon", false);
            night = obj.optBoolean("night", false);
            String freqHint = obj.optString("frequency", "").toLowerCase(Locale.US);
            if (!freqHint.isEmpty()) {
                if (freqHint.contains("morning") || freqHint.contains("সকাল") || freqHint.startsWith("1+")) morning = true;
                if (freqHint.contains("afternoon") || freqHint.contains("noon") || freqHint.contains("দুপুর") || freqHint.contains("+1+")) afternoon = true;
                if (freqHint.contains("night") || freqHint.contains("evening") || freqHint.contains("রাত") || freqHint.endsWith("+1")) night = true;
            }
            if (!morning && !afternoon && !night) {
                morning = true; // default safe daily morning alarm
            }
        } else if (fallback != null) {
            morning = !safe(fallback.morningTime).isEmpty() || safe(fallback.frequency).toLowerCase(Locale.US).contains("morning");
            afternoon = !safe(fallback.afternoonTime).isEmpty() || safe(fallback.frequency).toLowerCase(Locale.US).contains("afternoon");
            night = !safe(fallback.nightTime).isEmpty() || safe(fallback.frequency).toLowerCase(Locale.US).contains("night");
            if (!morning && !afternoon && !night) morning = true;
        } else {
            morning = true;
            afternoon = false;
            night = false;
        }

        String mTime = morning ? normalizeAlarmTime(obj.optString("morning_time",
                fallback != null && !safe(fallback.morningTime).isEmpty() ? fallback.morningTime : "08:00 AM"), "08:00 AM") : "";
        String aTime = afternoon ? normalizeAlarmTime(obj.optString("afternoon_time",
                fallback != null && !safe(fallback.afternoonTime).isEmpty() ? fallback.afternoonTime : "02:00 PM"), "02:00 PM") : "";
        String nTime = night ? normalizeAlarmTime(obj.optString("night_time",
                fallback != null && !safe(fallback.nightTime).isEmpty() ? fallback.nightTime : "09:00 PM"), "09:00 PM") : "";

        List<String> freqParts = new ArrayList<>();
        List<String> timeParts = new ArrayList<>();
        if (morning) {
            freqParts.add("Morning");
            timeParts.add(mTime);
        }
        if (afternoon) {
            freqParts.add("Afternoon");
            timeParts.add(aTime);
        }
        if (night) {
            freqParts.add("Night");
            timeParts.add(nTime);
        }

        String rawMeal = obj.has("meal_timing") && !obj.isNull("meal_timing")
                ? obj.optString("meal_timing", "")
                : (fallback != null ? fallback.mealTiming : "Anytime");
        String meal = canonicalMealTiming(rawMeal);

        int defaultDays = fallback != null ? Math.max(1, fallback.daysLeft) : 7;
        int days = obj.has("duration_days") && !obj.isNull("duration_days")
                ? obj.optInt("duration_days", defaultDays)
                : defaultDays;

        return new ParsedSchedule(
                String.join(", ", freqParts),
                String.join(" • ", timeParts),
                mTime, aTime, nTime,
                meal, days
        );
    }

    private static String normalizeAlarmTime(String raw, String defaultTime) {
        if (raw == null || raw.trim().isEmpty()) return defaultTime;
        String t = raw.trim().toUpperCase(Locale.US);
        if (t.matches("\\d{1,2}:\\d{2}\\s?(AM|PM)")) {
            int[] hm = AlarmHelper.parseTimingHourMinute(t);
            return AlarmHelper.formatTime12Hour(hm[0], hm[1]);
        }
        if (t.matches("\\d{1,2}:\\d{2}")) {
            String[] p = t.split(":");
            int h = Math.max(0, Math.min(23, Integer.parseInt(p[0])));
            int m = Math.max(0, Math.min(59, Integer.parseInt(p[1])));
            return AlarmHelper.formatTime12Hour(h, m);
        }
        return defaultTime;
    }

    private static String canonicalMealTiming(String raw) {
        if (raw == null) return "Anytime";
        String l = raw.trim().toLowerCase(Locale.US);
        if (l.contains("before") || l.contains("empty") || l.contains("আগে") || l.contains("খালি")) return "Before Meal";
        if (l.contains("after") || l.contains("পর")) return "After Meal";
        if (l.contains("with") || l.contains("food") || l.contains("সাথে")) return "With Food";
        return "Anytime";
    }

    private static ExecutionOutcome execAddMedicine(ToolDataStore store, JSONObject args,
                                                    AgentTurnTransaction tx) throws JSONException {
        List<JSONObject> items = new ArrayList<>();
        JSONArray batch = args.optJSONArray("medicines");
        if (batch != null && batch.length() > 0) {
            for (int i = 0; i < batch.length(); i++) {
                JSONObject obj = batch.optJSONObject(i);
                if (obj != null) items.add(obj);
            }
        } else if (args.has("name") && !args.optString("name", "").trim().isEmpty()) {
            items.add(args);
        }

        if (items.isEmpty()) {
            return new ExecutionOutcome(errorJson("Provide medicine 'name' or a non-empty 'medicines' array"), false);
        }

        boolean confirmOverride = args.optBoolean("confirm_safety_override", false);
        DatabaseHelper.UserRecord user = store.getUser();
        String allergies = user != null ? safe(user.allergies) : "";
        List<DatabaseHelper.MedicineRecord> existingMeds = store.getMedicines();
        List<String> activeNames = new ArrayList<>();
        for (DatabaseHelper.MedicineRecord m : existingMeds) activeNames.add(m.medName);

        AgentTurnTransaction localTx = tx != null ? tx : new AgentTurnTransaction();
        int checkpoint = localTx.getCurrentSize();

        JSONArray addedArr = new JSONArray();
        JSONArray skippedDuplicates = new JSONArray();
        JSONArray clinicalWarnings = new JSONArray();

        for (JSONObject item : items) {
            String name = item.optString("name", "").trim();
            if (name.isEmpty()) {
                localTx.rollbackToCheckpoint(store, checkpoint);
                return new ExecutionOutcome(new JSONObject()
                        .put("verified", false)
                        .put("rolled_back", true)
                        .put("error", "Every medicine must have a non-empty name; batch rolled back.").toString(),
                        false, true, false);
            }

            String dosage = item.optString("dosage", "").trim();
            if (dosage.isEmpty()) dosage = "As prescribed";

            ParsedSchedule sched = parseMedicineSchedule(item, null);
            if (sched.daysLeft < 1 || sched.daysLeft > 365) {
                localTx.rollbackToCheckpoint(store, checkpoint);
                return new ExecutionOutcome(new JSONObject()
                        .put("verified", false)
                        .put("rolled_back", true)
                        .put("error", "Invalid duration_days (" + sched.daysLeft + ") for '" + name + "'; batch rolled back.").toString(),
                        false, true, false);
            }

            MedicineSafetyChecker.SafetyResult safety = MedicineSafetyChecker.checkSafety(
                    name, allergies, activeNames, null);
            if (safety.allergyConflict && !confirmOverride) {
                localTx.rollbackToCheckpoint(store, checkpoint);
                return new ExecutionOutcome(new JSONObject()
                        .put("verified", false)
                        .put("safety_blocked", true)
                        .put("rolled_back", true)
                        .put("blocked_medicine", name)
                        .put("matched_allergy", safety.matchedAllergy)
                        .put("error", "CRITICAL ALLERGY ALERT: '" + name + "' matches recorded allergy '"
                                + safety.matchedAllergy + "'. Rolled back batch — ask the patient for explicit confirmation before overriding.").toString(),
                        false, true, true);
            }

            if (safety.duplicateConflict && !confirmOverride) {
                skippedDuplicates.put(new JSONObject()
                        .put("name", name)
                        .put("reason", "Already active in schedule as '" + safety.duplicateMedicine + "'"));
                continue;
            }

            String familyWarn = MedicineSafetyChecker.findSameIngredientWarning(name, activeNames);
            if (familyWarn != null) {
                clinicalWarnings.put(familyWarn);
            }

            DatabaseHelper.MedicineRecord inserted = store.insertMedicine(
                    name, dosage, sched.displayTiming, sched.frequency, sched.daysLeft,
                    sched.mealTiming, sched.morningTime, sched.afternoonTime, sched.nightTime);

            // Immediate post-write SQLite verification
            DatabaseHelper.MedicineRecord verifiedRec = findMedicineInStoreById(store, inserted != null ? inserted.localId : -1);
            if (inserted == null || verifiedRec == null || !name.equalsIgnoreCase(safe(verifiedRec.medName))) {
                localTx.rollbackToCheckpoint(store, checkpoint);
                return new ExecutionOutcome(new JSONObject()
                        .put("verified", false)
                        .put("rolled_back", true)
                        .put("error", "Database read-back verification failed after inserting '" + name + "'; rolled back safely.").toString(),
                        false, true, false);
            }

            activeNames.add(verifiedRec.medName);
            addedArr.put(medicineToJson(verifiedRec));
            localTx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.MED_INSERT,
                    verifiedRec.localId,
                    "Added " + verifiedRec.medName + " (" + verifiedRec.dosage + ")")
                    .wasNewInsert(true)
                    .safetyOverrideConfirmed(confirmOverride)
                    .expectedMed(verifiedRec)
                    .build());
        }

        boolean didMutate = addedArr.length() > 0;
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("added_count", addedArr.length())
                .put("added_medicines", addedArr)
                .put("skipped_duplicates", skippedDuplicates)
                .put("warnings", clinicalWarnings)
                .put("alarms_scheduled", didMutate).toString(), didMutate);
    }

    private static ExecutionOutcome execUpdateMedicine(ToolDataStore store, JSONObject args,
                                                       AgentTurnTransaction tx) throws JSONException {
        MedicineLookup lookup = resolveMedicine(store, args.optInt("medicine_id", -1), args.optString("medicine_name", ""));
        if (lookup.errorJson != null) {
            return new ExecutionOutcome(lookup.errorJson, false);
        }
        DatabaseHelper.MedicineRecord target = lookup.record;
        String newName = args.has("new_name") && !args.optString("new_name", "").trim().isEmpty()
                ? args.optString("new_name", "").trim() : target.medName;
        String newDosage = args.has("dosage") && !args.optString("dosage", "").trim().isEmpty()
                ? args.optString("dosage", "").trim() : target.dosage;

        ParsedSchedule sched = parseMedicineSchedule(args, target);
        if (sched.daysLeft < 1 || sched.daysLeft > 365) {
            return new ExecutionOutcome(errorJson("duration_days must be between 1 and 365"), false);
        }

        boolean confirmOverride = args.optBoolean("confirm_safety_override", false);
        DatabaseHelper.UserRecord user = store.getUser();
        String allergies = user != null ? safe(user.allergies) : "";
        List<String> otherNames = new ArrayList<>();
        for (DatabaseHelper.MedicineRecord m : store.getMedicines()) {
            if (m.localId != target.localId) otherNames.add(m.medName);
        }
        MedicineSafetyChecker.SafetyResult safety = MedicineSafetyChecker.checkSafety(
                newName, allergies, otherNames, target.medName);
        if (safety.allergyConflict && !confirmOverride) {
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("safety_blocked", true)
                    .put("error", "ALLERGY ALERT: '" + newName + "' matches recorded allergy '" + safety.matchedAllergy + "'.").toString(),
                    false, false, true);
        }

        DatabaseHelper.MedicineRecord updated = store.updateMedicine(
                target.localId, newName, newDosage, sched.displayTiming, sched.frequency, sched.daysLeft,
                sched.mealTiming, sched.morningTime, sched.afternoonTime, sched.nightTime);
        DatabaseHelper.MedicineRecord verified = findMedicineInStoreById(store, target.localId);
        if (updated == null || verified == null || !newName.equalsIgnoreCase(safe(verified.medName))) {
            store.restoreMedicine(target, target.localId, false);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Medicine update verification failed; restored previous schedule.").toString(),
                    false, true, false);
        }

        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.MED_UPDATE,
                    target.localId,
                    "Updated " + verified.medName)
                    .preMed(target)
                    .expectedMed(verified)
                    .safetyOverrideConfirmed(confirmOverride)
                    .build());
        }

        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("updated", true)
                .put("medicine", medicineToJson(verified))
                .put("alarms_rescheduled", true).toString(), true);
    }

    private static ExecutionOutcome execDeleteMedicine(ToolDataStore store, JSONObject args,
                                                       AgentTurnTransaction tx) throws JSONException {
        MedicineLookup lookup = resolveMedicine(store, args.optInt("medicine_id", -1), args.optString("medicine_name", ""));
        if (lookup.errorJson != null) {
            return new ExecutionOutcome(lookup.errorJson, false);
        }
        DatabaseHelper.MedicineRecord target = lookup.record;
        boolean deleted = store.deleteMedicine(target.localId);
        DatabaseHelper.MedicineRecord stillPresent = findMedicineInStoreById(store, target.localId);
        if (!deleted || stillPresent != null) {
            store.restoreMedicine(target, target.localId, false);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Failed to verify deletion of '" + target.medName + "'; restored.").toString(),
                    false, true, false);
        }

        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.MED_DELETE,
                    target.localId,
                    "Removed " + target.medName)
                    .preMed(target)
                    .build());
        }
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("deleted", true)
                .put("medicine_name", target.medName)
                .put("alarms_cancelled", true).toString(), true);
    }

    private static DatabaseHelper.MedicineRecord findMedicineInStoreById(ToolDataStore store, int medId) {
        if (medId <= 0) return null;
        for (DatabaseHelper.MedicineRecord m : store.getMedicines()) {
            if (m.localId == medId) return m;
        }
        return null;
    }

    private static final class MedicineLookup {
        final DatabaseHelper.MedicineRecord record;
        final String errorJson;
        MedicineLookup(DatabaseHelper.MedicineRecord record, String errorJson) {
            this.record = record;
            this.errorJson = errorJson;
        }
    }

    private static MedicineLookup resolveMedicine(ToolDataStore store, int medId, String queryName) throws JSONException {
        List<DatabaseHelper.MedicineRecord> meds = store.getMedicines();
        if (medId > 0) {
            for (DatabaseHelper.MedicineRecord m : meds) {
                if (m.localId == medId) return new MedicineLookup(m, null);
            }
            return new MedicineLookup(null, errorJson("No active medicine found with id=" + medId));
        }
        String trimmed = queryName != null ? queryName.trim() : "";
        if (trimmed.isEmpty()) {
            return new MedicineLookup(null, errorJson("medicine_id or medicine_name is required"));
        }
        String lower = trimmed.toLowerCase(Locale.US);
        DatabaseHelper.MedicineRecord exact = null;
        List<DatabaseHelper.MedicineRecord> partial = new ArrayList<>();
        for (DatabaseHelper.MedicineRecord m : meds) {
            String mLower = safe(m.medName).toLowerCase(Locale.US);
            if (mLower.equals(lower)) {
                exact = m;
                break;
            }
            if (mLower.contains(lower) || lower.contains(mLower)) {
                partial.add(m);
            }
        }
        if (exact != null) return new MedicineLookup(exact, null);
        if (partial.size() == 1) return new MedicineLookup(partial.get(0), null);
        if (partial.size() > 1) {
            JSONArray names = new JSONArray();
            for (DatabaseHelper.MedicineRecord m : partial) names.put(m.medName);
            return new MedicineLookup(null, new JSONObject()
                    .put("updated", false)
                    .put("ambiguous", true)
                    .put("matching_medicines", names).toString());
        }
        return new MedicineLookup(null, errorJson("No medicine found matching '" + trimmed + "'"));
    }

    private static ExecutionOutcome execMarkMedicineStatus(ToolDataStore store, JSONObject args,
                                                           AgentTurnTransaction tx) throws JSONException {
        String queryName = args.optString("medicine_name", "").trim();
        String status = args.optString("status", "").trim();
        String slot = args.optString("slot", "Daily").trim();
        if (slot.isEmpty()) slot = "Daily";

        if (!"Taken".equalsIgnoreCase(status) && !"Pending".equalsIgnoreCase(status)) {
            return new ExecutionOutcome(errorJson("status must be 'Taken' or 'Pending'"), false);
        }

        MedicineLookup lookup = resolveMedicine(store, args.optInt("medicine_id", -1), queryName);
        if (lookup.errorJson != null) {
            return new ExecutionOutcome(lookup.errorJson, false);
        }
        DatabaseHelper.MedicineRecord target = lookup.record;
        long actionTs = System.currentTimeMillis();

        if ("Taken".equalsIgnoreCase(status)) {
            DatabaseHelper.MedicineRecord updated = store.markMedicineTaken(target.localId, slot);
            DatabaseHelper.MedicineRecord verified = findMedicineInStoreById(store, target.localId);
            if (updated == null || verified == null || !"Taken".equalsIgnoreCase(verified.status)) {
                store.restoreMedicine(target, target.localId, false);
                store.restoreDoseLogOnRollback(target.cloudId, actionTs);
                return new ExecutionOutcome(new JSONObject()
                        .put("verified", false)
                        .put("rolled_back", true)
                        .put("error", "Dose status verification failed; restored.").toString(),
                        false, true, false);
            }
            if (tx != null) {
                tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                        AgentTurnTransaction.MutationType.MED_STATUS, target.localId, "Marked " + target.medName + " Taken")
                        .preMed(target)
                        .expectedMed(verified)
                        .actionTimestamp(actionTs)
                        .build());
            }
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", true)
                    .put("updated", true)
                    .put("medicine", target.medName)
                    .put("status", "Taken")
                    .put("days_left", verified.daysLeft)
                    .put("refill_needed", verified.daysLeft <= 2).toString(), true);
        } else {
            store.markMedicinePending(target.localId);
            DatabaseHelper.MedicineRecord verified = findMedicineInStoreById(store, target.localId);
            if (verified == null || !"Pending".equalsIgnoreCase(verified.status)) {
                store.restoreMedicine(target, target.localId, false);
                return new ExecutionOutcome(new JSONObject()
                        .put("verified", false)
                        .put("rolled_back", true)
                        .put("error", "Pending reset verification failed; restored.").toString(),
                        false, true, false);
            }
            if (tx != null) {
                tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                        AgentTurnTransaction.MutationType.MED_STATUS, target.localId, "Marked " + target.medName + " Pending")
                        .preMed(target)
                        .expectedMed(verified)
                        .actionTimestamp(actionTs)
                        .build());
            }
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", true)
                    .put("updated", true)
                    .put("medicine", target.medName)
                    .put("status", "Pending").toString(), true);
        }
    }

    private static JSONObject execCheckSafety(ToolDataStore store, JSONObject args) throws JSONException {
        String medName = args.optString("medicine_name", "").trim();
        if (medName.isEmpty()) {
            return new JSONObject().put("error", "medicine_name is required");
        }
        DatabaseHelper.UserRecord user = store.getUser();
        String allergies = user != null ? safe(user.allergies) : "";
        List<String> activeNames = new ArrayList<>();
        for (DatabaseHelper.MedicineRecord m : store.getMedicines()) {
            activeNames.add(m.medName);
        }

        MedicineSafetyChecker.SafetyResult result =
                MedicineSafetyChecker.checkSafety(medName, allergies, activeNames, null);
        String familyWarning = MedicineSafetyChecker.findSameIngredientWarning(medName, activeNames);
        String combinedWarning = result.hasWarning() ? result.buildWarningMessage(medName) : "";
        if (familyWarning != null) {
            combinedWarning = combinedWarning.isEmpty() ? familyWarning : combinedWarning + "\n\n" + familyWarning;
        }
        return new JSONObject()
                .put("medicine_name", medName)
                .put("has_warning", result.hasWarning() || familyWarning != null)
                .put("allergy_conflict", result.allergyConflict)
                .put("matched_allergy", result.matchedAllergy != null ? result.matchedAllergy : JSONObject.NULL)
                .put("duplicate_conflict", result.duplicateConflict)
                .put("same_ingredient_warning", familyWarning != null ? familyWarning : JSONObject.NULL)
                .put("warning_message", !combinedWarning.isEmpty()
                        ? combinedWarning
                        : "No allergy, duplicate, or therapeutic-family conflict detected against recorded profile.");
    }

    // ==================== PRESCRIPTIONS ====================

    private static JSONObject execGetPrescriptions(ToolDataStore store, JSONObject args) throws JSONException {
        int limit = Math.max(1, Math.min(20, args.optInt("limit", 10)));
        List<DatabaseHelper.PrescriptionRecord> list = store.getPrescriptionRecords();
        JSONArray arr = new JSONArray();
        int count = Math.min(limit, list.size());
        for (int i = 0; i < count; i++) {
            DatabaseHelper.PrescriptionRecord rx = list.get(i);
            boolean hasImg = (!safe(rx.imageUri).isEmpty()) || (!safe(rx.imageBase64).isEmpty());
            arr.put(new JSONObject()
                    .put("id", rx.localId)
                    .put("doctor_name", safe(rx.doctorName))
                    .put("diagnosis", safe(rx.diagnosis))
                    .put("date", safe(rx.date))
                    .put("details", safe(rx.details))
                    .put("has_image", hasImg));
        }
        return new JSONObject()
                .put("total_count", list.size())
                .put("prescriptions", arr);
    }

    private static ExecutionOutcome execAddPrescription(ToolDataStore store, JSONObject args,
                                                        AgentTurnTransaction tx) throws JSONException {
        String doctor = args.optString("doctor_name", "").trim();
        String diagnosis = args.optString("diagnosis", "").trim();
        String date = args.optString("date", "").trim();
        String details = args.optString("details", "").trim();
        if (doctor.isEmpty() || diagnosis.isEmpty() || details.isEmpty()) {
            return new ExecutionOutcome(errorJson("doctor_name, diagnosis, and details are required"), false);
        }
        if (date.isEmpty()) {
            date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        }

        DatabaseHelper.PrescriptionRecord inserted = store.insertPrescription(doctor, diagnosis, date, details);
        DatabaseHelper.PrescriptionRecord verified = findRxById(store, inserted != null ? inserted.localId : -1);
        if (inserted == null || verified == null) {
            if (inserted != null) store.restorePrescription(null, inserted.localId, true);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Failed to verify saved prescription.").toString(),
                    false, true, false);
        }

        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.RX_INSERT, verified.localId, "Added prescription from " + verified.doctorName)
                    .wasNewInsert(true)
                    .expectedRx(verified)
                    .build());
        }
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("saved", true)
                .put("id", verified.localId)
                .put("doctor_name", verified.doctorName)
                .put("diagnosis", verified.diagnosis)
                .put("date", verified.date)
                .put("details", verified.details).toString(), true);
    }

    private static ExecutionOutcome execUpdatePrescription(ToolDataStore store, JSONObject args,
                                                           AgentTurnTransaction tx) throws JSONException {
        DatabaseHelper.PrescriptionRecord target = resolvePrescription(
                store, args.optInt("prescription_id", -1), args.optString("match_doctor_name", ""));
        if (target == null) {
            return new ExecutionOutcome(errorJson("Prescription not found"), false);
        }
        String doctor = !args.optString("doctor_name", "").trim().isEmpty()
                ? args.optString("doctor_name", "").trim() : target.doctorName;
        String diagnosis = !args.optString("diagnosis", "").trim().isEmpty()
                ? args.optString("diagnosis", "").trim() : target.diagnosis;
        String date = !args.optString("date", "").trim().isEmpty()
                ? args.optString("date", "").trim() : target.date;
        String details = !args.optString("details", "").trim().isEmpty()
                ? args.optString("details", "").trim() : target.details;

        DatabaseHelper.PrescriptionRecord updated = store.updatePrescription(
                target.localId, doctor, diagnosis, date, details);
        DatabaseHelper.PrescriptionRecord verified = findRxById(store, target.localId);
        if (updated == null || verified == null || !doctor.equalsIgnoreCase(safe(verified.doctorName))) {
            store.restorePrescription(target, target.localId, false);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Prescription update verification failed; restored.").toString(),
                    false, true, false);
        }
        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.RX_UPDATE, target.localId, "Updated prescription " + doctor)
                    .preRx(target)
                    .expectedRx(verified)
                    .build());
        }
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("updated", true)
                .put("id", verified.localId)
                .put("doctor_name", verified.doctorName)
                .put("diagnosis", verified.diagnosis).toString(), true);
    }

    private static ExecutionOutcome execDeletePrescription(ToolDataStore store, JSONObject args,
                                                           AgentTurnTransaction tx) throws JSONException {
        DatabaseHelper.PrescriptionRecord target = resolvePrescription(
                store, args.optInt("prescription_id", -1), args.optString("doctor_name", ""));
        if (target == null) {
            return new ExecutionOutcome(errorJson("Prescription not found"), false);
        }
        boolean deleted = store.deletePrescription(target.localId);
        if (!deleted || findRxById(store, target.localId) != null) {
            store.restorePrescription(target, target.localId, false);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Prescription deletion verification failed; restored.").toString(),
                    false, true, false);
        }
        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.RX_DELETE, target.localId, "Deleted prescription " + target.doctorName)
                    .preRx(target)
                    .build());
        }
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("deleted", true)
                .put("doctor_name", target.doctorName).toString(), true);
    }

    private static DatabaseHelper.PrescriptionRecord findRxById(ToolDataStore store, int rxId) {
        if (rxId <= 0) return null;
        for (DatabaseHelper.PrescriptionRecord r : store.getPrescriptionRecords()) {
            if (r.localId == rxId) return r;
        }
        return null;
    }

    private static DatabaseHelper.PrescriptionRecord resolvePrescription(ToolDataStore store, int id, String doctorMatch) {
        List<DatabaseHelper.PrescriptionRecord> all = store.getPrescriptionRecords();
        if (id > 0) {
            for (DatabaseHelper.PrescriptionRecord r : all) {
                if (r.localId == id) return r;
            }
            return null;
        }
        if (doctorMatch != null && !doctorMatch.trim().isEmpty()) {
            String lower = doctorMatch.trim().toLowerCase(Locale.US);
            List<DatabaseHelper.PrescriptionRecord> matches = new ArrayList<>();
            for (DatabaseHelper.PrescriptionRecord r : all) {
                if (safe(r.doctorName).toLowerCase(Locale.US).contains(lower)) matches.add(r);
            }
            if (matches.size() == 1) return matches.get(0);
        }
        return null;
    }

    // ==================== HEALTH VITALS ====================

    private static JSONObject execGetVitals(ToolDataStore store, JSONObject args) throws JSONException {
        String filter = args.optString("vital_type", "all").trim();
        int limit = Math.max(1, Math.min(20, args.optInt("limit", 10)));
        String queryType = (filter.isEmpty() || "all".equalsIgnoreCase(filter)) ? null : filter;

        List<DatabaseHelper.VitalRecord> vitals = store.getVitals(queryType);
        JSONArray arr = new JSONArray();
        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US);
        int count = Math.min(limit, vitals.size());
        for (int i = 0; i < count; i++) {
            DatabaseHelper.VitalRecord v = vitals.get(i);
            JSONObject item = new JSONObject()
                    .put("id", v.localId)
                    .put("vital_type", v.vitalType)
                    .put("value_primary", v.valuePrimary)
                    .put("unit", safe(v.unit))
                    .put("status", safe(v.statusLabel))
                    .put("notes", safe(v.notes))
                    .put("recorded_at", fmt.format(new Date(v.recordedAt)));
            if (VitalClassifier.TYPE_BP.equalsIgnoreCase(v.vitalType)) {
                item.put("value_secondary", v.valueSecondary);
            }
            arr.put(item);
        }
        return new JSONObject()
                .put("total_count", vitals.size())
                .put("vitals", arr);
    }

    private static ExecutionOutcome execLogVital(ToolDataStore store, JSONObject args,
                                                 AgentTurnTransaction tx) throws JSONException {
        String rawType = args.optString("vital_type", "").trim();
        if (rawType.isEmpty() || !args.has("value_primary") || args.isNull("value_primary")) {
            return new ExecutionOutcome(errorJson("vital_type and value_primary are required"), false);
        }

        String canonicalType = canonicalVitalType(rawType);
        if (canonicalType == null) {
            return new ExecutionOutcome(errorJson("Unsupported vital_type: " + rawType), false);
        }

        double primary = args.optDouble("value_primary", Double.NaN);
        double secondary = args.optDouble("value_secondary", 0.0);
        if (Double.isNaN(primary) || primary <= 0) {
            return new ExecutionOutcome(errorJson("value_primary must be positive"), false);
        }

        // Clinical plausibility guard to prevent dangerous typos
        if (VitalClassifier.TYPE_BP.equals(canonicalType)) {
            if (Double.isNaN(secondary) || secondary < 20 || secondary > 200 || primary < 40 || primary > 300 || primary <= secondary) {
                return new ExecutionOutcome(errorJson("Invalid BP values: systolic (40..300) must exceed diastolic (20..200)."), false);
            }
        } else if (VitalClassifier.TYPE_SUGAR.equals(canonicalType)) {
            if (primary < 0.5 || primary > 60.0) {
                return new ExecutionOutcome(errorJson("Blood Sugar must be in mmol/L (0.5..60.0). If provided in mg/dL, divide by 18.0 first."), false);
            }
        } else if (VitalClassifier.TYPE_HEART_RATE.equals(canonicalType)) {
            if (primary < 20 || primary > 260) {
                return new ExecutionOutcome(errorJson("Heart Rate must be between 20 and 260 bpm."), false);
            }
        } else if (VitalClassifier.TYPE_TEMP.equals(canonicalType)) {
            if (primary >= 25.0 && primary <= 45.0) {
                return new ExecutionOutcome(errorJson("Temperature must be in °F (e.g., convert °C to °F: (C*9/5)+32)."), false);
            }
            if (primary < 85.0 || primary > 115.0) {
                return new ExecutionOutcome(errorJson("Body temperature must be between 85 and 115 °F."), false);
            }
        } else if (VitalClassifier.TYPE_WEIGHT.equals(canonicalType)) {
            if (primary < 1.0 || primary > 400.0) {
                return new ExecutionOutcome(errorJson("Weight must be between 1 and 400 kg."), false);
            }
        }

        String notes = args.optString("notes", "").trim();
        String unit = VitalClassifier.defaultUnit(canonicalType);
        String status = VitalClassifier.classify(canonicalType, primary, secondary);
        DatabaseHelper.VitalRecord saved = store.insertVital(canonicalType, primary, secondary, unit, status, notes);
        DatabaseHelper.VitalRecord verified = findVitalById(store, saved != null ? saved.localId : -1);
        if (saved == null || verified == null) {
            if (saved != null) store.restoreVital(null, saved.localId, true);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Vital verification read-back failed.").toString(),
                    false, true, false);
        }

        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.VITAL_INSERT, verified.localId, "Logged " + verified.vitalType)
                    .wasNewInsert(true)
                    .expectedVital(verified)
                    .build());
        }

        JSONObject res = new JSONObject()
                .put("verified", true)
                .put("saved", true)
                .put("id", verified.localId)
                .put("vital_type", verified.vitalType)
                .put("value_primary", verified.valuePrimary)
                .put("unit", unit)
                .put("status", status)
                .put("is_alert", VitalClassifier.isAlertStatus(status));
        if (VitalClassifier.TYPE_BP.equals(canonicalType)) {
            res.put("value_secondary", verified.valueSecondary);
        }
        return new ExecutionOutcome(res.toString(), true);
    }

    private static ExecutionOutcome execDeleteVital(ToolDataStore store, JSONObject args,
                                                    AgentTurnTransaction tx) throws JSONException {
        int id = args.optInt("vital_id", -1);
        String filterType = canonicalVitalType(args.optString("vital_type", ""));
        List<DatabaseHelper.VitalRecord> all = store.getVitals(filterType);
        DatabaseHelper.VitalRecord target = null;
        if (id > 0) {
            for (DatabaseHelper.VitalRecord v : store.getVitals(null)) {
                if (v.localId == id) {
                    target = v;
                    break;
                }
            }
        } else if (!all.isEmpty() && filterType != null) {
            target = all.get(0); // most recent of requested type
        }
        if (target == null) {
            return new ExecutionOutcome(errorJson("Specify vital_id or matching vital_type to delete"), false);
        }
        boolean deleted = store.deleteVital(target.localId);
        if (!deleted || findVitalById(store, target.localId) != null) {
            store.restoreVital(target, target.localId, false);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Failed to verify vital deletion; restored.").toString(),
                    false, true, false);
        }
        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.VITAL_DELETE, target.localId, "Deleted " + target.vitalType + " vital")
                    .preVital(target)
                    .build());
        }
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("deleted", true)
                .put("vital_type", target.vitalType).toString(), true);
    }

    private static DatabaseHelper.VitalRecord findVitalById(ToolDataStore store, int vitalId) {
        if (vitalId <= 0) return null;
        for (DatabaseHelper.VitalRecord v : store.getVitals(null)) {
            if (v.localId == vitalId) return v;
        }
        return null;
    }

    private static String canonicalVitalType(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        for (String t : VitalClassifier.ALL_TYPES) {
            if (t.equalsIgnoreCase(raw)) return t;
        }
        String lower = raw.toLowerCase(Locale.US);
        if (lower.contains("pressure") || "bp".equals(lower)) return VitalClassifier.TYPE_BP;
        if (lower.contains("sugar") || lower.contains("glucose")) return VitalClassifier.TYPE_SUGAR;
        if (lower.contains("heart") || lower.contains("pulse")) return VitalClassifier.TYPE_HEART_RATE;
        if (lower.contains("temp") || lower.contains("fever")) return VitalClassifier.TYPE_TEMP;
        if (lower.contains("weight")) return VitalClassifier.TYPE_WEIGHT;
        return null;
    }

    // ==================== WATER & APPOINTMENTS ====================

    private static JSONObject execGetWaterAndAppointments(ToolDataStore store) throws JSONException {
        DatabaseHelper.WaterLogRecord water = store.getTodayWater();
        List<DatabaseHelper.AppointmentRecord> appts = store.getAppointments();
        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US);
        JSONArray apptArr = new JSONArray();
        for (DatabaseHelper.AppointmentRecord a : appts) {
            apptArr.put(new JSONObject()
                    .put("id", a.localId)
                    .put("doctor_name", safe(a.doctorName))
                    .put("specialty", safe(a.specialty))
                    .put("hospital", safe(a.hospital))
                    .put("status", safe(a.status))
                    .put("notes", safe(a.notes))
                    .put("time", fmt.format(new Date(a.appointmentTime))));
        }
        return new JSONObject()
                .put("water_glasses_today", water != null ? water.glasses : 0)
                .put("water_goal", water != null ? water.goal : 8)
                .put("appointments", apptArr);
    }

    private static ExecutionOutcome execAddAppointment(ToolDataStore store, JSONObject args,
                                                       AgentTurnTransaction tx) throws JSONException {
        String doctor = args.optString("doctor_name", "").trim();
        String hospital = args.optString("hospital", "").trim();
        String specialty = args.optString("specialty", "").trim();
        String dateStr = args.optString("date_time", "").trim();
        String notes = args.optString("notes", "").trim();

        if (doctor.isEmpty() || dateStr.isEmpty()) {
            return new ExecutionOutcome(errorJson("doctor_name and date_time are required"), false);
        }
        long apptMs = parseAppointmentTimestamp(dateStr, null);
        if (apptMs <= 0) {
            return new ExecutionOutcome(errorJson("Could not parse date_time '" + dateStr + "'. Use e.g. '2026-12-15 10:30 AM' or 'tomorrow 10:00 AM'."), false);
        }

        DatabaseHelper.AppointmentRecord saved = store.insertAppointment(doctor, hospital, specialty, apptMs, notes);
        DatabaseHelper.AppointmentRecord verified = findApptById(store, saved != null ? saved.localId : -1);
        if (saved == null || verified == null) {
            if (saved != null) store.restoreAppointment(null, saved.localId, true);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Appointment verification read-back failed.").toString(),
                    false, true, false);
        }

        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.APPT_INSERT, verified.localId, "Scheduled visit with " + verified.doctorName)
                    .wasNewInsert(true)
                    .expectedAppt(verified)
                    .build());
        }

        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.US);
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("saved", true)
                .put("id", verified.localId)
                .put("doctor_name", verified.doctorName)
                .put("hospital", verified.hospital)
                .put("time", fmt.format(new Date(verified.appointmentTime)))
                .put("reminders_scheduled", true).toString(), true);
    }

    private static ExecutionOutcome execUpdateAppointment(ToolDataStore store, JSONObject args,
                                                          AgentTurnTransaction tx) throws JSONException {
        DatabaseHelper.AppointmentRecord target = resolveAppointment(
                store, args.optInt("appointment_id", -1), args.optString("doctor_name", ""));
        if (target == null) {
            return new ExecutionOutcome(errorJson("Appointment not found"), false);
        }
        String status = !args.optString("status", "").trim().isEmpty()
                ? args.optString("status", "").trim() : target.status;
        if (!"Upcoming".equalsIgnoreCase(status) && !"Completed".equalsIgnoreCase(status)) {
            return new ExecutionOutcome(errorJson("status must be 'Upcoming' or 'Completed'"), false);
        }
        status = "Completed".equalsIgnoreCase(status) ? "Completed" : "Upcoming";

        String hospital = args.has("hospital") && !args.isNull("hospital")
                ? args.optString("hospital", "").trim() : target.hospital;
        String notes = args.has("notes") && !args.isNull("notes")
                ? args.optString("notes", "").trim() : target.notes;
        long nextTime = target.appointmentTime;
        String newDateStr = args.optString("date_time", "").trim();
        if (!newDateStr.isEmpty()) {
            long parsed = parseAppointmentTimestamp(newDateStr, null);
            if (parsed <= 0) {
                return new ExecutionOutcome(errorJson("Could not parse updated date_time: " + newDateStr), false);
            }
            nextTime = parsed;
        }

        DatabaseHelper.AppointmentRecord updated = store.updateAppointment(
                target.localId, target.doctorName, hospital, target.specialty, nextTime, notes, status);
        DatabaseHelper.AppointmentRecord verified = findApptById(store, target.localId);
        if (updated == null || verified == null || !status.equalsIgnoreCase(safe(verified.status))) {
            store.restoreAppointment(target, target.localId, false);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Appointment update verification failed; restored.").toString(),
                    false, true, false);
        }

        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.APPT_UPDATE, target.localId, "Updated appointment " + target.doctorName)
                    .preAppt(target)
                    .expectedAppt(verified)
                    .build());
        }
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("updated", true)
                .put("id", verified.localId)
                .put("doctor_name", verified.doctorName)
                .put("status", verified.status).toString(), true);
    }

    private static ExecutionOutcome execDeleteAppointment(ToolDataStore store, JSONObject args,
                                                          AgentTurnTransaction tx) throws JSONException {
        DatabaseHelper.AppointmentRecord target = resolveAppointment(
                store, args.optInt("appointment_id", -1), args.optString("doctor_name", ""));
        if (target == null) {
            return new ExecutionOutcome(errorJson("Appointment not found"), false);
        }
        boolean deleted = store.deleteAppointment(target.localId);
        if (!deleted || findApptById(store, target.localId) != null) {
            store.restoreAppointment(target, target.localId, false);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Appointment deletion verification failed; restored.").toString(),
                    false, true, false);
        }
        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.APPT_DELETE, target.localId, "Deleted appointment " + target.doctorName)
                    .preAppt(target)
                    .build());
        }
        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("deleted", true)
                .put("doctor_name", target.doctorName)
                .put("reminders_cancelled", true).toString(), true);
    }

    private static DatabaseHelper.AppointmentRecord findApptById(ToolDataStore store, int id) {
        if (id <= 0) return null;
        for (DatabaseHelper.AppointmentRecord a : store.getAppointments()) {
            if (a.localId == id) return a;
        }
        return null;
    }

    private static DatabaseHelper.AppointmentRecord resolveAppointment(ToolDataStore store, int id, String doctorMatch) {
        List<DatabaseHelper.AppointmentRecord> all = store.getAppointments();
        if (id > 0) {
            for (DatabaseHelper.AppointmentRecord a : all) {
                if (a.localId == id) return a;
            }
            return null;
        }
        if (doctorMatch != null && !doctorMatch.trim().isEmpty()) {
            String lower = doctorMatch.trim().toLowerCase(Locale.US);
            List<DatabaseHelper.AppointmentRecord> matches = new ArrayList<>();
            for (DatabaseHelper.AppointmentRecord a : all) {
                if (safe(a.doctorName).toLowerCase(Locale.US).contains(lower)) matches.add(a);
            }
            if (matches.size() == 1) return matches.get(0);
        }
        return null;
    }

    public static long parseAppointmentTimestamp(String raw, Long nowMillisOverride) {
        if (raw == null || raw.trim().isEmpty()) return -1L;
        String input = raw.trim();
        if (input.matches("\\d{12,15}")) {
            try {
                return Long.parseLong(input);
            } catch (NumberFormatException ignored) {
            }
        }
        String[] patterns = new String[]{
                "yyyy-MM-dd HH:mm",
                "yyyy-MM-dd'T'HH:mm",
                "yyyy-MM-dd hh:mm a",
                "yyyy-MM-dd h:mm a",
                "dd MMM yyyy, hh:mm a",
                "dd MMM yyyy hh:mm a",
                "dd MMM yyyy HH:mm",
                "MM/dd/yyyy HH:mm",
                "dd-MM-yyyy HH:mm",
                "yyyy-MM-dd",
                "dd MMM yyyy"
        };
        for (String p : patterns) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(p, Locale.US);
                sdf.setLenient(false);
                Date parsed = sdf.parse(input);
                if (parsed != null) {
                    if ("yyyy-MM-dd".equals(p) || "dd MMM yyyy".equals(p)) {
                        Calendar c = Calendar.getInstance();
                        c.setTime(parsed);
                        c.set(Calendar.HOUR_OF_DAY, 10);
                        c.set(Calendar.MINUTE, 0);
                        return c.getTimeInMillis();
                    }
                    return parsed.getTime();
                }
            } catch (ParseException ignored) {
            }
        }

        // Relative phrase support ("today 5:00 PM", "tomorrow 10:30 AM", "next week")
        String lower = input.toLowerCase(Locale.US);
        Calendar cal = Calendar.getInstance();
        if (nowMillisOverride != null) cal.setTimeInMillis(nowMillisOverride);
        boolean matchedRelative = false;
        if (lower.contains("tomorrow") || lower.contains("kal") || lower.contains("আগামীকাল")) {
            cal.add(Calendar.DAY_OF_YEAR, 1);
            matchedRelative = true;
        } else if (lower.contains("next week") || lower.contains("আগামী সপ্তাহ")) {
            cal.add(Calendar.DAY_OF_YEAR, 7);
            matchedRelative = true;
        } else if (lower.contains("today") || lower.contains("ajke") || lower.contains("আজ")) {
            matchedRelative = true;
        }
        if (matchedRelative) {
            int hour = 10;
            int min = 0;
            Matcher m = Pattern.compile("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?", Pattern.CASE_INSENSITIVE).matcher(lower);
            if (m.find()) {
                hour = Integer.parseInt(m.group(1));
                min = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
                String ap = m.group(3);
                if (ap != null) {
                    if ("pm".equalsIgnoreCase(ap) && hour < 12) hour += 12;
                    else if ("am".equalsIgnoreCase(ap) && hour == 12) hour = 0;
                }
            }
            cal.set(Calendar.HOUR_OF_DAY, Math.max(0, Math.min(23, hour)));
            cal.set(Calendar.MINUTE, Math.max(0, Math.min(59, min)));
            cal.set(Calendar.SECOND, 0);
            cal.set(Calendar.MILLISECOND, 0);
            return cal.getTimeInMillis();
        }
        return -1L;
    }

    private static ExecutionOutcome execLogWater(ToolDataStore store, JSONObject args,
                                                 AgentTurnTransaction tx) throws JSONException {
        DatabaseHelper.WaterLogRecord cur = store.getTodayWater();
        int currentGlasses = cur != null ? cur.glasses : 0;
        int goal = cur != null ? cur.goal : 8;

        int nextGlasses;
        if (args.has("set_total_glasses") && !args.isNull("set_total_glasses")) {
            nextGlasses = args.optInt("set_total_glasses", currentGlasses);
        } else if (args.has("glasses_to_add") && !args.isNull("glasses_to_add")) {
            nextGlasses = currentGlasses + args.optInt("glasses_to_add", 1);
        } else {
            nextGlasses = currentGlasses + 1;
        }
        if (nextGlasses < 0 || nextGlasses > 30) {
            return new ExecutionOutcome(errorJson("Daily water glasses must be between 0 and 30"), false);
        }

        DatabaseHelper.WaterLogRecord saved = store.saveTodayWater(nextGlasses, goal);
        DatabaseHelper.WaterLogRecord verified = store.getTodayWater();
        if (saved == null || verified == null || verified.glasses != nextGlasses) {
            if (cur != null) store.restoreWater(cur);
            return new ExecutionOutcome(new JSONObject()
                    .put("verified", false)
                    .put("rolled_back", true)
                    .put("error", "Water log verification failed; restored.").toString(),
                    false, true, false);
        }

        if (tx != null && cur != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.WATER_UPDATE, cur.localId, "Updated water intake (" + verified.glasses + "/" + verified.goal + ")")
                    .preWater(cur)
                    .expectedWaterGlasses(verified.glasses)
                    .build());
        }

        return new ExecutionOutcome(new JSONObject()
                .put("verified", true)
                .put("saved", true)
                .put("glasses_today", verified.glasses)
                .put("goal", verified.goal)
                .put("goal_reached", verified.glasses >= verified.goal).toString(), true);
    }

    // ==================== ADHERENCE, EMERGENCY & SETTINGS ====================

    private static JSONObject execGetAdherenceAndEmergency(ToolDataStore store) throws JSONException {
        DatabaseHelper.UserRecord u = store.getUser();
        List<DatabaseHelper.MedicineRecord> meds = store.getMedicines();
        List<DatabaseHelper.DoseLogRecord> logs = store.getDoseLogs30d();
        AdherenceStatsCalculator.AdherenceStats stats = AdherenceStatsCalculator.compute(logs, meds.size());

        JSONArray recentLogs = new JSONArray();
        int maxLogs = Math.min(10, logs.size());
        for (int i = 0; i < maxLogs; i++) {
            DatabaseHelper.DoseLogRecord l = logs.get(i);
            recentLogs.put(new JSONObject()
                    .put("medicine", safe(l.medName))
                    .put("dosage", safe(l.dosage))
                    .put("slot", safe(l.slot))
                    .put("status", safe(l.status))
                    .put("date", safe(l.logDate)));
        }

        return new JSONObject()
                .put("adherence_percent_30d", stats.adherencePercent30d)
                .put("streak_days", stats.streakDays)
                .put("total_taken_30d", stats.totalTaken30d)
                .put("total_missed_30d", stats.totalMissed30d)
                .put("emergency_contact", u != null && !safe(u.emergencyContact).isEmpty() ? u.emergencyContact : "Not set")
                .put("caregiver_alerts_enabled", u != null && u.caregiverAlertsEnabled)
                .put("recent_dose_logs", recentLogs);
    }

    private static ExecutionOutcome execUpdateAppSettings(ToolDataStore store, JSONObject args,
                                                          AgentTurnTransaction tx) throws JSONException {
        JSONObject pre = store.getAppSettings();
        String lang = args.has("language") && !args.isNull("language") ? args.optString("language", "").trim() : null;
        if (lang != null && !"en".equalsIgnoreCase(lang) && !"bn".equalsIgnoreCase(lang)) {
            return new ExecutionOutcome(errorJson("language must be 'en' or 'bn'"), false);
        }
        Boolean darkMode = args.has("dark_mode") && !args.isNull("dark_mode")
                ? args.optBoolean("dark_mode") : null;
        Boolean aiVoice = args.has("ai_voice_enabled") && !args.isNull("ai_voice_enabled")
                ? args.optBoolean("ai_voice_enabled") : null;

        if (lang == null && darkMode == null && aiVoice == null) {
            return new ExecutionOutcome(errorJson("Specify at least one setting (language, dark_mode, or ai_voice_enabled)"), false);
        }

        JSONObject after = store.updateAppSettings(lang, darkMode, aiVoice);
        if (tx != null) {
            tx.record(new AgentTurnTransaction.MutationRecord.Builder(
                    AgentTurnTransaction.MutationType.SETTINGS_UPDATE, 0, "Updated app settings")
                    .preSettings(pre)
                    .expectedSettings(after)
                    .build());
        }
        after.put("verified", true).put("updated", true);
        return new ExecutionOutcome(after.toString(), true);
    }

    private static JSONObject execVerifyRecentChanges(ToolDataStore store, AgentTurnTransaction tx) throws JSONException {
        AgentTurnTransaction.VerificationReport report = tx != null
                ? tx.verify(store)
                : new AgentTurnTransaction.VerificationReport(true, "", Collections.emptyList());
        JSONObject res = new JSONObject()
                .put("verified", report.passed)
                .put("failure_reason", report.failureReason)
                .put("verified_actions", new JSONArray(report.verifiedSummaries))
                .put("active_medicine_count", store.getMedicines().size())
                .put("prescription_count", store.getPrescriptionRecords().size())
                .put("vital_count", store.getVitals(null).size())
                .put("appointment_count", store.getAppointments().size());
        return res;
    }

    private static String safe(String s) {
        return s != null ? s : "";
    }

    private static String errorJson(String msg) {
        try {
            return new JSONObject().put("verified", false).put("error", msg).toString();
        } catch (JSONException e) {
            return "{\"verified\":false,\"error\":\"Tool error\"}";
        }
    }
}
