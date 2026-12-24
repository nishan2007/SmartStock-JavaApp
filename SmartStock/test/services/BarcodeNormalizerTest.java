package services;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BarcodeNormalizerTest {
    @Test void requiresConfirmationEvenWhenOneCatalogueIsHidden() {
        for (String prefix : List.of("44AD","ACF","BCSI","HFP","MPS","OCSS","PSH","RCSI","SASH","SHGL","TCST")) {
            org.junit.jupiter.api.Assertions.assertTrue(BarcodeNormalizer.reusedLabel(prefix+"-0001"),prefix);
            org.junit.jupiter.api.Assertions.assertTrue(BarcodeNormalizer.reusedLabel(prefix.toLowerCase(java.util.Locale.ROOT)+" 0001"),prefix);
        }
        org.junit.jupiter.api.Assertions.assertTrue(BarcodeNormalizer.reusedLabel("BLCR-0003"));
        org.junit.jupiter.api.Assertions.assertFalse(BarcodeNormalizer.reusedLabel("RVRS-0001"));
    }

    @Test void normalizesScannerSeparatorsWithoutLosingLeadingZeros() {
        assertEquals("0036000291452", BarcodeNormalizer.normalize(" 0036-000 291452 "));
        assertEquals("ABC123", BarcodeNormalizer.normalize(" abc-123 "));
    }

    @Test void addsAndRemovesValidUpcCheckDigit() {
        assertEquals(List.of("03600029145", "036000291452"),
                BarcodeNormalizer.lookupCandidates("03600029145"));
        assertEquals(List.of("036000291452", "03600029145", "0360002914522"),
                BarcodeNormalizer.lookupCandidates("036000291452"));
    }

    @Test void supportsEan13DataAndValidatedCheckDigit() {
        assertEquals(List.of("400638133393", "4006381333931"),
                BarcodeNormalizer.lookupCandidates("400638133393"));
        assertEquals(List.of("4006381333931", "400638133393"),
                BarcodeNormalizer.lookupCandidates("4006381333931"));
    }

    @Test void doesNotAlterNonNumericIdentifiersBeyondNormalization() {
        assertEquals(List.of("CODE128ABC"), BarcodeNormalizer.lookupCandidates("CODE-128 ABC"));
    }
}
