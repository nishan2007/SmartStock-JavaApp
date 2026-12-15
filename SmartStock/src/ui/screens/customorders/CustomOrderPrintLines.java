package ui.screens.customorders;

import ui.design.DeckersPalette;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Common print text for an add-on, stored in its existing description. */
final class CustomOrderPrintLines extends JScrollPane {
    static final int MAX_COUNT = 100;
    private final JPanel rows = new JPanel(new GridBagLayout());
    private final List<JTextField> inputs = new ArrayList<>();
    private final Consumer<JComponent> styleInput;
    private int visibleCount;

    CustomOrderPrintLines(Consumer<JComponent> styleInput) {
        this.styleInput = styleInput;
        rows.setBackground(DeckersPalette.surface());
        setViewportView(rows);
        setHorizontalScrollBarPolicy(HORIZONTAL_SCROLLBAR_NEVER);
        setVisible(false);
    }

    static int count(String input) {
        try {
            return Math.max(0, Integer.parseInt(input.strip()));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    void showFields(int count) {
        int nextCount = count >= 2 && count <= MAX_COUNT ? count : 0;
        if (visibleCount == nextCount) return;
        visibleCount = nextCount;
        rows.removeAll();
        for (int i = 0; i < visibleCount; i++) {
            if (i == inputs.size()) {
                JTextField input = new JTextField(24);
                styleInput.accept(input);
                inputs.add(input);
            }
            JTextField input = inputs.get(i);
            JLabel label = new JLabel("Line " + (i + 1));
            label.setForeground(DeckersPalette.text());
            label.setLabelFor(input);
            GridBagConstraints cell = new GridBagConstraints();
            cell.gridy = i;
            cell.insets = new Insets(2, 6, 2, 6);
            cell.anchor = GridBagConstraints.WEST;
            rows.add(label, cell);
            cell.gridx = 1;
            cell.weightx = 1;
            cell.fill = GridBagConstraints.HORIZONTAL;
            rows.add(input, cell);
        }
        if (visibleCount > 0) {
            int rowHeight = inputs.get(0).getPreferredSize().height + 4;
            setPreferredSize(new Dimension(rows.getPreferredSize().width, Math.min(visibleCount, 3) * rowHeight + 4));
        }
        setVisible(visibleCount > 0);
        revalidate();
        repaint();
    }

    void restore(int count, List<String> saved) {
        showFields(count);
        for (int i = 0; i < Math.min(saved.size(), inputs.size()); i++) inputs.get(i).setText(saved.get(i));
    }

    void clear() {
        inputs.forEach(input -> input.setText(""));
    }

    String describe(String description) {
        List<String> lines = inputs.subList(0, visibleCount).stream().map(input -> input.getText().strip()).toList();
        return new Content(description, lines).format();
    }

    record Content(String description, List<String> lines) {
        String format() {
            if (lines.stream().allMatch(String::isBlank)) return description;
            StringBuilder content = new StringBuilder(description);
            for (int i = 0; i < lines.size(); i++) {
                if (!content.isEmpty()) content.append('\n');
                content.append(prefix(i));
                if (!lines.get(i).isBlank()) content.append(' ').append(lines.get(i));
            }
            return content.toString();
        }
    }

    static Content read(String saved) {
        if (saved == null) return new Content("", List.of());
        int start = saved.lastIndexOf("\n" + prefix(0)) + 1;
        String[] entries = saved.substring(start).split("\n");
        if (entries.length < 2 || entries.length > MAX_COUNT) return new Content(saved, List.of());
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < entries.length; i++) {
            String label = prefix(i);
            if (!entries[i].startsWith(label)) return new Content(saved, List.of());
            lines.add(entries[i].substring(label.length()).strip());
        }
        return new Content(start == 0 ? "" : saved.substring(0, start - 1), List.copyOf(lines));
    }

    private static String prefix(int index) {
        return "Print line " + (index + 1) + ":";
    }
}
