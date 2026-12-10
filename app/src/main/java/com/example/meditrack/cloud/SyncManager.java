package com.example.meditrack.cloud;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import com.example.meditrack.AlarmHelper;
import com.example.meditrack.DatabaseHelper;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates offline-first local SQLite persistence with automatic two-way Cloud MongoDB Atlas sync
 * across all 7 collections and emits live Online/Offline/Syncing/Synced state updates to active UIs.
 */
public class SyncManager {

    private static final String TAG = "MediTrackSync";
    public static final String PREFS_NAME = "MediTrackPrefs";
    public static final String KEY_USER_ID = "user_id";
    public static final String KEY_USER_CLOUD_ID = "user_cloud_id";
    public static final String KEY_USER_NAME = "user_name";
    public static final String KEY_USER_EMAIL = "user_email";
    public static final String KEY_LAST_SYNC_AT = "last_sync_at";

    public enum SyncState {
        SYNCING,
        SYNCED,
        OFFLINE,
        ERROR
    }

    public interface SyncListener {
        void onSyncStateChanged(SyncState state, int pendingCount);
    }

    private static SyncManager instance;

    private final Context appContext;
    private final DatabaseHelper dbHelper;
    private final MediTrackCloudRepository cloudRepo;
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Set<SyncListener> listeners = new CopyOnWriteArraySet<>();

    private final AtomicBoolean isSyncing = new AtomicBoolean(false);
    private final AtomicBoolean resyncRequested = new AtomicBoolean(false);
    private final AtomicBoolean networkMonitoringStarted = new AtomicBoolean(false);

    private volatile SyncState lastState = SyncState.OFFLINE;

    public static synchronized SyncManager getInstance(Context context) {
        if (instance == null) {
            instance = new SyncManager(context.getApplicationContext());
        }
        return instance;
    }

    private SyncManager(Context context) {
        this.appContext = context;
        this.dbHelper = DatabaseHelper.getInstance(context);
        this.cloudRepo = MediTrackCloudRepository.getInstance();
        this.lastState = NetworkUtils.isOnline(context) ? SyncState.SYNCED : SyncState.OFFLINE;
    }

    public void addListener(SyncListener listener) {
        if (listener != null) {
            listeners.add(listener);
            int userId = getLoggedInUserId();
            int pending = userId != -1 ? dbHelper.getPendingSyncCount(userId) : 0;
            SyncState state = NetworkUtils.isOnline(appContext) ? lastState : SyncState.OFFLINE;
            mainHandler.post(() -> listener.onSyncStateChanged(state, pending));
        }
    }

    public void removeListener(SyncListener listener) {
        if (listener != null) listeners.remove(listener);
    }

    public SyncState getCurrentState() {
        return NetworkUtils.isOnline(appContext) ? lastState : SyncState.OFFLINE;
    }

    private void notifyListeners(SyncState state, int pendingCount) {
        lastState = state;
        mainHandler.post(() -> {
            for (SyncListener l : listeners) {
                l.onSyncStateChanged(state, pendingCount);
            }
        });
    }

    private void evaluateConnectivityChange() {
        boolean online = NetworkUtils.isOnline(appContext);
        if (!online) {
            // Reset stale sockets so reconnect is instant when back online
            syncExecutor.execute(cloudRepo::resetConnection);
            int userId = getLoggedInUserId();
            int pending = userId != -1 ? dbHelper.getPendingSyncCount(userId) : 0;
            notifyListeners(SyncState.OFFLINE, pending);
        } else if (lastState == SyncState.OFFLINE || lastState == SyncState.ERROR) {
            syncCurrentUserAsync();
        }
    }

