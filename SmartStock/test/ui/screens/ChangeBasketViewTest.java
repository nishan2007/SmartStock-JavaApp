package ui.screens;

import org.junit.jupiter.api.Test;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static ui.design.DeckersPalette.*;

class ChangeBasketViewTest {
    @Test void liveQuantityRestoresCommittedValueOnCancel() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = new ChangeBasketView(new DefaultTableModel(8, 3) {
                @Override public Class<?> getColumnClass(int column) {
                    return column == 1 ? Integer.class : String.class;
                }
            });
            view.table.setValueAt(90, 6, 1);
            view.onQuantityEdit(() -> view.counted.setText(String.valueOf(view.displayedQuantity(6))));
            assertTrue(view.table.editCellAt(6, 1));
            ((JTextField) view.table.getEditorComponent()).setText("110");
            assertEquals("110", view.counted.getText());
            assertEquals(90, view.table.getValueAt(6, 1));
            view.table.getCellEditor().cancelCellEditing();
            assertEquals("90", view.counted.getText());
            assertTrue(view.table.editCellAt(6, 1));
            JTextField editor = (JTextField) view.table.getEditorComponent();
            editor.setText("1.5");
            assertFalse(view.table.getCellEditor().stopCellEditing());
            editor.setText("100");
            assertTrue(view.table.getCellEditor().stopCellEditing());
            assertEquals(100, view.table.getValueAt(6, 1));
        });
    }

    @Test void summaryAndAllRowsFitAfterResize() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var view = new ChangeBasketView(new DefaultTableModel(8, 3));
            view.loading.setVisible(false);
            view.showVariance(BigDecimal.ZERO, "G$0");
            assertEquals("Balanced", view.variance.getText());
            view.showVariance(BigDecimal.valueOf(200), "G$200");
            assertEquals("Extra G$200", view.variance.getText());
            view.showVariance(BigDecimal.valueOf(-200), "G$200");
            assertEquals("Short G$200", view.variance.getText());
            for (var size : new Dimension[]{new Dimension(1366,680), new Dimension(760,600), new Dimension(1920,1000)}) {
                view.setSize(size);
                layout(view);
                assertTrue(view.table.getRowHeight() >= 28);
                assertEquals(view.table.getHeight(), view.table.getCellRect(7, 0, true).getMaxY());
                assertTrue(view.variance.getWidth() >= view.variance.getPreferredSize().width);
                assertTrue(view.update.getWidth() >= view.update.getPreferredSize().width);
                assertEquals(sectionBorder(CORAL), view.table.getGridColor());
            }
        });
    }

    private static void layout(Container parent) {
        parent.doLayout();
        for (Component child : parent.getComponents())
            if (child instanceof Container container) layout(container);
    }
}
