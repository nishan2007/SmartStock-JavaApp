package ui.screens;

import services.LanApiClient.DrawerCountEvent;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.print.PrinterException;
import java.math.BigDecimal;
import java.util.List;

import static javax.swing.BorderFactory.*;
import static ui.design.DeckersPalette.*;
import static ui.screens.BalanceSheetUi.*;
import static ui.screens.DrawerHistory.*;

final class DrawerHistoryView extends JPanel {
    private final DrawerHistory history;
    private final DefaultListModel<Integer> visible = new DefaultListModel<>();
    final JList<Integer> timeline = new JList<>(visible);
    final JComboBox<String> filter = new JComboBox<>(new String[]{"All events", "Handovers", "Count edits", "Closing", "Corrections"});
    final JButton edits = button("Show count edits");
    private final JPanel detail = panel();
    private boolean expanded;
    private boolean filtering;

    static void show(JFrame owner, DrawerHistory history, Icon logo) {
        JDialog dialog = new JDialog(owner, "Drawer History", true);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var view = new DrawerHistoryView(history, logo, dialog::dispose);
        dialog.setContentPane(view);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.setSize(Math.min(1740, (int)(owner.getWidth() * .96)), Math.min(980, (int)(owner.getHeight() * .94)));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    DrawerHistoryView(DrawerHistory history, Icon logo, Runnable close) {
        super(new BorderLayout());
        this.history = history;
        setBackground(background());
        JPanel body = panel();
        body.setBorder(createEmptyBorder(12, 16, 12, 16));
        JPanel header = panel();
        JLabel title = label("Drawer History", 25, true);
        title.setIcon(logo);
        title.setIconTextGap(12);
        header.add(title, BorderLayout.WEST);
        int closed = history.closingIndex();
        JLabel drawer = plain(history.drawer(), 16);
        drawer.setFont(drawer.getFont().deriveFont(Font.BOLD));
        drawer.setToolTipText(history.drawer());
        JPanel identity = panel();
        identity.add(drawer);
        JPanel metadata = row(label("Session #" + history.session().sessionId(), 15, true));
        if (closed >= 0) {
            JLabel status = label("Closed", 14, true);
            status.setOpaque(true);
            status.setBorder(createEmptyBorder(4, 9, 4, 9));
            status.setBackground(tileHover(new Color(34,139,34)));
            status.setForeground(matched());
            metadata.add(status);
            metadata.add(label(history.when(history.events().get(closed), true), 14, false));
        }
        identity.add(metadata, BorderLayout.EAST);
        header.add(identity);
        JButton print = button("Print history");
        print.setEnabled(!history.events().isEmpty());
        print.addActionListener(e -> printHistory());
        header.add(print, BorderLayout.EAST);
        if (history.session().inferred()) header.add(label("Legacy balance sheet: session match inferred from store, period and row label.", 14, true), BorderLayout.SOUTH);
        body.add(header, BorderLayout.NORTH);
        JPanel activity = panel();
        activity.add(filter, BorderLayout.NORTH);
        filter.getAccessibleContext().setAccessibleName("Filter drawer events");
        filter.addActionListener(e -> refreshTimeline());
        timeline.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        timeline.setBackground(surface());
        timeline.setCellRenderer(this::entry);
        timeline.getAccessibleContext().setAccessibleName("Drawer activity");
        timeline.addListSelectionListener(e -> {
            if (!filtering && !e.getValueIsAdjusting()) selectEvent();
        });
        JScrollPane scroll = new JScrollPane(timeline);
        scroll.setBorder(createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        activity.add(scroll);
        edits.addActionListener(e -> { expanded = !expanded; refreshTimeline(); });
        activity.add(edits, BorderLayout.SOUTH);
        JPanel sidebar = section("Activity", activity);
        sidebar.setPreferredSize(new Dimension(300, 0));
        JPanel main = panel();
        main.add(sidebar, BorderLayout.WEST);
        main.add(detail);
        body.add(main);
        JPanel bottom = panel();
        bottom.add(label("Local time · " + history.zone().getId().replace('_', ' '), 13, false));
        JButton done = new JButton("Done");
        done.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        done.setBackground(PRIMARY_RED);
        done.setForeground(Color.WHITE);
        done.setFont(done.getFont().deriveFont(Font.BOLD, 16f));
        done.setBorder(createEmptyBorder(10, 42, 10, 42));
        done.addActionListener(e -> close.run());
        bottom.add(done, BorderLayout.EAST);
        body.add(bottom, BorderLayout.SOUTH);
        add(page(body, 1120, 612));
        refreshTimeline();
    }

    private Component entry(JList<? extends Integer> list, Integer index, int position, boolean selected, boolean focus) {
        DrawerCountEvent event = history.events().get(index);
        String date = history.when(event,true);
        JPanel item = new JPanel(new BorderLayout());
        item.setBackground(surface());
        if (position == 0 || !history.when(history.events().get(visible.get(position-1)),true).equals(date)) {
            JLabel day = label(date, 14, true);
            day.setOpaque(true);
            day.setBackground(tableHeader(CORAL));
            day.setBorder(createEmptyBorder(6, 10, 6, 10));
            item.add(day, BorderLayout.NORTH);
        }
        JPanel line = new JPanel(new GridLayout(3, 1, 0, 3));
        line.setBackground(selected ? tileHover(CORAL) : surface());
        line.setBorder(createEmptyBorder(10, 8, 10, 6));
        line.add(label(history.when(event,false) + "    ·    #" + event.revision(), 13, false));
        line.add(label(DrawerHistory.action(event), 15, true));
        line.add(plain(cashier(event), 14));
        JPanel track = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D pen = (Graphics2D) g.create();
                pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                pen.setColor(border());
                pen.fillRect(12, position == 0 ? 19 : 0, 2, position == visible.size()-1 ? 20 : getHeight());
                pen.setColor(getBackground());
                pen.fillOval(7, 13, 12, 12);
                pen.setColor(selected ? CORAL : accent());
                pen.setStroke(new BasicStroke(2.5f));
                pen.drawOval(7, 13, 12, 12);
                pen.dispose();
            }
        };
        track.setBackground(line.getBackground());
        track.setBorder(createEmptyBorder(0, 21, 0, 0));
        track.add(line);
        item.add(track);
        return item;
    }

