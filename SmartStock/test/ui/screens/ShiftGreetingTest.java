package ui.screens;

import org.junit.jupiter.api.Test;
import services.ShiftGreetings;
import services.ShiftGreetings.*;
import ui.design.DeckersLogoManager;

import javax.swing.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ShiftGreetingTest {
    private final Event eve = ShiftGreetings.defaults().events().get(0);

    @Test void birthdayUsesBalloonsConfettiAndTheEmployeesFirstName() throws Exception {
        var birthday = ShiftGreetings.defaults().birthday();
        assertTrue(birthday.enabled());
        assertEquals(Background.Balloons, birthday.design().background());
        assertEquals(Motion.Confetti, birthday.design().motion());
        assertNotNull(ShiftGreeting.class.getResource("/Images/shift-balloons.png"));
        var card = new ShiftGreeting(new Card(birthday.message(), birthday.design()),
                ShiftGreeting.firstName("Maya Singh", "msingh"));
        assertTrue(card.description.startsWith("Happy Birthday, Maya!"));
        assertFalse(card.description.contains("Singh"));
        assertTrue(card.description.endsWith("From all of us at Deckers"));
        assertFalse(java.util.Arrays.equals(frame(card, .8), frame(card, 1.4)));
    }

    @Test void personalizesTheCardWithoutAccountIdentifiers() throws Exception {
        String name = ShiftGreeting.firstName("  Ana-María   Singh ", "asingh");
        assertEquals("Ana-María", name);
        for (String display : new String[]{null, " ", "asingh", "ana@example.org"})
            assertEquals("", ShiftGreeting.firstName(display, "asingh"));
        var card = new ShiftGreeting(new Card(eve.departure(), eve.design()), name);
        assertTrue(card.description.startsWith("Merry Christmas, Ana-María!"));
        assertTrue(card.description.endsWith("From all of us at Deckers"));
        assertNotNull(ShiftGreeting.class.getResource("/Images/shift-christmas.png"));
        assertTrue(DeckersLogoManager.loadDeckersLogoIcon(ShiftGreeting.class).getIconWidth() > 0);
    }

    @Test void animatesSnowAndRespectsStillModeWithAnImportedImage() throws Exception {
        var winter = new ShiftGreeting(new Card(eve.arrival(), eve.design()), "Maya");
        assertFalse(java.util.Arrays.equals(frame(winter, 1), frame(winter, 2)));
        String image = GreetingEditor.encode(new File("src/Images/Deckers.png"));
        var design = new Design(Background.Custom, image, Motion.Still, Type.Modern, Accent.Mint, 15);
        new Schedule(0, List.of(new Event("Test", eve.date(), true, true, null, eve.departure(), design))).validate();
        var custom = new ShiftGreeting(new Card(eve.departure(), design), "");
        assertArrayEquals(frame(custom, 1), frame(custom, 2));
    }

    @Test void fireworksAnimateAwayFromThePersonalizedMessage() throws Exception {
        assertNotNull(ShiftGreeting.class.getResource("/Images/shift-waterfront.png"));
        var card = ShiftGreetings.defaults().current(java.time.LocalDate.of(2027, 1, 1), Punch.CLOCK_IN).orElseThrow();
        var view = new ShiftGreeting(card, "Maya");
        assertTrue(view.description.startsWith("Happy New Year, Maya!"));
        assertTrue(view.description.endsWith("From all of us at Deckers"));
        var first = frame(view, .45);
        for (double t : new double[]{.8, 1.5, 2.2, 3.1, 29.9}) {
            var next = frame(view, t);
            assertFalse(java.util.Arrays.equals(first, next));
            for (int row = 0; row < 320; row++) {
                int start = row * 480 + 90;
                assertTrue(java.util.Arrays.equals(first, start, start + 300, next, start, start + 300));
            }
        }
    }

    @Test void dismissingRestoresTheOriginalGlassPane() throws Exception {
        var card = new ShiftGreeting(new Card(eve.arrival(), eve.design()), "Maya");
        SwingUtilities.invokeAndWait(() -> {
            var root = new JRootPane();
            var previous = root.getGlassPane();
            var view = new GreetingView(root);
            view.showCard(card);
            assertSame(view, root.getGlassPane());
            assertEquals(card.description, view.getAccessibleContext().getAccessibleName());
            view.dismiss();
            assertSame(previous, root.getGlassPane());
            assertFalse(previous.isVisible());
        });
    }

    private int[] frame(ShiftGreeting card, double t) {
        var image = new BufferedImage(480, 320, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try { card.paint(graphics, 480, 320, t, true); }
        finally { graphics.dispose(); }
        return image.getRGB(0, 0, 480, 320, null, 0, 480);
    }
}
