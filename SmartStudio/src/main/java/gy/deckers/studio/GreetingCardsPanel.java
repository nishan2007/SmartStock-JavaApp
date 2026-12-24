package gy.deckers.studio;

import publishing.Publication;
import publishing.PublicationFiles;
import publishing.PublicationRenderer;
import ui.design.DeckersSwing;

import javax.print.attribute.standard.PageRanges;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.geom.Rectangle2D;
import java.awt.print.Book;
import java.awt.print.PrinterJob;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

final class GreetingCardsPanel extends JPanel {
    static final String NAME = "Greeting Cards";
    static final String EXTENSION = ".ssgreet";

    private final TemplateWorkspace canvas = new TemplateWorkspace();
    private final CanvasImages canvasImages = new CanvasImages(canvas::repaint);
    private final StudioWorkspaceShell shell = new StudioWorkspaceShell(new JScrollPane(canvas));
    private final JComboBox<String> panels = new JComboBox<>();
    private final DefaultListModel<String> layers = new DefaultListModel<>();
    private final JList<String> layerList = new JList<>(layers);
    private final JLabel status = new JLabel();
    private final ArrayDeque<Publication> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private GreetingCardSheets.Setup setup = GreetingCardSheets.DEFAULT;
    private Publication card;
    private PublicationRenderer renderer;
    private Publication history;
    private String savedState;
    private Path file;
    private String revision;
    private int selectedPanel;
    private boolean updating, busy;
    private long session;

    GreetingCardsPanel() {
        super(new BorderLayout(8, 8));
        canvas.addHierarchyListener(event -> {
            if (!canvas.isShowing()) canvasImages.clear();
        });
        JPanel panelBar = DeckersSwing.panel();
        panelBar.setLayout(new FlowLayout(FlowLayout.LEFT));
        JLabel label = new JLabel("Panel");
        label.setLabelFor(panels);
        panelBar.add(label);
        panelBar.add(panels);
        add(panelBar, BorderLayout.NORTH);
        add(shell, BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);

        shell.title(NAME);
        addAction("Files", "New card…", this::newCard, true);
        addAction("Files", "Open…", this::chooseOpen, false);
        addAction("Files", "Save", () -> chooseSave(false), true);
        addAction("Files", "Save as…", () -> chooseSave(true), false);
        addAction("Files", "Close card…", () -> {
            if (discard()) {
                reset();
                firePropertyChange("closeWorkspace", false, true);
            }
        }, false);
        addAction("Artwork", "Add text…", () -> editText(-1), true);
        addAction("Artwork", "Add artwork…", this::chooseArtwork, true);
        addAction("Artwork", "Layers", () -> shell.showInspector(true), false);
        addAction("Output", "Preview", () -> showPreview(snapshot(), null), true);
        addAction("Output", "Print…", this::print, false);
        addAction("Output", "Export PDF…", this::exportPdf, false);

        JPanel inspector = DeckersSwing.panel();
        inspector.setLayout(new BorderLayout());
        inspector.add(new JScrollPane(layerList));
        JPanel layerActions = DeckersSwing.panel();
        layerActions.add(StudioWorkspaceShell.button("Edit text…", () -> {
            if (layerList.getSelectedIndex() >= 0) editText(layerList.getSelectedIndex());
        }));
        layerActions.add(StudioWorkspaceShell.button("Delete", canvas::deleteSelection));
        inspector.add(layerActions, BorderLayout.SOUTH);
        shell.addSection("Layers", inspector);
        layerList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        layerList.addListSelectionListener(e -> {
            if (!updating && !e.getValueIsAdjusting()) canvas.select(layerList.getSelectedIndex());
        });
        panels.addActionListener(e -> {
            if (updating) return;
            if (!canvas.finishText(true)) {
                updating = true;
                panels.setSelectedIndex(selectedPanel);
                updating = false;
                return;
            }
            selectedPanel = panels.getSelectedIndex();
            configureCanvas();
        });
        canvas.setLayerActivation(index -> {
            if ("TEXT".equals(objects().get(index).type)) {
                editText(index);
                return true;
            }
            return false;
        });
        canvas.setAspectRatioPolicy(index -> "IMAGE".equals(objects().get(index).type) ? Boolean.TRUE : null);
        canvas.addPropertyChangeListener("editCompleted", e -> recordChange());
        CanvasImageInsert.bindPaste(canvas, () -> {
            if (busy) return;
            try { loadArtwork(CanvasImageInsert.clipboard(true)); }
            catch (Exception ex) { error(ex); }
        });
        bindShortcut(KeyEvent.VK_S, "save", () -> chooseSave(false));
        bindShortcut(KeyEvent.VK_Z, "undo", () -> restore(undo, redo));
        bindShortcut(KeyEvent.VK_Y, "redo", () -> restore(redo, undo));
        reset();
    }

