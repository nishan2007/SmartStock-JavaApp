package ui.screens;

import org.junit.jupiter.api.Test;
import services.DeckersTvStyle;
import services.LanApiClient;
import services.LanApiClient.*;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class DeckersTvEditorTest {
    private CatalogProduct item(int id, int qty) {
        return new CatalogProduct(id, "Notebook " + id, "A5", "Internal", "ITEM-" + id,
                BigDecimal.valueOf(700), "INVENTORY", 1, qty, "Store", "", "", null,
                "Blue", null, null, null);
    }

    private static Stream<Component> all(Component node) {
        Stream<Component> children = node instanceof Container c ?
                Stream.of(c.getComponents()).flatMap(DeckersTvEditorTest::all) : Stream.empty();
        return Stream.concat(Stream.of(node), children);
    }

    private static AbstractButton button(Container panel, String name) {
        return all(panel).filter(AbstractButton.class::isInstance).map(AbstractButton.class::cast)
                .filter(b -> name.equals(b.getText()) || name.equals(b.getAccessibleContext().getAccessibleName()))
                .findFirst().orElseThrow(() -> new AssertionError(name));
    }

    private static JTable table(Container panel) {
        return all(panel).filter(JTable.class::isInstance).map(JTable.class::cast).findFirst().orElseThrow();
    }

    private static void layout(Container c) {
        c.doLayout();
        for (Component next : c.getComponents()) if (next instanceof Container child) layout(child);
    }

    @Test void unavailableIdsStayInOrderButOnlyAvailableProductsCanPlay() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var selected = new AtomicReference<TvAd>();
            var editor = new DeckersTvProducts(selected::set, () -> {}, message -> fail(message));
            try {
                editor.inventory(List.of(item(1, 0), item(2, 3), item(3, 2)));
                editor.editable(true);
                editor.select(List.of(3, 1, 99, 2));
                var order = table(editor.order);
                var inventory = table(editor.browse);
                assertEquals(2, inventory.getRowCount());
                assertEquals(4, order.getRowCount());
                assertEquals("Skipped", order.getValueAt(1, 3));
                assertEquals("Skipped", order.getValueAt(2, 3));
                assertEquals(List.of(3, 2), editor.ads().stream().map(TvAd::productId).toList());
                order.setRowSelectionInterval(3,3);
                button(editor.order, "Move up (Alt + Up)").doClick(0);
                assertEquals(List.of(3, 1, 2, 99), editor.ids());
                assertEquals(2, selected.get().productId());
                order.setRowSelectionInterval(3,3);
                button(editor.order, "Remove").doClick(0);
                assertEquals(List.of(3, 1, 2), editor.ids());
                editor.inventory(List.of(item(1, 4), item(2, 3), item(3, 2)));
                assertEquals(List.of(3,1,2), editor.ads().stream().map(TvAd::productId).toList());
                editor.editable(false);
                assertFalse(inventory.isCellEditable(0,0));
                assertFalse(button(editor.order, "Remove").isEnabled());
            } finally { editor.stop(); }
        });
    }

    @Test void appearanceIsReversibleAndCatalogueControlsPreserveManualSettings() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var editor = new DeckersTvAppearance(() -> {});
            assertEquals(DeckersTvStyle.DEFAULT, editor.value());
            button(editor, "Pop").doClick(0);
            button(editor, "Shuffle products").doClick(0);
            button(editor, "Show price").doClick(0);
            var caption = all(editor).filter(JTextField.class::isInstance).map(JTextField.class::cast)
                    .findFirst().orElseThrow();
            caption.setText("  Shop new arrivals   ");
            var draft = editor.value();
            assertEquals("Shop new arrivals", draft.caption());
            assertEquals(DeckersTvStyle.Design.POP, draft.design());
            assertTrue(draft.hidePrice());
            assertTrue(draft.shuffle());
            editor.setCatalog(true);
            assertFalse(button(editor, "Show price").isVisible());
            assertEquals(draft, editor.value());
            editor.setCatalog(false);
            button(editor, "Reset").doClick(0);
            assertEquals(DeckersTvStyle.DEFAULT, editor.value());
        });
    }

    @Test void editorGuardsTheMainDisplayAndRespondsAtCompactWidth() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var main = new TvScreen("main", "Register", LanApiClient.TV_MAIN, "", List.of(2), 6, false,
                    3, true, true, new TvNow(TvState.IDLE, 3, null, false, 0, 0));
            var linked = new TvPlaylist("books", "Books", List.of(1, 2), 1);
            for (boolean allowed : new boolean[]{true, false}) {
                var editor = new DeckersTvPanel(allowed, () -> {}, (ad,key) -> null);
                try {
                    editor.setSize(940, 535);
                    editor.populate(List.of(item(1,5),item(2,5)), List.of(linked), List.of(main));
                    layout(editor);
                    layout(editor);
                    assertEquals(allowed, button(editor,"Play on main screen…").isEnabled());
                    assertEquals(allowed, button(editor,"Use as till").isEnabled());
                    assertFalse(button(editor,"Assign screens…").isVisible());
                    assertTrue(button(editor,"Play on main screen…").getWidth() > 100);
                    var split = all(editor).filter(JSplitPane.class::isInstance).map(JSplitPane.class::cast)
                            .findFirst().orElseThrow();
                    assertTrue(split.getRightComponent().getWidth() >= 345);
                    assertTrue(split.getLeftComponent().getWidth() >= 385);
                    button(editor,"Enlarge preview").doClick(0);
                    layout(editor);
                    assertFalse(split.getLeftComponent().isVisible());
                    assertTrue(split.getRightComponent().getWidth() > 800);
                    editor.escape();
                    layout(editor);
                    assertTrue(split.getLeftComponent().isVisible());
                    var proof = new BufferedImage(editor.getWidth(), editor.getHeight(), BufferedImage.TYPE_INT_RGB);
                    var g = proof.createGraphics();
                    try { editor.printAll(g); } finally { g.dispose(); }
                } finally { editor.stop(); }
            }
        });
    }
}