    private static JLabel plain(String value, int size) {
        JLabel label = label("", size, false);
        label.putClientProperty("html.disable", true);
        label.setText(value);
        label.setToolTipText(value);
        return label;
    }

    private void refreshTimeline() {
        Integer previous = timeline.getSelectedValue();
        filtering = true;
        visible.clear();
        int hidden = 0;
        for (int i = 0; i < history.events().size(); i++) {
            String type = history.events().get(i).eventType();
            boolean edit = type.equals("COUNT_EDIT");
            if (edit) hidden++;
            boolean include = switch (filter.getSelectedIndex()) {
                case 1 -> type.equals("HANDOVER");
                case 2 -> edit || type.equals("CLEAR") || type.equals("FLOAT_CALCULATED");
                case 3 -> type.equals("CLOSE");
                case 4 -> type.equals("CORRECTION");
                default -> !edit || expanded;
            };
            if (include) visible.addElement(i);
        }
        edits.setVisible(hidden > 0 && filter.getSelectedIndex() == 0);
        edits.setText((expanded ? "Hide" : "Show") + " count edits (" + hidden + ")");
        int target = previous == null ? -1 : visible.indexOf(previous);
        if (target < 0) target = visible.indexOf(history.closingIndex());
        if (target < 0) target = visible.size() - 1;
        if (target >= 0) {
            timeline.setSelectedIndex(target);
            int selected = target;
            SwingUtilities.invokeLater(() -> timeline.ensureIndexIsVisible(selected));
        }
        filtering = false;
        selectEvent();
    }

    private void selectEvent() {
        detail.removeAll();
        Integer index = timeline.getSelectedValue();
        if (index == null) {
            detail.add(label(history.events().isEmpty() ? "No recorded history for this draw." : "No matching events.", 17, true), BorderLayout.NORTH);
        } else {
            var event = history.events().get(index);
            JPanel info = panel();
            String device = event.deviceName() == null ? "" : "    ·    " + event.deviceName();
            info.add(plain(cashier(event) + device + "    ·    " + history.when(event, true) + " " + history.when(event,false), 15), BorderLayout.NORTH);
            String notes = history.details(index);
            if (!notes.isBlank()) {
                JTextArea area = new JTextArea(notes, Math.min(3, notes.lines().mapToInt(s -> 1 + s.length()/95).sum()), 1);
                area.setEditable(false);
                area.setLineWrap(true);
                area.setWrapStyleWord(true);
                area.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
                area.setBackground(surface());
                area.setForeground(muted());
                area.setCaretPosition(0);
                JScrollPane reasons = new JScrollPane(area);
                reasons.setBorder(createEmptyBorder());
                info.add(reasons);
            }
            detail.add(section(DrawerHistory.action(event), info), BorderLayout.NORTH);
            JPanel tables = new JPanel(new GridLayout(1, 2, 10, 0));
            tables.setOpaque(false);
            tables.add(breakdown(event,false));
            tables.add(breakdown(event,true));
            detail.add(tables);
        }
        detail.revalidate();
        detail.repaint();
    }