    public void startNetworkMonitoring() {
        if (!networkMonitoringStarted.compareAndSet(false, true)) return;

        // 1. Register ConnectivityManager default network callback (API 24+) or NetworkRequest (API 21-23)
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(@NonNull Network network) {
                        mainHandler.postDelayed(() -> evaluateConnectivityChange(), 400);
                    }

                    @Override
                    public void onLost(@NonNull Network network) {
                        mainHandler.post(() -> evaluateConnectivityChange());
                    }

                    @Override
                    public void onUnavailable() {
                        mainHandler.post(() -> evaluateConnectivityChange());
                    }

                    @Override
                    public void onCapabilitiesChanged(@NonNull Network network,
                                                      @NonNull NetworkCapabilities caps) {
                        mainHandler.post(() -> evaluateConnectivityChange());
                    }
                };

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    cm.registerDefaultNetworkCallback(callback);
                } else {
                    NetworkRequest request = new NetworkRequest.Builder()
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .build();
                    cm.registerNetworkCallback(request, callback);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to register network callback", e);
        }

        // 2. Register Airplane Mode & legacy connectivity broadcast receiver for immediate transitions
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
            filter.addAction("android.net.conn.CONNECTIVITY_CHANGE");
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    mainHandler.post(() -> evaluateConnectivityChange());
                }
            };
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                appContext.registerReceiver(receiver, filter);
            }
        } catch (Exception e) {
            Log.w(TAG, "Unable to register connectivity receiver", e);
        }
    }

    private int getLoggedInUserId() {
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_USER_ID, -1);
    }

    private String getLoggedInUserCloudId() {
        return appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_USER_CLOUD_ID, null);
    }

    public void syncCurrentUserAsync() {
        syncCurrentUserAsync(null);
    }

    public void syncCurrentUserAsync(Runnable onComplete) {
        int userId = getLoggedInUserId();
        String userCloudId = getLoggedInUserCloudId();
        if (userId == -1 || userCloudId == null || userCloudId.isEmpty()) {
            if (onComplete != null) onComplete.run();
            return;
        }

        if (!NetworkUtils.isOnline(appContext)) {
            notifyListeners(SyncState.OFFLINE, dbHelper.getPendingSyncCount(userId));
            if (onComplete != null) onComplete.run();
            return;
        }

        if (!isSyncing.compareAndSet(false, true)) {
            resyncRequested.set(true);
            if (onComplete != null) syncExecutor.execute(onComplete);
            return;
        }

        syncExecutor.execute(() -> {
            try {
                do {
                    resyncRequested.set(false);
                    int activeUserId = getLoggedInUserId();
                    String activeCloudId = getLoggedInUserCloudId();
                    if (activeUserId == -1 || activeCloudId == null || activeCloudId.isEmpty()) break;
                    if (!NetworkUtils.isOnline(appContext)) {
                        notifyListeners(SyncState.OFFLINE, dbHelper.getPendingSyncCount(activeUserId));
                        break;
                    }

                    notifyListeners(SyncState.SYNCING, dbHelper.getPendingSyncCount(activeUserId));
                    try {
                        syncUserDataBlocking(activeUserId, activeCloudId);
                        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                .edit().putLong(KEY_LAST_SYNC_AT, System.currentTimeMillis()).apply();
                        notifyListeners(SyncState.SYNCED, dbHelper.getPendingSyncCount(activeUserId));
                    } catch (IOException e) {
                        Log.w(TAG, "Cloud sync failed: " + e.getMessage(), e);
                        SyncState failState = NetworkUtils.isOnline(appContext)
                                ? SyncState.ERROR : SyncState.OFFLINE;
                        notifyListeners(failState, dbHelper.getPendingSyncCount(activeUserId));
                    }
                } while (resyncRequested.get());
            } finally {
                isSyncing.set(false);
                if (onComplete != null) onComplete.run();
            }
        });
    }

    public void pushPendingChangesForUserAsync(int userId, String userCloudId) {
        if (userId == -1 || userCloudId == null || userCloudId.isEmpty()) return;
        if (!NetworkUtils.isOnline(appContext)) return;

        syncExecutor.execute(() -> {
            try {
                pushPendingChanges(userId, userCloudId);
            } catch (Exception e) {
                Log.w(TAG, "Background logout push failed: " + e.getMessage());
            }
        });
    }

    public void syncUserDataBlocking(int userId, String userCloudId) throws IOException {
        pushPendingChanges(userId, userCloudId);
        pullCloudSnapshot(userId, userCloudId);
    }

    private void pushPendingChanges(int userId, String userCloudId) throws IOException {
        // 1. User profile & Medical ID
        DatabaseHelper.UserRecord userRec = dbHelper.getUserRecord(userId);
        if (userRec != null && userRec.syncStatus == DatabaseHelper.SYNC_STATUS_PENDING_UPSERT) {
            cloudRepo.updateUserProfile(userRec);
            dbHelper.markUserSynced(userId, userRec.updatedAt);
        }

        // 2. Medicines
        for (DatabaseHelper.MedicineRecord med : dbHelper.getPendingMedicines(userId)) {
            if (med.cloudId == null || med.cloudId.isEmpty()) continue;
            if (med.syncStatus == DatabaseHelper.SYNC_STATUS_PENDING_DELETE) {
                cloudRepo.deleteMedicine(med.cloudId);
                dbHelper.hardDeleteMedicineByCloudId(med.cloudId, med.updatedAt);
            } else {
                cloudRepo.upsertMedicine(med, userCloudId);
                dbHelper.markMedicineSynced(med.cloudId, med.updatedAt);
            }
        }

        // 3. Prescriptions
        for (DatabaseHelper.PrescriptionRecord rx : dbHelper.getPendingPrescriptions(userId)) {
            if (rx.cloudId == null || rx.cloudId.isEmpty()) continue;
            if (rx.syncStatus == DatabaseHelper.SYNC_STATUS_PENDING_DELETE) {
                cloudRepo.deletePrescription(rx.cloudId);
                dbHelper.hardDeletePrescriptionByCloudId(rx.cloudId, rx.updatedAt);
            } else {
                cloudRepo.upsertPrescription(rx, userCloudId);
                dbHelper.markPrescriptionSynced(rx.cloudId, rx.updatedAt);
            }
        }

        // 4. Dose Logs
        for (DatabaseHelper.DoseLogRecord log : dbHelper.getPendingDoseLogs(userId)) {
            if (log.cloudId == null || log.cloudId.isEmpty()) continue;
            cloudRepo.upsertDoseLog(log, userCloudId);
            dbHelper.markDoseLogSynced(log.cloudId, log.updatedAt);
        }

        // 5. Vitals
        for (DatabaseHelper.VitalRecord v : dbHelper.getPendingVitals(userId)) {
            if (v.cloudId == null || v.cloudId.isEmpty()) continue;
            if (v.syncStatus == DatabaseHelper.SYNC_STATUS_PENDING_DELETE) {
                cloudRepo.deleteVital(v.cloudId);
                dbHelper.hardDeleteVitalByCloudId(v.cloudId, v.updatedAt);
            } else {
                cloudRepo.upsertVital(v, userCloudId);
                dbHelper.markVitalSynced(v.cloudId, v.updatedAt);
            }
        }

        // 6. Appointments
        for (DatabaseHelper.AppointmentRecord a : dbHelper.getPendingAppointments(userId)) {
            if (a.cloudId == null || a.cloudId.isEmpty()) continue;
            if (a.syncStatus == DatabaseHelper.SYNC_STATUS_PENDING_DELETE) {
                cloudRepo.deleteAppointment(a.cloudId);
                dbHelper.hardDeleteAppointmentByCloudId(a.cloudId, a.updatedAt);
            } else {
                cloudRepo.upsertAppointment(a, userCloudId);
                dbHelper.markAppointmentSynced(a.cloudId, a.updatedAt);
            }
        }

        // 7. Water Logs
        for (DatabaseHelper.WaterLogRecord w : dbHelper.getPendingWaterLogs(userId)) {
            if (w.cloudId == null || w.cloudId.isEmpty()) continue;
            cloudRepo.upsertWaterLog(w, userCloudId);
            dbHelper.markWaterLogSynced(w.cloudId, w.updatedAt);
        }

        // 8. AI Chat Messages
        for (DatabaseHelper.AiChatMessageRecord msg : dbHelper.getPendingAiChatMessages(userId)) {
            if (msg.cloudId == null || msg.cloudId.isEmpty()) continue;
            if (msg.syncStatus == DatabaseHelper.SYNC_STATUS_PENDING_DELETE) {
                cloudRepo.deleteAiChatMessage(msg.cloudId);
                dbHelper.hardDeleteAiChatMessageByCloudId(msg.cloudId, msg.updatedAt);
            } else {
                cloudRepo.upsertAiChatMessage(msg, userCloudId);
                dbHelper.markAiChatMessageSynced(msg.cloudId, msg.updatedAt);
            }
        }

        // 9. AI Conversation Summaries (Rolling Summary + Pinned Attention Facts)
        for (DatabaseHelper.AiConversationSummaryRecord sum : dbHelper.getPendingAiSummaries(userId)) {
            if (sum.cloudId == null || sum.cloudId.isEmpty()) continue;
            cloudRepo.upsertAiSummary(sum, userCloudId);
            dbHelper.markAiSummarySynced(sum.cloudId, sum.updatedAt);
        }
    }

    private void pullCloudSnapshot(int userId, String userCloudId) throws IOException {
        // 1. User profile
        BsonDoc cloudUser = cloudRepo.getUserByCloudId(userCloudId);
        if (cloudUser != null) {
            dbHelper.mergeCloudUserProfile(userId, cloudUser);
            SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (userCloudId.equals(prefs.getString(KEY_USER_CLOUD_ID, null))) {
                DatabaseHelper.UserRecord updated = dbHelper.getUserRecord(userId);
                if (updated != null) {
                    prefs.edit()
                            .putString(KEY_USER_NAME, updated.name)
                            .putString(KEY_USER_EMAIL, updated.email)
                            .apply();
                }
            }
        }

        // 2. Medicines & multi-slot alarms
        List<BsonDoc> cloudMeds = cloudRepo.getMedicinesByUser(userCloudId);
        DatabaseHelper.MedicineMergeResult medMerge =
                dbHelper.mergeCloudMedicines(userId, userCloudId, cloudMeds);
        for (Integer deletedId : medMerge.deletedLocalIds) {
            AlarmHelper.cancelAllAlarmsForMedicine(appContext, deletedId);
        }
        for (DatabaseHelper.MedicineRecord activeMed : medMerge.activeToSchedule) {
            AlarmHelper.scheduleAllAlarmsForMedicine(appContext, activeMed);
        }

        // 3. Prescriptions
        dbHelper.mergeCloudPrescriptions(userId, userCloudId,
                cloudRepo.getPrescriptionsByUser(userCloudId), appContext);

        // 4. Dose Logs
        dbHelper.mergeCloudDoseLogs(userId, userCloudId,
                cloudRepo.getDoseLogsByUser(userCloudId));

        // 5. Vitals
        dbHelper.mergeCloudVitals(userId, userCloudId,
                cloudRepo.getVitalsByUser(userCloudId));

        // 6. Appointments & reminders
        DatabaseHelper.AppointmentMergeResult apptMerge = dbHelper.mergeCloudAppointments(
                userId, userCloudId, cloudRepo.getAppointmentsByUser(userCloudId));
        for (Integer cancelledId : apptMerge.cancelledOrDeletedIds) {
            AlarmHelper.cancelAppointmentReminders(appContext, cancelledId);
        }
        for (DatabaseHelper.AppointmentRecord upcoming : apptMerge.upcomingToSchedule) {
            AlarmHelper.scheduleAppointmentReminders(appContext, upcoming);
        }

        // 7. Water Logs
        dbHelper.mergeCloudWaterLogs(userId, userCloudId,
                cloudRepo.getWaterLogsByUser(userCloudId));

        // 8. AI Chat Messages
        dbHelper.mergeCloudAiChatMessages(userId, userCloudId,
                cloudRepo.getAiChatMessagesByUser(userCloudId), appContext);

        // 9. AI Conversation Summaries
        dbHelper.mergeCloudAiSummary(userId, userCloudId,
                cloudRepo.getAiSummariesByUser(userCloudId));
    }
}
