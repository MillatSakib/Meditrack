package com.example.meditrack.util;

import com.example.meditrack.DatabaseHelper;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tracks all state mutations performed by MediTrack AI tools during a turn, verifies
 * end-of-turn database persistence and clinical safety via live read-back queries, and
 * rolls back every mutation in LIFO order if any verification or safety check fails.
 */
public class AgentTurnTransaction {

    public enum MutationType {
        PROFILE_UPDATE,
        MED_INSERT,
        MED_UPDATE,
        MED_DELETE,
        MED_STATUS,
        RX_INSERT,
        RX_UPDATE,
        RX_DELETE,
        VITAL_INSERT,
        VITAL_DELETE,
        APPT_INSERT,
        APPT_UPDATE,
        APPT_DELETE,
        WATER_UPDATE,
        SETTINGS_UPDATE
    }

    public static final class MutationRecord {
        public final MutationType type;
        public final int targetId;
        public final String label;
        public final boolean wasNewInsert;
        public final boolean safetyOverrideConfirmed;
        public final long actionTimestamp;

        public final DatabaseHelper.UserRecord preUser;
        public final DatabaseHelper.MedicineRecord preMed;
        public final DatabaseHelper.MedicineRecord expectedMed;
        public final DatabaseHelper.PrescriptionRecord preRx;
        public final DatabaseHelper.PrescriptionRecord expectedRx;
        public final DatabaseHelper.VitalRecord preVital;
        public final DatabaseHelper.VitalRecord expectedVital;
        public final DatabaseHelper.AppointmentRecord preAppt;
        public final DatabaseHelper.AppointmentRecord expectedAppt;
        public final DatabaseHelper.WaterLogRecord preWater;
        public final Integer expectedWaterGlasses;
        public final JSONObject preSettings;
        public final JSONObject expectedSettings;

        private MutationRecord(Builder b) {
            this.type = b.type;
            this.targetId = b.targetId;
            this.label = b.label;
            this.wasNewInsert = b.wasNewInsert;
            this.safetyOverrideConfirmed = b.safetyOverrideConfirmed;
            this.actionTimestamp = b.actionTimestamp;
            this.preUser = b.preUser;
            this.preMed = b.preMed;
            this.expectedMed = b.expectedMed;
            this.preRx = b.preRx;
            this.expectedRx = b.expectedRx;
            this.preVital = b.preVital;
            this.expectedVital = b.expectedVital;
            this.preAppt = b.preAppt;
            this.expectedAppt = b.expectedAppt;
            this.preWater = b.preWater;
            this.expectedWaterGlasses = b.expectedWaterGlasses;
            this.preSettings = b.preSettings;
            this.expectedSettings = b.expectedSettings;
        }

        public static class Builder {
            private final MutationType type;
            private final int targetId;
            private final String label;
            private boolean wasNewInsert;
            private boolean safetyOverrideConfirmed;
            private long actionTimestamp = System.currentTimeMillis();
            private DatabaseHelper.UserRecord preUser;
            private DatabaseHelper.MedicineRecord preMed;
            private DatabaseHelper.MedicineRecord expectedMed;
            private DatabaseHelper.PrescriptionRecord preRx;
            private DatabaseHelper.PrescriptionRecord expectedRx;
            private DatabaseHelper.VitalRecord preVital;
            private DatabaseHelper.VitalRecord expectedVital;
            private DatabaseHelper.AppointmentRecord preAppt;
            private DatabaseHelper.AppointmentRecord expectedAppt;
            private DatabaseHelper.WaterLogRecord preWater;
            private Integer expectedWaterGlasses;
            private JSONObject preSettings;
            private JSONObject expectedSettings;

            public Builder(MutationType type, int targetId, String label) {
                this.type = type;
                this.targetId = targetId;
                this.label = label != null ? label : type.name();
            }

