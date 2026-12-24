package gy.deckers.studio;

import services.LanApiClient;
import services.LanApiClient.SublimationTemplate;
import services.LanApiClient.SublimationSetup;
import publishing.SublimationSurface;
import publishing.Publication;
import ui.design.DeckersSwing;
import ui.helpers.UiTaskRunner;
import ui.design.DeckersPalette;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutionException;

final class SublimationPanel extends JPanel {
    static final String NAME = "Sublimation";
    private final CardLayout cards = new CardLayout();
    private final BusinessCardsPanel editor = new BusinessCardsPanel(false, false, false, false, this::showPicker);
    private final TemplateRows rows = new TemplateRows();
    private final SublimationItemTemplates.Locator itemTemplates;
    private final JLabel templateState = DeckersSwing.metaLabel("Shared template for this product");
    private final Timer checkTemplate = new Timer(250, e -> checkSelectedTemplate());
    private final boolean useSharedStatus;
    private long templateRequest;
    java.util.function.BiFunction<SublimationTemplate, Double, SublimationTemplate> sizePrompt =
            (item, margin) -> SublimationSizeDialog.ask(this, item, margin, this.canEditSetup);
    @FunctionalInterface
    interface SizeWriter {
        void save(int location, SublimationTemplate item, SublimationTemplate sized) throws Exception;
    }
    SizeWriter sizeWriter = LanApiClient::saveStudioSublimationSize;
    private final JTable templates = new JTable(rows);
    private final JComboBox<SurfaceChoice> surfaces = new JComboBox<>();
    private final JComboBox<VariantChoice> mockupVariants = new JComboBox<>();
    private final JTextField search = new JTextField(20);
    private final JSpinner bleed = new JSpinner(new SpinnerNumberModel(SublimationSheet.DEFAULT_BLEED, .5, 25., .5));
    private final JLabel size = new JLabel();
    private final JLabel sheetSize = new JLabel();
    private final JLabel productName = new JLabel();
    private final JLabel variantName = new JLabel();
    private final SheetPreview preview = new SheetPreview();
    private final JLabel finishLegend = new JLabel();
    private final JLabel status = new JLabel();
    private final JLabel setupStatus = new JLabel();
    private final JButton editModel = StudioWorkspaceShell.button("Edit 3D model…", () -> editModel(this.setup == null ? null : this.setup.model()));
    private final JButton copyModel = StudioWorkspaceShell.button("Copy variant geometry…", this::copyVariantGeometry);
    private final JButton previewModel = StudioWorkspaceShell.button("Preview blank in 3D", this::previewModel);
    private final JLabel photo = new JLabel();
    private final JButton reload = StudioWorkspaceShell.button("Refresh catalog", this::loadCatalog);
    private final JButton openTemplate = StudioWorkspaceShell.button("Open template", this::openSelectedTemplate);
    private final JButton create = StudioWorkspaceShell.button("New design", this::createTemplate);
    private final JButton addSurface = StudioWorkspaceShell.button("Add surface…", () -> editSetup(null));
    private final JButton configure = StudioWorkspaceShell.button("Edit surface…", () -> editSetup(surface()));
    private final JButton test = StudioWorkspaceShell.button("Test surface…", this::testSurface);
    private final JButton link = StudioWorkspaceShell.button("Link to open design", this::linkTemplate);
    private final JButton previewDesign = StudioWorkspaceShell.button("Preview open design", this::previewDesign);
    private boolean prefer3DProof = true;
    private final JLabel proofHint = new JLabel("Choose a product and a matching printable surface.");
    private final JButton openSaved = StudioWorkspaceShell.button("Open template file…", editor::browseSublimation);
    private final JButton openShared = StudioWorkspaceShell.button("Shared library…", editor::browseSharedSublimation);
    private final JButton heat = StudioWorkspaceShell.button("Heat settings…", () -> {
        SublimationTemplate template = selected();
        if (template != null) SublimationHeatSettings.show(this, template.heatingPresets());
    });
    private final JButton back = StudioWorkspaceShell.button("Return to design", () -> cards.show(this, "editor"));
    private final JLabel surfaceLabel = DeckersSwing.metaLabel("Surface");
    private final JPanel options = DeckersSwing.panel();
    private final JPanel variantRow = row();
    private final JToggleButton showOptions = new JToggleButton("Product mockup setup");
    private boolean online, catalogLoaded, loading, loadingSetup, savingSetup, setupSupported, canEditSetup, updating;
    private boolean modelSupported;
    private int locationId;
    private long generation, selectionGeneration;
    private List<SublimationTemplateGroup> catalog = List.of();
    private SublimationSetup setup;

    private final java.util.concurrent.Callable<LanApiClient.SublimationCatalog> catalogSource;

    SublimationPanel() { this(null, LanApiClient::studioSublimationCatalog); }

