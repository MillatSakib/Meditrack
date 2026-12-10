package com.example.meditrack;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;

import com.example.meditrack.cloud.BsonDoc;
import com.example.meditrack.cloud.ImageEncodingHelper;
import com.example.meditrack.cloud.PasswordHasher;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Local SQLite offline-first database backing MediTrack (v4).
 * Supports two-way synchronization with Cloud MongoDB Atlas ("meditrack" database) across:
 * users, medicines, prescriptions, dose_logs, vitals, appointments, and water_logs.
 */
public class DatabaseHelper extends SQLiteOpenHelper {

    private static final String DATABASE_NAME = "MediTrack.db";
    private static final int DATABASE_VERSION = 7;

    // Sync status flags
    public static final int SYNC_STATUS_SYNCED = 0;
    public static final int SYNC_STATUS_PENDING_UPSERT = 1;
    public static final int SYNC_STATUS_PENDING_DELETE = 2;

    // Common sync columns
    public static final String COL_CLOUD_ID = "cloud_id";
    public static final String COL_USER_CLOUD_ID = "user_cloud_id";
    public static final String COL_UPDATED_AT = "updated_at";
    public static final String COL_SYNC_STATUS = "sync_status";

    // ==================== TABLE: users ====================
    public static final String TABLE_USERS = "users";
    public static final String COL_USER_ID = "id";
    public static final String COL_USER_NAME = "name";
    public static final String COL_USER_EMAIL = "email";
    public static final String COL_USER_PASSWORD = "password";
    public static final String COL_USER_EMERGENCY = "emergency_contact";
    public static final String COL_USER_BLOOD_GROUP = "blood_group";
    public static final String COL_USER_ALLERGIES = "allergies";
    public static final String COL_USER_CONDITIONS = "chronic_conditions";
    public static final String COL_USER_CAREGIVER_ALERT = "caregiver_alerts_enabled";
    public static final String COL_USER_AGE = "age";
    public static final String COL_USER_GENDER = "gender";
    public static final String COL_USER_HEIGHT_FT = "height_ft";
    public static final String COL_USER_HEIGHT_IN = "height_in";

    // ==================== TABLE: medicines ====================
    public static final String TABLE_MEDICINES = "medicines";
    public static final String COL_MED_ID = "id";
    public static final String COL_MED_USER_ID = "user_id";
    public static final String COL_MED_NAME = "med_name";
    public static final String COL_MED_DOSAGE = "dosage";
    public static final String COL_MED_TIMING = "timing";
    public static final String COL_MED_FREQUENCY = "frequency";
    public static final String COL_MED_DAYS_LEFT = "days_left";
    public static final String COL_MED_STATUS = "status";
    public static final String COL_MED_MEAL_TIMING = "meal_timing";
    public static final String COL_MED_MORNING_TIME = "morning_time";
    public static final String COL_MED_AFTERNOON_TIME = "afternoon_time";
    public static final String COL_MED_NIGHT_TIME = "night_time";
    public static final String COL_MED_LAST_TAKEN_DATE = "last_taken_date";

    // ==================== TABLE: prescriptions ====================
    public static final String TABLE_PRESCRIPTIONS = "prescriptions";
    public static final String COL_RX_ID = "id";
    public static final String COL_RX_USER_ID = "user_id";
    public static final String COL_RX_DOCTOR = "doctor_name";
    public static final String COL_RX_DIAGNOSIS = "diagnosis";
    public static final String COL_RX_DATE = "date";
    public static final String COL_RX_DETAILS = "details";
    public static final String COL_RX_IMAGE_URI = "image_uri";
    public static final String COL_RX_IMAGE_BASE64 = "image_base64";

    // ==================== TABLE: dose_logs ====================
    public static final String TABLE_DOSE_LOGS = "dose_logs";
    public static final String COL_LOG_ID = "id";
    public static final String COL_LOG_USER_ID = "user_id";
    public static final String COL_LOG_MED_CLOUD_ID = "med_cloud_id";
    public static final String COL_LOG_MED_NAME = "med_name";
    public static final String COL_LOG_DOSAGE = "dosage";
    public static final String COL_LOG_DATE = "log_date";
    public static final String COL_LOG_SLOT = "slot";
    public static final String COL_LOG_STATUS = "status";
    public static final String COL_LOG_TIMESTAMP = "logged_at";

    // ==================== TABLE: vitals ====================
    public static final String TABLE_VITALS = "vitals";
    public static final String COL_VITAL_ID = "id";
    public static final String COL_VITAL_USER_ID = "user_id";
    public static final String COL_VITAL_TYPE = "vital_type";
    public static final String COL_VITAL_PRIMARY = "value_primary";
    public static final String COL_VITAL_SECONDARY = "value_secondary";
    public static final String COL_VITAL_UNIT = "unit";
    public static final String COL_VITAL_STATUS = "status_label";
    public static final String COL_VITAL_NOTES = "notes";
    public static final String COL_VITAL_RECORDED_AT = "recorded_at";

    // ==================== TABLE: appointments ====================
    public static final String TABLE_APPOINTMENTS = "appointments";
    public static final String COL_APPT_ID = "id";
    public static final String COL_APPT_USER_ID = "user_id";
    public static final String COL_APPT_DOCTOR = "doctor_name";
    public static final String COL_APPT_HOSPITAL = "hospital";
    public static final String COL_APPT_SPECIALTY = "specialty";
    public static final String COL_APPT_TIME = "appointment_time";
    public static final String COL_APPT_NOTES = "notes";
    public static final String COL_APPT_STATUS = "status";

    // ==================== TABLE: water_logs ====================
    public static final String TABLE_WATER_LOGS = "water_logs";
    public static final String COL_WATER_ID = "id";
    public static final String COL_WATER_USER_ID = "user_id";
    public static final String COL_WATER_DATE = "log_date";
    public static final String COL_WATER_GLASSES = "glasses";
    public static final String COL_WATER_GOAL = "goal";

    // ==================== TABLE: ai_chat_messages ====================
    public static final String TABLE_AI_CHAT_MESSAGES = "ai_chat_messages";
    public static final String COL_CHAT_ID = "id";
    public static final String COL_CHAT_USER_ID = "user_id";
    public static final String COL_CHAT_ROLE = "role";
    public static final String COL_CHAT_MESSAGE = "message_text";
    public static final String COL_CHAT_IS_CLOUD_AI = "is_cloud_ai";
    public static final String COL_CHAT_IMAGE_URI = "image_uri";
    public static final String COL_CHAT_IMAGE_BASE64 = "image_base64";
    public static final String COL_CHAT_CREATED_AT = "created_at";

    // ==================== TABLE: ai_conversation_summaries ====================
    public static final String TABLE_AI_SUMMARIES = "ai_conversation_summaries";
    public static final String COL_SUM_ID = "id";
    public static final String COL_SUM_USER_ID = "user_id";
    public static final String COL_SUM_ROLLING = "rolling_summary";
    public static final String COL_SUM_PINNED_FACTS = "pinned_facts_json";
    public static final String COL_SUM_TURN_COUNT = "turn_count";

    private static DatabaseHelper instance;

    public static synchronized DatabaseHelper getInstance(Context context) {
        if (instance == null) {
            instance = new DatabaseHelper(context.getApplicationContext());
        }
        return instance;
    }

    public DatabaseHelper(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + TABLE_USERS + " ("
                + COL_USER_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_USER_NAME + " TEXT NOT NULL, "
                + COL_USER_EMAIL + " TEXT NOT NULL UNIQUE, "
                + COL_USER_PASSWORD + " TEXT NOT NULL, "
                + COL_USER_EMERGENCY + " TEXT, "
                + COL_USER_BLOOD_GROUP + " TEXT DEFAULT '', "
                + COL_USER_ALLERGIES + " TEXT DEFAULT '', "
                + COL_USER_CONDITIONS + " TEXT DEFAULT '', "
                + COL_USER_CAREGIVER_ALERT + " INTEGER DEFAULT 0, "
                + COL_USER_AGE + " INTEGER DEFAULT 0, "
                + COL_USER_GENDER + " TEXT DEFAULT '', "
                + COL_USER_HEIGHT_FT + " INTEGER DEFAULT 0, "
                + COL_USER_HEIGHT_IN + " INTEGER DEFAULT 0, "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0)");

        db.execSQL("CREATE TABLE " + TABLE_MEDICINES + " ("
                + COL_MED_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_MED_USER_ID + " INTEGER NOT NULL, "
                + COL_USER_CLOUD_ID + " TEXT, "
                + COL_MED_NAME + " TEXT NOT NULL, "
                + COL_MED_DOSAGE + " TEXT, "
                + COL_MED_TIMING + " TEXT, "
                + COL_MED_FREQUENCY + " TEXT, "
                + COL_MED_DAYS_LEFT + " INTEGER DEFAULT 0, "
                + COL_MED_STATUS + " TEXT DEFAULT 'Pending', "
                + COL_MED_MEAL_TIMING + " TEXT DEFAULT 'Anytime', "
                + COL_MED_MORNING_TIME + " TEXT DEFAULT '', "
                + COL_MED_AFTERNOON_TIME + " TEXT DEFAULT '', "
                + COL_MED_NIGHT_TIME + " TEXT DEFAULT '', "
                + COL_MED_LAST_TAKEN_DATE + " TEXT DEFAULT '', "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0, "
                + "FOREIGN KEY (" + COL_MED_USER_ID + ") REFERENCES "
                + TABLE_USERS + "(" + COL_USER_ID + "))");

        db.execSQL("CREATE TABLE " + TABLE_PRESCRIPTIONS + " ("
                + COL_RX_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_RX_USER_ID + " INTEGER NOT NULL, "
                + COL_USER_CLOUD_ID + " TEXT, "
                + COL_RX_DOCTOR + " TEXT NOT NULL, "
                + COL_RX_DIAGNOSIS + " TEXT, "
                + COL_RX_DATE + " TEXT, "
                + COL_RX_DETAILS + " TEXT, "
                + COL_RX_IMAGE_URI + " TEXT, "
                + COL_RX_IMAGE_BASE64 + " TEXT, "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0, "
                + "FOREIGN KEY (" + COL_RX_USER_ID + ") REFERENCES "
                + TABLE_USERS + "(" + COL_USER_ID + "))");