    private void addAction(String group, String label, Runnable action, boolean compact) {
        JButton button = StudioRibbon.button(label, action);
        shell.ribbon().add("Home", group, button);
        if (compact) shell.quickAction(button);
    }

    private void bindShortcut(int key, String action, Runnable run) {
        int modifier = GraphicsEnvironment.isHeadless() ? java.awt.event.InputEvent.CTRL_DOWN_MASK
                : Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(key, modifier), action);
        getActionMap().put(action, new AbstractAction() {
            @Override public void actionPerformed(ActionEvent e) { run.run(); }
        });
    }

    void reset() {
        session++;
        busy = false;
        load(GreetingCardSheets.blank(GreetingCardSheets.DEFAULT), GreetingCardSheets.DEFAULT, null, null);
    }

    private void load(Publication next, GreetingCardSheets.Setup nextSetup, Path path, String hash) {
        card = next;
        setup = nextSetup;
        file = path;
        revision = hash;
        savedState = designState(card);
        history = card.copy();
        undo.clear();
        redo.clear();
        updating = true;
        panels.setModel(new DefaultComboBoxModel<>(setup.panels().toArray(String[]::new)));
        updating = false;
        selectedPanel = 0;
        configureCanvas();
        status.setText(setup.fold() + " · " + setup.size() + " · " + PrintCheck.size(card.width, card.height));
    }

    private static String designState(Publication design) {
        return Publication.JSON.toJson(design);
    }

    private void recordChange() {
        if (designState(history).equals(designState(card))) return;
        if (undo.size() >= 30) undo.removeFirst();
        undo.addLast(history);
        redo.clear();
        history = card.copy();
    }

    private void restore(ArrayDeque<Publication> from, ArrayDeque<Publication> to) {
        if (!canvas.finishText(true) || from.isEmpty()) return;
        to.addLast(card.copy());
        card = from.removeLast();
        history = card.copy();
        configureCanvas();
    }

    private List<Publication.Element> objects() { return card.pages.get(selectedPanel).objects; }

    private void configureCanvas() {
        renderer = new PublicationRenderer(card, 1600, canvasImages::get);
        canvas.configure(new TemplateWorkspace.Design() {
            @Override public double width() { return card.width; }
            @Override public double height() { return card.height; }
            @Override public int size() { return objects().size(); }
            @Override public Rectangle2D bounds(int index) {
                var layer = objects().get(index);
                return new Rectangle2D.Double(layer.x, layer.y, layer.width, layer.height);
            }
            @Override public void move(int index, double x, double y) {
                var layer = objects().get(index);
                layer.x = x;
                layer.y = y;
            }
            @Override public boolean canResize() { return true; }
            @Override public void resize(int index, Rectangle2D bounds) {
                move(index, bounds.getX(), bounds.getY());
                var layer = objects().get(index);
                layer.width = bounds.getWidth();
                layer.height = bounds.getHeight();
            }
            @Override public void remove(int index) { objects().remove(index); }
            @Override public boolean hidden(int index) { return objects().get(index).hidden; }
            @Override public boolean locked(int index) { return objects().get(index).locked; }
            @Override public double rotation(int index) { return objects().get(index).rotation; }
            @Override public void paint(Graphics2D graphics, double scale) {
                if(canvas.isShowing()){
                    canvasImages.show(card,selectedPanel);
                    renderer.page(graphics, selectedPanel, Map.of());
                }else new PublicationRenderer(card,1600).page(graphics,selectedPanel,Map.of());
            }
        }, this::selectLayer, () -> {
            if (!canvas.gestureActive()) {
                recordChange();
                refreshLayers();
            }
        });
        refreshLayers();
    }

    private void selectLayer(int index) {
        updating = true;
        layerList.setSelectedIndex(index);
        updating = false;
    }

    private void refreshLayers() {
        updating = true;
        int[] selected = canvas.selectedIndices();
        layers.clear();
        for (var layer : objects()) {
            String label = "TEXT".equals(layer.type) ? layer.text.strip().replaceAll("\\s+", " ") : "Artwork";
            layers.addElement(label.isBlank() ? "Text" : label.substring(0, Math.min(45, label.length())));
        }
        if (selected.length > 0 && selected[selected.length - 1] < layers.size())
            layerList.setSelectedIndex(selected[selected.length - 1]);
        updating = false;
    }

    private void editText(int index) {
        var layer = index < 0 ? new Publication.Element() : objects().get(index);
        if (!"TEXT".equals(layer.type) || layer.locked) return;
        JTextArea content = new JTextArea(index < 0 ? "" : layer.text, 5, 30);
        content.setLineWrap(true);
        content.setWrapStyleWord(true);
        JComboBox<String> font = new JComboBox<>(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
        font.setEditable(true);
        font.setSelectedItem(layer.font);
        JSpinner size = new JSpinner(new SpinnerNumberModel(layer.fontSize, 1d, 600d, 1d));
        JCheckBox bold = new JCheckBox("Bold", layer.bold);
        Color[] color = {Color.decode(layer.color)};
        JButton pickColor = new JButton("Text color…");
        pickColor.setForeground(color[0]);
        pickColor.addActionListener(e -> {
            Color picked = JColorChooser.showDialog(this, "Text color", color[0]);
            if (picked != null) { color[0] = picked; pickColor.setForeground(picked); }
        });
        JPanel editor = new JPanel(new BorderLayout(0, 8));
        JPanel type = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JLabel fontLabel = new JLabel("Font");
        fontLabel.setLabelFor(font);
        JLabel sizeLabel = new JLabel("Size (pt)");
        sizeLabel.setLabelFor(size);
        type.add(fontLabel);
        type.add(font);
        type.add(sizeLabel);
        type.add(size);
        type.add(bold);
        type.add(pickColor);
        editor.add(type, BorderLayout.NORTH);
        editor.add(new JScrollPane(content));
        if (JOptionPane.showConfirmDialog(this, editor, index < 0 ? "Add text" : "Edit text",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        layer.text = content.getText();
        String family = String.valueOf(font.getEditor().getItem()).strip();
        layer.font = family.isBlank() ? Font.SANS_SERIF : family;
        layer.fontSize = ((Number) size.getValue()).doubleValue();
        layer.bold = bold.isSelected();
        layer.color = String.format(Locale.ROOT, "#%06x", color[0].getRGB() & 0xffffff);
        if (index < 0) {
            layer.width = card.width - 10;
            layer.height = Math.min(card.height - 10, Math.max(15, layer.fontSize * .5 * content.getLineCount()));
            objects().add(layer);
            index = objects().size() - 1;
        }
        recordChange();
        canvas.select(index);
        refreshLayers();
        canvas.repaint();
    }

    private void chooseArtwork() {
        if (busy) return;
        int source=StudioPhotoPicker.source(this);
        if(source==2){var files=StudioDocumentQueuePanel.pick(this,DocumentQueueFiles.Item::image,false);
            if(!files.isEmpty())loadArtwork(()->DocumentMedia.artwork(files,true).get(0));return;}
        if(source==1){var photo=StudioPhotoPicker.queued(this);if(photo!=null)loadArtwork(()->new StudioImageFile.Loaded(photo.bytes(),photo.image(),photo.name()));return;}
        if(source!=0)return;
        Path path = choose(false, "Artwork", "png", "jpg", "jpeg", "webp", "gif", "bmp", "tif", "tiff");
        if (path != null) loadArtwork(() -> StudioImageFile.loadArtwork(path));
    }

    private void loadArtwork(Callable<StudioImageFile.Loaded> loader) {
        if (!canvas.finishText(true)) return;
        int panel = selectedPanel;
        run("Loading artwork…", loader, image -> insertArtwork(panel, image));
    }

    void receiveArtwork(StudioImageFile.Loaded image) throws IOException {
        if (busy) throw new IOException("Wait for the current Greeting Cards operation.");
        if (!canvas.finishText(true)) return;
        applyArtwork(selectedPanel, image);
    }

    private void insertArtwork(int panel, StudioImageFile.Loaded image) {
        try {
            if (!canvas.finishText(true)) return;
            applyArtwork(panel, image);
            status.setText("Artwork added to " + setup.panels().get(panel) + ".");
        } catch (IOException | RuntimeException ex) { error(ex); }
    }

    private void applyArtwork(int panel, StudioImageFile.Loaded image) throws IOException {
        Publication next = BusinessCardsPanel.imageDraft(card,panel);
        BusinessCardsPanel.placeImageLayers(next, panel, List.of(image), true);
        card = next;
        recordChange();
        configureCanvas();
        if (selectedPanel == panel) {
            canvas.select(objects().size() - 1);
            refreshLayers();
        }
    }

    private void newCard() {
        if (!discard()) return;
        JComboBox<GreetingCardSheets.Fold> fold = new JComboBox<>(GreetingCardSheets.Fold.values());
        JComboBox<GreetingCardSheets.Size> size = new JComboBox<>(GreetingCardSheets.Size.values());
        JPanel options = new JPanel(new GridLayout(0, 2, 8, 8));
        options.add(new JLabel("Fold direction"));
        options.add(fold);
        options.add(new JLabel("Card size"));
        options.add(size);
        if (JOptionPane.showConfirmDialog(this, options, "New greeting card",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        var next = new GreetingCardSheets.Setup((GreetingCardSheets.Fold) fold.getSelectedItem(),
                (GreetingCardSheets.Size) size.getSelectedItem());
        load(GreetingCardSheets.blank(next), next, null, null);
    }

    boolean discard() {
        if (busy || !canvas.finishText(true)) return false;
        return savedState.equals(designState(card)) || JOptionPane.showConfirmDialog(this,
                "Discard unsaved greeting card changes?", NAME, JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
    }

    private void chooseOpen() {
        if (busy) return;
        Path path = choose(false, "Greeting card design", "ssgreet");
        if (path != null) openDocument(path);
    }

    void openDocument(Path path) {
        if (!discard()) return;
        Path source = path.toAbsolutePath().normalize();
        String beforeOpen = designState(card);
        run("Opening greeting card…", () -> {
            if (Files.size(source) > PublicationFiles.MAX_BYTES) throw new IOException("Design exceeds 48 MB.");
            String before = BadgeTemplateLibrary.fingerprint(source);
            Publication opened = PublicationFiles.read(Files.readAllBytes(source));
            var openedSetup = GreetingCardSheets.readSetup(opened);
            if (!before.equals(BadgeTemplateLibrary.fingerprint(source)))
                throw new IOException("The file changed while opening. Please reopen it.");
            return new Opened(opened, openedSetup, before);
        }, opened -> {
            if (!canvas.finishText(true)) return;
            if (beforeOpen.equals(designState(card)) || discard())
                load(opened.card(), opened.setup(), source, opened.hash());
        });
    }

    private record Opened(Publication card, GreetingCardSheets.Setup setup, String hash) {}

    private void chooseSave(boolean copy) {
        if (busy || !canvas.finishText(true)) return;
        Path target = copy || file == null ? choose(true, "Greeting card design", "ssgreet") : file;
        if (target == null) return;
        Publication design = snapshot();
        try {
            String expected = target.equals(file) ? revision : StudioDocumentSave.observe(target);
            run("Saving greeting card…", () -> BusinessCardsPanel.writeTemplate(target, design, expected, false), hash -> {
                file = target;
                revision = hash;
                savedState = designState(design);
                status.setText("Saved " + target.getFileName() + ".");
            });
        } catch (Exception ex) { error(ex); }
    }

    private Path choose(boolean save, String label, String... extensions) {
        JFileChooser picker = new JFileChooser();
        picker.setFileFilter(new FileNameExtensionFilter(label, extensions));
        if (file != null) picker.setCurrentDirectory(file.getParent().toFile());
        if ((save ? picker.showSaveDialog(this) : picker.showOpenDialog(this)) != JFileChooser.APPROVE_OPTION) return null;
        Path path = picker.getSelectedFile().toPath().toAbsolutePath().normalize();
        String suffix = "." + extensions[0];
        if (save && !path.toString().toLowerCase(Locale.ROOT).endsWith(suffix))
            path = path.resolveSibling(path.getFileName() + suffix);
        if (save && Files.exists(path) && JOptionPane.showConfirmDialog(this, "Replace " + path.getFileName() + "?",
                NAME, JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return null;
        return path;
    }

    private Publication snapshot() {
        canvas.finishText(true);
        return card.copy();
    }

    private boolean showPreview(Publication design, String action) {
        var view = new GreetingCardSheets(design, setup, 1200);
        JComboBox<String> side = new JComboBox<>(new String[]{"Outside", "Inside"});
        JLabel positions = new JLabel();
        JPanel sheet = new JPanel() {
            @Override protected void paintComponent(Graphics graphics) {
                super.paintComponent(graphics);
                Graphics2D g = (Graphics2D) graphics.create();
                try {
                    double scale = Math.min((getWidth() - 12) / setup.sheetWidth(),
                            (getHeight() - 12) / setup.sheetHeight());
                    if (scale <= 0) return;
                    g.translate((getWidth() - setup.sheetWidth() * scale) / 2,
                            (getHeight() - setup.sheetHeight() * scale) / 2);
                    g.scale(scale, scale);
                    view.paint(g, side.getSelectedIndex(), true);
                } finally { g.dispose(); }
            }
        };
        sheet.setBackground(StudioVisuals.BACKGROUND);
        sheet.setPreferredSize(new Dimension(540, 430));
        Runnable update = () -> {
            positions.setText(side.getSelectedIndex() == 0
                    ? (setup.sideFold() ? "Left: Back   ·   Right: Front" : "Top: Back (rotated)   ·   Bottom: Front")
                    : (setup.sideFold() ? "Left: Inside Left   ·   Right: Inside Right" : "Top: Inside Top   ·   Bottom: Inside Bottom"));
            sheet.repaint();
        };
        side.addActionListener(e -> update.run());
        update.run();
        JPanel preview = new JPanel(new BorderLayout(0, 8));
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(side);
        top.add(positions);
        preview.add(top, BorderLayout.NORTH);
        preview.add(sheet);
        preview.add(new JLabel("Dashed line shows the fold. Print at actual size (100%)."), BorderLayout.SOUTH);
        if (action == null) {
            JOptionPane.showMessageDialog(this, preview, "Greeting card preview", JOptionPane.PLAIN_MESSAGE);
            return false;
        }
        return JOptionPane.showOptionDialog(this, preview, "Greeting card preview", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, new String[]{action, "Cancel"}, action) == 0;
    }

    void print() {
        if (busy) return;
        Publication design = snapshot();
        if (!showPreview(design, "Continue to printer…")) return;
        var output = new GreetingCardSheets(design, setup, Integer.MAX_VALUE);
        if (!review(design, "Continue to printer…")) return;
        String title = file == null ? NAME : file.getFileName().toString();
        run("Opening printer settings…", () -> {
            PublicationPrinting.configureNativePipeline();
            PrinterJob job = PrinterJob.getPrinterJob();
            job.setJobName(title);
            var settings = output.printSettings();
            var printable = output.printable();
            Book sheets = new Book();
            sheets.append(printable, job.getPageFormat(settings), 2);
            job.setPageable(sheets);
            if (!job.printDialog(settings)) return null;
            settings.remove(PageRanges.class);
            output.checkDuplex(job.getPrintService(), settings);
            PrintMargins.apply(job, settings);
            var page = job.validatePage(job.getPageFormat(settings));
            var media = output.checkMedia(page);
            sheets.setPage(0, printable, page);
            sheets.setPage(1, printable, page);
            return new PrintJob(job, settings, media);
        }, configured -> {
            if (configured == null || (!configured.media().warnings().isEmpty()
                    && !PrintCheck.review(this, "Print at actual size", configured::media))) {
                status.setText("Printing cancelled.");
                return;
            }
            run("Sending greeting card to printer…", () -> {
                configured.job().print(configured.settings());
                return true;
            }, sent -> status.setText("Greeting card sent to printer."));
        });
    }

    private record PrintJob(PrinterJob job, javax.print.attribute.PrintRequestAttributeSet settings,
                            PrintCheck.Report media) {}

    private void exportPdf() {
        if (busy) return;
        Publication design = snapshot();
        if (!showPreview(design, "Continue to export…") || !review(design, "Continue to export…")) return;
        Path target = choose(true, "Greeting card PDF", "pdf");
        if (target == null) return;
        var output = new GreetingCardSheets(design, setup, 0);
        run("Exporting greeting card PDF…", () -> {
            output.writePdf(target);
            return target;
        }, saved -> status.setText("Saved " + saved.getFileName() + " · Print at 100%, short-edge duplex."));
    }

    private boolean review(Publication design, String action) {
        return PrintCheck.review(this, action, () ->
                PrintCheck.publication(design, 0, 3, Map.of(), false)
                        .withDetails("Letter · Outside, then Inside · Short-edge duplex"));
    }

    private <T> void run(String message, Callable<T> work, Consumer<T> done) {
        if (busy) return;
        busy = true;
        status.setText(message);
        long activeSession = session;
        new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception { return work.call(); }
            @Override protected void done() {
                if (activeSession != session) return;
                busy = false;
                try { done.accept(get()); }
                catch (Exception ex) { error(ex.getCause() == null ? ex : ex.getCause()); }
            }
        }.execute();
    }

    private void error(Throwable error) {
        status.setText("Greeting card operation failed.");
        JOptionPane.showMessageDialog(this, error.getMessage(), NAME, JOptionPane.ERROR_MESSAGE);
    }
}