            public Builder wasNewInsert(boolean v) { this.wasNewInsert = v; return this; }
            public Builder safetyOverrideConfirmed(boolean v) { this.safetyOverrideConfirmed = v; return this; }
            public Builder actionTimestamp(long v) { this.actionTimestamp = v; return this; }
            public Builder preUser(DatabaseHelper.UserRecord v) { this.preUser = v; return this; }
            public Builder preMed(DatabaseHelper.MedicineRecord v) { this.preMed = v; return this; }
            public Builder expectedMed(DatabaseHelper.MedicineRecord v) { this.expectedMed = v; return this; }
            public Builder preRx(DatabaseHelper.PrescriptionRecord v) { this.preRx = v; return this; }
            public Builder expectedRx(DatabaseHelper.PrescriptionRecord v) { this.expectedRx = v; return this; }
            public Builder preVital(DatabaseHelper.VitalRecord v) { this.preVital = v; return this; }
            public Builder expectedVital(DatabaseHelper.VitalRecord v) { this.expectedVital = v; return this; }
            public Builder preAppt(DatabaseHelper.AppointmentRecord v) { this.preAppt = v; return this; }
            public Builder expectedAppt(DatabaseHelper.AppointmentRecord v) { this.expectedAppt = v; return this; }
            public Builder preWater(DatabaseHelper.WaterLogRecord v) { this.preWater = v; return this; }
            public Builder expectedWaterGlasses(Integer v) { this.expectedWaterGlasses = v; return this; }
            public Builder preSettings(JSONObject v) { this.preSettings = v; return this; }
            public Builder expectedSettings(JSONObject v) { this.expectedSettings = v; return this; }

            public MutationRecord build() { return new MutationRecord(this); }
        }
    }

    public static final class VerificationReport {
        public final boolean passed;
        public final String failureReason;
        public final List<String> verifiedSummaries;

        public VerificationReport(boolean passed, String failureReason, List<String> verifiedSummaries) {
            this.passed = passed;
            this.failureReason = failureReason != null ? failureReason : "";
            this.verifiedSummaries = verifiedSummaries != null
                    ? Collections.unmodifiableList(new ArrayList<>(verifiedSummaries))
                    : Collections.emptyList();
        }
    }

    private final List<MutationRecord> mutations = new ArrayList<>();
    private final List<String> recordedFailures = new ArrayList<>();
    private boolean rolledBack = false;

    public synchronized void record(MutationRecord mutation) {
        if (mutation != null) {
            mutations.add(mutation);
        }
    }

    public synchronized void recordFailure(String failureReason) {
        if (failureReason != null && !failureReason.trim().isEmpty()) {
            recordedFailures.add(failureReason.trim());
        }
    }

    public synchronized boolean isEmpty() {
        return mutations.isEmpty();
    }

    public synchronized int size() {
        return mutations.size();
    }

    public synchronized boolean isRolledBack() {
        return rolledBack;
    }

    public synchronized int getCurrentSize() {
        return mutations.size();
    }

    public synchronized List<MutationRecord> getMutationsSnapshot() {
        return Collections.unmodifiableList(new ArrayList<>(mutations));
    }

    /**
     * Rolls back mutations recorded after {@code checkpointIndex} (used by atomic batch operations).
     */
    public synchronized boolean rollbackToCheckpoint(AiToolExecutor.ToolDataStore store, int checkpointIndex) {
        if (store == null || checkpointIndex < 0 || checkpointIndex > mutations.size()) return false;
        boolean ok = true;
        for (int i = mutations.size() - 1; i >= checkpointIndex; i--) {
            MutationRecord rec = mutations.remove(i);
            if (!undoSingleMutation(store, rec)) {
                ok = false;
            }
        }
        return ok;
    }