        createFeatureTablesV4(db);
    }

    private void createFeatureTablesV4(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_DOSE_LOGS + " ("
                + COL_LOG_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_LOG_USER_ID + " INTEGER NOT NULL, "
                + COL_USER_CLOUD_ID + " TEXT, "
                + COL_LOG_MED_CLOUD_ID + " TEXT, "
                + COL_LOG_MED_NAME + " TEXT, "
                + COL_LOG_DOSAGE + " TEXT, "
                + COL_LOG_DATE + " TEXT, "
                + COL_LOG_SLOT + " TEXT, "
                + COL_LOG_STATUS + " TEXT, "
                + COL_LOG_TIMESTAMP + " INTEGER DEFAULT 0, "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0)");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_VITALS + " ("
                + COL_VITAL_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_VITAL_USER_ID + " INTEGER NOT NULL, "
                + COL_USER_CLOUD_ID + " TEXT, "
                + COL_VITAL_TYPE + " TEXT NOT NULL, "
                + COL_VITAL_PRIMARY + " REAL DEFAULT 0, "
                + COL_VITAL_SECONDARY + " REAL DEFAULT 0, "
                + COL_VITAL_UNIT + " TEXT, "
                + COL_VITAL_STATUS + " TEXT, "
                + COL_VITAL_NOTES + " TEXT, "
                + COL_VITAL_RECORDED_AT + " INTEGER DEFAULT 0, "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0)");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_APPOINTMENTS + " ("
                + COL_APPT_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_APPT_USER_ID + " INTEGER NOT NULL, "
                + COL_USER_CLOUD_ID + " TEXT, "
                + COL_APPT_DOCTOR + " TEXT NOT NULL, "
                + COL_APPT_HOSPITAL + " TEXT, "
                + COL_APPT_SPECIALTY + " TEXT, "
                + COL_APPT_TIME + " INTEGER DEFAULT 0, "
                + COL_APPT_NOTES + " TEXT, "
                + COL_APPT_STATUS + " TEXT DEFAULT 'Upcoming', "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0)");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_WATER_LOGS + " ("
                + COL_WATER_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_WATER_USER_ID + " INTEGER NOT NULL, "
                + COL_USER_CLOUD_ID + " TEXT, "
                + COL_WATER_DATE + " TEXT NOT NULL, "
                + COL_WATER_GLASSES + " INTEGER DEFAULT 0, "
                + COL_WATER_GOAL + " INTEGER DEFAULT 8, "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0)");

        createAiMemoryTablesV6(db);
    }

    private void createAiMemoryTablesV6(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_AI_CHAT_MESSAGES + " ("
                + COL_CHAT_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_CHAT_USER_ID + " INTEGER NOT NULL, "
                + COL_USER_CLOUD_ID + " TEXT, "
                + COL_CHAT_ROLE + " TEXT NOT NULL, "
                + COL_CHAT_MESSAGE + " TEXT NOT NULL, "
                + COL_CHAT_IS_CLOUD_AI + " INTEGER DEFAULT 0, "
                + COL_CHAT_IMAGE_URI + " TEXT DEFAULT '', "
                + COL_CHAT_IMAGE_BASE64 + " TEXT DEFAULT '', "
                + COL_CHAT_CREATED_AT + " INTEGER NOT NULL, "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0)");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_AI_SUMMARIES + " ("
                + COL_SUM_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, "
                + COL_CLOUD_ID + " TEXT UNIQUE, "
                + COL_SUM_USER_ID + " INTEGER NOT NULL UNIQUE, "
                + COL_USER_CLOUD_ID + " TEXT, "
                + COL_SUM_ROLLING + " TEXT DEFAULT '', "
                + COL_SUM_PINNED_FACTS + " TEXT DEFAULT '[]', "
                + COL_SUM_TURN_COUNT + " INTEGER DEFAULT 0, "
                + COL_UPDATED_AT + " INTEGER DEFAULT 0, "
                + COL_SYNC_STATUS + " INTEGER DEFAULT 0)");

        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_ai_chat_cloud_id ON "
                + TABLE_AI_CHAT_MESSAGES + "(" + COL_CLOUD_ID + ")");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ai_chat_user_time ON "
                + TABLE_AI_CHAT_MESSAGES + "(" + COL_CHAT_USER_ID + ", " + COL_CHAT_CREATED_AT + ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            addColumnIfMissing(db, TABLE_PRESCRIPTIONS, COL_RX_IMAGE_URI, "TEXT");
        }
        if (oldVersion < 3) {
            addColumnIfMissing(db, TABLE_USERS, COL_CLOUD_ID, "TEXT");
            addColumnIfMissing(db, TABLE_USERS, COL_UPDATED_AT, "INTEGER DEFAULT 0");
            addColumnIfMissing(db, TABLE_USERS, COL_SYNC_STATUS, "INTEGER DEFAULT 0");

            addColumnIfMissing(db, TABLE_MEDICINES, COL_CLOUD_ID, "TEXT");
            addColumnIfMissing(db, TABLE_MEDICINES, COL_USER_CLOUD_ID, "TEXT");
            addColumnIfMissing(db, TABLE_MEDICINES, COL_UPDATED_AT, "INTEGER DEFAULT 0");
            addColumnIfMissing(db, TABLE_MEDICINES, COL_SYNC_STATUS, "INTEGER DEFAULT 0");

            addColumnIfMissing(db, TABLE_PRESCRIPTIONS, COL_CLOUD_ID, "TEXT");
            addColumnIfMissing(db, TABLE_PRESCRIPTIONS, COL_USER_CLOUD_ID, "TEXT");
            addColumnIfMissing(db, TABLE_PRESCRIPTIONS, COL_RX_IMAGE_BASE64, "TEXT");
            addColumnIfMissing(db, TABLE_PRESCRIPTIONS, COL_UPDATED_AT, "INTEGER DEFAULT 0");
            addColumnIfMissing(db, TABLE_PRESCRIPTIONS, COL_SYNC_STATUS, "INTEGER DEFAULT 0");

            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_users_cloud_id ON " + TABLE_USERS + "(" + COL_CLOUD_ID + ")");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_medicines_cloud_id ON " + TABLE_MEDICINES + "(" + COL_CLOUD_ID + ")");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_prescriptions_cloud_id ON " + TABLE_PRESCRIPTIONS + "(" + COL_CLOUD_ID + ")");
            backfillLegacySyncColumns(db);
        }
        if (oldVersion < 4) {
            addColumnIfMissing(db, TABLE_USERS, COL_USER_BLOOD_GROUP, "TEXT DEFAULT ''");
            addColumnIfMissing(db, TABLE_USERS, COL_USER_ALLERGIES, "TEXT DEFAULT ''");
            addColumnIfMissing(db, TABLE_USERS, COL_USER_CONDITIONS, "TEXT DEFAULT ''");
            addColumnIfMissing(db, TABLE_USERS, COL_USER_CAREGIVER_ALERT, "INTEGER DEFAULT 0");

            addColumnIfMissing(db, TABLE_MEDICINES, COL_MED_MEAL_TIMING, "TEXT DEFAULT 'Anytime'");
            addColumnIfMissing(db, TABLE_MEDICINES, COL_MED_MORNING_TIME, "TEXT DEFAULT ''");
            addColumnIfMissing(db, TABLE_MEDICINES, COL_MED_AFTERNOON_TIME, "TEXT DEFAULT ''");
            addColumnIfMissing(db, TABLE_MEDICINES, COL_MED_NIGHT_TIME, "TEXT DEFAULT ''");
            addColumnIfMissing(db, TABLE_MEDICINES, COL_MED_LAST_TAKEN_DATE, "TEXT DEFAULT ''");

            createFeatureTablesV4(db);
        }
        if (oldVersion < 5) {
            addColumnIfMissing(db, TABLE_USERS, COL_USER_AGE, "INTEGER DEFAULT 0");
            addColumnIfMissing(db, TABLE_USERS, COL_USER_GENDER, "TEXT DEFAULT ''");
        }
        if (oldVersion < 6) {
            createAiMemoryTablesV6(db);
        }
        if (oldVersion < 7) {
            addColumnIfMissing(db, TABLE_USERS, COL_USER_HEIGHT_FT, "INTEGER DEFAULT 0");
            addColumnIfMissing(db, TABLE_USERS, COL_USER_HEIGHT_IN, "INTEGER DEFAULT 0");
        }
    }

    private void addColumnIfMissing(SQLiteDatabase db, String table, String column, String typeDef) {
        Cursor cursor = db.rawQuery("PRAGMA table_info(" + table + ")", null);
        boolean exists = false;
        while (cursor.moveToNext()) {
            String name = cursor.getString(cursor.getColumnIndexOrThrow("name"));
            if (column.equalsIgnoreCase(name)) {
                exists = true;
                break;
            }
        }
        cursor.close();
        if (!exists) {
            db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + column + " " + typeDef);
        }
    }

    private void backfillLegacySyncColumns(SQLiteDatabase db) {
        long now = System.currentTimeMillis();
        Map<Integer, String> userCloudIds = new HashMap<>();

        Cursor uc = db.rawQuery("SELECT " + COL_USER_ID + ", " + COL_CLOUD_ID + ", " + COL_USER_PASSWORD
                + " FROM " + TABLE_USERS, null);
        while (uc.moveToNext()) {
            int id = uc.getInt(0);
            String cid = uc.getString(1);
            String pwd = uc.getString(2);
            if (cid == null || cid.isEmpty()) cid = UUID.randomUUID().toString();
            userCloudIds.put(id, cid);
            ContentValues cv = new ContentValues();
            cv.put(COL_CLOUD_ID, cid);
            cv.put(COL_UPDATED_AT, now);
            cv.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
            if (pwd != null && !pwd.isEmpty() && !PasswordHasher.isHashed(pwd)) {
                cv.put(COL_USER_PASSWORD, PasswordHasher.hashPassword(pwd));
            }
            db.update(TABLE_USERS, cv, COL_USER_ID + "=?", new String[]{String.valueOf(id)});
        }
        uc.close();

        Cursor mc = db.rawQuery("SELECT " + COL_MED_ID + ", " + COL_MED_USER_ID + ", " + COL_CLOUD_ID
                + " FROM " + TABLE_MEDICINES, null);
        while (mc.moveToNext()) {
            int id = mc.getInt(0);
            int uid = mc.getInt(1);
            String cid = mc.getString(2);
            ContentValues cv = new ContentValues();
            if (cid == null || cid.isEmpty()) cv.put(COL_CLOUD_ID, UUID.randomUUID().toString());
            cv.put(COL_USER_CLOUD_ID, userCloudIds.get(uid));
            cv.put(COL_UPDATED_AT, now);
            cv.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
            db.update(TABLE_MEDICINES, cv, COL_MED_ID + "=?", new String[]{String.valueOf(id)});
        }
        mc.close();

        Cursor rc = db.rawQuery("SELECT " + COL_RX_ID + ", " + COL_RX_USER_ID + ", " + COL_CLOUD_ID
                + " FROM " + TABLE_PRESCRIPTIONS, null);
        while (rc.moveToNext()) {
            int id = rc.getInt(0);
            int uid = rc.getInt(1);
            String cid = rc.getString(2);
            ContentValues cv = new ContentValues();
            if (cid == null || cid.isEmpty()) cv.put(COL_CLOUD_ID, UUID.randomUUID().toString());
            cv.put(COL_USER_CLOUD_ID, userCloudIds.get(uid));
            cv.put(COL_UPDATED_AT, now);
            cv.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
            db.update(TABLE_PRESCRIPTIONS, cv, COL_RX_ID + "=?", new String[]{String.valueOf(id)});
        }
        rc.close();
    }

    public static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.US);
    }

    public static String getTodayDateString() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    // ========================= DATA RECORD MODELS =========================

    public static class UserRecord {
        public final int localId;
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
        public final int syncStatus;

        public UserRecord(int localId, String cloudId, String name, String email,
                          String passwordHash, String emergencyContact,
                          String bloodGroup, String allergies, String chronicConditions,
                          boolean caregiverAlertsEnabled, long updatedAt, int syncStatus) {
            this(localId, cloudId, name, email, passwordHash, emergencyContact,
                    bloodGroup, allergies, chronicConditions, caregiverAlertsEnabled,
                    0, "", 0, 0, updatedAt, syncStatus);
        }

        public UserRecord(int localId, String cloudId, String name, String email,
                          String passwordHash, String emergencyContact,
                          String bloodGroup, String allergies, String chronicConditions,
                          boolean caregiverAlertsEnabled, int age, String gender,
                          long updatedAt, int syncStatus) {
            this(localId, cloudId, name, email, passwordHash, emergencyContact,
                    bloodGroup, allergies, chronicConditions, caregiverAlertsEnabled,
                    age, gender, 0, 0, updatedAt, syncStatus);
        }

        public UserRecord(int localId, String cloudId, String name, String email,
                          String passwordHash, String emergencyContact,
                          String bloodGroup, String allergies, String chronicConditions,
                          boolean caregiverAlertsEnabled, int age, String gender,
                          int heightFt, int heightIn, long updatedAt, int syncStatus) {
            this.localId = localId;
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
            this.syncStatus = syncStatus;
        }
    }

    public static class MedicineRecord {
        public final int localId;
        public final String cloudId;
        public final int localUserId;
        public final String userCloudId;
        public final String medName;
        public final String dosage;
        public final String timing;
        public final String frequency;
        public final int daysLeft;
        public final String status;
        public final String mealTiming;
        public final String morningTime;
        public final String afternoonTime;
        public final String nightTime;
        public final String lastTakenDate;
        public final long updatedAt;
        public final int syncStatus;

        public MedicineRecord(int localId, String cloudId, int localUserId, String userCloudId,
                              String medName, String dosage, String timing, String frequency,
                              int daysLeft, String status, String mealTiming,
                              String morningTime, String afternoonTime, String nightTime,
                              String lastTakenDate, long updatedAt, int syncStatus) {
            this.localId = localId;
            this.cloudId = cloudId;
            this.localUserId = localUserId;
            this.userCloudId = userCloudId;
            this.medName = medName;
            this.dosage = dosage;
            this.timing = timing;
            this.frequency = frequency;
            this.daysLeft = daysLeft;
            this.status = status;
            this.mealTiming = mealTiming != null && !mealTiming.isEmpty() ? mealTiming : "Anytime";
            this.morningTime = morningTime != null ? morningTime : "";
            this.afternoonTime = afternoonTime != null ? afternoonTime : "";
            this.nightTime = nightTime != null ? nightTime : "";
            this.lastTakenDate = lastTakenDate != null ? lastTakenDate : "";
            this.updatedAt = updatedAt;
            this.syncStatus = syncStatus;
        }
    }

    public static class PrescriptionRecord {
        public final int localId;
        public final String cloudId;
        public final int localUserId;
        public final String userCloudId;
        public final String doctorName;
        public final String diagnosis;
        public final String date;
        public final String details;
        public final String imageUri;
        public final String imageBase64;
        public final long updatedAt;
        public final int syncStatus;

        public PrescriptionRecord(int localId, String cloudId, int localUserId, String userCloudId,
                                  String doctorName, String diagnosis, String date, String details,
                                  String imageUri, String imageBase64, long updatedAt, int syncStatus) {
            this.localId = localId;
            this.cloudId = cloudId;
            this.localUserId = localUserId;
            this.userCloudId = userCloudId;
            this.doctorName = doctorName;
            this.diagnosis = diagnosis;
            this.date = date;
            this.details = details;
            this.imageUri = imageUri;
            this.imageBase64 = imageBase64;
            this.updatedAt = updatedAt;
            this.syncStatus = syncStatus;
        }
    }

    public static class DoseLogRecord {
        public final int localId;
        public final String cloudId;
        public final int localUserId;
        public final String userCloudId;
        public final String medCloudId;
        public final String medName;
        public final String dosage;
        public final String logDate;
        public final String slot;
        public final String status;
        public final long loggedAt;
        public final long updatedAt;
        public final int syncStatus;

        public DoseLogRecord(int localId, String cloudId, int localUserId, String userCloudId,
                             String medCloudId, String medName, String dosage, String logDate,
                             String slot, String status, long loggedAt, long updatedAt, int syncStatus) {
            this.localId = localId;
            this.cloudId = cloudId;
            this.localUserId = localUserId;
            this.userCloudId = userCloudId;
            this.medCloudId = medCloudId;
            this.medName = medName;
            this.dosage = dosage;
            this.logDate = logDate;
            this.slot = slot;
            this.status = status;
            this.loggedAt = loggedAt;
            this.updatedAt = updatedAt;
            this.syncStatus = syncStatus;
        }
    }

    public static class VitalRecord {
        public final int localId;
        public final String cloudId;
        public final int localUserId;
        public final String userCloudId;
        public final String vitalType;
        public final double valuePrimary;
        public final double valueSecondary;
        public final String unit;
        public final String statusLabel;
        public final String notes;
        public final long recordedAt;
        public final long updatedAt;
        public final int syncStatus;

        public VitalRecord(int localId, String cloudId, int localUserId, String userCloudId,
                           String vitalType, double valuePrimary, double valueSecondary,
                           String unit, String statusLabel, String notes,
                           long recordedAt, long updatedAt, int syncStatus) {
            this.localId = localId;
            this.cloudId = cloudId;
            this.localUserId = localUserId;
            this.userCloudId = userCloudId;
            this.vitalType = vitalType;
            this.valuePrimary = valuePrimary;
            this.valueSecondary = valueSecondary;
            this.unit = unit;
            this.statusLabel = statusLabel;
            this.notes = notes != null ? notes : "";
            this.recordedAt = recordedAt;
            this.updatedAt = updatedAt;
            this.syncStatus = syncStatus;
        }
    }

    public static class AppointmentRecord {
        public final int localId;
        public final String cloudId;
        public final int localUserId;
        public final String userCloudId;
        public final String doctorName;
        public final String hospital;
        public final String specialty;
        public final long appointmentTime;
        public final String notes;
        public final String status;
        public final long updatedAt;
        public final int syncStatus;

        public AppointmentRecord(int localId, String cloudId, int localUserId, String userCloudId,
                                 String doctorName, String hospital, String specialty,
                                 long appointmentTime, String notes, String status,
                                 long updatedAt, int syncStatus) {
            this.localId = localId;
            this.cloudId = cloudId;
            this.localUserId = localUserId;
            this.userCloudId = userCloudId;
            this.doctorName = doctorName;
            this.hospital = hospital != null ? hospital : "";
            this.specialty = specialty != null ? specialty : "";
            this.appointmentTime = appointmentTime;
            this.notes = notes != null ? notes : "";
            this.status = status != null ? status : "Upcoming";
            this.updatedAt = updatedAt;
            this.syncStatus = syncStatus;
        }
    }

    public static class WaterLogRecord {
        public final int localId;
        public final String cloudId;
        public final int localUserId;
        public final String userCloudId;
        public final String logDate;
        public final int glasses;
        public final int goal;
        public final long updatedAt;
        public final int syncStatus;

        public WaterLogRecord(int localId, String cloudId, int localUserId, String userCloudId,
                              String logDate, int glasses, int goal, long updatedAt, int syncStatus) {
            this.localId = localId;
            this.cloudId = cloudId;
            this.localUserId = localUserId;
            this.userCloudId = userCloudId;
            this.logDate = logDate;
            this.glasses = glasses;
            this.goal = goal;
            this.updatedAt = updatedAt;
            this.syncStatus = syncStatus;
        }
    }

    public static class AiChatMessageRecord {
        public final int localId;
        public final String cloudId;
        public final int localUserId;
        public final String userCloudId;
        public final String role;
        public final String messageText;
        public final boolean isCloudAi;
        public final String imageUri;
        public final String imageBase64;
        public final long createdAt;
        public final long updatedAt;
        public final int syncStatus;

        public AiChatMessageRecord(int localId, String cloudId, int localUserId, String userCloudId,
                                   String role, String messageText, boolean isCloudAi,
                                   String imageUri, String imageBase64,
                                   long createdAt, long updatedAt, int syncStatus) {
            this.localId = localId;
            this.cloudId = cloudId;
            this.localUserId = localUserId;
            this.userCloudId = userCloudId;
            this.role = role != null ? role : "user";
            this.messageText = messageText != null ? messageText : "";
            this.isCloudAi = isCloudAi;
            this.imageUri = imageUri != null ? imageUri : "";
            this.imageBase64 = imageBase64 != null ? imageBase64 : "";
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
            this.syncStatus = syncStatus;
        }
    }

    public static class AiConversationSummaryRecord {
        public final int localId;
        public final String cloudId;
        public final int localUserId;
        public final String userCloudId;
        public final String rollingSummary;
        public final String pinnedFactsJson;
        public final int turnCount;
        public final long updatedAt;
        public final int syncStatus;

        public AiConversationSummaryRecord(int localId, String cloudId, int localUserId,
                                           String userCloudId, String rollingSummary,
                                           String pinnedFactsJson, int turnCount,
                                           long updatedAt, int syncStatus) {
            this.localId = localId;
            this.cloudId = cloudId;
            this.localUserId = localUserId;
            this.userCloudId = userCloudId;
            this.rollingSummary = rollingSummary != null ? rollingSummary : "";
            this.pinnedFactsJson = (pinnedFactsJson != null && !pinnedFactsJson.trim().isEmpty())
                    ? pinnedFactsJson : "[]";
            this.turnCount = Math.max(0, turnCount);
            this.updatedAt = updatedAt;
            this.syncStatus = syncStatus;
        }
    }

    public static class MedicineMergeResult {
        public final List<MedicineRecord> activeToSchedule = new ArrayList<>();
        public final List<Integer> deletedLocalIds = new ArrayList<>();
    }

    public static class AppointmentMergeResult {
        public final List<AppointmentRecord> upcomingToSchedule = new ArrayList<>();
        public final List<Integer> cancelledOrDeletedIds = new ArrayList<>();
    }

    // ========================= USER CRUD =========================

    public synchronized int upsertUserFromCloud(String cloudId, String name, String email,
                                                String passwordHash, String emergencyContact,
                                                String bloodGroup, String allergies,
                                                String chronicConditions, boolean caregiverAlertsEnabled,
                                                long updatedAt) {
        return upsertUserFromCloud(cloudId, name, email, passwordHash, emergencyContact,
                bloodGroup, allergies, chronicConditions, caregiverAlertsEnabled, 0, "", updatedAt);
    }

    public synchronized int upsertUserFromCloud(String cloudId, String name, String email,
                                                String passwordHash, String emergencyContact,
                                                String bloodGroup, String allergies,
                                                String chronicConditions, boolean caregiverAlertsEnabled,
                                                int age, String gender, long updatedAt) {
        return upsertUserFromCloud(cloudId, name, email, passwordHash, emergencyContact,
                bloodGroup, allergies, chronicConditions, caregiverAlertsEnabled,
                age, gender, 0, 0, updatedAt);
    }

    public synchronized int upsertUserFromCloud(String cloudId, String name, String email,
                                                String passwordHash, String emergencyContact,
                                                String bloodGroup, String allergies,
                                                String chronicConditions, boolean caregiverAlertsEnabled,
                                                int age, String gender, int heightFt, int heightIn,
                                                long updatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        String normEmail = normalizeEmail(email);

        int existingId = -1;
        Cursor cursor = db.rawQuery(
                "SELECT " + COL_USER_ID + " FROM " + TABLE_USERS
                        + " WHERE " + COL_CLOUD_ID + "=? OR LOWER(" + COL_USER_EMAIL + ")=?",
                new String[]{cloudId, normEmail});
        if (cursor.moveToFirst()) {
            existingId = cursor.getInt(0);
        }
        cursor.close();

        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, cloudId);
        values.put(COL_USER_NAME, name);
        values.put(COL_USER_EMAIL, normEmail);
        values.put(COL_USER_PASSWORD, passwordHash);
        values.put(COL_USER_EMERGENCY, emergencyContact != null ? emergencyContact : "");
        values.put(COL_USER_BLOOD_GROUP, bloodGroup != null ? bloodGroup : "");
        values.put(COL_USER_ALLERGIES, allergies != null ? allergies : "");
        values.put(COL_USER_CONDITIONS, chronicConditions != null ? chronicConditions : "");
        values.put(COL_USER_CAREGIVER_ALERT, caregiverAlertsEnabled ? 1 : 0);
        values.put(COL_USER_AGE, Math.max(0, age));
        values.put(COL_USER_GENDER, gender != null ? gender : "");
        values.put(COL_USER_HEIGHT_FT, Math.max(0, heightFt));
        values.put(COL_USER_HEIGHT_IN, Math.max(0, Math.min(11, heightIn)));
        values.put(COL_UPDATED_AT, updatedAt);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

        if (existingId != -1) {
            db.update(TABLE_USERS, values, COL_USER_ID + "=?", new String[]{String.valueOf(existingId)});
            return existingId;
        } else {
            return (int) db.insert(TABLE_USERS, null, values);
        }
    }

    public synchronized int upsertUserFromCloud(String cloudId, String name, String email,
                                                String passwordHash, String emergencyContact, long updatedAt) {
        return upsertUserFromCloud(cloudId, name, email, passwordHash, emergencyContact,
                "", "", "", false, updatedAt);
    }

    public boolean isEmailExists(String email) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT " + COL_USER_ID + " FROM " + TABLE_USERS
                + " WHERE LOWER(" + COL_USER_EMAIL + ")=?", new String[]{normalizeEmail(email)});
        boolean exists = cursor.getCount() > 0;
        cursor.close();
        return exists;
    }

    public Cursor getUserById(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        return db.rawQuery("SELECT * FROM " + TABLE_USERS
                + " WHERE " + COL_USER_ID + "=?", new String[]{String.valueOf(userId)});
    }

    public String getUserCloudId(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT " + COL_CLOUD_ID + " FROM " + TABLE_USERS
                + " WHERE " + COL_USER_ID + "=?", new String[]{String.valueOf(userId)});
        String cloudId = null;
        if (cursor.moveToFirst()) cloudId = cursor.getString(0);
        cursor.close();
        return cloudId;
    }

    public UserRecord getUserRecord(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_USERS
                + " WHERE " + COL_USER_ID + "=?", new String[]{String.valueOf(userId)});
        UserRecord record = null;
        if (cursor.moveToFirst()) {
            record = new UserRecord(
                    cursor.getInt(cursor.getColumnIndexOrThrow(COL_USER_ID)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_CLOUD_ID)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_NAME)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_EMAIL)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_PASSWORD)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_EMERGENCY)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_BLOOD_GROUP)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_ALLERGIES)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_CONDITIONS)),
                    cursor.getInt(cursor.getColumnIndexOrThrow(COL_USER_CAREGIVER_ALERT)) == 1,
                    cursor.getInt(cursor.getColumnIndexOrThrow(COL_USER_AGE)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_GENDER)),
                    getIntOrZero(cursor, COL_USER_HEIGHT_FT),
                    getIntOrZero(cursor, COL_USER_HEIGHT_IN),
                    cursor.getLong(cursor.getColumnIndexOrThrow(COL_UPDATED_AT)),
                    cursor.getInt(cursor.getColumnIndexOrThrow(COL_SYNC_STATUS))
            );
        }
        cursor.close();
        return record;
    }

    private static int getIntOrZero(Cursor c, String colName) {
        int idx = c.getColumnIndex(colName);
        return (idx >= 0 && !c.isNull(idx)) ? c.getInt(idx) : 0;
    }

    public synchronized int updateUser(int userId, String name, String email, String emergencyContact) {
        UserRecord existing = getUserRecord(userId);
        return updateUserMedicalProfile(
                userId, name, email, emergencyContact,
                existing != null ? existing.bloodGroup : "",
                existing != null ? existing.allergies : "",
                existing != null ? existing.chronicConditions : "",
                existing != null && existing.caregiverAlertsEnabled,
                existing != null ? existing.age : 0,
                existing != null ? existing.gender : ""
        );
    }

    public synchronized int updateUserMedicalProfile(int userId, String name, String email,
                                                     String emergencyContact, String bloodGroup,
                                                     String allergies, String chronicConditions,
                                                     boolean caregiverAlertsEnabled) {
        UserRecord existing = getUserRecord(userId);
        return updateUserMedicalProfile(
                userId, name, email, emergencyContact, bloodGroup, allergies, chronicConditions,
                caregiverAlertsEnabled,
                existing != null ? existing.age : 0,
                existing != null ? existing.gender : ""
        );
    }

    public synchronized int updateUserMedicalProfile(int userId, String name, String email,
                                                     String emergencyContact, String bloodGroup,
                                                     String allergies, String chronicConditions,
                                                     boolean caregiverAlertsEnabled,
                                                     int age, String gender) {
        UserRecord existing = getUserRecord(userId);
        return updateUserMedicalProfile(
                userId, name, email, emergencyContact, bloodGroup, allergies, chronicConditions,
                caregiverAlertsEnabled, age, gender,
                existing != null ? existing.heightFt : 0,
                existing != null ? existing.heightIn : 0
        );
    }

    public synchronized int updateUserMedicalProfile(int userId, String name, String email,
                                                     String emergencyContact, String bloodGroup,
                                                     String allergies, String chronicConditions,
                                                     boolean caregiverAlertsEnabled,
                                                     int age, String gender,
                                                     int heightFt, int heightIn) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_USER_NAME, name);
        values.put(COL_USER_EMAIL, normalizeEmail(email));
        values.put(COL_USER_EMERGENCY, emergencyContact != null ? emergencyContact : "");
        values.put(COL_USER_BLOOD_GROUP, bloodGroup != null ? bloodGroup : "");
        values.put(COL_USER_ALLERGIES, allergies != null ? allergies : "");
        values.put(COL_USER_CONDITIONS, chronicConditions != null ? chronicConditions : "");
        values.put(COL_USER_CAREGIVER_ALERT, caregiverAlertsEnabled ? 1 : 0);
        values.put(COL_USER_AGE, Math.max(0, age));
        values.put(COL_USER_GENDER, gender != null ? gender : "");
        values.put(COL_USER_HEIGHT_FT, Math.max(0, heightFt));
        values.put(COL_USER_HEIGHT_IN, Math.max(0, Math.min(11, heightIn)));
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.update(TABLE_USERS, values, COL_USER_ID + "=?",
                new String[]{String.valueOf(userId)});
    }

    public synchronized int updateUserBasicDemographics(int userId, String name, int age, String gender) {
        UserRecord existing = getUserRecord(userId);
        if (existing == null) return 0;
        String finalName = (name != null && !name.trim().isEmpty()) ? name.trim() : existing.name;
        return updateUserMedicalProfile(
                userId, finalName, existing.email, existing.emergencyContact,
                existing.bloodGroup, existing.allergies, existing.chronicConditions,
                existing.caregiverAlertsEnabled, age, gender, existing.heightFt, existing.heightIn
        );
    }

    public synchronized int updateUserBasicDemographics(int userId, String name, int age,
                                                        String gender, int heightFt, int heightIn) {
        UserRecord existing = getUserRecord(userId);
        if (existing == null) return 0;
        String finalName = (name != null && !name.trim().isEmpty()) ? name.trim() : existing.name;
        return updateUserMedicalProfile(
                userId, finalName, existing.email, existing.emergencyContact,
                existing.bloodGroup, existing.allergies, existing.chronicConditions,
                existing.caregiverAlertsEnabled, age, gender, heightFt, heightIn
        );
    }

    public synchronized int updateCaregiverAlertPreference(int userId, boolean enabled) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_USER_CAREGIVER_ALERT, enabled ? 1 : 0);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.update(TABLE_USERS, values, COL_USER_ID + "=?",
                new String[]{String.valueOf(userId)});
    }

    public synchronized boolean restoreUserRecord(UserRecord snapshot) {
        if (snapshot == null || snapshot.localId <= 0) return false;
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_USER_NAME, snapshot.name);
        values.put(COL_USER_EMAIL, snapshot.email);
        values.put(COL_USER_EMERGENCY, snapshot.emergencyContact);
        values.put(COL_USER_BLOOD_GROUP, snapshot.bloodGroup);
        values.put(COL_USER_ALLERGIES, snapshot.allergies);
        values.put(COL_USER_CONDITIONS, snapshot.chronicConditions);
        values.put(COL_USER_CAREGIVER_ALERT, snapshot.caregiverAlertsEnabled ? 1 : 0);
        values.put(COL_USER_AGE, snapshot.age);
        values.put(COL_USER_GENDER, snapshot.gender);
        values.put(COL_USER_HEIGHT_FT, snapshot.heightFt);
        values.put(COL_USER_HEIGHT_IN, snapshot.heightIn);
        values.put(COL_UPDATED_AT, snapshot.updatedAt);
        values.put(COL_SYNC_STATUS, snapshot.syncStatus);
        return db.update(TABLE_USERS, values, COL_USER_ID + "=?",
                new String[]{String.valueOf(snapshot.localId)}) > 0;
    }

    public synchronized void updateUserPasswordHashSynced(int userId, String newPasswordHash, long updatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_USER_PASSWORD, newPasswordHash);
        values.put(COL_UPDATED_AT, updatedAt);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_USERS, values, COL_USER_ID + "=?", new String[]{String.valueOf(userId)});
    }

    public synchronized void markUserSynced(int userId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_USERS, values,
                COL_USER_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{String.valueOf(userId), String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void mergeCloudUserProfile(int userId, BsonDoc cloudUser) {
        if (cloudUser == null) return;
        UserRecord local = getUserRecord(userId);
        if (local == null) return;

        long cloudUpdatedAt = cloudUser.getLong("updated_at", 0L);
        if (local.syncStatus == SYNC_STATUS_SYNCED || cloudUpdatedAt >= local.updatedAt) {
            SQLiteDatabase db = this.getWritableDatabase();
            ContentValues values = new ContentValues();
            values.put(COL_USER_NAME, cloudUser.getString("name", local.name));
            values.put(COL_USER_EMAIL, normalizeEmail(cloudUser.getString("email", local.email)));
            String cloudHash = cloudUser.getString("password_hash");
            if (cloudHash != null && !cloudHash.isEmpty()) {
                values.put(COL_USER_PASSWORD, cloudHash);
            }
            values.put(COL_USER_EMERGENCY, cloudUser.getString("emergency_contact", ""));
            values.put(COL_USER_BLOOD_GROUP, cloudUser.getString("blood_group", ""));
            values.put(COL_USER_ALLERGIES, cloudUser.getString("allergies", ""));
            values.put(COL_USER_CONDITIONS, cloudUser.getString("chronic_conditions", ""));
            values.put(COL_USER_CAREGIVER_ALERT, cloudUser.getBoolean("caregiver_alerts_enabled", false) ? 1 : 0);
            values.put(COL_USER_AGE, cloudUser.getInt("age", 0));
            values.put(COL_USER_GENDER, cloudUser.getString("gender", ""));
            values.put(COL_USER_HEIGHT_FT, cloudUser.getInt("height_ft", 0));
            values.put(COL_USER_HEIGHT_IN, cloudUser.getInt("height_in", 0));
            values.put(COL_UPDATED_AT, cloudUpdatedAt);
            values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
            db.update(TABLE_USERS, values, COL_USER_ID + "=?", new String[]{String.valueOf(userId)});
        }
    }

    public String getEmergencyContact(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT " + COL_USER_EMERGENCY + " FROM " + TABLE_USERS
                + " WHERE " + COL_USER_ID + "=?", new String[]{String.valueOf(userId)});
        String contact = null;
        if (cursor.moveToFirst()) contact = cursor.getString(0);
        cursor.close();
        return contact;
    }

    // ========================= MEDICINE CRUD =========================

    public synchronized long insertMedicine(int userId, String medName, String dosage,
                                            String timing, String frequency, int daysLeft) {
        return insertMedicine(userId, medName, dosage, timing, frequency, daysLeft,
                "Anytime", "", "", "");
    }

    public synchronized long insertMedicine(int userId, String medName, String dosage,
                                            String timing, String frequency, int daysLeft,
                                            String mealTiming, String morningTime,
                                            String afternoonTime, String nightTime) {
        SQLiteDatabase db = this.getWritableDatabase();
        String userCloudId = getUserCloudId(userId);
        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, UUID.randomUUID().toString());
        values.put(COL_MED_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_MED_NAME, medName);
        values.put(COL_MED_DOSAGE, dosage);
        values.put(COL_MED_TIMING, timing);
        values.put(COL_MED_FREQUENCY, frequency);
        values.put(COL_MED_DAYS_LEFT, daysLeft);
        values.put(COL_MED_STATUS, "Pending");
        values.put(COL_MED_MEAL_TIMING, mealTiming != null && !mealTiming.isEmpty() ? mealTiming : "Anytime");
        values.put(COL_MED_MORNING_TIME, morningTime != null ? morningTime : "");
        values.put(COL_MED_AFTERNOON_TIME, afternoonTime != null ? afternoonTime : "");
        values.put(COL_MED_NIGHT_TIME, nightTime != null ? nightTime : "");
        values.put(COL_MED_LAST_TAKEN_DATE, "");
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.insert(TABLE_MEDICINES, null, values);
    }

    public synchronized int updateMedicine(int medId, String medName, String dosage,
                                           String timing, String frequency, int daysLeft,
                                           String mealTiming, String morningTime,
                                           String afternoonTime, String nightTime) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_MED_NAME, medName);
        values.put(COL_MED_DOSAGE, dosage);
        values.put(COL_MED_TIMING, timing);
        values.put(COL_MED_FREQUENCY, frequency);
        values.put(COL_MED_DAYS_LEFT, daysLeft);
        values.put(COL_MED_MEAL_TIMING, mealTiming != null && !mealTiming.isEmpty() ? mealTiming : "Anytime");
        values.put(COL_MED_MORNING_TIME, morningTime != null ? morningTime : "");
        values.put(COL_MED_AFTERNOON_TIME, afternoonTime != null ? afternoonTime : "");
        values.put(COL_MED_NIGHT_TIME, nightTime != null ? nightTime : "");
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.update(TABLE_MEDICINES, values, COL_MED_ID + "=?",
                new String[]{String.valueOf(medId)});
    }

    public Cursor getMedicinesByUser(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        return db.rawQuery("SELECT * FROM " + TABLE_MEDICINES
                        + " WHERE " + COL_MED_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?"
                        + " ORDER BY " + COL_UPDATED_AT + " DESC, " + COL_MED_ID + " DESC",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE)});
    }

    public List<MedicineRecord> getMedicineRecordsByUser(int userId) {
        List<MedicineRecord> list = new ArrayList<>();
        Cursor cursor = getMedicinesByUser(userId);
        while (cursor.moveToNext()) {
            list.add(readMedicineRecord(cursor));
        }
        cursor.close();
        return list;
    }

    public MedicineRecord getMedicineRecordById(int medId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_MEDICINES
                + " WHERE " + COL_MED_ID + "=?", new String[]{String.valueOf(medId)});
        MedicineRecord rec = null;
        if (cursor.moveToFirst()) {
            rec = readMedicineRecord(cursor);
        }
        cursor.close();
        return rec;
    }

    public List<String[]> getMedicineListByUser(int userId) {
        List<String[]> medicines = new ArrayList<>();
        for (MedicineRecord rec : getMedicineRecordsByUser(userId)) {
            medicines.add(new String[]{
                    String.valueOf(rec.localId),
                    rec.medName,
                    rec.dosage,
                    rec.timing,
                    rec.frequency,
                    String.valueOf(rec.daysLeft),
                    rec.status,
                    rec.mealTiming
            });
        }
        return medicines;
    }

    /**
     * Automatically resets any medicine marked "Taken" on a previous calendar day back to "Pending".
     */
    public synchronized int performDailyResetIfNeeded(int userId) {
        String today = getTodayDateString();
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_MED_STATUS, "Pending");
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.update(TABLE_MEDICINES, values,
                COL_MED_USER_ID + "=? AND " + COL_MED_STATUS + "='Taken' AND "
                        + COL_SYNC_STATUS + "!=? AND ("
                        + COL_MED_LAST_TAKEN_DATE + " IS NULL OR "
                        + COL_MED_LAST_TAKEN_DATE + "='' OR "
                        + COL_MED_LAST_TAKEN_DATE + "!=?)",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE), today});
    }

    /**
     * Marks a medicine as Taken, decrements days_left once per day, records a dose_logs entry,
     * and returns the updated MedicineRecord (for refill alert check).
     */
    public synchronized MedicineRecord markMedicineTaken(int medId, String slot) {
        MedicineRecord existing = getMedicineRecordById(medId);
        if (existing == null) return null;

        String today = getTodayDateString();
        int newDaysLeft = existing.daysLeft;
        boolean firstTimeToday = !today.equals(existing.lastTakenDate);
        if (firstTimeToday && newDaysLeft > 0) {
            newDaysLeft = newDaysLeft - 1;
        }

        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_MED_STATUS, "Taken");
        values.put(COL_MED_DAYS_LEFT, newDaysLeft);
        values.put(COL_MED_LAST_TAKEN_DATE, today);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        db.update(TABLE_MEDICINES, values, COL_MED_ID + "=?", new String[]{String.valueOf(medId)});

        logDoseEvent(existing.localUserId, existing.cloudId, existing.medName,
                existing.dosage, slot != null && !slot.isEmpty() ? slot : "Daily", "Taken");

        return getMedicineRecordById(medId);
    }

    public synchronized int updateMedicineStatus(int medId, String status) {
        if ("Taken".equalsIgnoreCase(status)) {
            return markMedicineTaken(medId, "Daily") != null ? 1 : 0;
        }
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_MED_STATUS, status);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.update(TABLE_MEDICINES, values, COL_MED_ID + "=?",
                new String[]{String.valueOf(medId)});
    }

    public synchronized int deleteMedicine(int medId) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_DELETE);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        return db.update(TABLE_MEDICINES, values, COL_MED_ID + "=?",
                new String[]{String.valueOf(medId)});
    }

    public synchronized boolean restoreMedicineRecord(MedicineRecord snapshot) {
        if (snapshot == null || snapshot.localId <= 0) return false;
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_MED_NAME, snapshot.medName);
        values.put(COL_MED_DOSAGE, snapshot.dosage);
        values.put(COL_MED_TIMING, snapshot.timing);
        values.put(COL_MED_FREQUENCY, snapshot.frequency);
        values.put(COL_MED_DAYS_LEFT, snapshot.daysLeft);
        values.put(COL_MED_STATUS, snapshot.status);
        values.put(COL_MED_MEAL_TIMING, snapshot.mealTiming);
        values.put(COL_MED_MORNING_TIME, snapshot.morningTime);
        values.put(COL_MED_AFTERNOON_TIME, snapshot.afternoonTime);
        values.put(COL_MED_NIGHT_TIME, snapshot.nightTime);
        values.put(COL_MED_LAST_TAKEN_DATE, snapshot.lastTakenDate);
        values.put(COL_UPDATED_AT, snapshot.updatedAt);
        values.put(COL_SYNC_STATUS, snapshot.syncStatus);
        return db.update(TABLE_MEDICINES, values, COL_MED_ID + "=?",
                new String[]{String.valueOf(snapshot.localId)}) > 0;
    }

    public synchronized int hardDeleteMedicineById(int medId) {
        SQLiteDatabase db = this.getWritableDatabase();
        return db.delete(TABLE_MEDICINES, COL_MED_ID + "=?", new String[]{String.valueOf(medId)});
    }

    public int getTotalMedicineCount(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT COUNT(*) FROM " + TABLE_MEDICINES
                        + " WHERE " + COL_MED_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE)});
        int count = cursor.moveToFirst() ? cursor.getInt(0) : 0;
        cursor.close();
        return count;
    }

    public int getTakenMedicineCount(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT COUNT(*) FROM " + TABLE_MEDICINES
                        + " WHERE " + COL_MED_USER_ID + "=? AND " + COL_MED_STATUS + "='Taken'"
                        + " AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE)});
        int count = cursor.moveToFirst() ? cursor.getInt(0) : 0;
        cursor.close();
        return count;
    }

    public List<MedicineRecord> getPendingMedicines(int userId) {
        List<MedicineRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_MEDICINES
                        + " WHERE " + COL_MED_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_SYNCED)});
        while (cursor.moveToNext()) list.add(readMedicineRecord(cursor));
        cursor.close();
        return list;
    }

    public synchronized void markMedicineSynced(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_MEDICINES, values,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void hardDeleteMedicineByCloudId(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.delete(TABLE_MEDICINES,
                COL_CLOUD_ID + "=? AND " + COL_SYNC_STATUS + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(SYNC_STATUS_PENDING_DELETE), String.valueOf(expectedUpdatedAt)});
    }

    public synchronized MedicineMergeResult mergeCloudMedicines(int userId, String userCloudId,
                                                                List<BsonDoc> cloudDocs) {
        MedicineMergeResult result = new MedicineMergeResult();
        SQLiteDatabase db = this.getWritableDatabase();
        db.beginTransaction();
        try {
            Map<String, MedicineRecord> localByCloudId = new HashMap<>();
            Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_MEDICINES
                    + " WHERE " + COL_MED_USER_ID + "=?", new String[]{String.valueOf(userId)});
            while (cursor.moveToNext()) {
                MedicineRecord rec = readMedicineRecord(cursor);
                if (rec.cloudId != null) localByCloudId.put(rec.cloudId, rec);
            }
            cursor.close();

            Set<String> seenCloudIds = new HashSet<>();
            for (BsonDoc doc : cloudDocs) {
                String cloudId = doc.getString("_id");
                if (cloudId == null || cloudId.isEmpty()) continue;
                seenCloudIds.add(cloudId);

                String medName = doc.getString("med_name", "");
                String dosage = doc.getString("dosage", "");
                String timing = doc.getString("timing", "");
                String frequency = doc.getString("frequency", "");
                int daysLeft = doc.getInt("days_left", 0);
                String status = doc.getString("status", "Pending");
                String mealTiming = doc.getString("meal_timing", "Anytime");
                String morningTime = doc.getString("morning_time", "");
                String afternoonTime = doc.getString("afternoon_time", "");
                String nightTime = doc.getString("night_time", "");
                String lastTakenDate = doc.getString("last_taken_date", "");
                long cloudUpdatedAt = doc.getLong("updated_at", 0L);

                MedicineRecord local = localByCloudId.get(cloudId);
                ContentValues values = new ContentValues();
                values.put(COL_CLOUD_ID, cloudId);
                values.put(COL_MED_USER_ID, userId);
                values.put(COL_USER_CLOUD_ID, userCloudId);
                values.put(COL_MED_NAME, medName);
                values.put(COL_MED_DOSAGE, dosage);
                values.put(COL_MED_TIMING, timing);
                values.put(COL_MED_FREQUENCY, frequency);
                values.put(COL_MED_DAYS_LEFT, daysLeft);
                values.put(COL_MED_STATUS, status);
                values.put(COL_MED_MEAL_TIMING, mealTiming);
                values.put(COL_MED_MORNING_TIME, morningTime);
                values.put(COL_MED_AFTERNOON_TIME, afternoonTime);
                values.put(COL_MED_NIGHT_TIME, nightTime);
                values.put(COL_MED_LAST_TAKEN_DATE, lastTakenDate);
                values.put(COL_UPDATED_AT, cloudUpdatedAt);
                values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

                if (local == null) {
                    long insertedId = db.insert(TABLE_MEDICINES, null, values);
                    if (insertedId != -1 && !"Taken".equalsIgnoreCase(status) && daysLeft > 0) {
                        result.activeToSchedule.add(new MedicineRecord(
                                (int) insertedId, cloudId, userId, userCloudId,
                                medName, dosage, timing, frequency, daysLeft, status,
                                mealTiming, morningTime, afternoonTime, nightTime, lastTakenDate,
                                cloudUpdatedAt, SYNC_STATUS_SYNCED));
                    }
                } else if (local.syncStatus == SYNC_STATUS_SYNCED || cloudUpdatedAt >= local.updatedAt) {
                    db.update(TABLE_MEDICINES, values, COL_MED_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                    if (!"Taken".equalsIgnoreCase(status) && daysLeft > 0) {
                        result.activeToSchedule.add(new MedicineRecord(
                                local.localId, cloudId, userId, userCloudId,
                                medName, dosage, timing, frequency, daysLeft, status,
                                mealTiming, morningTime, afternoonTime, nightTime, lastTakenDate,
                                cloudUpdatedAt, SYNC_STATUS_SYNCED));
                    } else {
                        result.deletedLocalIds.add(local.localId);
                    }
                }
            }

            for (MedicineRecord local : localByCloudId.values()) {
                if (local.syncStatus == SYNC_STATUS_SYNCED && !seenCloudIds.contains(local.cloudId)) {
                    db.delete(TABLE_MEDICINES, COL_MED_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                    result.deletedLocalIds.add(local.localId);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return result;
    }

    private MedicineRecord readMedicineRecord(Cursor cursor) {
        return new MedicineRecord(
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_MED_ID)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_CLOUD_ID)),
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_MED_USER_ID)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_CLOUD_ID)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_NAME)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_DOSAGE)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_TIMING)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_FREQUENCY)),
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_MED_DAYS_LEFT)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_STATUS)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_MEAL_TIMING)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_MORNING_TIME)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_AFTERNOON_TIME)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_NIGHT_TIME)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_MED_LAST_TAKEN_DATE)),
                cursor.getLong(cursor.getColumnIndexOrThrow(COL_UPDATED_AT)),
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_SYNC_STATUS))
        );
    }

    // ========================= PRESCRIPTION CRUD =========================

    public synchronized long insertPrescription(int userId, String doctorName, String diagnosis,
                                                String date, String details, String imageUri) {
        return insertPrescription(userId, doctorName, diagnosis, date, details, imageUri, null);
    }

    public synchronized long insertPrescription(int userId, String doctorName, String diagnosis,
                                                String date, String details, String imageUri,
                                                String imageBase64) {
        SQLiteDatabase db = this.getWritableDatabase();
        String userCloudId = getUserCloudId(userId);
        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, UUID.randomUUID().toString());
        values.put(COL_RX_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_RX_DOCTOR, doctorName);
        values.put(COL_RX_DIAGNOSIS, diagnosis);
        values.put(COL_RX_DATE, date);
        values.put(COL_RX_DETAILS, details);
        values.put(COL_RX_IMAGE_URI, imageUri);
        values.put(COL_RX_IMAGE_BASE64, imageBase64);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.insert(TABLE_PRESCRIPTIONS, null, values);
    }

    public Cursor getPrescriptionsByUser(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        return db.rawQuery("SELECT * FROM " + TABLE_PRESCRIPTIONS
                        + " WHERE " + COL_RX_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?"
                        + " ORDER BY " + COL_UPDATED_AT + " DESC, " + COL_RX_ID + " DESC",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE)});
    }

    public List<String[]> getPrescriptionListByUser(int userId) {
        List<String[]> prescriptions = new ArrayList<>();
        Cursor cursor = getPrescriptionsByUser(userId);
        while (cursor.moveToNext()) {
            prescriptions.add(new String[]{
                    String.valueOf(cursor.getInt(cursor.getColumnIndexOrThrow(COL_RX_ID))),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_DOCTOR)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_DIAGNOSIS)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_DATE)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_DETAILS)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_IMAGE_URI)),
                    cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_IMAGE_BASE64))
            });
        }
        cursor.close();
        return prescriptions;
    }

    public synchronized int deletePrescription(int rxId) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_DELETE);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        return db.update(TABLE_PRESCRIPTIONS, values, COL_RX_ID + "=?",
                new String[]{String.valueOf(rxId)});
    }

    public PrescriptionRecord getPrescriptionRecordById(int rxId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor c = db.rawQuery("SELECT * FROM " + TABLE_PRESCRIPTIONS
                + " WHERE " + COL_RX_ID + "=?", new String[]{String.valueOf(rxId)});
        PrescriptionRecord rec = c.moveToFirst() ? readPrescriptionRecord(c) : null;
        c.close();
        return rec;
    }

    public List<PrescriptionRecord> getPrescriptionRecordsByUser(int userId) {
        List<PrescriptionRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor c = getPrescriptionsByUser(userId);
        while (c.moveToNext()) list.add(readPrescriptionRecord(c));
        c.close();
        return list;
    }

    public synchronized int updatePrescription(int rxId, String doctorName, String diagnosis,
                                               String date, String details) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_RX_DOCTOR, doctorName);
        values.put(COL_RX_DIAGNOSIS, diagnosis);
        values.put(COL_RX_DATE, date);
        values.put(COL_RX_DETAILS, details);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.update(TABLE_PRESCRIPTIONS, values, COL_RX_ID + "=?",
                new String[]{String.valueOf(rxId)});
    }

    public synchronized boolean restorePrescriptionRecord(PrescriptionRecord snapshot) {
        if (snapshot == null || snapshot.localId <= 0) return false;
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_RX_DOCTOR, snapshot.doctorName);
        values.put(COL_RX_DIAGNOSIS, snapshot.diagnosis);
        values.put(COL_RX_DATE, snapshot.date);
        values.put(COL_RX_DETAILS, snapshot.details);
        values.put(COL_RX_IMAGE_URI, snapshot.imageUri != null ? snapshot.imageUri : "");
        values.put(COL_RX_IMAGE_BASE64, snapshot.imageBase64 != null ? snapshot.imageBase64 : "");
        values.put(COL_UPDATED_AT, snapshot.updatedAt);
        values.put(COL_SYNC_STATUS, snapshot.syncStatus);
        return db.update(TABLE_PRESCRIPTIONS, values, COL_RX_ID + "=?",
                new String[]{String.valueOf(snapshot.localId)}) > 0;
    }

    public synchronized int hardDeletePrescriptionById(int rxId) {
        SQLiteDatabase db = this.getWritableDatabase();
        return db.delete(TABLE_PRESCRIPTIONS, COL_RX_ID + "=?", new String[]{String.valueOf(rxId)});
    }

    public List<PrescriptionRecord> getPendingPrescriptions(int userId) {
        List<PrescriptionRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_PRESCRIPTIONS
                        + " WHERE " + COL_RX_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_SYNCED)});
        while (cursor.moveToNext()) list.add(readPrescriptionRecord(cursor));
        cursor.close();
        return list;
    }

    public synchronized void markPrescriptionSynced(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_PRESCRIPTIONS, values,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void hardDeletePrescriptionByCloudId(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.delete(TABLE_PRESCRIPTIONS,
                COL_CLOUD_ID + "=? AND " + COL_SYNC_STATUS + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(SYNC_STATUS_PENDING_DELETE), String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void mergeCloudPrescriptions(int userId, String userCloudId,
                                                     List<BsonDoc> cloudDocs, Context context) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.beginTransaction();
        try {
            Map<String, PrescriptionRecord> localByCloudId = new HashMap<>();
            Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_PRESCRIPTIONS
                    + " WHERE " + COL_RX_USER_ID + "=?", new String[]{String.valueOf(userId)});
            while (cursor.moveToNext()) {
                PrescriptionRecord rec = readPrescriptionRecord(cursor);
                if (rec.cloudId != null) localByCloudId.put(rec.cloudId, rec);
            }
            cursor.close();

            Set<String> seenCloudIds = new HashSet<>();
            for (BsonDoc doc : cloudDocs) {
                String cloudId = doc.getString("_id");
                if (cloudId == null || cloudId.isEmpty()) continue;
                seenCloudIds.add(cloudId);

                String doctor = doc.getString("doctor_name", "");
                String diagnosis = doc.getString("diagnosis", "");
                String date = doc.getString("date", "");
                String details = doc.getString("details", "");
                String imageUri = doc.getString("image_uri", "");
                String imageBase64 = doc.getString("image_base64", "");
                long cloudUpdatedAt = doc.getLong("updated_at", 0L);

                PrescriptionRecord local = localByCloudId.get(cloudId);
                String effectiveUri = imageUri;
                if (imageBase64 != null && !imageBase64.isEmpty()) {
                    if (local != null && local.imageUri != null && isFileUriExisting(local.imageUri)) {
                        effectiveUri = local.imageUri;
                    } else if (context != null) {
                        String cached = ImageEncodingHelper.cacheBase64ToLocalFile(context, cloudId, imageBase64);
                        if (cached != null) effectiveUri = cached;
                    }
                }

                ContentValues values = new ContentValues();
                values.put(COL_CLOUD_ID, cloudId);
                values.put(COL_RX_USER_ID, userId);
                values.put(COL_USER_CLOUD_ID, userCloudId);
                values.put(COL_RX_DOCTOR, doctor);
                values.put(COL_RX_DIAGNOSIS, diagnosis);
                values.put(COL_RX_DATE, date);
                values.put(COL_RX_DETAILS, details);
                values.put(COL_RX_IMAGE_URI, effectiveUri);
                values.put(COL_RX_IMAGE_BASE64, imageBase64);
                values.put(COL_UPDATED_AT, cloudUpdatedAt);
                values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

                if (local == null) {
                    db.insert(TABLE_PRESCRIPTIONS, null, values);
                } else if (local.syncStatus == SYNC_STATUS_SYNCED || cloudUpdatedAt >= local.updatedAt) {
                    db.update(TABLE_PRESCRIPTIONS, values, COL_RX_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                }
            }

            for (PrescriptionRecord local : localByCloudId.values()) {
                if (local.syncStatus == SYNC_STATUS_SYNCED && !seenCloudIds.contains(local.cloudId)) {
                    db.delete(TABLE_PRESCRIPTIONS, COL_RX_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static boolean isFileUriExisting(String uriStr) {
        try {
            Uri uri = Uri.parse(uriStr);
            if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
                return new File(uri.getPath()).exists();
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static boolean areAllSerializedFileUrisExisting(String serializedUris) {
        List<String> uris = ImageEncodingHelper.deserializeStringList(serializedUris);
        if (uris.isEmpty()) return false;
        for (String u : uris) {
            if (!isFileUriExisting(u)) return false;
        }
        return true;
    }

    private PrescriptionRecord readPrescriptionRecord(Cursor cursor) {
        return new PrescriptionRecord(
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_RX_ID)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_CLOUD_ID)),
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_RX_USER_ID)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_USER_CLOUD_ID)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_DOCTOR)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_DIAGNOSIS)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_DATE)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_DETAILS)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_IMAGE_URI)),
                cursor.getString(cursor.getColumnIndexOrThrow(COL_RX_IMAGE_BASE64)),
                cursor.getLong(cursor.getColumnIndexOrThrow(COL_UPDATED_AT)),
                cursor.getInt(cursor.getColumnIndexOrThrow(COL_SYNC_STATUS))
        );
    }

    // ========================= DOSE LOGS CRUD =========================

    public synchronized long logDoseEvent(int userId, String medCloudId, String medName,
                                          String dosage, String slot, String status) {
        SQLiteDatabase db = this.getWritableDatabase();
        String userCloudId = getUserCloudId(userId);
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, UUID.randomUUID().toString());
        values.put(COL_LOG_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_LOG_MED_CLOUD_ID, medCloudId != null ? medCloudId : "");
        values.put(COL_LOG_MED_NAME, medName != null ? medName : "");
        values.put(COL_LOG_DOSAGE, dosage != null ? dosage : "");
        values.put(COL_LOG_DATE, getTodayDateString());
        values.put(COL_LOG_SLOT, slot != null ? slot : "Daily");
        values.put(COL_LOG_STATUS, status);
        values.put(COL_LOG_TIMESTAMP, now);
        values.put(COL_UPDATED_AT, now);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.insert(TABLE_DOSE_LOGS, null, values);
    }

    public synchronized int hardDeleteDoseLogsSince(int userId, String medCloudId, long minTimestamp) {
        if (medCloudId == null || medCloudId.isEmpty()) return 0;
        SQLiteDatabase db = this.getWritableDatabase();
        return db.delete(TABLE_DOSE_LOGS,
                COL_LOG_USER_ID + "=? AND " + COL_LOG_MED_CLOUD_ID + "=? AND " + COL_LOG_TIMESTAMP + ">=?",
                new String[]{String.valueOf(userId), medCloudId, String.valueOf(minTimestamp)});
    }

    public List<DoseLogRecord> getDoseLogsLastNDays(int userId, int days) {
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.DAY_OF_YEAR, -Math.max(1, days));
        String sinceDate = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.getTime());

        List<DoseLogRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_DOSE_LOGS
                        + " WHERE " + COL_LOG_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=? AND "
                        + COL_LOG_DATE + ">=? ORDER BY " + COL_LOG_TIMESTAMP + " DESC",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE), sinceDate});
        while (cursor.moveToNext()) list.add(readDoseLogRecord(cursor));
        cursor.close();
        return list;
    }

    public List<DoseLogRecord> getPendingDoseLogs(int userId) {
        List<DoseLogRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_DOSE_LOGS
                        + " WHERE " + COL_LOG_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_SYNCED)});
        while (cursor.moveToNext()) list.add(readDoseLogRecord(cursor));
        cursor.close();
        return list;
    }

    public synchronized void markDoseLogSynced(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_DOSE_LOGS, values,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void mergeCloudDoseLogs(int userId, String userCloudId, List<BsonDoc> cloudDocs) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.beginTransaction();
        try {
            Map<String, DoseLogRecord> localMap = new HashMap<>();
            Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_DOSE_LOGS
                    + " WHERE " + COL_LOG_USER_ID + "=?", new String[]{String.valueOf(userId)});
            while (cursor.moveToNext()) {
                DoseLogRecord r = readDoseLogRecord(cursor);
                if (r.cloudId != null) localMap.put(r.cloudId, r);
            }
            cursor.close();

            for (BsonDoc doc : cloudDocs) {
                String cloudId = doc.getString("_id");
                if (cloudId == null || cloudId.isEmpty()) continue;
                long cloudUpdatedAt = doc.getLong("updated_at", 0L);

                ContentValues values = new ContentValues();
                values.put(COL_CLOUD_ID, cloudId);
                values.put(COL_LOG_USER_ID, userId);
                values.put(COL_USER_CLOUD_ID, userCloudId);
                values.put(COL_LOG_MED_CLOUD_ID, doc.getString("med_cloud_id", ""));
                values.put(COL_LOG_MED_NAME, doc.getString("med_name", ""));
                values.put(COL_LOG_DOSAGE, doc.getString("dosage", ""));
                values.put(COL_LOG_DATE, doc.getString("log_date", ""));
                values.put(COL_LOG_SLOT, doc.getString("slot", "Daily"));
                values.put(COL_LOG_STATUS, doc.getString("status", "Taken"));
                values.put(COL_LOG_TIMESTAMP, doc.getLong("logged_at", cloudUpdatedAt));
                values.put(COL_UPDATED_AT, cloudUpdatedAt);
                values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

                DoseLogRecord local = localMap.get(cloudId);
                if (local == null) {
                    db.insert(TABLE_DOSE_LOGS, null, values);
                } else if (local.syncStatus == SYNC_STATUS_SYNCED || cloudUpdatedAt >= local.updatedAt) {
                    db.update(TABLE_DOSE_LOGS, values, COL_LOG_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private DoseLogRecord readDoseLogRecord(Cursor c) {
        return new DoseLogRecord(
                c.getInt(c.getColumnIndexOrThrow(COL_LOG_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_CLOUD_ID)),
                c.getInt(c.getColumnIndexOrThrow(COL_LOG_USER_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_USER_CLOUD_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_LOG_MED_CLOUD_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_LOG_MED_NAME)),
                c.getString(c.getColumnIndexOrThrow(COL_LOG_DOSAGE)),
                c.getString(c.getColumnIndexOrThrow(COL_LOG_DATE)),
                c.getString(c.getColumnIndexOrThrow(COL_LOG_SLOT)),
                c.getString(c.getColumnIndexOrThrow(COL_LOG_STATUS)),
                c.getLong(c.getColumnIndexOrThrow(COL_LOG_TIMESTAMP)),
                c.getLong(c.getColumnIndexOrThrow(COL_UPDATED_AT)),
                c.getInt(c.getColumnIndexOrThrow(COL_SYNC_STATUS))
        );
    }

    // ========================= VITALS CRUD =========================

    public synchronized long insertVital(int userId, String vitalType, double primary,
                                         double secondary, String unit, String statusLabel,
                                         String notes) {
        SQLiteDatabase db = this.getWritableDatabase();
        String userCloudId = getUserCloudId(userId);
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, UUID.randomUUID().toString());
        values.put(COL_VITAL_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_VITAL_TYPE, vitalType);
        values.put(COL_VITAL_PRIMARY, primary);
        values.put(COL_VITAL_SECONDARY, secondary);
        values.put(COL_VITAL_UNIT, unit);
        values.put(COL_VITAL_STATUS, statusLabel);
        values.put(COL_VITAL_NOTES, notes != null ? notes : "");
        values.put(COL_VITAL_RECORDED_AT, now);
        values.put(COL_UPDATED_AT, now);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.insert(TABLE_VITALS, null, values);
    }

    public List<VitalRecord> getVitalsByUser(int userId, String optionalType) {
        List<VitalRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor;
        if (optionalType != null && !optionalType.isEmpty() && !"All".equalsIgnoreCase(optionalType)) {
            cursor = db.rawQuery("SELECT * FROM " + TABLE_VITALS
                            + " WHERE " + COL_VITAL_USER_ID + "=? AND " + COL_VITAL_TYPE + "=? AND "
                            + COL_SYNC_STATUS + "!=? ORDER BY " + COL_VITAL_RECORDED_AT + " DESC",
                    new String[]{String.valueOf(userId), optionalType, String.valueOf(SYNC_STATUS_PENDING_DELETE)});
        } else {
            cursor = db.rawQuery("SELECT * FROM " + TABLE_VITALS
                            + " WHERE " + COL_VITAL_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?"
                            + " ORDER BY " + COL_VITAL_RECORDED_AT + " DESC",
                    new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE)});
        }
        while (cursor.moveToNext()) list.add(readVitalRecord(cursor));
        cursor.close();
        return list;
    }

    public synchronized int deleteVital(int vitalId) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_DELETE);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        return db.update(TABLE_VITALS, values, COL_VITAL_ID + "=?", new String[]{String.valueOf(vitalId)});
    }

    public VitalRecord getVitalRecordById(int vitalId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor c = db.rawQuery("SELECT * FROM " + TABLE_VITALS + " WHERE " + COL_VITAL_ID + "=?",
                new String[]{String.valueOf(vitalId)});
        VitalRecord rec = c.moveToFirst() ? readVitalRecord(c) : null;
        c.close();
        return rec;
    }

    public synchronized boolean restoreVitalRecord(VitalRecord snapshot) {
        if (snapshot == null || snapshot.localId <= 0) return false;
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_VITAL_TYPE, snapshot.vitalType);
        values.put(COL_VITAL_PRIMARY, snapshot.valuePrimary);
        values.put(COL_VITAL_SECONDARY, snapshot.valueSecondary);
        values.put(COL_VITAL_UNIT, snapshot.unit);
        values.put(COL_VITAL_STATUS, snapshot.statusLabel);
        values.put(COL_VITAL_NOTES, snapshot.notes);
        values.put(COL_VITAL_RECORDED_AT, snapshot.recordedAt);
        values.put(COL_UPDATED_AT, snapshot.updatedAt);
        values.put(COL_SYNC_STATUS, snapshot.syncStatus);
        return db.update(TABLE_VITALS, values, COL_VITAL_ID + "=?",
                new String[]{String.valueOf(snapshot.localId)}) > 0;
    }

    public synchronized int hardDeleteVitalById(int vitalId) {
        SQLiteDatabase db = this.getWritableDatabase();
        return db.delete(TABLE_VITALS, COL_VITAL_ID + "=?", new String[]{String.valueOf(vitalId)});
    }

    public List<VitalRecord> getPendingVitals(int userId) {
        List<VitalRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_VITALS
                        + " WHERE " + COL_VITAL_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_SYNCED)});
        while (cursor.moveToNext()) list.add(readVitalRecord(cursor));
        cursor.close();
        return list;
    }

    public synchronized void markVitalSynced(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_VITALS, values,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void hardDeleteVitalByCloudId(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.delete(TABLE_VITALS,
                COL_CLOUD_ID + "=? AND " + COL_SYNC_STATUS + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(SYNC_STATUS_PENDING_DELETE), String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void mergeCloudVitals(int userId, String userCloudId, List<BsonDoc> cloudDocs) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.beginTransaction();
        try {
            Map<String, VitalRecord> localMap = new HashMap<>();
            Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_VITALS
                    + " WHERE " + COL_VITAL_USER_ID + "=?", new String[]{String.valueOf(userId)});
            while (cursor.moveToNext()) {
                VitalRecord r = readVitalRecord(cursor);
                if (r.cloudId != null) localMap.put(r.cloudId, r);
            }
            cursor.close();

            Set<String> seen = new HashSet<>();
            for (BsonDoc doc : cloudDocs) {
                String cloudId = doc.getString("_id");
                if (cloudId == null || cloudId.isEmpty()) continue;
                seen.add(cloudId);
                long cloudUpdatedAt = doc.getLong("updated_at", 0L);

                ContentValues values = new ContentValues();
                values.put(COL_CLOUD_ID, cloudId);
                values.put(COL_VITAL_USER_ID, userId);
                values.put(COL_USER_CLOUD_ID, userCloudId);
                values.put(COL_VITAL_TYPE, doc.getString("vital_type", "BP"));
                values.put(COL_VITAL_PRIMARY, doc.getDouble("value_primary", 0.0));
                values.put(COL_VITAL_SECONDARY, doc.getDouble("value_secondary", 0.0));
                values.put(COL_VITAL_UNIT, doc.getString("unit", ""));
                values.put(COL_VITAL_STATUS, doc.getString("status_label", "Normal"));
                values.put(COL_VITAL_NOTES, doc.getString("notes", ""));
                values.put(COL_VITAL_RECORDED_AT, doc.getLong("recorded_at", cloudUpdatedAt));
                values.put(COL_UPDATED_AT, cloudUpdatedAt);
                values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

                VitalRecord local = localMap.get(cloudId);
                if (local == null) {
                    db.insert(TABLE_VITALS, null, values);
                } else if (local.syncStatus == SYNC_STATUS_SYNCED || cloudUpdatedAt >= local.updatedAt) {
                    db.update(TABLE_VITALS, values, COL_VITAL_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                }
            }
            for (VitalRecord local : localMap.values()) {
                if (local.syncStatus == SYNC_STATUS_SYNCED && !seen.contains(local.cloudId)) {
                    db.delete(TABLE_VITALS, COL_VITAL_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private VitalRecord readVitalRecord(Cursor c) {
        return new VitalRecord(
                c.getInt(c.getColumnIndexOrThrow(COL_VITAL_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_CLOUD_ID)),
                c.getInt(c.getColumnIndexOrThrow(COL_VITAL_USER_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_USER_CLOUD_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_VITAL_TYPE)),
                c.getDouble(c.getColumnIndexOrThrow(COL_VITAL_PRIMARY)),
                c.getDouble(c.getColumnIndexOrThrow(COL_VITAL_SECONDARY)),
                c.getString(c.getColumnIndexOrThrow(COL_VITAL_UNIT)),
                c.getString(c.getColumnIndexOrThrow(COL_VITAL_STATUS)),
                c.getString(c.getColumnIndexOrThrow(COL_VITAL_NOTES)),
                c.getLong(c.getColumnIndexOrThrow(COL_VITAL_RECORDED_AT)),
                c.getLong(c.getColumnIndexOrThrow(COL_UPDATED_AT)),
                c.getInt(c.getColumnIndexOrThrow(COL_SYNC_STATUS))
        );
    }

    // ========================= APPOINTMENTS CRUD =========================

    public synchronized long insertAppointment(int userId, String doctorName, String hospital,
                                               String specialty, long appointmentTime, String notes) {
        SQLiteDatabase db = this.getWritableDatabase();
        String userCloudId = getUserCloudId(userId);
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, UUID.randomUUID().toString());
        values.put(COL_APPT_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_APPT_DOCTOR, doctorName);
        values.put(COL_APPT_HOSPITAL, hospital != null ? hospital : "");
        values.put(COL_APPT_SPECIALTY, specialty != null ? specialty : "");
        values.put(COL_APPT_TIME, appointmentTime);
        values.put(COL_APPT_NOTES, notes != null ? notes : "");
        values.put(COL_APPT_STATUS, "Upcoming");
        values.put(COL_UPDATED_AT, now);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.insert(TABLE_APPOINTMENTS, null, values);
    }

    public List<AppointmentRecord> getAppointmentsByUser(int userId) {
        List<AppointmentRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_APPOINTMENTS
                        + " WHERE " + COL_APPT_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?"
                        + " ORDER BY " + COL_APPT_TIME + " ASC",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE)});
        while (cursor.moveToNext()) list.add(readAppointmentRecord(cursor));
        cursor.close();
        return list;
    }

    public synchronized int updateAppointmentStatus(int apptId, String status) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_APPT_STATUS, status);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.update(TABLE_APPOINTMENTS, values, COL_APPT_ID + "=?",
                new String[]{String.valueOf(apptId)});
    }

    public synchronized int deleteAppointment(int apptId) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_DELETE);
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        return db.update(TABLE_APPOINTMENTS, values, COL_APPT_ID + "=?",
                new String[]{String.valueOf(apptId)});
    }

    public AppointmentRecord getAppointmentRecordById(int apptId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor c = db.rawQuery("SELECT * FROM " + TABLE_APPOINTMENTS + " WHERE " + COL_APPT_ID + "=?",
                new String[]{String.valueOf(apptId)});
        AppointmentRecord rec = c.moveToFirst() ? readAppointmentRecord(c) : null;
        c.close();
        return rec;
    }

    public synchronized int updateAppointment(int apptId, String doctorName, String hospital,
                                              String specialty, long appointmentTime,
                                              String notes, String status) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_APPT_DOCTOR, doctorName);
        values.put(COL_APPT_HOSPITAL, hospital != null ? hospital : "");
        values.put(COL_APPT_SPECIALTY, specialty != null ? specialty : "");
        values.put(COL_APPT_TIME, appointmentTime);
        values.put(COL_APPT_NOTES, notes != null ? notes : "");
        values.put(COL_APPT_STATUS, status != null && !status.isEmpty() ? status : "Upcoming");
        values.put(COL_UPDATED_AT, System.currentTimeMillis());
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);
        return db.update(TABLE_APPOINTMENTS, values, COL_APPT_ID + "=?",
                new String[]{String.valueOf(apptId)});
    }

    public synchronized boolean restoreAppointmentRecord(AppointmentRecord snapshot) {
        if (snapshot == null || snapshot.localId <= 0) return false;
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_APPT_DOCTOR, snapshot.doctorName);
        values.put(COL_APPT_HOSPITAL, snapshot.hospital);
        values.put(COL_APPT_SPECIALTY, snapshot.specialty);
        values.put(COL_APPT_TIME, snapshot.appointmentTime);
        values.put(COL_APPT_NOTES, snapshot.notes);
        values.put(COL_APPT_STATUS, snapshot.status);
        values.put(COL_UPDATED_AT, snapshot.updatedAt);
        values.put(COL_SYNC_STATUS, snapshot.syncStatus);
        return db.update(TABLE_APPOINTMENTS, values, COL_APPT_ID + "=?",
                new String[]{String.valueOf(snapshot.localId)}) > 0;
    }

    public synchronized int hardDeleteAppointmentById(int apptId) {
        SQLiteDatabase db = this.getWritableDatabase();
        return db.delete(TABLE_APPOINTMENTS, COL_APPT_ID + "=?", new String[]{String.valueOf(apptId)});
    }

    public List<AppointmentRecord> getPendingAppointments(int userId) {
        List<AppointmentRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_APPOINTMENTS
                        + " WHERE " + COL_APPT_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_SYNCED)});
        while (cursor.moveToNext()) list.add(readAppointmentRecord(cursor));
        cursor.close();
        return list;
    }

    public synchronized void markAppointmentSynced(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_APPOINTMENTS, values,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void hardDeleteAppointmentByCloudId(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.delete(TABLE_APPOINTMENTS,
                COL_CLOUD_ID + "=? AND " + COL_SYNC_STATUS + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(SYNC_STATUS_PENDING_DELETE), String.valueOf(expectedUpdatedAt)});
    }

    public synchronized AppointmentMergeResult mergeCloudAppointments(int userId, String userCloudId,
                                                                      List<BsonDoc> cloudDocs) {
        AppointmentMergeResult result = new AppointmentMergeResult();
        SQLiteDatabase db = this.getWritableDatabase();
        db.beginTransaction();
        try {
            Map<String, AppointmentRecord> localMap = new HashMap<>();
            Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_APPOINTMENTS
                    + " WHERE " + COL_APPT_USER_ID + "=?", new String[]{String.valueOf(userId)});
            while (cursor.moveToNext()) {
                AppointmentRecord r = readAppointmentRecord(cursor);
                if (r.cloudId != null) localMap.put(r.cloudId, r);
            }
            cursor.close();

            Set<String> seen = new HashSet<>();
            long now = System.currentTimeMillis();
            for (BsonDoc doc : cloudDocs) {
                String cloudId = doc.getString("_id");
                if (cloudId == null || cloudId.isEmpty()) continue;
                seen.add(cloudId);

                String doctor = doc.getString("doctor_name", "");
                String hospital = doc.getString("hospital", "");
                String specialty = doc.getString("specialty", "");
                long apptTime = doc.getLong("appointment_time", 0L);
                String notes = doc.getString("notes", "");
                String status = doc.getString("status", "Upcoming");
                long cloudUpdatedAt = doc.getLong("updated_at", 0L);

                ContentValues values = new ContentValues();
                values.put(COL_CLOUD_ID, cloudId);
                values.put(COL_APPT_USER_ID, userId);
                values.put(COL_USER_CLOUD_ID, userCloudId);
                values.put(COL_APPT_DOCTOR, doctor);
                values.put(COL_APPT_HOSPITAL, hospital);
                values.put(COL_APPT_SPECIALTY, specialty);
                values.put(COL_APPT_TIME, apptTime);
                values.put(COL_APPT_NOTES, notes);
                values.put(COL_APPT_STATUS, status);
                values.put(COL_UPDATED_AT, cloudUpdatedAt);
                values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

                AppointmentRecord local = localMap.get(cloudId);
                if (local == null) {
                    long id = db.insert(TABLE_APPOINTMENTS, null, values);
                    if (id != -1 && "Upcoming".equalsIgnoreCase(status) && apptTime > now) {
                        result.upcomingToSchedule.add(new AppointmentRecord(
                                (int) id, cloudId, userId, userCloudId, doctor, hospital,
                                specialty, apptTime, notes, status, cloudUpdatedAt, SYNC_STATUS_SYNCED));
                    }
                } else if (local.syncStatus == SYNC_STATUS_SYNCED || cloudUpdatedAt >= local.updatedAt) {
                    db.update(TABLE_APPOINTMENTS, values, COL_APPT_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                    if ("Upcoming".equalsIgnoreCase(status) && apptTime > now) {
                        result.upcomingToSchedule.add(new AppointmentRecord(
                                local.localId, cloudId, userId, userCloudId, doctor, hospital,
                                specialty, apptTime, notes, status, cloudUpdatedAt, SYNC_STATUS_SYNCED));
                    } else {
                        result.cancelledOrDeletedIds.add(local.localId);
                    }
                }
            }
            for (AppointmentRecord local : localMap.values()) {
                if (local.syncStatus == SYNC_STATUS_SYNCED && !seen.contains(local.cloudId)) {
                    db.delete(TABLE_APPOINTMENTS, COL_APPT_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                    result.cancelledOrDeletedIds.add(local.localId);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return result;
    }

    private AppointmentRecord readAppointmentRecord(Cursor c) {
        return new AppointmentRecord(
                c.getInt(c.getColumnIndexOrThrow(COL_APPT_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_CLOUD_ID)),
                c.getInt(c.getColumnIndexOrThrow(COL_APPT_USER_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_USER_CLOUD_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_APPT_DOCTOR)),
                c.getString(c.getColumnIndexOrThrow(COL_APPT_HOSPITAL)),
                c.getString(c.getColumnIndexOrThrow(COL_APPT_SPECIALTY)),
                c.getLong(c.getColumnIndexOrThrow(COL_APPT_TIME)),
                c.getString(c.getColumnIndexOrThrow(COL_APPT_NOTES)),
                c.getString(c.getColumnIndexOrThrow(COL_APPT_STATUS)),
                c.getLong(c.getColumnIndexOrThrow(COL_UPDATED_AT)),
                c.getInt(c.getColumnIndexOrThrow(COL_SYNC_STATUS))
        );
    }

    // ========================= WATER LOGS CRUD =========================

    public WaterLogRecord getTodayWaterLog(int userId) {
        String today = getTodayDateString();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_WATER_LOGS
                        + " WHERE " + COL_WATER_USER_ID + "=? AND " + COL_WATER_DATE + "=?",
                new String[]{String.valueOf(userId), today});
        WaterLogRecord rec = null;
        if (cursor.moveToFirst()) {
            rec = readWaterLogRecord(cursor);
        }
        cursor.close();
        if (rec == null) {
            String userCloudId = getUserCloudId(userId);
            String cid = (userCloudId != null ? userCloudId : String.valueOf(userId)) + "_" + today;
            return new WaterLogRecord(-1, cid, userId, userCloudId, today, 0, 8, 0L, SYNC_STATUS_SYNCED);
        }
        return rec;
    }

    public synchronized WaterLogRecord saveTodayWaterLog(int userId, int glasses, int goal) {
        String today = getTodayDateString();
        int clampedGlasses = Math.max(0, Math.min(30, glasses));
        int clampedGoal = Math.max(1, Math.min(30, goal));
        String userCloudId = getUserCloudId(userId);
        String cloudId = (userCloudId != null ? userCloudId : String.valueOf(userId)) + "_" + today;
        long now = System.currentTimeMillis();

        SQLiteDatabase db = this.getWritableDatabase();
        Cursor cursor = db.rawQuery("SELECT " + COL_WATER_ID + " FROM " + TABLE_WATER_LOGS
                        + " WHERE " + COL_WATER_USER_ID + "=? AND " + COL_WATER_DATE + "=?",
                new String[]{String.valueOf(userId), today});
        int existingId = cursor.moveToFirst() ? cursor.getInt(0) : -1;
        cursor.close();

        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, cloudId);
        values.put(COL_WATER_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_WATER_DATE, today);
        values.put(COL_WATER_GLASSES, clampedGlasses);
        values.put(COL_WATER_GOAL, clampedGoal);
        values.put(COL_UPDATED_AT, now);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);

        if (existingId != -1) {
            db.update(TABLE_WATER_LOGS, values, COL_WATER_ID + "=?", new String[]{String.valueOf(existingId)});
        } else {
            db.insert(TABLE_WATER_LOGS, null, values);
        }
        return getTodayWaterLog(userId);
    }

    public synchronized void restoreWaterLogRecord(WaterLogRecord snapshot) {
        if (snapshot == null) return;
        SQLiteDatabase db = this.getWritableDatabase();
        if (snapshot.localId <= 0) {
            db.delete(TABLE_WATER_LOGS, COL_WATER_USER_ID + "=? AND " + COL_WATER_DATE + "=?",
                    new String[]{String.valueOf(snapshot.localUserId), snapshot.logDate});
            return;
        }
        ContentValues values = new ContentValues();
        values.put(COL_WATER_GLASSES, snapshot.glasses);
        values.put(COL_WATER_GOAL, snapshot.goal);
        values.put(COL_UPDATED_AT, snapshot.updatedAt);
        values.put(COL_SYNC_STATUS, snapshot.syncStatus);
        db.update(TABLE_WATER_LOGS, values, COL_WATER_ID + "=?",
                new String[]{String.valueOf(snapshot.localId)});
    }

    public List<WaterLogRecord> getPendingWaterLogs(int userId) {
        List<WaterLogRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_WATER_LOGS
                        + " WHERE " + COL_WATER_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_SYNCED)});
        while (cursor.moveToNext()) list.add(readWaterLogRecord(cursor));
        cursor.close();
        return list;
    }

    public synchronized void markWaterLogSynced(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_WATER_LOGS, values,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void mergeCloudWaterLogs(int userId, String userCloudId, List<BsonDoc> cloudDocs) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.beginTransaction();
        try {
            Map<String, WaterLogRecord> localMap = new HashMap<>();
            Cursor cursor = db.rawQuery("SELECT * FROM " + TABLE_WATER_LOGS
                    + " WHERE " + COL_WATER_USER_ID + "=?", new String[]{String.valueOf(userId)});
            while (cursor.moveToNext()) {
                WaterLogRecord r = readWaterLogRecord(cursor);
                if (r.cloudId != null) localMap.put(r.cloudId, r);
            }
            cursor.close();

            for (BsonDoc doc : cloudDocs) {
                String cloudId = doc.getString("_id");
                if (cloudId == null || cloudId.isEmpty()) continue;
                long cloudUpdatedAt = doc.getLong("updated_at", 0L);

                ContentValues values = new ContentValues();
                values.put(COL_CLOUD_ID, cloudId);
                values.put(COL_WATER_USER_ID, userId);
                values.put(COL_USER_CLOUD_ID, userCloudId);
                values.put(COL_WATER_DATE, doc.getString("log_date", ""));
                values.put(COL_WATER_GLASSES, doc.getInt("glasses", 0));
                values.put(COL_WATER_GOAL, doc.getInt("goal", 8));
                values.put(COL_UPDATED_AT, cloudUpdatedAt);
                values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

                WaterLogRecord local = localMap.get(cloudId);
                if (local == null) {
                    db.insert(TABLE_WATER_LOGS, null, values);
                } else if (local.syncStatus == SYNC_STATUS_SYNCED || cloudUpdatedAt >= local.updatedAt) {
                    db.update(TABLE_WATER_LOGS, values, COL_WATER_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private WaterLogRecord readWaterLogRecord(Cursor c) {
        return new WaterLogRecord(
                c.getInt(c.getColumnIndexOrThrow(COL_WATER_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_CLOUD_ID)),
                c.getInt(c.getColumnIndexOrThrow(COL_WATER_USER_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_USER_CLOUD_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_WATER_DATE)),
                c.getInt(c.getColumnIndexOrThrow(COL_WATER_GLASSES)),
                c.getInt(c.getColumnIndexOrThrow(COL_WATER_GOAL)),
                c.getLong(c.getColumnIndexOrThrow(COL_UPDATED_AT)),
                c.getInt(c.getColumnIndexOrThrow(COL_SYNC_STATUS))
        );
    }

    // ========================= AI CHAT MESSAGES & SUMMARY =========================

    public synchronized AiChatMessageRecord insertAiChatMessage(int userId, String role, String messageText,
                                                                boolean isCloudAi, String imageUri,
                                                                String imageBase64, long createdAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        String userCloudId = getUserCloudId(userId);
        String cloudId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();

        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, cloudId);
        values.put(COL_CHAT_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_CHAT_ROLE, role != null ? role : "user");
        values.put(COL_CHAT_MESSAGE, messageText != null ? messageText : "");
        values.put(COL_CHAT_IS_CLOUD_AI, isCloudAi ? 1 : 0);
        values.put(COL_CHAT_IMAGE_URI, imageUri != null ? imageUri : "");
        values.put(COL_CHAT_IMAGE_BASE64, imageBase64 != null ? imageBase64 : "");
        values.put(COL_CHAT_CREATED_AT, createdAt > 0 ? createdAt : now);
        values.put(COL_UPDATED_AT, now);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);

        long id = db.insert(TABLE_AI_CHAT_MESSAGES, null, values);
        return new AiChatMessageRecord(
                (int) id, cloudId, userId, userCloudId,
                role, messageText, isCloudAi, imageUri, imageBase64,
                createdAt > 0 ? createdAt : now, now, SYNC_STATUS_PENDING_UPSERT
        );
    }

    public List<AiChatMessageRecord> getAiChatMessagesByUser(int userId) {
        List<AiChatMessageRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor c = db.rawQuery("SELECT * FROM " + TABLE_AI_CHAT_MESSAGES
                        + " WHERE " + COL_CHAT_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?"
                        + " ORDER BY " + COL_CHAT_CREATED_AT + " ASC, " + COL_CHAT_ID + " ASC",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_PENDING_DELETE)});
        while (c.moveToNext()) list.add(readAiChatMessageRecord(c));
        c.close();
        return list;
    }

    /**
     * Fetches up to {@code maxMessages} recent messages chronologically (e.g. 20 = last 10 turns).
     */
    public List<AiChatMessageRecord> getLastNAiChatMessages(int userId, int maxMessages) {
        List<AiChatMessageRecord> all = getAiChatMessagesByUser(userId);
        if (all.size() <= maxMessages) return all;
        return new ArrayList<>(all.subList(all.size() - maxMessages, all.size()));
    }

    public synchronized void clearAiChatForUser(int userId) {
        SQLiteDatabase db = this.getWritableDatabase();
        long now = System.currentTimeMillis();
        ContentValues msgVals = new ContentValues();
        msgVals.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_DELETE);
        msgVals.put(COL_UPDATED_AT, now);
        db.update(TABLE_AI_CHAT_MESSAGES, msgVals, COL_CHAT_USER_ID + "=?",
                new String[]{String.valueOf(userId)});

        saveAiConversationSummary(userId, "", "[]", 0);
    }

    public List<AiChatMessageRecord> getPendingAiChatMessages(int userId) {
        List<AiChatMessageRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor c = db.rawQuery("SELECT * FROM " + TABLE_AI_CHAT_MESSAGES
                        + " WHERE " + COL_CHAT_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_SYNCED)});
        while (c.moveToNext()) list.add(readAiChatMessageRecord(c));
        c.close();
        return list;
    }

    public synchronized void markAiChatMessageSynced(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_AI_CHAT_MESSAGES, values,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void hardDeleteAiChatMessageByCloudId(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.delete(TABLE_AI_CHAT_MESSAGES,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void mergeCloudAiChatMessages(int userId, String userCloudId,
                                                      List<BsonDoc> cloudDocs, Context appContext) {
        SQLiteDatabase db = this.getWritableDatabase();
        db.beginTransaction();
        try {
            Map<String, AiChatMessageRecord> localMap = new HashMap<>();
            Cursor c = db.rawQuery("SELECT * FROM " + TABLE_AI_CHAT_MESSAGES
                    + " WHERE " + COL_CHAT_USER_ID + "=?", new String[]{String.valueOf(userId)});
            while (c.moveToNext()) {
                AiChatMessageRecord r = readAiChatMessageRecord(c);
                if (r.cloudId != null) localMap.put(r.cloudId, r);
            }
            c.close();

            Set<String> seenCloudIds = new HashSet<>();
            for (BsonDoc doc : cloudDocs) {
                String cloudId = doc.getString("_id");
                if (cloudId == null || cloudId.isEmpty()) continue;
                seenCloudIds.add(cloudId);

                AiChatMessageRecord local = localMap.get(cloudId);
                long cloudUpdatedAt = doc.getLong("updated_at", 0L);

                if (local == null || local.syncStatus == SYNC_STATUS_SYNCED || cloudUpdatedAt >= local.updatedAt) {
                    String imgBase64 = doc.getString("image_base64", "");
                    String effectiveUri = local != null ? local.imageUri : "";
                    if ((effectiveUri == null || effectiveUri.isEmpty() || !areAllSerializedFileUrisExisting(effectiveUri))
                            && imgBase64 != null && !imgBase64.isEmpty() && appContext != null) {
                        List<String> b64List = ImageEncodingHelper.deserializeStringList(imgBase64);
                        List<String> cachedUris = new ArrayList<>();
                        for (int i = 0; i < b64List.size(); i++) {
                            String cachedUri = ImageEncodingHelper.cacheBase64ToLocalFile(
                                    appContext,
                                    ImageEncodingHelper.cacheIdForIndex(cloudId, i, b64List.size()),
                                    b64List.get(i));
                            if (cachedUri != null && !cachedUri.isEmpty()) {
                                cachedUris.add(cachedUri);
                            }
                        }
                        if (!cachedUris.isEmpty()) {
                            effectiveUri = ImageEncodingHelper.serializeStringList(cachedUris);
                        }
                    }

                    ContentValues values = new ContentValues();
                    values.put(COL_CLOUD_ID, cloudId);
                    values.put(COL_CHAT_USER_ID, userId);
                    values.put(COL_USER_CLOUD_ID, userCloudId);
                    values.put(COL_CHAT_ROLE, doc.getString("role", "user"));
                    values.put(COL_CHAT_MESSAGE, doc.getString("message_text", ""));
                    values.put(COL_CHAT_IS_CLOUD_AI, doc.getBoolean("is_cloud_ai", false) ? 1 : 0);
                    values.put(COL_CHAT_IMAGE_URI, effectiveUri != null ? effectiveUri : "");
                    values.put(COL_CHAT_IMAGE_BASE64, imgBase64 != null ? imgBase64 : "");
                    values.put(COL_CHAT_CREATED_AT, doc.getLong("created_at", cloudUpdatedAt));
                    values.put(COL_UPDATED_AT, cloudUpdatedAt);
                    values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

                    if (local == null) {
                        db.insert(TABLE_AI_CHAT_MESSAGES, null, values);
                    } else {
                        db.update(TABLE_AI_CHAT_MESSAGES, values, COL_CHAT_ID + "=?",
                                new String[]{String.valueOf(local.localId)});
                    }
                }
            }

            for (AiChatMessageRecord local : localMap.values()) {
                if (local.syncStatus == SYNC_STATUS_SYNCED && !seenCloudIds.contains(local.cloudId)) {
                    db.delete(TABLE_AI_CHAT_MESSAGES, COL_CHAT_ID + "=?",
                            new String[]{String.valueOf(local.localId)});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private AiChatMessageRecord readAiChatMessageRecord(Cursor c) {
        return new AiChatMessageRecord(
                c.getInt(c.getColumnIndexOrThrow(COL_CHAT_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_CLOUD_ID)),
                c.getInt(c.getColumnIndexOrThrow(COL_CHAT_USER_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_USER_CLOUD_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_CHAT_ROLE)),
                c.getString(c.getColumnIndexOrThrow(COL_CHAT_MESSAGE)),
                c.getInt(c.getColumnIndexOrThrow(COL_CHAT_IS_CLOUD_AI)) == 1,
                c.getString(c.getColumnIndexOrThrow(COL_CHAT_IMAGE_URI)),
                c.getString(c.getColumnIndexOrThrow(COL_CHAT_IMAGE_BASE64)),
                c.getLong(c.getColumnIndexOrThrow(COL_CHAT_CREATED_AT)),
                c.getLong(c.getColumnIndexOrThrow(COL_UPDATED_AT)),
                c.getInt(c.getColumnIndexOrThrow(COL_SYNC_STATUS))
        );
    }

    public AiConversationSummaryRecord getAiConversationSummary(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor c = db.rawQuery("SELECT * FROM " + TABLE_AI_SUMMARIES
                        + " WHERE " + COL_SUM_USER_ID + "=?",
                new String[]{String.valueOf(userId)});
        AiConversationSummaryRecord rec = null;
        if (c.moveToFirst()) {
            rec = readAiSummaryRecord(c);
        }
        c.close();
        if (rec == null) {
            String userCloudId = getUserCloudId(userId);
            String cid = "aisum_" + (userCloudId != null ? userCloudId : String.valueOf(userId));
            return new AiConversationSummaryRecord(-1, cid, userId, userCloudId, "", "[]", 0, 0L, SYNC_STATUS_SYNCED);
        }
        return rec;
    }

    public synchronized AiConversationSummaryRecord saveAiConversationSummary(int userId, String rollingSummary,
                                                                              String pinnedFactsJson, int turnCount) {
        String userCloudId = getUserCloudId(userId);
        String cloudId = "aisum_" + (userCloudId != null ? userCloudId : String.valueOf(userId));
        long now = System.currentTimeMillis();

        SQLiteDatabase db = this.getWritableDatabase();
        Cursor c = db.rawQuery("SELECT " + COL_SUM_ID + " FROM " + TABLE_AI_SUMMARIES
                        + " WHERE " + COL_SUM_USER_ID + "=?",
                new String[]{String.valueOf(userId)});
        int existingId = c.moveToFirst() ? c.getInt(0) : -1;
        c.close();

        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, cloudId);
        values.put(COL_SUM_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_SUM_ROLLING, rollingSummary != null ? rollingSummary : "");
        values.put(COL_SUM_PINNED_FACTS, (pinnedFactsJson != null && !pinnedFactsJson.trim().isEmpty())
                ? pinnedFactsJson : "[]");
        values.put(COL_SUM_TURN_COUNT, Math.max(0, turnCount));
        values.put(COL_UPDATED_AT, now);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_PENDING_UPSERT);

        if (existingId != -1) {
            db.update(TABLE_AI_SUMMARIES, values, COL_SUM_ID + "=?", new String[]{String.valueOf(existingId)});
        } else {
            db.insert(TABLE_AI_SUMMARIES, null, values);
        }
        return getAiConversationSummary(userId);
    }

    public List<AiConversationSummaryRecord> getPendingAiSummaries(int userId) {
        List<AiConversationSummaryRecord> list = new ArrayList<>();
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor c = db.rawQuery("SELECT * FROM " + TABLE_AI_SUMMARIES
                        + " WHERE " + COL_SUM_USER_ID + "=? AND " + COL_SYNC_STATUS + "!=?",
                new String[]{String.valueOf(userId), String.valueOf(SYNC_STATUS_SYNCED)});
        while (c.moveToNext()) list.add(readAiSummaryRecord(c));
        c.close();
        return list;
    }

    public synchronized void markAiSummarySynced(String cloudId, long expectedUpdatedAt) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);
        db.update(TABLE_AI_SUMMARIES, values,
                COL_CLOUD_ID + "=? AND " + COL_UPDATED_AT + "=?",
                new String[]{cloudId, String.valueOf(expectedUpdatedAt)});
    }

    public synchronized void mergeCloudAiSummary(int userId, String userCloudId, List<BsonDoc> cloudDocs) {
        if (cloudDocs == null || cloudDocs.isEmpty()) return;
        BsonDoc latest = cloudDocs.get(0);
        String cloudId = latest.getString("_id");
        if (cloudId == null || cloudId.isEmpty()) return;
        long cloudUpdatedAt = latest.getLong("updated_at", 0L);

        AiConversationSummaryRecord local = getAiConversationSummary(userId);
        if (local.localId != -1 && local.syncStatus != SYNC_STATUS_SYNCED && cloudUpdatedAt < local.updatedAt) {
            return;
        }

        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COL_CLOUD_ID, cloudId);
        values.put(COL_SUM_USER_ID, userId);
        values.put(COL_USER_CLOUD_ID, userCloudId);
        values.put(COL_SUM_ROLLING, latest.getString("rolling_summary", ""));
        values.put(COL_SUM_PINNED_FACTS, latest.getString("pinned_facts_json", "[]"));
        values.put(COL_SUM_TURN_COUNT, latest.getInt("turn_count", 0));
        values.put(COL_UPDATED_AT, cloudUpdatedAt);
        values.put(COL_SYNC_STATUS, SYNC_STATUS_SYNCED);

        if (local.localId == -1) {
            db.insert(TABLE_AI_SUMMARIES, null, values);
        } else {
            db.update(TABLE_AI_SUMMARIES, values, COL_SUM_ID + "=?",
                    new String[]{String.valueOf(local.localId)});
        }
    }

    private AiConversationSummaryRecord readAiSummaryRecord(Cursor c) {
        return new AiConversationSummaryRecord(
                c.getInt(c.getColumnIndexOrThrow(COL_SUM_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_CLOUD_ID)),
                c.getInt(c.getColumnIndexOrThrow(COL_SUM_USER_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_USER_CLOUD_ID)),
                c.getString(c.getColumnIndexOrThrow(COL_SUM_ROLLING)),
                c.getString(c.getColumnIndexOrThrow(COL_SUM_PINNED_FACTS)),
                c.getInt(c.getColumnIndexOrThrow(COL_SUM_TURN_COUNT)),
                c.getLong(c.getColumnIndexOrThrow(COL_UPDATED_AT)),
                c.getInt(c.getColumnIndexOrThrow(COL_SYNC_STATUS))
        );
    }

    // ========================= SYNC SUMMARY =========================

    public int getPendingSyncCount(int userId) {
        SQLiteDatabase db = this.getReadableDatabase();
        String uid = String.valueOf(userId);
        String synced = String.valueOf(SYNC_STATUS_SYNCED);
        int total = 0;
        total += countPending(db, TABLE_USERS, COL_USER_ID, uid, synced);
        total += countPending(db, TABLE_MEDICINES, COL_MED_USER_ID, uid, synced);
        total += countPending(db, TABLE_PRESCRIPTIONS, COL_RX_USER_ID, uid, synced);
        total += countPending(db, TABLE_DOSE_LOGS, COL_LOG_USER_ID, uid, synced);
        total += countPending(db, TABLE_VITALS, COL_VITAL_USER_ID, uid, synced);
        total += countPending(db, TABLE_APPOINTMENTS, COL_APPT_USER_ID, uid, synced);
        total += countPending(db, TABLE_WATER_LOGS, COL_WATER_USER_ID, uid, synced);
        total += countPending(db, TABLE_AI_CHAT_MESSAGES, COL_CHAT_USER_ID, uid, synced);
        total += countPending(db, TABLE_AI_SUMMARIES, COL_SUM_USER_ID, uid, synced);
        return total;
    }

    private static int countPending(SQLiteDatabase db, String table, String userCol,
                                    String uid, String synced) {
        Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + table
                + " WHERE " + userCol + "=? AND " + COL_SYNC_STATUS + "!=?", new String[]{uid, synced});
        int count = c.moveToFirst() ? c.getInt(0) : 0;
        c.close();
        return count;
    }
}
