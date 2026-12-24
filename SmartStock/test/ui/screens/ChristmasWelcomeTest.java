package ui.screens;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class ChristmasWelcomeTest {
    @Test void switchesAtTheChristmasSeasonBoundariesEveryYear() {
        for (int year : new int[]{2026, 2027, 2028}) {
            assertNull(ChristmasWelcome.titleFor(LocalDate.of(year, 11, 30)));
            assertEquals("Merry Christmas!", ChristmasWelcome.titleFor(LocalDate.of(year, 12, 1)));
            assertEquals("Happy Christmas Eve!", ChristmasWelcome.titleFor(LocalDate.of(year, 12, 24)));
            assertEquals("Merry Christmas!", ChristmasWelcome.titleFor(LocalDate.of(year, 12, 25)));
            assertEquals("Happy Boxing Day!", ChristmasWelcome.titleFor(LocalDate.of(year, 12, 26)));
            assertNull(ChristmasWelcome.titleFor(LocalDate.of(year, 12, 27)));
            assertNull(ChristmasWelcome.titleFor(LocalDate.of(year + 1, 1, 1)));
        }
    }

    @Test void supportsWideArtworkAndAnAccessibleGreetingWhileLoading() throws Exception {
        var resource = ChristmasWelcome.class.getResource("/Images/welcome-christmas.png");
        assertNotNull(resource);
        var artwork = ImageIO.read(resource);
        assertTrue(artwork.getWidth() > 2 * artwork.getHeight());
        SwingUtilities.invokeAndWait(() -> {
            ChristmasWelcome banner = new ChristmasWelcome(null, null);
            banner.setGreeting("Happy Christmas Eve!", "Deckers");
            assertEquals("Happy Christmas Eve! Welcome to Deckers", banner.getAccessibleContext().getAccessibleName());
            assertFalse(banner.isFocusable());
            for (var size : new Dimension[]{new Dimension(800, 130), new Dimension(900, 188), new Dimension(1876, 188)}) {
                banner.setSize(size);
                var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = image.createGraphics();
                try { banner.printAll(g); }
                finally { g.dispose(); }
                assertEquals(banner.getBackground().getRGB(), image.getRGB(0, 0));
            }
        });
    }
}