    SublimationPanel(SublimationItemTemplates.Locator itemTemplates,
                     java.util.concurrent.Callable<LanApiClient.SublimationCatalog> catalogSource) {
        this.catalogSource = catalogSource;
        useSharedStatus = itemTemplates == null;
        checkTemplate.setRepeats(false);
        this.itemTemplates = itemTemplates == null ? editor::sublimationDestination : itemTemplates;
        setLayout(cards);
        var picker = DeckersSwing.panel();
        picker.setLayout(new BorderLayout(0, 8));
        picker.setBorder(BorderFactory.createEmptyBorder(8, 10, 10, 10));
        var heading = row();
        var title = new JLabel("Sublimation templates");
        title.setFont(StudioVisuals.font(Font.BOLD, 20));
        heading.add(title);
        heading.add(openSaved);
        heading.add(openShared);
        heading.add(back);
        picker.add(heading, BorderLayout.NORTH);

        var library = DeckersSwing.panel();
        library.setLayout(new BorderLayout(0, 6));
        var productRow = DeckersSwing.panel();
        productRow.setLayout(new BorderLayout(6, 0));
        var searchLabel = DeckersSwing.metaLabel("Search products");
        searchLabel.setLabelFor(search);
        productRow.add(searchLabel, BorderLayout.WEST);
        productRow.add(search, BorderLayout.CENTER);
        productRow.add(reload, BorderLayout.EAST);
        library.add(productRow, BorderLayout.NORTH);
        DeckersSwing.styleTable(templates, DeckersPalette.PURPLE);
        templates.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        templates.setRowHeight(48);
        templates.getTableHeader().setReorderingAllowed(false);
        templates.getColumnModel().getColumn(0).setPreferredWidth(295);
        templates.getColumnModel().getColumn(0).setCellRenderer(new ProductCell(rows));
        templates.getColumnModel().getColumn(1).setPreferredWidth(110);
        templates.getColumnModel().getColumn(1).setMinWidth(95);
        var sizeCell = new DefaultTableCellRenderer();
        sizeCell.setHorizontalAlignment(SwingConstants.TRAILING);
        templates.getColumnModel().getColumn(1).setCellRenderer(sizeCell);
        templates.getAccessibleContext().setAccessibleName("Sublimation product templates");
        library.add(new JScrollPane(templates), BorderLayout.CENTER);
        library.setMinimumSize(new Dimension(310, 210));

        var details = DeckersSwing.panel();
        details.setLayout(new BoxLayout(details, BoxLayout.Y_AXIS));
        details.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        productName.setFont(StudioVisuals.font(Font.BOLD, 18));
        productName.setAlignmentX(Component.LEFT_ALIGNMENT);
        variantName.setForeground(DeckersPalette.muted());
        variantName.setAlignmentX(Component.LEFT_ALIGNMENT);
        details.add(productName);
        details.add(variantName);
        details.add(Box.createVerticalStrut(8));
        preview.setAlignmentX(Component.LEFT_ALIGNMENT);
        details.add(preview);
        var legend = row();
        finishLegend.setForeground(SublimationSheet.OUTLINE);
        finishLegend.putClientProperty("SmartStock.preserveForeground", Boolean.TRUE);
        legend.add(finishLegend);
        legend.add(DeckersSwing.metaLabel("┄ Bleed edge"));
        details.add(legend);
        var measurements = row();
        var bleedLabel = DeckersSwing.metaLabel("Bleed per edge");
        bleedLabel.setLabelFor(bleed);
        bleed.getAccessibleContext().setAccessibleName("Bleed per edge in millimetres");
        measurements.add(measurement("Finished size", size));
        var bleedField = DeckersSwing.panel();
        bleedField.setLayout(new BoxLayout(bleedField, BoxLayout.Y_AXIS));
        bleedField.add(bleedLabel);
        var bleedInput = DeckersSwing.panel();
        bleedInput.setLayout(new BorderLayout(4, 0));
        bleedInput.setAlignmentX(Component.LEFT_ALIGNMENT);
        bleedInput.add(bleed, BorderLayout.CENTER);
        bleedInput.add(DeckersSwing.metaLabel("mm"), BorderLayout.EAST);
        bleedField.add(bleedInput);
        measurements.add(bleedField);
        measurements.add(measurement("Sheet with bleed", sheetSize));
        details.add(measurements);
        var actions = row();
        var sharedHeading = row();
        sharedHeading.add(templateState);
        details.add(sharedHeading);
        openTemplate.setToolTipText("Open this product’s latest shared template from the store.");
        create.setToolTipText("Add a page to this product’s shared template, or start its first page.");
        StudioVisuals.primaryButton(openTemplate);
        actions.add(openTemplate);
        actions.add(create);
        details.add(actions);
        var messages = row();
        messages.add(status);
        details.add(messages);
        proofHint.setVisible(false);
        var proofInstructions = row();
        proofInstructions.add(proofHint);
        details.add(proofInstructions);
        var mockupActions = row();
        mockupActions.add(heat);
        mockupActions.add(showOptions);
        details.add(mockupActions);

        options.setLayout(new BoxLayout(options, BoxLayout.Y_AXIS));
        options.setAlignmentX(Component.LEFT_ALIGNMENT);
        var mockupVariantLabel = DeckersSwing.metaLabel("Mockup variant");
        mockupVariantLabel.setLabelFor(mockupVariants);
        variantRow.add(mockupVariantLabel);
        variantRow.add(mockupVariants);
        options.add(variantRow);
        var surfaceRow = row();
        surfaceLabel.setLabelFor(surfaces);
        surfaceRow.add(surfaceLabel);
        surfaceRow.add(surfaces);
        options.add(surfaceRow);
        var setupActions = row();
        setupActions.add(addSurface);
        setupActions.add(configure);
        options.add(setupActions);
        var modelActions = row();
        modelActions.add(editModel);
        modelActions.add(previewModel);
        options.add(modelActions);
        var copyActions = row();
        copyActions.add(copyModel);
        options.add(copyActions);
        var linkRow = row();
        linkRow.add(test);
        linkRow.add(link);
        options.add(linkRow);
        var proofActions = row();
        proofActions.add(previewDesign);
        options.add(proofActions);
        var setupMessages = row();
        setupMessages.add(setupStatus);
        options.add(setupMessages);
        var photoRow = row();
        photoRow.add(photo);
        options.add(photoRow);
        options.setVisible(false);
        showOptions.addActionListener(e -> options.setVisible(showOptions.isSelected()));
        details.add(options);
        var detailsScroll = new JScrollPane(details, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        detailsScroll.setMinimumSize(new Dimension(345, 210));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, library, detailsScroll);
        split.setContinuousLayout(true);
        split.setResizeWeight(.45);
        split.setBorder(null);
        picker.add(split, BorderLayout.CENTER);
        split.setDividerLocation(405);
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                int orientation = split.getWidth() < 695 ? JSplitPane.VERTICAL_SPLIT : JSplitPane.HORIZONTAL_SPLIT;
                if (split.getOrientation() != orientation) {
                    split.setOrientation(orientation);
                    split.setDividerLocation(orientation == JSplitPane.VERTICAL_SPLIT ? .39 : .45);
                }
            }
        });
        add(picker, "picker");
        add(editor, "editor");
        editor.addPropertyChangeListener("sublimationDocument", e -> cards.show(this, "editor"));
        editor.addPropertyChangeListener("sublimationProofRequested", e -> showProofPicker(true));
        editor.addPropertyChangeListener("sublimationPhotoProofRequested", e -> showProofPicker(false));
        editor.addPropertyChangeListener("closeWorkspace", e -> {
            cards.show(this, "picker");
            refresh();
            firePropertyChange("closeWorkspace", false, true);
        });
        templates.getSelectionModel().addListSelectionListener(e -> {
            if (!updating && !e.getValueIsAdjusting()) selectTemplate(null);
        });
        mockupVariants.addActionListener(e -> { if (!updating) loadSelectedSetup(); });
        surfaces.addActionListener(e -> { if (!updating) selectSurface(); });
        search.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { filterCatalog(); }
            public void removeUpdate(DocumentEvent e) { filterCatalog(); }
            public void changedUpdate(DocumentEvent e) { filterCatalog(); }
        });
        bleed.addChangeListener(e -> refresh());
        refresh();
    }

    void online(boolean value) {
        generation++;
        selectionGeneration++;
        loading = false;
        loadingSetup = false;
        savingSetup = false;
        catalogLoaded = false;
        online = value;
        catalog = List.of();
        setupSupported = false;
        locationId = 0;
        canEditSetup = false;
        search.setText("");
        filterCatalog(true);
        bleed.setValue(SublimationSheet.DEFAULT_BLEED);
        editor.resetSublimation();
        if(value)editor.useSharedLibrary(false);else editor.stopSharedLibrary();
        cards.show(this, "picker");
        status.setText(value ? "Load the catalog from SmartStock or open a saved template."
                : "Sign in to work with Sublimation templates.");
        refresh();
    }

    void open() {
        if (!editor.isVisible() && online && !loading && !savingSetup && !loadingSetup) loadCatalog();
    }

    boolean discard() { return editor.discard(); }
    boolean hasDesign() { return editor.hasSublimationTemplate(); }
    void openDocument(Path path) throws Exception { editor.openDocument(path); }
    void receiveArtwork(StudioImageFile.Loaded image) throws Exception {
        editor.receiveArtwork(image);
        cards.show(this, "editor");
    }
    void print() { if (editor.hasSublimationTemplate() && editor.isVisible()) editor.printCards(); }

    private void showPicker() {
        prefer3DProof = true;
        proofHint.setVisible(false);
        showCatalogPicker();
    }

    private void showProofPicker(boolean prefer3D) {
        prefer3DProof = prefer3D;
        var selectedProduct = selected();
        if (!loadingSetup && selectedProduct != null && editor.isSublimationItem(selectedProduct.itemId())
                && (selectedProduct.variantId() == null || mockupVariants.getItemCount() == 1)
                && setup != null && setup.surfaces().size() == 1 && previewDesign.isEnabled()) {
            previewDesign();
            return;
        }
        proofHint.setVisible(true);
        proofHint.setText(online ? "Choose a matching surface, then select Preview open design."
                : "Sign in for catalog proofs, or open a saved design that includes a product surface.");
        showOptions.setSelected(true);
        showCatalogPicker();
        if (surface() == null && setup != null) selectOnlyProofSurface();
    }

    private void showCatalogPicker() {
        cards.show(this, "picker");
        scheduleTemplateCheck();
        refresh();
        if (online && !catalogLoaded && !loading) loadCatalog();
    }

    private void scheduleTemplateCheck() {
        templateRequest++;
        checkTemplate.stop();
        templateState.setText(selected() == null ? "Shared template for this product" : "Checking shared template…");
        if (online && selected() != null) checkTemplate.restart();
    }

    private void checkSelectedTemplate() {
        var product = selected();
        if (!online || product == null) return;
        long request = templateRequest;
        int location = locationId;
        new SwingWorker<Boolean, Void>() {
            protected Boolean doInBackground() throws Exception {
                return useSharedStatus ? editor.missingSublimationItem(product.itemId(), location)
                        : itemTemplates.find(product.itemId(), location).missing();
            }
            protected void done() {
                if (request != templateRequest) return;
                try {
                    templateState.setText(get() ? "No shared template yet" : "Shared template available");
                } catch (Exception ex) {
                    templateState.setText("Couldn’t check shared template");
                }
            }
        }.execute();
    }

    private java.util.concurrent.Callable<Publication> firstPage(SublimationTemplate item, int location, double margin) {
        var sized = sizePrompt.apply(item, margin);
        if (sized == null) return null;
        var sheet = SublimationSheet.from(sized, margin);
        var design = sheet.document(sized);
        boolean changed = !SublimationSheet.finishedSize(sized).equals(SublimationSheet.finishedSize(item));
        long session = generation;
        return () -> {
            if (changed) {
                sizeWriter.save(location, item, sized);
                SwingUtilities.invokeLater(() -> {
                    if (generation == session && locationId == location) {
                        catalogLoaded = false;
                        catalog = SublimationTemplateGroup.group(catalog.stream().flatMap(group -> group.variants().stream())
                                .map(t -> t.itemId() == item.itemId() && Objects.equals(t.variantId(), item.variantId()) ? sized : t).toList());
                        filterCatalog(true);
                    }
                });
            }
            return design;
        };
    }

    private void openSelectedTemplate() {
        if (!openTemplate.isEnabled()) return;
        var template = selected();
        try { bleed.commitEdit(); }
        catch (java.text.ParseException ex) { status.setText("Enter a valid bleed in millimetres."); return; }
        double margin = ((Number) bleed.getValue()).doubleValue();
        int location = locationId;
        editor.openSublimationItem(template, location, itemTemplates, catalogSource, this::applyCatalog,
                latest -> firstPage(latest, location, margin));
    }

    private void createTemplate() {
        if (!create.isEnabled()) return;
        try {
            bleed.commitEdit();
            SublimationTemplate template = selected();
            SublimationSheet sheet = sheet();
            if (sheet == null && SublimationSheet.finishedSize(template) != null) {
                status.setText("The finished size and bleed exceed the supported sheet size.");
                return;
            }
            var surface = surface();
            Publication selection = sheet == null ? null : surface == null ? sheet.document(template) : sheet.document(template, setup, surface);
            double margin = ((Number) bleed.getValue()).doubleValue();
            int location = locationId;
            editor.appendSublimationItem(template.itemId(), location, selection, itemTemplates, () -> {
                if (surface == null) return firstPage(template, location, margin);
                int answer = JOptionPane.showConfirmDialog(this, "Use the verified surface size of "
                        + sizeInMillimetres(surface.widthMm(), surface.heightMm()) + "?", "New template", JOptionPane.OK_CANCEL_OPTION);
                return answer == JOptionPane.OK_OPTION ? () -> selection : null;
            });
        } catch (Exception ex) {
            status.setText(Objects.toString(ex.getMessage(), "Enter a valid bleed in millimetres."));
        }
    }

    private void previewDesign() {
        if (!previewDesign.isEnabled()) return;
        cards.show(this, "editor");
        editor.previewSublimation(selected(), setup, surface(), prefer3DProof);
    }

    private void linkTemplate() {
        if (!verifiedSurface()) return;
        try {
            if (JOptionPane.showConfirmDialog(this, "Link the current design to " + label(selected()) + " · "
                    + surface().name() + "?", "Link sublimation design", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return;
            editor.linkSublimation(selected(), setup, surface());
        } catch (IllegalArgumentException ex) { status.setText(ex.getMessage()); }
    }

    private void testSurface() {
        if (!test.isEnabled()) return;
        var sheet = sheet();
        var surface = surface();
        if (!canEditSetup || sheet == null || surface == null || surface.verified() || surface.views().isEmpty()) return;
        try {
            var sample = sheet.document(selected(), setup, surface);
            sample.title = "Test sample · " + sample.title;
            if (sample.title.length() > 200) sample.title = sample.title.substring(0, 200);
            editor.createSublimation(sample);
        } catch (IllegalArgumentException ex) { status.setText(ex.getMessage()); }
    }

    private void loadCatalog() {
        if (!online || loading) return;
        loading = true;
        status.setText("Loading the sublimation catalog…");
        refresh();
        long request = generation;
        new SwingWorker<LanApiClient.SublimationCatalog, Void>() {
            @Override protected LanApiClient.SublimationCatalog doInBackground() throws Exception {
                return catalogSource.call();
            }

            @Override protected void done() {
                if (request != generation) return;
                try { applyCatalog(get()); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    status.setText(cause instanceof LanApiClient.LanApiException api && api.statusCode() == 404
                            ? "Update the SmartStock server to load sublimation sizes."
                            : Objects.toString(cause.getMessage(), "Could not load the catalog.").split("\\R", 2)[0]);
                } finally {
                    loading = false;
                    refresh();
                }
            }
        }.execute();
    }

    private void applyCatalog(LanApiClient.SublimationCatalog result) {
        catalogLoaded = true;
        catalog = SublimationTemplateGroup.group(result.templates());
        setupSupported = result.setupSupported();
        modelSupported = result.modelSupported();
        locationId = result.locationId();
        canEditSetup = result.canEditSetup();
        filterCatalog(true);
    }

    private void filterCatalog() { filterCatalog(false); }

    private void filterCatalog(boolean reload) {
        SublimationTemplate previous = selected();
        String term = search.getText().strip().toLowerCase(Locale.ROOT);
        var matches = catalog.stream().filter(group -> group.variants().stream()
                .anyMatch(template -> label(template).toLowerCase(Locale.ROOT).contains(term))).toList();
        updating = true;
        try {
            rows.items = matches;
            rows.fireTableDataChanged();
            if (!matches.isEmpty()) {
                int index = 0;
                for (int i = 0; i < matches.size(); i++) if (matches.get(i).contains(previous)) { index = i; break; }
                templates.setRowSelectionInterval(index, index);
                templates.scrollRectToVisible(templates.getCellRect(index, 0, true));
            }
        } finally { updating = false; }
        var group = selectedGroup();
        if (reload || group == null || !group.contains(previous)) selectTemplate(previous);
        else refresh();
    }

    private void selectTemplate(SublimationTemplate previous) {
        var group = selectedGroup();
        var model = new DefaultComboBoxModel<VariantChoice>();
        if (group != null) {
            boolean retainVariant = group.contains(previous);
            for (var template : group.variants()) {
                var choice = new VariantChoice(template);
                model.addElement(choice);
                if (retainVariant && Objects.equals(previous.variantId(), template.variantId())) model.setSelectedItem(choice);
            }
        }
        updating = true;
        try { mockupVariants.setModel(model); }
        finally { updating = false; }
        loadSelectedSetup();
    }

    private void loadSelectedSetup() {
        long request = ++selectionGeneration;
        String term = search.getText().strip();
        bleed.setValue(SublimationSheet.DEFAULT_BLEED);
        setSetup(null, null);
        loadingSetup = false;
        savingSetup = false;
        var template = selected();
        scheduleTemplateCheck();
        status.setText(template == null ? term.isEmpty() ? "No active sublimation products loaded." : "No matching products."
                : SublimationSheet.finishedSize(template) == null ? "No finished size in SmartStock." : "Ready to design");
        if (template != null && setupSupported) fetchSetup(template, null, request, null);
        else refresh();
    }

    private void copyVariantGeometry() {
        var target = selected();
        var group = selectedGroup();
        if (target == null || group == null || !canEditSetup || loadingSetup || setup == null || setup.model() != null) return;
        var choices = group.variants().stream().filter(candidate -> !Objects.equals(target.variantId(), candidate.variantId()))
                .map(VariantChoice::new).toArray(VariantChoice[]::new);
        if (choices.length == 0) return;
        var choice = (VariantChoice) JOptionPane.showInputDialog(this,
                "Choose a variant with the same measured blank shape. Calibrate this color's photos and placement separately.",
                "Copy 3D geometry", JOptionPane.PLAIN_MESSAGE, null, choices, choices[0]);
        if (choice == null) return;
        int location = locationId;
        long request = selectionGeneration;
        UiTaskRunner.submit(SwingUtilities.getWindowAncestor(this), "sublimation.copy-model", () ->
                LanApiClient.studioSublimationSetup(location, choice.template(), null).model(), model -> {
            if (request != selectionGeneration) return;
            if (model == null) {
                JOptionPane.showMessageDialog(this, "The selected variant has no saved geometry.");
                return;
            }
            editModel(new publishing.SublimationModel(model.shape(), model.widthMm(), model.heightMm(), model.depthMm(),
                    model.color(), model.outline(), model.profile(), List.of(), false, model.parts()));
        }, failure -> JOptionPane.showMessageDialog(this, failure.getMessage(),
                "Copy 3D geometry", JOptionPane.WARNING_MESSAGE));
    }

    private void editModel(publishing.SublimationModel initial) {
        if (!modelSupported || !canEditSetup || setup == null || loadingSetup) return;
        var model = SublimationModelDialog.edit(this, setup, initial);
        if (model == null) return;
        var selectedSurface = surface();
        fetchSetup(selected(), new SublimationSetup(setup.revision(), setup.surfaces(), setup.photos(), model),
                ++selectionGeneration, selectedSurface == null ? null : selectedSurface.id());
    }

    private void previewModel() {
        if (setup == null || setup.model() == null || selected() == null) return;
        var current = setup;
        var template = selected();
        UiTaskRunner.submit(SwingUtilities.getWindowAncestor(this), "sublimation.preview-blank", () -> {
            publishing.SublimationViewer.openBlank(template.product(), template.itemId(), template.variantId(),
                    current.model(), current.surfaces(), current.photos());
            return true;
        }, ignored -> {}, failure -> JOptionPane.showMessageDialog(this, failure.getMessage(), "3D product preview", JOptionPane.WARNING_MESSAGE));
    }

    private void editSetup(SublimationSurface current) {
        if (!canEditSetup || setup == null || loadingSetup) return;
        var template = selected();
        var update = SublimationSetupDialog.edit(this, template, setup, current);
        if (update != null) {
            String id = current != null ? current.id() : update.surfaces().get(update.surfaces().size() - 1).id();
            fetchSetup(template, update, ++selectionGeneration, id);
        }
    }

    private void fetchSetup(SublimationTemplate template, SublimationSetup update, long request, String surfaceId) {
        loadingSetup = true;
        savingSetup = update != null;
        int location = locationId;
        setupStatus.setText(update == null ? "Loading product surfaces…" : "Saving product surfaces…");
        refresh();
        new SwingWorker<SublimationSetup, Void>() {
            @Override protected SublimationSetup doInBackground() throws Exception {
                return LanApiClient.studioSublimationSetup(location, template, update);
            }
            @Override protected void done() {
                if (request != selectionGeneration) return;
                loadingSetup = false;
                savingSetup = false;
                try {
                    var saved = get();
                    setSetup(saved, surfaceId);
                    if (update != null && update.model() != null && saved.model() == null)
                        setupStatus.setText("The store server did not save the 3D model. Update the server and retry.");
                }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                catch (ExecutionException ex) {
                    setupStatus.setText(Objects.toString(ex.getCause().getMessage(), "Could not load product surfaces.").split("\\R", 2)[0]);
                }
                refresh();
            }
        }.execute();
    }

    private void setSetup(SublimationSetup value, String id) {
        var previous = surface();
        setup = value;
        updating = true;
        try {
            var entries = value == null ? List.<SublimationSurface>of() : value.surfaces();
            var model = new DefaultComboBoxModel<SurfaceChoice>();
            model.addElement(new SurfaceChoice(null));
            for (var entry : entries) {
                var choice = new SurfaceChoice(entry);
                model.addElement(choice);
                if (Objects.equals(entry.id(), id)) model.setSelectedItem(choice);
            }
            surfaces.setModel(model);
        } finally { updating = false; }
        if (proofHint.isVisible() && surface() == null && setup != null && selectOnlyProofSurface()) return;
        if (!Objects.equals(previous, surface())) selectSurface();
        else updateSurfaceDetails();
    }

    private boolean selectOnlyProofSurface() {
        int match = -1;
        for (int i = 1; i < surfaces.getItemCount(); i++) {
            if (!editor.canPreviewSublimation(surfaces.getItemAt(i).surface(), setup)) continue;
            if (match >= 0) return false;
            match = i;
        }
        if (match < 0) return false;
        surfaces.setSelectedIndex(match);
        return true;
    }

    private void selectSurface() {
        var selected = surface();
        bleed.setValue(selected == null ? SublimationSheet.DEFAULT_BLEED : selected.bleedMm());
        updateSurfaceDetails();
    }

    private void updateSurfaceDetails() {
        var selected = surface();
        photo.setText("");
        var view = selected == null || selected.views().isEmpty() ? null : selected.views().get(0);
        SublimationSetupDialog.showPhoto(photo, view == null ? null : setup.photos().get(view.asset()), view);
        setupStatus.setText(setup == null ? "" : selected == null ? "Uses the saved SmartStock size."
                : selected.verified() ? "Verified surface"
                : selected.views().isEmpty() ? "Needs calibrated product photos." : "Needs verification against a pressed sample.");
        refresh();
    }

    private static JPanel row() {
        JPanel row = new JPanel() {
            @Override public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        row.setOpaque(false);
        row.setLayout(new FlowLayout(FlowLayout.LEFT, 6, 4));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    private static JPanel measurement(String title, JLabel value) {
        var panel = DeckersSwing.panel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.add(DeckersSwing.metaLabel(title));
        panel.add(value);
        return panel;
    }

    private SublimationTemplateGroup selectedGroup() {
        int index = templates.getSelectedRow();
        return index < 0 ? null : rows.items.get(templates.convertRowIndexToModel(index));
    }

    private SublimationTemplate selected() {
        var choice = (VariantChoice) mockupVariants.getSelectedItem();
        return choice == null ? null : choice.template();
    }

    private SublimationSurface surface() {
        var choice = (SurfaceChoice)surfaces.getSelectedItem();
        return choice == null ? null : choice.surface();
    }

    private boolean verifiedSurface() {
        return setup != null && surface() != null && surface().verified() && SublimationSheet.finishedSize(selected()) != null;
    }

    private SublimationSheet sheet() {
        var s = surface();
        double b = ((Number)bleed.getValue()).doubleValue();
        if (s == null) return SublimationSheet.from(selected(), b);
        return s.widthMm() + 2 * b > 5080 || s.heightMm() + 2 * b > 5080
                ? null : new SublimationSheet(s.widthMm(), s.heightMm(), b);
    }

    private void refresh() {
        SublimationSheet sheet = sheet();
        SublimationTemplate selected = selected();
        var group = selectedGroup();
        SublimationSurface surface = surface();
        boolean hasSize = SublimationSheet.finishedSize(selected) != null;
        boolean available = online && !loading;
        boolean idle = available && !loadingSetup;
        reload.setEnabled(available && !loadingSetup);
        search.setEnabled(available && !savingSetup);
        openTemplate.setEnabled(available && !savingSetup && selected != null);
        create.setEnabled(available && !savingSetup && selected != null && (sheet != null || !hasSize)
                && (surface == null || idle && verifiedSurface()));
        link.setVisible(editor.canLinkSublimation());
        link.setEnabled(idle && verifiedSurface());
        previewDesign.setVisible(editor.hasSublimationTemplate());
        previewDesign.setEnabled(idle && editor.canPreviewSublimation(surface, setup));
        previewDesign.setToolTipText(surface != null && !previewDesign.isEnabled()
                ? "Select a surface with a model or photo that matches the open design’s finished dimensions." : null);
        addSurface.setVisible(canEditSetup);
        addSurface.setEnabled(idle && setup != null && setup.surfaces().size() < 8);
        configure.setVisible(canEditSetup);
        configure.setEnabled(idle && surface != null);
        test.setVisible(canEditSetup);
        test.setEnabled(idle && hasSize && sheet != null && surface != null && !surface.verified() && !surface.views().isEmpty());
        openSaved.setEnabled(online);
        openShared.setEnabled(online);
        heat.setEnabled(available && selected != null);
        back.setVisible(editor.hasSublimationTemplate());
        templates.setEnabled(available && !savingSetup && rows.getRowCount() > 0);
        boolean optionsAvailable = selected != null && setupSupported;
        showOptions.setVisible(optionsAvailable);
        options.setVisible(optionsAvailable && showOptions.isSelected());
        variantRow.setVisible(mockupVariants.getItemCount() > 1);
        mockupVariants.setEnabled(available && !savingSetup);
        boolean hasSurfaces = surfaces.getItemCount() > 1;
        surfaceLabel.setVisible(hasSurfaces);
        surfaces.setVisible(hasSurfaces);
        surfaces.setEnabled(idle && hasSurfaces);
        bleed.setEnabled(available && !savingSetup && selected != null);
        productName.setText(selected == null ? "Choose a template" : selected.product());
        productName.setToolTipText(selected == null ? null : selected.product());
        variantName.setText(group == null ? " " : groupSummary(group));
        variantName.setToolTipText(group == null ? null : group.variantNames());
        size.setText(surface == null ? catalogSize(selected) : sizeInMillimetres(surface.widthMm(), surface.heightMm()));
        sheetSize.setText(sheet == null ? "—" : sizeInMillimetres(sheet.pageWidth(), sheet.pageHeight()));
        editModel.setEnabled(modelSupported && canEditSetup && setup != null && !loadingSetup);
        editModel.setToolTipText(modelSupported ? null : "Update the SmartStock server to configure 3D models.");
        copyModel.setEnabled(editModel.isEnabled() && setup.model() == null && mockupVariants.getItemCount() > 1);
        previewModel.setEnabled(setup != null && setup.model() != null && !loadingSetup);
        String plaque = surface == null ? PlaqueGuide.identify(selected) : null;
        finishLegend.setText(plaque == null ? "━ Print area" : "━ Estimated area");
        preview.update(sheet, surface, plaque, selected == null ? "Select a product to preview its template."
                : hasSize || surface != null ? "Finished size and bleed exceed the supported sheet size." : "Template size needed");
    }

    private static String label(SublimationTemplate template) {
        String variant = variantLabel(template);
        String product = template.product() + (template.productSize() == null ? "" : " · " + template.productSize());
        return variant.isEmpty() ? product : product + " · " + variant;
    }

    private static String groupSummary(SublimationTemplateGroup group) {
        var template = group.representative();
        String variants = group.variants().size() == 1 ? variantLabel(template)
                : group.variants().size() + " variants share this template";
        String productSize = Objects.toString(template.productSize(), "").strip();
        if (productSize.isEmpty()) return variants;
        return variants.isEmpty() ? productSize : productSize + " · " + variants;
    }

    private static String variantLabel(SublimationTemplate template) {
        String variant = template.variantId() == null ? "" : Objects.toString(template.variant(), "");
        String color = Objects.toString(template.color(), "");
        if (!color.isBlank() && !variant.equalsIgnoreCase(color)) variant += (variant.isBlank() ? "" : " · ") + color;
        return template.variantId() == null ? variant : variant + (variant.isBlank() ? "" : " · ") + "#" + template.variantId();
    }

    private static String catalogSize(SublimationTemplate template) {
        if (template == null) return "—";
        if (SublimationSheet.finishedSize(template) == null) return "Needs size";
        return template.width().stripTrailingZeros().toPlainString() + " × "
                + template.height().stripTrailingZeros().toPlainString() + " " + template.unit().strip().toLowerCase(Locale.ROOT);
    }

    private static String sizeInMillimetres(double width, double height) {
        var format = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.ROOT));
        return format.format(width) + " × " + format.format(height) + " mm";
    }

    private record SurfaceChoice(SublimationSurface surface) {
        @Override public String toString() { return surface == null ? "Catalog size" : surface.name(); }
    }

    private record VariantChoice(SublimationTemplate template) {
        @Override public String toString() { return variantLabel(template); }
    }

    private static final class TemplateRows extends AbstractTableModel {
        private List<SublimationTemplateGroup> items = List.of();
        @Override public int getRowCount() { return items.size(); }
        @Override public int getColumnCount() { return 2; }
        @Override public String getColumnName(int column) { return column == 0 ? "Product template" : "Finished size"; }
        @Override public String getValueAt(int row, int column) {
            var group = items.get(row);
            var template = group.representative();
            return column == 0 ? template.product() + " · " + groupSummary(group) : catalogSize(template);
        }
    }

    private static final class ProductCell extends JPanel implements TableCellRenderer {
        private final TemplateRows rows;
        private final JLabel product = new JLabel();
        private final JLabel variant = new JLabel();

        ProductCell(TemplateRows rows) {
            this.rows = rows;
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBorder(BorderFactory.createEmptyBorder(4, 7, 4, 5));
            add(product);
            add(variant);
            setOpaque(true);
        }

        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                                 boolean focus, int row, int column) {
            var group = rows.items.get(table.convertRowIndexToModel(row));
            product.setText(group.representative().product());
            product.setFont(table.getFont().deriveFont(Font.BOLD));
            product.setForeground(selected ? table.getSelectionForeground() : table.getForeground());
            variant.setText(groupSummary(group));
            variant.setFont(table.getFont().deriveFont(12f));
            variant.setForeground(selected ? table.getSelectionForeground() : DeckersPalette.muted());
            setToolTipText(group.variantNames());
            setBackground(selected ? table.getSelectionBackground() : table.getBackground());
            return this;
        }
    }

    private static final class SheetPreview extends JPanel {
        private SublimationSheet sheet;
        private SublimationSurface surface;
        private String plaque;
        private String empty = "";

        SheetPreview() {
            setBackground(DeckersPalette.background());
            setBorder(BorderFactory.createLineBorder(DeckersPalette.border()));
            setPreferredSize(new Dimension(320, 184));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 184));
            getAccessibleContext().setAccessibleName("Transfer sheet preview");
        }

        void update(SublimationSheet sheet, SublimationSurface surface, String plaque, String empty) {
            this.plaque = plaque;
            this.sheet = sheet;
            this.surface = surface;
            this.empty = empty;
            getAccessibleContext().setAccessibleDescription(sheet == null ? empty
                    : "Red finished-size border within the bleed edge, sheet " + sizeInMillimetres(sheet.pageWidth(), sheet.pageHeight()));
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            var g = (Graphics2D)graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (sheet == null) {
                    g.setColor(DeckersPalette.muted());
                    int width = g.getFontMetrics().stringWidth(empty);
                    g.drawString(empty, Math.max(8, (getWidth() - width) / 2), getHeight() / 2);
                    return;
                }
                double scale = Math.min((getWidth() - 34.0) / sheet.pageWidth(), (getHeight() - 28.0) / sheet.pageHeight());
                if (scale <= 0) return;
                double width = sheet.pageWidth() * scale, height = sheet.pageHeight() * scale;
                double x = (getWidth() - width) / 2, y = (getHeight() - height) / 2;
                var page = new Rectangle2D.Double(x, y, width, height);
                g.setColor(DeckersPalette.surface());
                g.fill(page);
                g.setColor(DeckersPalette.muted());
                g.setStroke(new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[]{4, 3}, 0));
                g.draw(page);
                double inset = sheet.bleed() * scale;
                double finishedWidth = sheet.width() * scale, finishedHeight = sheet.height() * scale;
                Shape outline = PlaqueGuide.outline(plaque, x + inset, y + inset, finishedWidth, finishedHeight);
                if (surface != null) {
                    var transform = AffineTransform.getTranslateInstance(x + inset, y + inset);
                    transform.scale(finishedWidth, finishedHeight);
                    outline = transform.createTransformedShape(SublimationSurface.path(surface.outline()));
                }
                g.setColor(SublimationSheet.OUTLINE);
                g.setStroke(new BasicStroke(2));
                g.draw(outline);
            } finally { g.dispose(); }
        }
    }
}
