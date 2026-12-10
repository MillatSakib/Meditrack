package com.example.meditrack.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java heuristic parser that converts raw on-device OCR text from a paper prescription
 * into structured Doctor Name, Diagnosis, and Medication Details fields.
 */
public final class PrescriptionOcrParser {

    private static final Pattern DOCTOR_PATTERN = Pattern.compile(
            "(?i)(?:prof\\.?\\s*)?(?:dr\\.?|doctor)\\s+([A-Za-z][A-Za-z.\\s]{2,40})");
    private static final Pattern DIAGNOSIS_PATTERN = Pattern.compile(
            "(?i)(?:diagnosis|dx|c/c|chief\\s*complaint|impression)\\s*[:\\-]?\\s*(.+)");

    private PrescriptionOcrParser() {
    }

    public static class ParsedPrescription {
        public final String doctorName;
        public final String diagnosis;
        public final String details;

        public ParsedPrescription(String doctorName, String diagnosis, String details) {
            this.doctorName = doctorName;
            this.diagnosis = diagnosis;
            this.details = details;
        }
    }

    public static ParsedPrescription parse(String rawOcrText) {
        if (rawOcrText == null || rawOcrText.trim().isEmpty()) {
            return new ParsedPrescription("", "", "");
        }

        String doctor = "";
        String diagnosis = "";
        List<String> detailLines = new ArrayList<>();

        String[] lines = rawOcrText.split("\\r?\\n");
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            if (doctor.isEmpty()) {
                Matcher dm = DOCTOR_PATTERN.matcher(line);
                if (dm.find()) {
                    doctor = cleanField(dm.group(1));
                    continue;
                }
            }

            if (diagnosis.isEmpty()) {
                Matcher dx = DIAGNOSIS_PATTERN.matcher(line);
                if (dx.find()) {
                    diagnosis = cleanField(dx.group(1));
                    continue;
                }
            }

            detailLines.add(line);
        }

        StringBuilder detailsBuilder = new StringBuilder();
        for (int i = 0; i < detailLines.size(); i++) {
            if (i > 0) detailsBuilder.append("\n");
            detailsBuilder.append(detailLines.get(i));
        }

        return new ParsedPrescription(doctor, diagnosis, detailsBuilder.toString().trim());
    }

    private static String cleanField(String s) {
        if (s == null) return "";
        String cleaned = s.replaceAll("[,;:\\-]+$", "").trim();
        if (cleaned.length() > 60) {
            cleaned = cleaned.substring(0, 60).trim();
        }
        return cleaned;
    }
}