    /**
     * Verifies all net mutations recorded in this turn against live read-back queries
     * from {@code store} and enforces critical drug allergy safety on final records.
     */
    public synchronized VerificationReport verify(AiToolExecutor.ToolDataStore store) {
        if (!recordedFailures.isEmpty()) {
            return new VerificationReport(false, String.join("; ", recordedFailures), Collections.emptyList());
        }
        if (mutations.isEmpty()) {
            return new VerificationReport(true, "", Collections.emptyList());
        }
        if (store == null) {
            return new VerificationReport(false, "Storage unavailable for verification", Collections.emptyList());
        }

        // Compute net expected changes in chronological order
        Map<Integer, MutationRecord> expectedMeds = new LinkedHashMap<>();
        Set<Integer> expectedDeletedMeds = new HashSet<>();
        Map<Integer, MutationRecord> expectedRx = new LinkedHashMap<>();
        Set<Integer> expectedDeletedRx = new HashSet<>();
        Map<Integer, MutationRecord> expectedVitals = new LinkedHashMap<>();
        Set<Integer> expectedDeletedVitals = new HashSet<>();
        Map<Integer, MutationRecord> expectedAppts = new LinkedHashMap<>();
        Set<Integer> expectedDeletedAppts = new HashSet<>();
        MutationRecord latestProfile = null;
        MutationRecord latestWater = null;
        MutationRecord latestSettings = null;
        List<String> summaryLabels = new ArrayList<>();

        for (MutationRecord r : mutations) {
            summaryLabels.add(r.label);
            switch (r.type) {
                case PROFILE_UPDATE:
                    latestProfile = r;
                    break;
                case MED_INSERT:
                case MED_UPDATE:
                case MED_STATUS:
                    expectedDeletedMeds.remove(r.targetId);
                    expectedMeds.put(r.targetId, r);
                    break;
                case MED_DELETE:
                    expectedMeds.remove(r.targetId);
                    expectedDeletedMeds.add(r.targetId);
                    break;
                case RX_INSERT:
                case RX_UPDATE:
                    expectedDeletedRx.remove(r.targetId);
                    expectedRx.put(r.targetId, r);
                    break;
                case RX_DELETE:
                    expectedRx.remove(r.targetId);
                    expectedDeletedRx.add(r.targetId);
                    break;
                case VITAL_INSERT:
                    expectedDeletedVitals.remove(r.targetId);
                    expectedVitals.put(r.targetId, r);
                    break;
                case VITAL_DELETE:
                    expectedVitals.remove(r.targetId);
                    expectedDeletedVitals.add(r.targetId);
                    break;
                case APPT_INSERT:
                case APPT_UPDATE:
                    expectedDeletedAppts.remove(r.targetId);
                    expectedAppts.put(r.targetId, r);
                    break;
                case APPT_DELETE:
                    expectedAppts.remove(r.targetId);
                    expectedDeletedAppts.add(r.targetId);
                    break;
                case WATER_UPDATE:
                    latestWater = r;
                    break;
                case SETTINGS_UPDATE:
                    latestSettings = r;
                    break;
            }
        }

        // Fresh read-back queries
        DatabaseHelper.UserRecord liveUser = store.getUser();
        Map<Integer, DatabaseHelper.MedicineRecord> liveMedMap = new HashMap<>();
        for (DatabaseHelper.MedicineRecord m : store.getMedicines()) {
            liveMedMap.put(m.localId, m);
        }
        Map<Integer, DatabaseHelper.PrescriptionRecord> liveRxMap = new HashMap<>();
        for (DatabaseHelper.PrescriptionRecord rx : store.getPrescriptionRecords()) {
            liveRxMap.put(rx.localId, rx);
        }
        Map<Integer, DatabaseHelper.VitalRecord> liveVitalMap = new HashMap<>();
        for (DatabaseHelper.VitalRecord v : store.getVitals(null)) {
            liveVitalMap.put(v.localId, v);
        }
        Map<Integer, DatabaseHelper.AppointmentRecord> liveApptMap = new HashMap<>();
        for (DatabaseHelper.AppointmentRecord a : store.getAppointments()) {
            liveApptMap.put(a.localId, a);
        }

        // 1. Verify Profile Update
        if (latestProfile != null && liveUser == null) {
            return new VerificationReport(false, "Patient profile record could not be re-read after update", Collections.emptyList());
        }

        // 2. Verify Medicines + Re-check Allergy Safety against final patient allergies
        String finalAllergies = liveUser != null && liveUser.allergies != null ? liveUser.allergies : "";
        for (Map.Entry<Integer, MutationRecord> entry : expectedMeds.entrySet()) {
            int id = entry.getKey();
            MutationRecord rec = entry.getValue();
            DatabaseHelper.MedicineRecord live = liveMedMap.get(id);
            if (live == null) {
                return new VerificationReport(false, "Medicine verification failed: '" + rec.label + "' missing from active schedule", Collections.emptyList());
            }
            if (rec.expectedMed != null) {
                if (!safeEq(live.medName, rec.expectedMed.medName)
                        || !safeEq(live.dosage, rec.expectedMed.dosage)
                        || !safeEq(live.status, rec.expectedMed.status)) {
                    return new VerificationReport(false,
                            "Medicine verification mismatch for '" + rec.expectedMed.medName + "'",
                            Collections.emptyList());
                }
            }
            if ((rec.type == MutationType.MED_INSERT || rec.type == MutationType.MED_UPDATE)
                    && !rec.safetyOverrideConfirmed) {
                MedicineSafetyChecker.SafetyResult safety = MedicineSafetyChecker.checkSafety(
                        live.medName, finalAllergies, Collections.emptyList(), null);
                if (safety.allergyConflict) {
                    return new VerificationReport(false,
                            "Critical safety check blocked '" + live.medName + "' (allergy match: " + safety.matchedAllergy + ")",
                            Collections.emptyList());
                }
            }
        }
        for (Integer delId : expectedDeletedMeds) {
            if (liveMedMap.containsKey(delId)) {
                return new VerificationReport(false, "Medicine deletion failed verification (id=" + delId + " still active)", Collections.emptyList());
            }
        }

        // 3. Verify Prescriptions
        for (Map.Entry<Integer, MutationRecord> entry : expectedRx.entrySet()) {
            DatabaseHelper.PrescriptionRecord live = liveRxMap.get(entry.getKey());
            MutationRecord rec = entry.getValue();
            if (live == null) {
                return new VerificationReport(false, "Prescription verification failed: '" + rec.label + "' not found", Collections.emptyList());
            }
            if (rec.expectedRx != null && !safeEq(live.doctorName, rec.expectedRx.doctorName)) {
                return new VerificationReport(false, "Prescription doctor mismatch for '" + rec.expectedRx.doctorName + "'", Collections.emptyList());
            }
        }
        for (Integer delId : expectedDeletedRx) {
            if (liveRxMap.containsKey(delId)) {
                return new VerificationReport(false, "Prescription deletion failed verification (id=" + delId + " still present)", Collections.emptyList());
            }
        }

        // 4. Verify Vitals
        for (Map.Entry<Integer, MutationRecord> entry : expectedVitals.entrySet()) {
            DatabaseHelper.VitalRecord live = liveVitalMap.get(entry.getKey());
            MutationRecord rec = entry.getValue();
            if (live == null) {
                return new VerificationReport(false, "Vital verification failed: '" + rec.label + "' not saved", Collections.emptyList());
            }
            if (rec.expectedVital != null
                    && (!safeEq(live.vitalType, rec.expectedVital.vitalType)
                    || Math.abs(live.valuePrimary - rec.expectedVital.valuePrimary) > 0.05)) {
                return new VerificationReport(false, "Vital value mismatch for '" + rec.expectedVital.vitalType + "'", Collections.emptyList());
            }
        }
        for (Integer delId : expectedDeletedVitals) {
            if (liveVitalMap.containsKey(delId)) {
                return new VerificationReport(false, "Vital deletion failed verification (id=" + delId + " still present)", Collections.emptyList());
            }
        }

        // 5. Verify Appointments
        for (Map.Entry<Integer, MutationRecord> entry : expectedAppts.entrySet()) {
            DatabaseHelper.AppointmentRecord live = liveApptMap.get(entry.getKey());
            MutationRecord rec = entry.getValue();
            if (live == null) {
                return new VerificationReport(false, "Appointment verification failed: '" + rec.label + "' not found", Collections.emptyList());
            }
            if (rec.expectedAppt != null
                    && (!safeEq(live.doctorName, rec.expectedAppt.doctorName)
                    || !safeEq(live.status, rec.expectedAppt.status))) {
                return new VerificationReport(false, "Appointment mismatch for '" + rec.expectedAppt.doctorName + "'", Collections.emptyList());
            }
        }
        for (Integer delId : expectedDeletedAppts) {
            if (liveApptMap.containsKey(delId)) {
                return new VerificationReport(false, "Appointment deletion failed verification (id=" + delId + " still present)", Collections.emptyList());
            }
        }

        // 6. Verify Water
        if (latestWater != null && latestWater.expectedWaterGlasses != null) {
            DatabaseHelper.WaterLogRecord liveWater = store.getTodayWater();
            if (liveWater == null || liveWater.glasses != latestWater.expectedWaterGlasses) {
                return new VerificationReport(false, "Water intake verification mismatch", Collections.emptyList());
            }
        }

        // 7. Verify Settings
        if (latestSettings != null && latestSettings.expectedSettings != null) {
            JSONObject liveSettings = store.getAppSettings();
            if (latestSettings.expectedSettings.has("language")
                    && !safeEq(liveSettings.optString("language"), latestSettings.expectedSettings.optString("language"))) {
                return new VerificationReport(false, "Language setting verification failed", Collections.emptyList());
            }
        }

        return new VerificationReport(true, "", summaryLabels);
    }

