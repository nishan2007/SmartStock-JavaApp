package gy.deckers.studio;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import services.LanApiClient;
import ui.design.DeckersSwing;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Files;
import java.util.List;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

final class StudioImageGenPanel extends JPanel {
    static final String NAME = "Image Gen";
    private static final int MAX_REFS = 3;
    private final DefaultListModel<Session> historyModel = new DefaultListModel<>();
    private final JList<Session> history = new JList<>(historyModel);
    private final JPanel historyPane = panel(new BorderLayout(6, 6));
    private final JPanel conversation = new Conversation();
    private final JScrollPane transcript = scroll(conversation);
    private final JTextArea prompt = new JTextArea(3, 36);
    private final JComboBox<Shape> shape = new JComboBox<>(Shape.values());
    private final JComboBox<Model> models = new JComboBox<>();
    private final JPanel attachments = panel(new FlowLayout(FlowLayout.LEADING, 6, 2));
    private final JLabel status = new JLabel(" ");
    private final JButton generate = button("Generate", this::generate);
    private final JButton addPhotos = button("Add photos…", this::choose);
    private final JButton newSession = button("New session", this::create);
    private final JButton rename = button("Rename…", this::rename);
    private final JButton delete = button("Delete…", this::delete);
    private final List<Reference> references = new ArrayList<>();
    private final Map<UUID, Preview> previews = new LinkedHashMap<>();
    private final javax.swing.Timer timer = new javax.swing.Timer(2200, event -> poll());
    private List<Turn> turns = List.of();
    private UUID selected;
    private UUID requestId;
    private boolean ready;
    private boolean busy;
    private boolean selecting;
    private boolean polling;
    private long requestVersion;
    private long accountEpoch;

    private final Callable<JsonObject> loadSessions;

    private Consumer<StudioImageFile.Loaded> artworkDestination;

    void setArtworkDestination(Consumer<StudioImageFile.Loaded> destination) {
        artworkDestination=destination;
    }

    StudioImageGenPanel() {
        this(() -> api("LIST", null, null));
    }

