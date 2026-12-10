package com.example.meditrack.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Checks newly added or edited medicines against the user's saved drug allergies
 * (including common clinical cross-reactivity families) and existing active medicines.
 */
public final class MedicineSafetyChecker {

    private static final Map<String, List<String>> ALLERGY_FAMILIES = new HashMap<>();

    static {
        ALLERGY_FAMILIES.put("penicillin", Arrays.asList("penicillin", "amoxicillin", "ampicillin", "augmentin", "amoxyclav", "cloxacillin", "flucloxacillin"));
        ALLERGY_FAMILIES.put("aspirin", Arrays.asList("aspirin", "ecosprin", "disprin", "nsaid", "ibuprofen", "naproxen", "diclofenac", "ketorolac"));
        ALLERGY_FAMILIES.put("nsaid", Arrays.asList("ibuprofen", "naproxen", "diclofenac", "ketorolac", "aspirin", "indomethacin", "aceclofenac"));
        ALLERGY_FAMILIES.put("sulfa", Arrays.asList("sulfa", "sulfamethoxazole", "cotrimoxazole", "bactrim", "sulfasalazine"));
        ALLERGY_FAMILIES.put("cephalosporin", Arrays.asList("cefixime", "cefuroxime", "ceftriaxone", "cephalexin", "cefpodoxime"));
        ALLERGY_FAMILIES.put("paracetamol", Arrays.asList("paracetamol", "acetaminophen", "napa", "ace", "tylenol", "napadol", "napa extra", "napa extend", "reset", "fast"));
    }

    private MedicineSafetyChecker() {
    }

    public static class SafetyResult {
        public final boolean allergyConflict;
        public final boolean duplicateConflict;
        public final String matchedAllergy;
        public final String duplicateMedicine;

        public SafetyResult(boolean allergyConflict, boolean duplicateConflict,
                            String matchedAllergy, String duplicateMedicine) {
            this.allergyConflict = allergyConflict;
            this.duplicateConflict = duplicateConflict;
            this.matchedAllergy = matchedAllergy;
            this.duplicateMedicine = duplicateMedicine;
        }

        public boolean hasWarning() {
            return allergyConflict || duplicateConflict;
        }

        public String buildWarningMessage(String medName) {
            StringBuilder sb = new StringBuilder();
            if (allergyConflict) {
                sb.append("ALLERGY ALERT: \"").append(medName)
                        .append("\" may conflict with your recorded allergy: \"")
                        .append(matchedAllergy).append("\". Please consult your doctor before taking it.");
            }
            if (duplicateConflict) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append("DUPLICATE MEDICINE: \"").append(duplicateMedicine)
                        .append("\" is already in your active schedule. Make sure you are not doubling your dose.");
            }
            return sb.toString();
        }
    }

    public static SafetyResult checkSafety(String candidateName, String userAllergiesCsv,
                                           List<String> existingMedNames, String editingOriginalName) {
        if (candidateName == null || candidateName.trim().isEmpty()) {
            return new SafetyResult(false, false, null, null);
        }
        String normCandidate = candidateName.trim().toLowerCase(Locale.US);

        // 1. Check allergies
        String matchedAllergy = null;
        if (userAllergiesCsv != null && !userAllergiesCsv.trim().isEmpty()) {
            String[] tokens = userAllergiesCsv.split("[,;\\n]");
            for (String rawAllergy : tokens) {
                String allergy = rawAllergy.trim().toLowerCase(Locale.US);
                if (allergy.length() < 2) continue;

                if (normCandidate.contains(allergy) || allergy.contains(normCandidate)) {
                    matchedAllergy = rawAllergy.trim();
                    break;
                }
                List<String> family = ALLERGY_FAMILIES.get(allergy);
                if (family != null) {
                    for (String member : family) {
                        if (normCandidate.contains(member)) {
                            matchedAllergy = rawAllergy.trim();
                            break;
                        }
                    }
                    if (matchedAllergy != null) break;
                }
            }
        }

        // 2. Check duplicate active medicines
        String duplicateMed = null;
        String normEditing = editingOriginalName != null ? editingOriginalName.trim().toLowerCase(Locale.US) : "";
        if (existingMedNames != null) {
            for (String existing : existingMedNames) {
                if (existing == null) continue;
                String normExisting = existing.trim().toLowerCase(Locale.US);
                if (!normEditing.isEmpty() && normExisting.equals(normEditing)) {
                    continue;
                }
                if (normExisting.equals(normCandidate)) {
                    duplicateMed = existing;
                    break;
                }
            }
        }

        return new SafetyResult(matchedAllergy != null, duplicateMed != null, matchedAllergy, duplicateMed);
    }

    public static List<String> extractNames(List<String> source) {
        return source != null ? source : new ArrayList<>();
    }

    /**
     * Checks if a candidate medication shares an active therapeutic ingredient family
     * (e.g., paracetamol across Napa and Napadol, or NSAIDs) with an existing scheduled medicine.
     */
    public static String findSameIngredientWarning(String candidateName, List<String> existingMedNames) {
        if (candidateName == null || candidateName.trim().isEmpty() || existingMedNames == null) {
            return null;
        }
        String normCandidate = candidateName.trim().toLowerCase(Locale.US);
        for (Map.Entry<String, List<String>> entry : ALLERGY_FAMILIES.entrySet()) {
            String familyName = entry.getKey();
            List<String> members = entry.getValue();
            boolean candidateInFamily = false;
            for (String m : members) {
                if (normCandidate.contains(m)) {
                    candidateInFamily = true;
                    break;
                }
            }
            if (!candidateInFamily) continue;

            for (String existing : existingMedNames) {
                if (existing == null || existing.trim().isEmpty()) continue;
                String normExisting = existing.trim().toLowerCase(Locale.US);
                if (normExisting.equals(normCandidate)) continue;
                for (String m : members) {
                    if (normExisting.contains(m)) {
                        return "Caution: \"" + candidateName.trim() + "\" belongs to the same "
                                + familyName + " family as your active \"" + existing.trim() + "\". Verify dosing with your doctor.";
                    }
                }
            }
        }
        return null;
    }
}
