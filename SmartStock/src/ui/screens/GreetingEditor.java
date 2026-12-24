package ui.screens;

import managers.SessionManager;
import services.LanApiClient;
import services.ShiftGreetings;
import services.ShiftGreetings.*;
import services.ShiftGreetings.Event;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

final class GreetingEditor extends JDialog {
    private final int location = SessionManager.getCurrentLocationId();
    private final Integer manager = SessionManager.getCurrentUserId();
    private final JComboBox<String> events = new JComboBox<>();
    private final JTextField name = new JTextField(16), date = new JTextField(10);
    private final JCheckBox annual = new JCheckBox("Every year"), enabled = new JCheckBox("Enabled");
    private final JPanel dateRow = row(label("Date (YYYY-MM-DD)"), date, annual);
    private final JPanel birthdayNote = row(label("Uses the employee’s birthday at clock-in each year."));
    private final JPanel departurePanel = new JPanel(new BorderLayout(6, 5));
    private final JCheckBox[] use = {new JCheckBox("Clock in"), new JCheckBox("Clock out")};
    private final JTextField[] heading = {new JTextField(), new JTextField()};
    private final JTextArea[] body = {new JTextArea(3, 28), new JTextArea(3, 28)};
    private final JComboBox<Background> background = new JComboBox<>(Background.values());
    private final JComboBox<Motion> motion = new JComboBox<>(Motion.values());
    private final JComboBox<ShiftGreetings.Type> type = new JComboBox<>(ShiftGreetings.Type.values());
    private final JComboBox<Accent> accent = new JComboBox<>(Accent.values());
    private final JSpinner seconds = new JSpinner(new SpinnerNumberModel(10, 5, 30, 1));
    private final JComboBox<String> sample = new JComboBox<>(new String[]{"Clock in", "Clock out"});
    private final GreetingView preview = new GreetingView(null);
    private final JLabel status = DeckersSwing.metaLabel("Loading greeting cards…");
    private final Timer debounce = new Timer(200, e -> preview());
    private final JButton remove = button("Delete", DeckersPalette.CORAL);
    private final JButton save = button("Save event", DeckersPalette.PURPLE);
    private final JButton create = button("New event", DeckersPalette.ORANGE);
    private final JButton upload = button("Import image", DeckersPalette.PURPLE);
    private Schedule schedule;
    private int index = -1;
    private boolean loading, dirty;
    private boolean editingBirthday;
    private String image;
    private long version;

    static void open(JFrame owner) {
        var editor = new GreetingEditor(owner);
        editor.request(null, 0);
        editor.setVisible(true);
    }