    private static Color matched() {
        return dark() ? new Color(111,220,126) : new Color(24,122,38);
    }

    private JPanel totals(String caption, BigDecimal expected, BigDecimal counted) {
        Metric expectedMetric = new Metric("Expected"), countedMetric = new Metric(caption), delta = new Metric("Variance");
        for (Metric metric : new Metric[]{expectedMetric, countedMetric, delta}) {
            metric.setBorder(createEmptyBorder(5, 8, 5, 8));
            metric.value.setFont(metric.value.getFont().deriveFont(17f));
        }
        expectedMetric.showAmount(amount(expected));
        countedMetric.showAmount(amount(counted));
        if (expected != null && counted != null) {
            BigDecimal variance = counted.subtract(expected);
            delta.showAmount(amount(variance));
            delta.value.setForeground(variance.signum() == 0 ? matched()
                    : dark() ? CORAL : blend(CORAL, Color.BLACK, .32));
        }
        return strip(expectedMetric, countedMetric, delta);
    }

    private JPanel breakdown(DrawerCountEvent event, boolean overseas) {
        JPanel content = panel();
        List<String[]> values = rows(event, overseas);
        if (!overseas)
            content.add(totals("OPEN".equals(event.eventType()) ? "Opening float" : "Counted",
                    event.expectedCash(), event.countedCash()), BorderLayout.NORTH);
        else if (overseasTotal(event) != null || event.overseasExpected() != null)
            content.add(totals(event.overseasCounted() == null ? "Draft subtotal" : "Counted",
                    event.overseasExpected(), overseasTotal(event)), BorderLayout.NORTH);
        if (values.isEmpty()) {
            JLabel empty = label("Note breakdown not recorded", 15, false);
            empty.setHorizontalAlignment(SwingConstants.CENTER);
            content.add(empty);
        } else {
            var model = new DefaultTableModel(values.toArray(String[][]::new), columns(overseas)) {
                @Override public boolean isCellEditable(int r, int c) { return false; }
            };
            JTable table = new JTable(model);
            table.getAccessibleContext().setAccessibleName(overseas ? "Overseas notes" : "Register notes");
            JScrollPane pane = tablePane(table, overseas ? new int[]{1,2} : new int[]{1,2,3});
            for (int i=0; i<table.getColumnCount(); i++) table.getColumnModel().getColumn(i).setPreferredWidth(110);
            pane.getViewport().addChangeListener(e -> {
                int height = Math.max(22, Math.min(72, pane.getViewport().getHeight()/model.getRowCount()));
                if (table.getRowHeight() != height) table.setRowHeight(height);
                int fontSize = height >= 40 && table.getWidth() >= 500 ? 16 : 14;
                if (table.getFont().getSize() != fontSize) table.setFont(table.getFont().deriveFont((float)fontSize));
            });
            content.add(pane);
        }
        if (overseas && event.overseasCounted() != null)
            content.add(label("To store fund    " + amount(event.overseasCounted()), 15, true), BorderLayout.SOUTH);
        if (!overseas && event.floatTotal() != null && event.complete())
            content.add(label("Float " + amount(event.floatTotal()) + "    ·    Removed " + amount(event.cashInHand()), 14, true), BorderLayout.SOUTH);
        return section(overseas ? "Overseas order cash" : "Register cash", content);
    }

    private void printHistory() {
        JEditorPane report = new JEditorPane("text/html", history.printHtml());
        report.setEditable(false);
        try {
            report.print(null, new java.text.MessageFormat("Page {0}"));
        } catch (PrinterException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Unable to print history", JOptionPane.ERROR_MESSAGE);
        }
    }
}