    StudioImageGenPanel(Callable<JsonObject> loadSessions) {
        super(new BorderLayout());
        this.loadSessions = loadSessions;
        setBackground(StudioVisuals.BACKGROUND);
        history.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        history.getAccessibleContext().setAccessibleName("Image Gen session history");
        history.setFixedCellHeight(30);
        history.addListSelectionListener(event -> {
            if (event.getValueIsAdjusting() || selecting) return;
            Session next = history.getSelectedValue();
            if (next != null && !next.id().equals(selected)) {
                if (busy || !discardDraft()) selectHistory();
                else showSession(next.id());
            }
        });

        JPanel historyBar = panel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        historyBar.add(rename);
        historyBar.add(delete);
        historyPane.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 2));
        historyPane.setPreferredSize(new Dimension(215, 0));
        historyPane.add(new JLabel("History"), BorderLayout.NORTH);
        historyPane.add(scroll(history), BorderLayout.CENTER);
        historyPane.add(historyBar, BorderLayout.SOUTH);

        JPanel main = panel(new BorderLayout(0, 8));
        main.setBorder(BorderFactory.createEmptyBorder(6, 10, 8, 10));
        transcript.getViewport().setBackground(StudioVisuals.BACKGROUND);
        main.add(transcript, BorderLayout.CENTER);
        main.add(composer(), BorderLayout.SOUTH);
        JPanel body = panel(new BorderLayout());
        body.add(historyPane, BorderLayout.WEST);
        body.add(main, BorderLayout.CENTER);
        body.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                if (body.getWidth() < 750) historyPane.setVisible(false);
            }
        });
        var shell = new StudioWorkspaceShell(body);
        shell.title(NAME);
        JPanel sessionActions = panel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        sessionActions.setOpaque(false);
        JButton toggleHistory = button("History", () -> historyPane.setVisible(!historyPane.isVisible()));
        for (JButton action : List.of(newSession, toggleHistory)) {
            StudioVisuals.headerButton(action);
            sessionActions.add(action);
        }
        shell.ribbon().outputActions(sessionActions);
        shell.ribbon().add("Home", "Sessions", button("Refresh", this::open));
        add(shell);
        transcript.getVerticalScrollBar().setUnitIncrement(22);
        installTransfers(body);
        redrawTurns(false);
        updateControls();
    }

    private JPanel composer() {
        JPanel panel = panel(new BorderLayout(0, 5));
        JLabel label = new JLabel("Describe the image you want");
        label.setLabelFor(prompt);
        prompt.setLineWrap(true);
        prompt.setWrapStyleWord(true);
        prompt.setFont(StudioVisuals.font(Font.PLAIN, 15));
        prompt.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { draftChanged(); }
            @Override public void removeUpdate(DocumentEvent event) { draftChanged(); }
            @Override public void changedUpdate(DocumentEvent event) { draftChanged(); }
        });
        shape.getAccessibleContext().setAccessibleName("Output shape");
        String sizes = "Long edge: 1,024 pixels for text-only prompts and 512 pixels with reference images.";
        shape.setToolTipText(sizes);
        shape.getAccessibleContext().setAccessibleDescription(sizes);
        shape.addActionListener(event -> draftChanged());
        prompt.getInputMap().put(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER,
                Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()), "generate-image");
        prompt.getActionMap().put("generate-image", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { if (generate.isEnabled()) generate(); }
        });
        JPanel top = panel(new BorderLayout());
        top.add(label, BorderLayout.NORTH);
        top.add(scroll(attachments), BorderLayout.CENTER);
        panel.add(top, BorderLayout.NORTH);
        panel.add(scroll(prompt), BorderLayout.CENTER);
        JPanel actions = panel(new FlowLayout(FlowLayout.TRAILING, 7, 0));
        actions.add(addPhotos);
        models.getAccessibleContext().setAccessibleName("Image model");
        models.addActionListener(event -> draftChanged());
        actions.add(models);
        actions.add(shape);
        actions.add(generate);
        JPanel footer = panel(new BorderLayout(4, 0));
        footer.add(status, BorderLayout.CENTER);
        footer.add(actions, BorderLayout.EAST);
        panel.add(footer, BorderLayout.SOUTH);
        return panel;
    }

    private void installTransfers(JPanel body) {
        TransferHandler textTransfer = prompt.getTransferHandler();
        prompt.setTransferHandler(new TransferHandler() {
            @Override public boolean canImport(TransferSupport support) {
                return StudioImageTransfer.supports(support.getTransferable()) || textTransfer.canImport(support);
            }

            @Override public boolean importData(TransferSupport support) {
                if (StudioImageTransfer.supports(support.getTransferable())) return attach(support.getTransferable());
                return textTransfer.importData(support);
            }

            @Override public boolean importData(JComponent component, Transferable data) {
                if (StudioImageTransfer.supports(data)) return attach(data);
                return textTransfer.importData(component, data);
            }

            @Override public void exportToClipboard(JComponent source, Clipboard clipboard, int action) {
                textTransfer.exportToClipboard(source, clipboard, action);
            }
        });
        body.setTransferHandler(new TransferHandler() {
            @Override public boolean canImport(TransferSupport support) {
                return !busy && StudioImageTransfer.supports(support.getTransferable());
            }

            @Override public boolean importData(TransferSupport support) { return attach(support.getTransferable()); }
        });
    }

    void open() {
        if (busy) return;
        ready = false;
        work("Loading Image Gen…", loadSessions, data -> {
            applyHistory(data);
            status.setText(ready ? " " : "The image model is unavailable on the store server.");
            if (selected != null) loadTurns(selected, false);
        });
    }

    boolean requestInProgress() { return busy || polling; }

    void reset() {
        accountEpoch++;
        timer.stop();
        busy = false;
        polling = false;
        selected = null;
        ready = false;
        turns = List.of();
        previews.clear();
        selecting = true;
        historyModel.clear();
        selecting = false;
        clearDraft();
        redrawTurns(false);
        status.setText(" ");
    }

    private void applyHistory(JsonObject data) {
        List<Model> available = new ArrayList<>();
        if (data.has("models")) {
            for (var entry : data.getAsJsonArray("models")) {
                Model model = Model.parse(entry.getAsString());
                if (model != null) available.add(model);
            }
        } else if (data.get("ready").getAsBoolean()) available.add(Model.FLUX);
        Model previous = (Model) models.getSelectedItem();
        if (!available.equals(java.util.stream.IntStream.range(0, models.getItemCount()).mapToObj(models::getItemAt).toList())) {
            models.setModel(new DefaultComboBoxModel<>(available.toArray(Model[]::new)));
            if (available.contains(previous)) models.setSelectedItem(previous);
        }
        ready = !available.isEmpty();
        selecting = true;
        historyModel.clear();
        for (var item : data.getAsJsonArray("sessions")) {
            JsonObject row = item.getAsJsonObject();
            historyModel.addElement(new Session(uuid(row, "id"), text(row, "title")));
        }
        selectHistory();
    }

    private void selectHistory() {
        selecting = true;
        history.clearSelection();
        for (int index = 0; index < historyModel.size(); index++) {
            if (historyModel.get(index).id().equals(selected)) {
                history.setSelectedIndex(index);
                break;
            }
        }
        selecting = false;
    }

    private void showSession(UUID id) {
        selected = id;
        turns = List.of();
        previews.clear();
        clearDraft();
        selectHistory();
        redrawTurns(true);
        loadTurns(id, true);
    }

    private void loadTurns(UUID id, boolean scrollEnd) {
        work("Loading session…", () -> readTurns(api("OPEN", id, null)), loaded -> applyTurns(loaded, scrollEnd));
    }

    private void applyTurns(List<Turn> loaded, boolean scrollEnd) {
        if (!turns.equals(loaded)) {
            turns = loaded;
            redrawTurns(scrollEnd);
        }
        if (turns.stream().anyMatch(Turn::active)) timer.start();
        else timer.stop();
        showLatestPreview();
    }

    private void create() {
        if (!discardDraft()) return;
        work("Creating session…", () -> {
            UUID id = uuid(api("CREATE", null, null).getAsJsonObject("session"), "id");
            return new NewSession(id, api("LIST", null, null));
        }, created -> {
            applyHistory(created.history());
            showSession(created.id());
        });
    }

    private void rename() {
        Session session = history.getSelectedValue();
        if (session == null) return;
        String value = JOptionPane.showInputDialog(this, "Session name", session.title());
        if (value == null || value.isBlank()) return;
        work("Renaming session…", () -> {
            JsonObject body = request("RENAME", session.id(), null);
            body.addProperty("title", value);
            LanApiClient.studioImageGeneration(body);
            return api("LIST", null, null);
        }, this::applyHistory);
    }

    private void delete() {
        UUID id = selected;
        if (id == null || JOptionPane.showConfirmDialog(this, "Delete this session and its saved images?",
                "Delete session", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        work("Deleting session…", () -> {
            api("DELETE", id, null);
            return api("LIST", null, null);
        }, data -> {
            selected = null;
            turns = List.of();
            previews.clear();
            timer.stop();
            clearDraft();
            applyHistory(data);
            redrawTurns(false);
        });
    }

    private void choose() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("PNG and JPEG images", "png", "jpg", "jpeg"));
        chooser.setMultiSelectionEnabled(true);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) addFiles(List.of(chooser.getSelectedFiles()));
    }

    private void addFiles(List<File> files) {
        if (!canAttach(files.size())) return;
        work("Loading reference images…", () -> {
            List<Reference> loaded = new ArrayList<>();
            for (File file : files) {
                var image = StudioImageFile.loadPhoto(file.toPath());
                loaded.add(reference(image.image(), image.name()));
            }
            return loaded;
        }, this::appendReferences);
    }

    private boolean attach(Transferable source) {
        if (busy) return false;
        try {
            if (source.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                Object data = source.getTransferData(DataFlavor.javaFileListFlavor);
                if (data instanceof List<?> list && !list.isEmpty() && list.stream().allMatch(File.class::isInstance)) {
                    addFiles(list.stream().map(File.class::cast).toList());
                    return true;
                }
            }
            if (!canAttach(1)) return true;
            var loader = StudioImageTransfer.capture(source);
            work("Loading reference image…", () -> {
                var image = loader.call();
                return reference(image.image(), image.name());
            }, image -> appendReferences(List.of(image)));
            return true;
        } catch (Exception ex) {
            showError(ex);
            return true;
        }
    }

    private boolean canAttach(int count) {
        if (references.size() + count <= MAX_REFS) return true;
        status.setText("Attach up to three reference images.");
        return false;
    }

    private void appendReferences(List<Reference> added) {
        references.addAll(added);
        redrawAttachments();
        draftChanged();
    }

    private void redrawAttachments() {
        attachments.removeAll();
        for (int index = 0; index < references.size(); index++) {
            Reference reference = references.get(index);
            JButton remove = button("Image " + (index + 1) + " ×", () -> {
                if (busy) return;
                references.remove(reference);
                redrawAttachments();
                draftChanged();
            });
            remove.setIcon(icon(reference.image(), 48));
            remove.setToolTipText("Remove " + reference.name());
            attachments.add(remove);
        }
        attachments.setVisible(!references.isEmpty());
        attachments.revalidate();
        attachments.repaint();
    }

    private void generate() {
        if (busy || !ready || prompt.getText().isBlank()) return;
        Model model = (Model) models.getSelectedItem();
        if (model == null) return;
        if (model == Model.QWEN && references.isEmpty()) {
            status.setText("Add a reference photo for Qwen Image Edit.");
            return;
        }
        String instruction = prompt.getText().strip();
        if (instruction.length() > 4000) {
            status.setText("Use up to 4,000 characters in a prompt.");
            return;
        }
        if (requestId == null) requestId = UUID.randomUUID();
        UUID submission = requestId;
        UUID session = selected;
        Shape output = (Shape) shape.getSelectedItem();
        List<Reference> images = List.copyOf(references);
        // Create the session separately so retrying an uncertain submission uses the same session and request ID.
        if (session == null) {
            work("Creating session…", () -> uuid(api("CREATE", null, null).getAsJsonObject("session"), "id"), id -> {
                selected = id;
                submit(id, submission, instruction, output, model, images);
            });
        } else submit(session, submission, instruction, output, model, images);
    }

    private void submit(UUID session, UUID submission, String instruction, Shape output, Model model, List<Reference> images) {
        work("Sending to the store server…", () -> {
            JsonObject body = request("SUBMIT", session, submission);
            body.addProperty("prompt", instruction);
            body.addProperty("shape", output.name());
            body.addProperty("model", model.name());
            JsonArray refs = new JsonArray();
            for (Reference image : images) refs.add(Base64.getEncoder().encodeToString(image.bytes()));
            body.add("references", refs);
            LanApiClient.studioImageGeneration(body);
            return new Sent(api("LIST", null, null), readTurns(api("OPEN", session, null)));
        }, sent -> {
            clearDraft();
            applyHistory(sent.history());
            applyTurns(sent.turns(), true);
        });
    }

    private void poll() {
        if (busy || polling || !isShowing() || selected == null) return;
        UUID id = selected;
        long epoch = accountEpoch;
        long version = requestVersion;
        polling = true;
        new SwingWorker<List<Turn>, Void>() {
            @Override protected List<Turn> doInBackground() throws Exception { return readTurns(api("OPEN", id, null)); }
            @Override protected void done() {
                if (epoch != accountEpoch) return;
                polling = false;
                if (busy || version != requestVersion || !id.equals(selected)) return;
                try { applyTurns(get(), false); }
                catch (Exception ex) { showError(ex.getCause() == null ? ex : ex.getCause()); }
            }
        }.execute();
    }

    private void redrawTurns(boolean scrollEnd) {
        conversation.removeAll();
        GridBagConstraints row = new GridBagConstraints();
        row.gridx = 0;
        row.gridy = 0;
        row.weightx = 1;
        row.fill = GridBagConstraints.HORIZONTAL;
        row.anchor = GridBagConstraints.NORTHWEST;
        row.insets = new Insets(4, 6, 6, 6);
        if (turns.isEmpty()) {
            JLabel empty = new JLabel("Describe a new image or add photos to edit.");
            empty.setFont(StudioVisuals.font(Font.PLAIN, 15));
            conversation.add(empty, row);
            row.gridy++;
        }
        for (Turn turn : turns) {
            conversation.add(card(turn), row);
            row.gridy++;
        }
        row.weighty = 1;
        conversation.add(Box.createVerticalGlue(), row);
        conversation.revalidate();
        conversation.repaint();
        if (scrollEnd) SwingUtilities.invokeLater(() ->
                transcript.getVerticalScrollBar().setValue(transcript.getVerticalScrollBar().getMaximum()));
    }

    private JPanel card(Turn turn) {
        JPanel card = panel(new BorderLayout(0, 6));
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(StudioVisuals.BORDER), BorderFactory.createEmptyBorder(9, 12, 9, 12)));
        JTextArea instruction = new JTextArea(turn.prompt(), 0, 34);
        instruction.setEditable(false);
        instruction.setOpaque(false);
        instruction.setLineWrap(true);
        instruction.setWrapStyleWord(true);
        instruction.setFont(StudioVisuals.font(Font.PLAIN, 14));
        card.add(instruction, BorderLayout.NORTH);
        JPanel details = panel(new BorderLayout(0, 4));
        Preview preview = previews.get(turn.id());
        if (preview != null) {
            JLabel picture = new JLabel(preview.icon(), SwingConstants.LEADING);
            picture.getAccessibleContext().setAccessibleName("Generated image");
            details.add(picture, BorderLayout.CENTER);
        }
        String label = switch (turn.status()) {
            case "QUEUED" -> "Queued";
            case "RUNNING" -> "Generating…";
            case "COMPLETE" -> "Generated";
            case "CANCELED" -> "Canceled";
            default -> turn.message().isBlank() ? "Generation failed" : turn.message();
        };
        if ("QWEN".equals(turn.model())) label += " · Qwen Image Edit";
        if (turn.referenceCount() > 0) label += " · " + turn.referenceCount() + " reference" + (turn.referenceCount() == 1 ? "" : "s");
        details.add(new JLabel(label), BorderLayout.SOUTH);
        card.add(details, BorderLayout.CENTER);
        JPanel actions = panel(new FlowLayout(FlowLayout.LEADING, 5, 0));
        if (turn.active()) actions.add(button("Cancel", () -> cancel(turn)));
        else actions.add(button(turn.complete() ? "Regenerate" : "Retry", () -> restore(turn)));
        if (turn.complete()) {
            actions.add(button(preview == null ? "Show image" : "Preview", () -> preview(turn, true)));
            actions.add(button("Use as reference", () -> useResult(turn)));
            actions.add(button("Copy image", () -> withResult(turn, this::copy)));
            if(artworkDestination!=null)actions.add(button("Send to design",()->withResult(turn,generated->
                    artworkDestination.accept(new StudioImageFile.Loaded(generated.bytes(),generated.image(),"Generated image")))));
            actions.add(button("Save PNG…", () -> save(turn)));
        }
        card.add(actions, BorderLayout.SOUTH);
        return card;
    }

    private void cancel(Turn turn) {
        if (busy) return;
        UUID id = selected;
        work("Canceling…", () -> {
            api("CANCEL", null, turn.id());
            return readTurns(api("OPEN", id, null));
        }, loaded -> applyTurns(loaded, false));
    }

    private void restore(Turn turn) {
        if (busy || !discardDraft()) return;
        work("Loading prompt and references…", () -> {
            List<Reference> restored = new ArrayList<>();
            for (int index = 1; index <= turn.referenceCount(); index++) {
                Preview image = getImage(turn.id(), index);
                restored.add(new Reference(image.bytes(), image.image(), "Saved reference " + index));
            }
            return restored;
        }, restored -> {
            clearDraft();
            prompt.setText(turn.prompt());
            shape.setSelectedItem(Shape.valueOf(turn.shape()));
            appendReferences(restored);
            Model model = Model.parse(turn.model());
            for (int index = 0; index < models.getItemCount(); index++) {
                if (models.getItemAt(index) == model) {
                    models.setSelectedIndex(index);
                    generate();
                    return;
                }
            }
            status.setText("The original model is unavailable. Choose a model to retry.");
        });
    }

    private void showLatestPreview() {
        if (turns.isEmpty()) return;
        Turn latest = turns.get(turns.size() - 1);
        if (latest.complete() && !previews.containsKey(latest.id())) preview(latest, false);
    }

    private void preview(Turn turn, boolean expand) {
        if (busy) return;
        Preview stored = previews.get(turn.id());
        if (stored != null && !expand) return;
        withResult(turn, result -> {
            if (previews.size() >= 12 && !previews.containsKey(turn.id())) previews.remove(previews.keySet().iterator().next());
            previews.put(turn.id(), result);
            redrawTurns(!expand);
            if (expand) JOptionPane.showMessageDialog(this, new JLabel(icon(result.image(), 720)), "Generated image", JOptionPane.PLAIN_MESSAGE);
        });
    }

    private void useResult(Turn turn) {
        if (busy || !canAttach(1)) return;
        work("Loading generated image…", () -> reference(getImage(turn.id(), 0).image(), "Generated image"), ref -> {
            appendReferences(List.of(ref));
            prompt.requestFocusInWindow();
        });
    }

    private void withResult(Turn turn, Consumer<Preview> action) {
        if (busy) return;
        Preview stored = previews.get(turn.id());
        if (stored != null) action.accept(stored);
        else work("Loading image…", () -> getImage(turn.id(), 0), action);
    }

    private void save(Turn turn) {
        if (busy) return;
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new File("generated-image.png"));
        chooser.setFileFilter(new FileNameExtensionFilter("PNG image", "png"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File chosen = chooser.getSelectedFile();
        File file = chosen.getName().toLowerCase(Locale.ROOT).endsWith(".png") ? chosen : new File(chosen.getPath() + ".png");
        if (file.exists() && JOptionPane.showConfirmDialog(this, "Replace the existing PNG?",
                "Save image", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
        work("Saving PNG…", () -> {
            Files.write(file.toPath(), getImage(turn.id(), 0).bytes());
            return file;
        }, result -> status.setText("Saved " + result.getName()));
    }

    private void copy(Preview preview) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                    StudioImageTransfer.result(preview.image(), preview.bytes()), null);
            status.setText("Image copied");
        } catch (IllegalStateException ex) {
            status.setText("The clipboard is busy. Try Copy image again.");
        }
    }

    private static Preview getImage(UUID job, int index) throws Exception {
        JsonObject request = request("IMAGE", null, job);
        request.addProperty("index", index);
        byte[] bytes = Base64.getDecoder().decode(text(LanApiClient.studioImageGeneration(request), "png"));
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) throw new IOException("The image could not be opened.");
        return new Preview(bytes, image, icon(image, 420));
    }

    private static Reference reference(BufferedImage source, String name) throws IOException {
        BufferedImage image = scale(source, 384);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "PNG", bytes)) throw new IOException("Could not encode the reference image.");
        return new Reference(bytes.toByteArray(), image, name);
    }

    private static ImageIcon icon(BufferedImage image, int size) { return new ImageIcon(scale(image, size)); }

    private static BufferedImage scale(BufferedImage image, int size) {
        double ratio = Math.min(1, (double) size / Math.max(image.getWidth(), image.getHeight()));
        var scaled = new BufferedImage(Math.max(1, (int) Math.round(image.getWidth() * ratio)),
                Math.max(1, (int) Math.round(image.getHeight() * ratio)), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(image, 0, 0, scaled.getWidth(), scaled.getHeight(), Color.WHITE, null);
        } finally { graphics.dispose(); }
        return scaled;
    }

    private boolean discardDraft() {
        return prompt.getText().isBlank() && references.isEmpty() || JOptionPane.showConfirmDialog(this,
                "Discard the unsent prompt and references?", "Switch Image Gen session",
                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION;
    }

    private void clearDraft() {
        prompt.setText("");
        references.clear();
        redrawAttachments();
        draftChanged();
    }

    private void draftChanged() {
        requestId = null;
        updateControls();
    }

    private void updateControls() {
        boolean hasPrompt = !prompt.getText().isBlank();
        generate.setEnabled(ready && !busy && hasPrompt);
        generate.setToolTipText(busy ? "Wait for the current Image Gen request."
                : !ready ? "Check the Image Gen status beside the composer."
                : !hasPrompt ? "Enter a prompt describing what you want to generate." : null);
        prompt.setEditable(!busy);
        shape.setEnabled(!busy);
        models.setEnabled(!busy && ready);
        addPhotos.setEnabled(!busy);
        newSession.setEnabled(!busy && ready);
        rename.setEnabled(!busy && selected != null);
        delete.setEnabled(!busy && selected != null);
        history.setEnabled(!busy);
    }

    private <T> void work(String message, Callable<T> task, Consumer<T> success) {
        if (busy) return;
        long epoch = accountEpoch;
        requestVersion++;
        busy = true;
        if (message != null) status.setText(message);
        updateControls();
        new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception { return task.call(); }
            @Override protected void done() {
                if (epoch != accountEpoch) return;
                busy = false;
                updateControls();
                try {
                    T value = get();
                    if (message != null) status.setText(" ");
                    success.accept(value);
                } catch (Exception ex) {
                    showError(ex.getCause() == null ? ex : ex.getCause());
                } finally {
                    updateControls();
                }
            }
        }.execute();
    }

    private void showError(Throwable error) {
        String message = error instanceof LanApiClient.LanApiException api && "PERMISSION_DENIED".equals(api.code())
                ? "Image Gen requires the Generate images role permission."
                : error.getMessage();
        status.setText(message == null || message.isBlank() ? "Image Gen could not complete the request." : message);
    }

    private static List<Turn> readTurns(JsonObject data) {
        List<Turn> turns = new ArrayList<>();
        for (var item : data.getAsJsonArray("jobs")) {
            JsonObject row = item.getAsJsonObject();
            turns.add(new Turn(uuid(row, "id"), text(row, "prompt"), text(row, "shape"),
                    row.get("referenceCount").getAsInt(), text(row, "status"), text(row, "message"),
                    row.has("model") ? text(row, "model") : "FLUX"));
        }
        return List.copyOf(turns);
    }

    private static JsonObject api(String action, UUID session, UUID job) throws Exception {
        return LanApiClient.studioImageGeneration(request(action, session, job));
    }

    private static JsonObject request(String action, UUID session, UUID job) {
        JsonObject body = new JsonObject();
        body.addProperty("action", action);
        if (session != null) body.addProperty("sessionId", session.toString());
        if (job != null) body.addProperty("jobId", job.toString());
        return body;
    }

    private static UUID uuid(JsonObject object, String field) { return UUID.fromString(text(object, field)); }
    private static String text(JsonObject object, String field) { return object.get(field).getAsString(); }
    private static JButton button(String label, Runnable action) { return StudioWorkspaceShell.button(label, action); }
    private static JPanel panel(LayoutManager layout) {
        JPanel panel = DeckersSwing.panel();
        panel.setLayout(layout);
        return panel;
    }
    private static JScrollPane scroll(Component content) {
        JScrollPane pane = new JScrollPane(content);
        pane.setBorder(BorderFactory.createEmptyBorder());
        return pane;
    }

    private static final class Conversation extends JPanel implements Scrollable {
        Conversation() {
            super(new GridBagLayout());
            setBackground(StudioVisuals.BACKGROUND);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return new Dimension(680, 420); }
        @Override public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) { return 22; }
        @Override public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(22, visible.height - 22);
        }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }

    private record Session(UUID id, String title) { @Override public String toString() { return title; } }
    private record NewSession(UUID id, JsonObject history) {}
    private record Sent(JsonObject history, List<Turn> turns) {}
    private record Reference(byte[] bytes, BufferedImage image, String name) {}
    private record Preview(byte[] bytes, BufferedImage image, ImageIcon icon) {}
    private record Turn(UUID id, String prompt, String shape, int referenceCount, String status, String message, String model) {
        boolean active() { return "QUEUED".equals(status) || "RUNNING".equals(status); }
        boolean complete() { return "COMPLETE".equals(status); }
    }

    private enum Model {
        FLUX("FLUX.2 Klein"), QWEN("Qwen Image Edit");
        private final String label;
        Model(String label) { this.label = label; }
        @Override public String toString() { return label; }
        static Model parse(String value) {
            try { return valueOf(value); }
            catch (IllegalArgumentException ex) { return null; }
        }
    }

    private enum Shape {
        SQUARE("Square"), PORTRAIT("Portrait"), LANDSCAPE("Landscape");
        private final String label;
        Shape(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }
}