    private GreetingEditor(JFrame owner) {
        super(owner, "Greeting Cards  •  " + SessionManager.getCurrentLocationName(), true);
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) {
                if (discard()) dispose();
            }
        });
        debounce.setRepeats(false);
        JPanel main = DeckersSwing.panel();
        main.setLayout(new BorderLayout(12, 12));
        main.setBorder(new EmptyBorder(16, 16, 16, 16));
        setContentPane(main);
        JPanel bar = row(DeckersSwing.totalLabel("Greeting cards", true), events, create, remove);
        events.setPreferredSize(new Dimension(295, 33));
        main.add(bar, BorderLayout.NORTH);

        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setBorder(new EmptyBorder(8, 10, 8, 10));
        form.add(row(label("Event"), name, enabled));
        form.add(dateRow);
        form.add(birthdayNote);
        for (int i = 0; i < 2; i++) {
            int side = i;
            JPanel section = i == 0 ? new JPanel(new BorderLayout(6, 5)) : departurePanel;
            DeckersSwing.styleBand(section, i == 0 ? DeckersPalette.PURPLE : DeckersPalette.ORANGE,
                    new Insets(6, 8, 8, 8));
            JPanel header = new JPanel(new BorderLayout(6, 0));
            header.setOpaque(false);
            header.add(use[i], BorderLayout.WEST);
            header.add(heading[i], BorderLayout.CENTER);
            heading[i].setToolTipText("Heading, up to 40 characters. The employee’s first name is added automatically.");
            body[i].setLineWrap(true);
            body[i].setWrapStyleWord(true);
            body[i].setToolTipText("Message, up to 150 characters");
            body[i].setFont(name.getFont());
            section.add(header, BorderLayout.NORTH);
            section.add(new JScrollPane(body[i]), BorderLayout.CENTER);
            form.add(Box.createVerticalStrut(8));
            section.setAlignmentX(Component.LEFT_ALIGNMENT);
            form.add(section);
            use[i].addActionListener(e -> {
                setMessageEnabled(side);
                sample.setSelectedIndex(use[side].isSelected() ? side : 1 - side);
                changed();
            });
            FocusAdapter focus = new FocusAdapter() {
                @Override public void focusGained(FocusEvent e) { sample.setSelectedIndex(side); }
            };
            heading[i].addFocusListener(focus);
            body[i].addFocusListener(focus);
        }
        form.add(row(label("Background"), background, upload));
        form.add(row(label("Typeface"), type, label("Accent"), accent));
        form.add(row(label("Animation"), motion, seconds, label("seconds")));
        JScrollPane scroll = new JScrollPane(form);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.setPreferredSize(new Dimension(445, 510));
        main.add(scroll, BorderLayout.WEST);
        JPanel right = new JPanel(new BorderLayout(0, 8));
        right.setOpaque(false);
        right.add(row(label("Live preview"), sample), BorderLayout.NORTH);
        right.add(preview, BorderLayout.CENTER);
        right.add(label("The employee’s first name is added automatically."), BorderLayout.SOUTH);
        main.add(right, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(12, 0));
        bottom.setOpaque(false);
        bottom.add(status, BorderLayout.CENTER);
        JButton close = button("Close", DeckersPalette.ORANGE);
        bottom.add(row(close, save), BorderLayout.EAST);
        main.add(bottom, BorderLayout.SOUTH);
        close.addActionListener(e -> { if (discard()) dispose(); });
        sample.addActionListener(e -> debounce.restart());
        save.addActionListener(e -> persist(false));
        remove.addActionListener(e -> persist(true));
        create.addActionListener(e -> newEventMenu());
        upload.addActionListener(e -> importImage());
        events.addActionListener(e -> {
            if (loading || events.getSelectedIndex() == index) return;
            if (discard()) select(events.getSelectedIndex());
            else events.setSelectedIndex(index);
        });
        DocumentListener listener = new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { changed(); }
            public void removeUpdate(DocumentEvent e) { changed(); }
            public void changedUpdate(DocumentEvent e) { changed(); }
        };
        for (var field : List.of(name, date, heading[0], heading[1], body[0], body[1]))
            field.getDocument().addDocumentListener(listener);
        for (var box : List.of(background, motion, type, accent)) box.addActionListener(e -> changed());
        enabled.addActionListener(e -> changed());
        annual.addActionListener(e -> changed());
        seconds.addChangeListener(e -> changed());
        Rectangle bounds = owner.getGraphicsConfiguration().getBounds();
        setSize(Math.min(1150, bounds.width - 40), Math.min(710, bounds.height - 80));
        setLocationRelativeTo(owner);
    }

    private static JLabel label(String text) { return DeckersSwing.metaLabel(text); }

    private static JButton button(String text, Color color) {
        JButton button = new JButton(text);
        DeckersSwing.styleUtilityButton(button, color);
        return button;
    }

    private static JPanel row(Component... children) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 5));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setOpaque(false);
        for (Component component : children) panel.add(component);
        return panel;
    }

    private void changed() {
        if (loading) return;
        dirty = true;
        status.setText("Unsaved changes");
        debounce.restart();
    }

    private boolean discard() {
        return !dirty || JOptionPane.showConfirmDialog(this, "Discard unsaved changes?", "Greeting Cards",
                JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
    }

    private void setMessageEnabled(int i) {
        heading[i].setEnabled(use[i].isSelected());
        body[i].setEnabled(use[i].isSelected());
    }

    private void newEventMenu() {
        JPopupMenu menu = new JPopupMenu();
        menu.add("Blank event").addActionListener(e -> { if (discard()) select(-1); });
        menu.addSeparator();
        for (Event template : ShiftGreetings.defaults().events()) {
            menu.add(template.name()).addActionListener(e -> {
                if (discard()) {
                    select(-1, template);
                    changed();
                }
            });
        }
        menu.show(create, 0, create.getHeight());
    }

    private void select(int selected) {
        if (selected == schedule.events().size()) {
            var birthday = schedule.birthday();
            select(selected, new Event("Employee birthdays", null, true, birthday.enabled(),
                    birthday.message(), null, birthday.design()));
            return;
        }
        Event event = selected >= 0 ? schedule.events().get(selected) : new Event("New event",
                ShiftGreetings.storeDate(Instant.now(), SessionManager.getCurrentLocationTimezone()), false, true,
                new Message("Welcome", "We’re glad you’re here today."),
                new Message("Thank you", "We appreciate everything you do for our team."),
                new Design(Background.Midnight, null, Motion.Confetti, ShiftGreetings.Type.Modern, Accent.Gold, 10));
        select(selected, event);
    }

    private void select(int selected, Event event) {
        loading = true;
        index = selected;
        editingBirthday = index == schedule.events().size();
        events.setSelectedIndex(index);
        events.setToolTipText(event.name());
        dateRow.setVisible(!editingBirthday);
        birthdayNote.setVisible(editingBirthday);
        departurePanel.setVisible(!editingBirthday);
        configureControls();
        name.setText(event.name());
        date.setText(editingBirthday ? "" : event.date().toString());
        annual.setSelected(event.annual());
        enabled.setSelected(event.enabled());
        for (int i = 0; i < 2; i++) {
            Message message = i == 0 ? event.arrival() : event.departure();
            use[i].setSelected(message != null);
            heading[i].setText(message == null ? "" : message.heading());
            body[i].setText(message == null ? "" : message.body());
            setMessageEnabled(i);
        }
        sample.setSelectedIndex(event.arrival() == null ? 1 : 0);
        var d = event.design();
        image = d.image();
        background.setSelectedItem(d.background());
        type.setSelectedItem(d.type());
        accent.setSelectedItem(d.accent());
        seconds.setValue(d.seconds());
        motion.setSelectedItem(d.motion());
        status.setText(index < 0 ? "New event • Choose a date and save to schedule it." : "Saved for this store");
        loading = dirty = false;
        debounce.restart();
    }

    private Design design() {
        Background bg = (Background) background.getSelectedItem();
        return new Design(bg, bg == Background.Custom ? image : null, (Motion) motion.getSelectedItem(),
                (ShiftGreetings.Type) type.getSelectedItem(), (Accent) accent.getSelectedItem(), (Integer) seconds.getValue());
    }

    private Message message(int i) {
        return use[i].isSelected() ? new Message(heading[i].getText().strip(),
                body[i].getText().strip().replaceAll("\\s+", " ")) : null;
    }

    private void preview() {
        long revision = ++version;
        Message m = message(sample.getSelectedIndex());
        Design d = design();
        if (m == null || d.background() == Background.Custom && image == null) {
            preview.dismiss();
            status.setText(m == null ? "This message is turned off." : "Import a background image.");
            return;
        }
        work(() -> new ShiftGreeting(new Card(m, d), "Maya"), card -> {
            if (revision == version) preview.showCard(card);
        });
    }

    private void persist(boolean delete) {
        List<Event> updated = new ArrayList<>(schedule.events());
        if (delete) {
            if (JOptionPane.showConfirmDialog(this, "Delete this event for the whole store?", "Greeting Cards",
                    JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            updated.remove(index);
        } else {
            try {
                seconds.commitEdit();
                if (editingBirthday) {
                    var birthday = new Birthday(enabled.isSelected(), message(0), design());
                    request(new Schedule(schedule.revision(), updated, birthday), index);
                    return;
                }
                Event event = new Event(name.getText().strip(), LocalDate.parse(date.getText().strip()),
                        annual.isSelected(), enabled.isSelected(), message(0), message(1), design());
                if (index < 0) updated.add(event);
                else updated.set(index, event);
            } catch (java.time.DateTimeException | java.text.ParseException ex) {
                error("Enter the date as YYYY-MM-DD and a duration of 5 to 30 seconds.");
                return;
            }
        }
        request(new Schedule(schedule.revision(), updated, schedule.birthday()), index < 0 ? updated.size() - 1 : index);
    }

    private void request(Schedule update, int selected) {
        busy(true);
        work(() -> {
            if (update != null) update.validate();
            return LanApiClient.greetingSchedule(location, update);
        }, result -> {
            schedule = result;
            loading = true;
            events.removeAllItems();
            for (Event e : schedule.events()) events.addItem((e.enabled() ? "" : "Off · ") + e.name());
            events.addItem((schedule.birthday().enabled() ? "" : "Off · ") + "Employee birthdays");
            busy(false);
            select(Math.min(selected, schedule.events().size()));
        });
    }

    private void importImage() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("JPEG or PNG • cropped to 3:2", "jpg", "jpeg", "png"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File file = chooser.getSelectedFile();
        busy(true);
        work(() -> encode(file), result -> {
            image = result;
            background.setSelectedItem(Background.Custom);
            busy(false);
            changed();
        });
    }

    static String encode(File file) throws Exception {
        if (file.length() > 20_000_000) throw new IllegalArgumentException("Choose a JPEG or PNG under 20 MB.");
        BufferedImage target = new BufferedImage(960, 640, BufferedImage.TYPE_INT_RGB);
        try (var in = ImageIO.createImageInputStream(file)) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new IllegalArgumentException("Choose a JPEG or PNG.");
            var reader = readers.next();
            try {
                reader.setInput(in);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (!List.of("JPEG", "PNG").contains(reader.getFormatName().toUpperCase(java.util.Locale.ROOT))
                        || (long) w * h > 40_000_000) throw new IllegalArgumentException("Choose a JPEG or PNG up to 40 megapixels.");
                var param = reader.getDefaultReadParam();
                int step = Math.max(1, Math.min(w / 960, h / 640));
                param.setSourceSubsampling(step, step, 0, 0);
                BufferedImage source = reader.read(0, param);
                Graphics2D g = target.createGraphics();
                try {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    double scale = Math.max(960d / source.getWidth(), 640d / source.getHeight());
                    int width = (int)Math.ceil(scale * source.getWidth()), height = (int)Math.ceil(scale * source.getHeight());
                    g.drawImage(source, (960-width)/2, (640-height)/2, width, height, null);
                } finally { g.dispose(); }
            } finally { reader.dispose(); }
        }
        var out = new ByteArrayOutputStream();
        ImageIO.write(target, "jpg", out);
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    private void configureControls() {
        remove.setEnabled(index >= 0 && !editingBirthday);
        name.setEnabled(!editingBirthday);
        use[0].setEnabled(!editingBirthday);
        sample.setEnabled(!editingBirthday);
    }

    private void busy(boolean busy) {
        for (Component c : getContentPane().getComponents()) enable(c, !busy);
        if (!busy) {
            for (int i = 0; i < 2; i++) setMessageEnabled(i);
            configureControls();
        }
        setCursor(Cursor.getPredefinedCursor(busy ? Cursor.WAIT_CURSOR : Cursor.DEFAULT_CURSOR));
    }

    private void enable(Component component, boolean enabled) {
        component.setEnabled(enabled);
        if (component instanceof Container group)
            for (Component child : group.getComponents()) enable(child, enabled);
    }

    private void error(String text) {
        busy(false);
        JOptionPane.showMessageDialog(this, text, "Greeting Cards", JOptionPane.ERROR_MESSAGE);
        if (schedule == null) dispose();
    }

    private <T> void work(Callable<T> task, Consumer<T> done) {
        new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception { return task.call(); }
            @Override protected void done() {
                if (!isDisplayable()) return;
                if (!manager.equals(SessionManager.getCurrentUserId()) || !Integer.valueOf(location).equals(SessionManager.getCurrentLocationId())) {
                    dispose();
                    return;
                }
                try { done.accept(get()); }
                catch (Exception ex) { error((ex.getCause() == null ? ex : ex.getCause()).getMessage()); }
            }
        }.execute();
    }

    @Override public void dispose() {
        debounce.stop();
        super.dispose();
    }
}
