package services;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Normalizes scanner input without discarding meaningful identifier characters. */
public final class BarcodeNormalizer {
    private BarcodeNormalizer() {
    }

    public static String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("[\\s-]+", "").toUpperCase(Locale.ROOT);
    }

    // Labels issued to multiple owners before SKU immutability. A branch may hide
    // one owner (archived, no active sizes, or excluded from POS).
    private static final java.util.Set<String> REUSED = java.util.Set.of(
            "CSBR0001","CSBR0002","BPS0001","BPS0002","BRBR0001","BRBR0003",
            "TWTW0008","11KI0001","11KI0003","BLCR0001","BLCR0002","BLCR0003",
            "BLBL0001","BLBL0002","BLBL0003","BLBL0004","BLBL0005","BLBL0006","BLBL0007",
            "BLBL0008","BLBL0009","BLBL0010","BLBL0011","BLBL0013","BLBL0014","BLBL0015",
            "BLBL0016","BLBL0017","BLBL0018","BLBL0019","WHWH0001","WHWH0002","WHWH0003",
            // Rosehall legacy variants sharing a label with a different Skeldon variant.
            "20200001","20200002","20200003","20200004","20200005","30300001","30300003",
            "ACAC0001","ACAC0003","BABA0002","BABA0004","BRBR0002","BRBR0004",
            "CLCL0002","CLCL0003","CLCL0004","CSCS0007","CSCS0008","CSCS0009","CSCS0010","CSCS0011",
            "DADA0001","DADA0003","LGLG0001","LGLG0004","MSMS0001","MSMS0002","MSMS0003",
            "MSMS0004","MSMS0005","NANA0001","NANA0002","NANA0003","SPSP0002","SPSP0004",
            "TWHR0001","TWHR0003","TWHR0004","YLYL0001","YLYL0004",
            // Shared across regular products, custom items and their variants.
            "44AD0001","ACF0001","BCSI0001","HFP0001","MPS0001","OCSS0001",
            "PSH0001","RCSI0001","SASH0001","SHGL0001","TCST0001");

    public static boolean reusedLabel(String code) {
        return REUSED.contains(normalize(code));
    }

    public static List<String> lookupCandidates(String value) {
        String normalized = normalize(value);
        if (normalized.isEmpty()) {
            return List.of();
        }

        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        candidates.add(normalized);
        if (!normalized.chars().allMatch(Character::isDigit)) {
            return List.copyOf(candidates);
        }

        if (normalized.length() == 11) {
            candidates.add(normalized + checkDigit(normalized));
        } else if (normalized.length() == 12) {
            String data = normalized.substring(0, 11);
            if (normalized.charAt(11) == checkDigit(data)) {
                candidates.add(data);
            }
            candidates.add(normalized + checkDigit(normalized));
        } else if (normalized.length() == 13) {
            String data = normalized.substring(0, 12);
            if (normalized.charAt(12) == checkDigit(data)) {
                candidates.add(data);
            }
        }
        return List.copyOf(candidates);
    }

    static char checkDigit(String digits) {
        int sum = 0;
        boolean weightThree = true;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int digit = digits.charAt(i) - '0';
            sum += digit * (weightThree ? 3 : 1);
            weightThree = !weightThree;
        }
        return (char) ('0' + ((10 - (sum % 10)) % 10));
    }
}