    /**
     * Rolls back every mutation recorded in this turn in reverse chronological (LIFO) order.
     */
    public synchronized boolean rollbackAll(AiToolExecutor.ToolDataStore store) {
        if (store == null) return false;
        boolean ok = true;
        for (int i = mutations.size() - 1; i >= 0; i--) {
            if (!undoSingleMutation(store, mutations.get(i))) {
                ok = false;
            }
        }
        mutations.clear();
        rolledBack = true;
        return ok;
    }

    private boolean undoSingleMutation(AiToolExecutor.ToolDataStore store, MutationRecord rec) {
        try {
            switch (rec.type) {
                case PROFILE_UPDATE:
                    return rec.preUser != null && store.restoreUser(rec.preUser);
                case MED_INSERT:
                    return store.restoreMedicine(null, rec.targetId, true);
                case MED_UPDATE:
                case MED_DELETE:
                    return rec.preMed != null && store.restoreMedicine(rec.preMed, rec.targetId, false);
                case MED_STATUS:
                    boolean medRestored = rec.preMed != null && store.restoreMedicine(rec.preMed, rec.targetId, false);
                    if (rec.preMed != null) {
                        store.restoreDoseLogOnRollback(rec.preMed.cloudId, rec.actionTimestamp);
                    }
                    return medRestored;
                case RX_INSERT:
                    return store.restorePrescription(null, rec.targetId, true);
                case RX_UPDATE:
                case RX_DELETE:
                    return rec.preRx != null && store.restorePrescription(rec.preRx, rec.targetId, false);
                case VITAL_INSERT:
                    return store.restoreVital(null, rec.targetId, true);
                case VITAL_DELETE:
                    return rec.preVital != null && store.restoreVital(rec.preVital, rec.targetId, false);
                case APPT_INSERT:
                    return store.restoreAppointment(null, rec.targetId, true);
                case APPT_UPDATE:
                case APPT_DELETE:
                    return rec.preAppt != null && store.restoreAppointment(rec.preAppt, rec.targetId, false);
                case WATER_UPDATE:
                    return rec.preWater != null && store.restoreWater(rec.preWater);
                case SETTINGS_UPDATE:
                    if (rec.preSettings != null) {
                        store.updateAppSettings(
                                rec.preSettings.has("language") ? rec.preSettings.optString("language") : null,
                                rec.preSettings.has("dark_mode") ? rec.preSettings.optBoolean("dark_mode") : null,
                                rec.preSettings.has("ai_voice_enabled") ? rec.preSettings.optBoolean("ai_voice_enabled") : null
                        );
                    }
                    return true;
                default:
                    return false;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean safeEq(String a, String b) {
        String sa = a != null ? a.trim().toLowerCase(Locale.US) : "";
        String sb = b != null ? b.trim().toLowerCase(Locale.US) : "";
        return sa.equals(sb);
    }
}
