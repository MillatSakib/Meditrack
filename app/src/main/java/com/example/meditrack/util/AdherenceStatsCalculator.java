package com.example.meditrack.util;

import com.example.meditrack.DatabaseHelper;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Computes 7-day bar chart metrics, 30-day overall adherence percentage,
 * and consecutive daily streak from dose_logs.
 */
public final class AdherenceStatsCalculator {

    private AdherenceStatsCalculator() {
    }

    public static class AdherenceStats {
        public final String[] last7DayLabels = new String[7];
        public final int[] last7DayPercents = new int[7];
        public final int[] last7DayTakenCounts = new int[7];
        public final int streakDays;
        public final int totalTaken30d;
        public final int totalMissed30d;
        public final int adherencePercent30d;

        public AdherenceStats(int streakDays, int totalTaken30d, int totalMissed30d, int adherencePercent30d) {
            this.streakDays = streakDays;
            this.totalTaken30d = totalTaken30d;
            this.totalMissed30d = totalMissed30d;
            this.adherencePercent30d = adherencePercent30d;
        }
    }

    public static AdherenceStats compute(List<DatabaseHelper.DoseLogRecord> logs, int activeDailyMedCount) {
        Map<String, Integer> takenByDate = new HashMap<>();
        Map<String, Integer> missedByDate = new HashMap<>();

        int totalTaken = 0;
        int totalMissed = 0;
        if (logs != null) {
            for (DatabaseHelper.DoseLogRecord log : logs) {
                if (log.logDate == null) continue;
                if ("Taken".equalsIgnoreCase(log.status)) {
                    totalTaken++;
                    takenByDate.put(log.logDate, takenByDate.getOrDefault(log.logDate, 0) + 1);
                } else if ("Missed".equalsIgnoreCase(log.status)) {
                    totalMissed++;
                    missedByDate.put(log.logDate, missedByDate.getOrDefault(log.logDate, 0) + 1);
                }
            }
        }

        int denom30 = totalTaken + totalMissed;
        int pct30 = denom30 > 0 ? Math.round((totalTaken * 100f) / denom30) : 0;

        SimpleDateFormat dateFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        SimpleDateFormat dayLabelFmt = new SimpleDateFormat("EEE", Locale.getDefault());

        // Compute consecutive daily streak (today or starting from yesterday if today has no logs yet)
        Calendar streakCal = Calendar.getInstance();
        String todayKey = dateFmt.format(streakCal.getTime());
        if (takenByDate.getOrDefault(todayKey, 0) == 0 && missedByDate.getOrDefault(todayKey, 0) == 0) {
            streakCal.add(Calendar.DAY_OF_YEAR, -1);
        }
        int streak = 0;
        for (int i = 0; i < 60; i++) {
            String key = dateFmt.format(streakCal.getTime());
            int t = takenByDate.getOrDefault(key, 0);
            int m = missedByDate.getOrDefault(key, 0);
            if (t > 0 && m == 0) {
                streak++;
                streakCal.add(Calendar.DAY_OF_YEAR, -1);
            } else {
                break;
            }
        }

        AdherenceStats stats = new AdherenceStats(streak, totalTaken, totalMissed, pct30);

        // Fill last 7 days oldest -> today
        for (int i = 0; i < 7; i++) {
            Calendar dayCal = Calendar.getInstance();
            dayCal.add(Calendar.DAY_OF_YEAR, -(6 - i));
            String key = dateFmt.format(dayCal.getTime());
            stats.last7DayLabels[i] = dayLabelFmt.format(dayCal.getTime());
            int t = takenByDate.getOrDefault(key, 0);
            int m = missedByDate.getOrDefault(key, 0);
            stats.last7DayTakenCounts[i] = t;
            int dayDenom = Math.max(t + m, activeDailyMedCount > 0 && t > 0 ? activeDailyMedCount : t + m);
            stats.last7DayPercents[i] = dayDenom > 0 ? Math.min(100, Math.round((t * 100f) / dayDenom)) : 0;
        }
        return stats;
    }
}
