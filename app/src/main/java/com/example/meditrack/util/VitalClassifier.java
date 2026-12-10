package com.example.meditrack.util;

/**
 * Clinical range helper for Health Vitals Tracker (BP, Blood Sugar, Heart Rate, Temperature, Weight).
 */
public final class VitalClassifier {

    public static final String TYPE_BP = "BP";
    public static final String TYPE_SUGAR = "Blood Sugar";
    public static final String TYPE_HEART_RATE = "Heart Rate";
    public static final String TYPE_TEMP = "Temperature";
    public static final String TYPE_WEIGHT = "Weight";

    public static final String[] ALL_TYPES = new String[]{
            TYPE_BP, TYPE_SUGAR, TYPE_HEART_RATE, TYPE_TEMP, TYPE_WEIGHT
    };

    private VitalClassifier() {
    }

    public static String defaultUnit(String vitalType) {
        if (TYPE_BP.equalsIgnoreCase(vitalType)) return "mmHg";
        if (TYPE_SUGAR.equalsIgnoreCase(vitalType)) return "mmol/L";
        if (TYPE_HEART_RATE.equalsIgnoreCase(vitalType)) return "bpm";
        if (TYPE_TEMP.equalsIgnoreCase(vitalType)) return "°F";
        if (TYPE_WEIGHT.equalsIgnoreCase(vitalType)) return "kg";
        return "";
    }

    public static String classify(String vitalType, double primary, double secondary) {
        if (TYPE_BP.equalsIgnoreCase(vitalType)) {
            if (primary >= 140 || secondary >= 90) return "High";
            if (primary >= 120 || secondary >= 80) return "Elevated";
            if (primary < 90 || secondary < 60) return "Low";
            return "Normal";
        }
        if (TYPE_SUGAR.equalsIgnoreCase(vitalType)) {
            if (primary < 3.9) return "Low";
            if (primary <= 7.8) return "Normal";
            if (primary <= 11.0) return "Elevated";
            return "High";
        }
        if (TYPE_HEART_RATE.equalsIgnoreCase(vitalType)) {
            if (primary < 60) return "Low";
            if (primary <= 100) return "Normal";
            return "High";
        }
        if (TYPE_TEMP.equalsIgnoreCase(vitalType)) {
            if (primary < 97.0) return "Low";
            if (primary <= 99.5) return "Normal";
            return "Fever";
        }
        return "Recorded";
    }

    public static boolean isAlertStatus(String status) {
        return "High".equalsIgnoreCase(status)
                || "Low".equalsIgnoreCase(status)
                || "Fever".equalsIgnoreCase(status);
    }
}
