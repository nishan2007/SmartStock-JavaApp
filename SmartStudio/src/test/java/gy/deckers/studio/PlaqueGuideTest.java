package gy.deckers.studio;

import org.junit.jupiter.api.Test;
import services.LanApiClient.SublimationTemplate;

import java.awt.geom.Area;
import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlaqueGuideTest {
    private static SublimationTemplate plaque(long id, String name) {
        return new SublimationTemplate(23, id, "Sublimation plaque", name, null,
                BigDecimal.valueOf(5), BigDecimal.valueOf(8), "IN");
    }

    @Test void contoursFitThePrintableAreaAfterBleedChanges() {
        for (String name : List.of("Diamond", "Tall Star", "Blue Flame with star", "Irregular Pentagon",
                "Hearts BXP13", "Pointed Top", "Curved Top", "Rounded Pentagon", "Curved Shield")) {
            var template = plaque(1, name);
            var doc = SublimationSheet.withBleed(SublimationSheet.from(template, 3).document(template), 5);
            var area = new Area(SublimationSheet.printableOutline(doc));
            assertFalse(area.isRectangular(), name);
            var bounds = area.getBounds2D();
            assertEquals(5, bounds.getX(), .001, name);
            assertEquals(5, bounds.getY(), .001, name);
            assertEquals(127, bounds.getWidth(), .001, name);
            assertEquals(203.2, bounds.getHeight(), .001, name);
        }
    }

    @Test void sameSizeDifferentFacesStaySelectableAndCanUpdateLegacyFiles() {
        var curved = plaque(1, "Curved top");
        var pointed = plaque(2, "Pointed top");
        assertEquals(2, SublimationTemplateGroup.group(List.of(curved, pointed, plaque(3, "Curved top"))).size());
        var doc = SublimationSheet.from(curved, 3).document(plaque(4, "Other"));
        assertTrue(new Area(SublimationSheet.printableOutline(doc)).isRectangular());
        PlaqueGuide.applySelection(doc, curved);
        assertEquals("curved", doc.copy().sublimationPlaqueShape);
        PlaqueGuide.applySelection(doc, pointed);
        assertEquals("pointed", doc.sublimationPlaqueShape);
        doc.width += 1;
        PlaqueGuide.applySelection(doc, curved);
        assertEquals("pointed", doc.sublimationPlaqueShape);
        assertNull(PlaqueGuide.identify(new SublimationTemplate(1, 1L, "Heart mug", "Star", null,
                BigDecimal.ONE, BigDecimal.ONE, "IN")));
    }
}
