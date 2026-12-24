package ui.screens;

import managers.SessionManager;
import services.DeckersTvStyle;
import services.InventoryCatalogCache;
import services.LanApiClient;
import services.LanApiClient.*;

import ui.design.DeckersSwing;

import javax.swing.*;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import static ui.design.DeckersPalette.*;
import static ui.screens.DeckersTvUi.*;

final class DeckersTvPanel extends JPanel {
    private static final TvPlaylist CUSTOM = new TvPlaylist(null, "This screen only", List.of(), 0);
    private static final TvPlaylist CATALOG = new TvPlaylist(LanApiClient.TV_CATALOG, "Whole catalogue · Approved ads", List.of(), 0);

    private final boolean editable;
    private final Runnable close;
    private final JComboBox<TvScreen> displays = new JComboBox<>();
    private final JComboBox<TvPlaylist> playlists = new JComboBox<>();
    private final JTextField label = new JTextField();
    private final JSpinner seconds = new JSpinner(new SpinnerNumberModel(10, 3, 120, 1));
    private final JTabbedPane edit = new JTabbedPane(), views = new JTabbedPane();
    private final JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT);
    private final JLabel status = hint("Loading screens…");
    private final JLabel summary = hint("");
    private final JLabel connections = hint("");
    private final JLabel draft = DeckersSwing.metaLabel("");
    private final JButton reload = button("Refresh", PURPLE);
    private final JButton expand = icon(Control.EXPAND, "Enlarge preview");
    private final JButton saveAs = button("Save as…", PURPLE);
    private final JButton more = icon(Control.MORE, "Playlist options");
    private final JButton update = button("Update shared…", ORANGE);
    private final JButton assign = button("Assign screens…", PURPLE);
    private final JButton play = primary("Save and play");
    private final JButton stop = button("Save stopped", CORAL);
    private final JButton done = button("Close", PURPLE);
    private final DeckersTvPreview preview;
    private final DeckersTvMonitor live;
    private final DeckersTvProducts products;
    private final DeckersTvAppearance appearance;
    private final DeckersTvCatalog automatic;
    private final Timer styling = new Timer(160, e -> applyStyle());
    private TvScreen screen;
    private List<TvScreen> reported = List.of();
    private TvPlaylist playlist = CUSTOM;
    private boolean busy, syncing, stopped, loaded, expanded;
    private int divider;
    private int eligibleCount;

    DeckersTvPanel(boolean editable, Runnable close, DeckersTvSlide.Loader images) {
        super(new BorderLayout(10, 11));
        this.editable = editable;
        this.close = close;
        setBackground(background());
        putClientProperty("SmartStock.preserveBackground", true);
        setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        preview = new DeckersTvPreview(this::formatChanged, images);
        live = new DeckersTvMonitor(this::selectLive, images, this::onReports);
        products = new DeckersTvProducts(this::inspect, this::selectionChanged, this::message);
        appearance = new DeckersTvAppearance(this::appearanceChanged);
        automatic = new DeckersTvCatalog(this::inspect, this::approved);
        styling.setRepeats(false);
        add(header(), BorderLayout.NORTH);
        add(workspace());
        add(footer(), BorderLayout.SOUTH);
        bindActions();
        updateControls();
    }

    private JPanel header() {
        var top = row(new BorderLayout(8, 10));
        var tools = banner();
        var brand = bar();
        var title = DeckersSwing.totalLabel("Deckers TV", true);
        title.setIcon(Control.TV);
        title.setIconTextGap(10);
        title.setFont(SalesTaskVisuals.font(Font.BOLD, 24));
        title.setForeground(Color.WHITE);
        connections.setForeground(DeckersTvArt.LILAC);
        connections.setFont(SalesTaskVisuals.font(Font.PLAIN, 14));
        brand.add(title, BorderLayout.WEST);
        brand.add(connections);
        tools.add(brand);
        reload.setIcon(Control.REFRESH);
        var actions = group(DeckersTv.identifyButton(), reload, done);
        actions.setBorder(BorderFactory.createEmptyBorder(3, 0, 0, 0));
        tools.add(actions, BorderLayout.EAST);
        top.add(tools, BorderLayout.NORTH);

        var setup = card(new GridLayout(1, 2, 19, 0), 9);
        var choose = bar();
        choose.add(field("Screen", displays), BorderLayout.WEST);
        displays.setFont(DeckersSwing.metaLabel("").getFont());
        combo(displays);
        displays.setRenderer(new ScreenRenderer());
        displays.setPreferredSize(new Dimension(1, 34));
        choose.add(displays);
        setup.add(choose);
        var settings = bar();
        settings.add(field("Name", label), BorderLayout.WEST);
        DeckersSwing.styleField(label);
        label.setToolTipText("Give this TV a name everyone can recognise");
        settings.add(label);
        var timing = bar();
        timing.add(field("Seconds per ad", seconds), BorderLayout.WEST);
        var value = ((JSpinner.DefaultEditor)seconds.getEditor()).getTextField();
        value.setForeground(text());
        value.setBackground(fieldBackground());
        value.setCaretColor(text());
        seconds.setPreferredSize(new Dimension(72, 34));
        seconds.setToolTipText("Time on screen after the ad is ready, from 3 to 120 seconds");
        timing.add(seconds);
        settings.add(timing, BorderLayout.EAST);
        setup.add(settings);
        top.add(setup);
        return top;
    }

    private static JLabel field(String name, Component input) {
        var title = DeckersSwing.metaLabel(name);
        title.setLabelFor(input);
        return title;
    }

    private JComponent workspace() {
        var left = card(new BorderLayout(6, 9), 10);
        var library = bar();
        library.add(field("Playlist", playlists), BorderLayout.WEST);
        playlists.setPreferredSize(new Dimension(1, 34));
        playlists.setFont(DeckersSwing.metaLabel("").getFont());
        combo(playlists);
        playlists.setRenderer(new PlaylistRenderer());
        library.add(playlists);
        library.add(group(saveAs, more), BorderLayout.EAST);
        left.add(library, BorderLayout.NORTH);
        tabs(edit);
        edit.addTab("Products", products.browse);
        edit.addTab("Order", products.order);
        edit.addTab("Appearance", appearance);
        left.add(edit);
        var details = bar();
        details.add(summary);
        details.add(update, BorderLayout.EAST);
        left.add(details, BorderLayout.SOUTH);
        left.setMinimumSize(new Dimension(385, 1));
        left.setPreferredSize(new Dimension(1, 1));
        var right = card(new BorderLayout(6, 9), 10);
        var toolbar = bar();
        toolbar.add(draft);
        toolbar.add(expand, BorderLayout.EAST);
        right.add(toolbar, BorderLayout.NORTH);
        tabs(views);
        views.addTab("Draft preview", preview);
        views.addTab("Live screens", live);
        right.add(views);
        right.setMinimumSize(new Dimension(345, 1));
        right.setPreferredSize(new Dimension(1, 1));
        split.setLeftComponent(left);
        split.setRightComponent(right);
        split.setUI(new javax.swing.plaf.basic.BasicSplitPaneUI() {
            @Override public javax.swing.plaf.basic.BasicSplitPaneDivider createDefaultDivider() {
                var handle = new javax.swing.plaf.basic.BasicSplitPaneDivider(this);
                handle.setBackground(background());
                handle.setBorder(null);
                return handle;
            }
        });
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setBackground(background());
        split.setDividerSize(9);
        split.setResizeWeight(.5);
        split.setContinuousLayout(true);
        return split;
    }

    private JPanel footer() {
        var panel = bar();
        panel.add(status);
        panel.add(group(assign, stop, play), BorderLayout.EAST);
        play.setFont(play.getFont().deriveFont(Font.BOLD, 14f));
        return panel;
    }

    private void bindActions() {
        reload.addActionListener(e -> { if (discardChanges()) load(true); });
        done.addActionListener(e -> requestClose());
        expand.addActionListener(e -> expand(!expanded));
        stop.addActionListener(e -> save(false));
        play.addActionListener(e -> save(true));
        saveAs.addActionListener(e -> savePlaylist(true));
        update.addActionListener(e -> savePlaylist(false));
        more.addActionListener(e -> options());
        assign.addActionListener(e -> assignScreens());
        displays.addActionListener(e -> {
            if (busy || syncing || screen == displays.getSelectedItem()) return;
            if (!discardChanges()) {
                syncing = true;
                displays.setSelectedItem(screen);
                syncing = false;
                return;
            }
            chooseScreen();
        });
        playlists.addActionListener(e -> {
            if (!syncing && !busy && playlist != playlists.getSelectedItem())
                choosePlaylist((TvPlaylist)playlists.getSelectedItem());
        });
        watch(label, this::updateDraft);
        seconds.addChangeListener(e -> {
            if (syncing) return;
            applyStyle();
            updateDraft();
        });
        edit.addChangeListener(e -> {
            if (!syncing && edit.getSelectedComponent() == appearance) views.setSelectedComponent(preview);
        });
        views.addChangeListener(e -> {
            if (views.getSelectedComponent() != preview) preview.pause();
            updateDraft();
        });
    }

    private void expand(boolean value) {
        if (value == expanded) return;
        expanded = value;
        if (expanded) divider = split.getDividerLocation();
        split.getLeftComponent().setVisible(!value);
        split.setDividerSize(value ? 0 : 9);
        split.setDividerLocation(value ? 0 : Math.max(0, divider));
        expand.setIcon(value ? Control.RESTORE : Control.EXPAND);
        String name = value ? "Show editor" : "Enlarge preview";
        expand.setToolTipText(name);
        expand.getAccessibleContext().setAccessibleName(name);
        revalidate();
    }

    void escape() {
        if (expanded) expand(false);
        else requestClose();
    }

    void requestClose() {
        if (discardChanges()) close.run();
    }

    void stop() {
        stopped = true;
        styling.stop();
        products.stop();
        preview.stop();
        automatic.stop();
        live.stop();
    }

    private record Data(InventoryCatalogCache.Snapshot inventory, List<TvPlaylist> playlists, List<TvScreen> screens) {}

    void load(boolean refresh) {
        load(refresh, screen);
    }

    private void load(boolean refresh, TvScreen preferred) {
        request("Loading screens and products…", () -> {
            var inventory = (refresh ? InventoryCatalogCache.refresh() : InventoryCatalogCache.warmIfNeeded()).get();
            return new Data(inventory, LanApiClient.tvPlaylists(), LanApiClient.tvScreens());
        }, data -> {
            var scope = new InventoryCatalogCache.Scope(SessionManager.getCurrentUserId(), SessionManager.getCurrentLocationId());
            if (!data.inventory().scope().equals(scope)) {
                close.run();
                return;
            }
            screen = preferred;
            populate(data.inventory().products(), data.playlists(), data.screens());
            live.start();
        }, "Could not load screens. Check the store server and refresh.");
    }

    void populate(List<CatalogProduct> inventory, List<TvPlaylist> library, List<TvScreen> screens) {
        loaded = true;
        syncing = true;
        products.inventory(inventory);
        playlists.removeAllItems();
        playlists.addItem(CUSTOM);
        playlists.addItem(CATALOG);
        library.forEach(playlists::addItem);
        displays.setModel(new DefaultComboBoxModel<>(screens.toArray(TvScreen[]::new)));
        if (screen != null) screens.stream().filter(s -> s.id().equals(screen.id())).findFirst()
                .ifPresent(displays::setSelectedItem);
        live.display(screens);
        syncing = false;
        chooseScreen();
        if (screen == null || screen.enabled()) views.setSelectedComponent(live);
    }

    private <T> void request(String activity, Callable<T> work, Consumer<T> success, String errorText) {
        if (busy || stopped) return;
        busy = true;
        updateControls();
        message(activity);
        new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception { return work.call(); }
            @Override protected void done() {
                if (stopped) return;
                busy = false;
                T value;
                try {
                    value = get();
                } catch (Exception failure) {
                    updateControls();
                    if (failure.getCause() instanceof LanApiClient.LanApiException api) {
                        message(switch (api.code()) {
                            case "TV_CHANGED" -> "Changed on another computer. Refresh before saving.";
                            case "TV_NAME" -> "That playlist name is taken. Choose another name.";
                            case "TV_PLAYLIST_IN_USE" -> "Still assigned or changed. Check the screens and refresh.";
                            default -> errorText;
                        });
                    } else message(errorText);
                    return;
                }
                success.accept(value);
                updateControls();
            }
        }.execute();
    }

    private void selectLive(TvScreen latest) {
        if (busy) return;
        if (screen != null && screen.id().equals(latest.id()) && screen.revision() == latest.revision()
                && screen.ids().equals(latest.ids())) {
            expand(false);
            return;
        }
        if (!discardChanges()) return;
        expand(false);
        load(false, latest);
    }

    private void chooseScreen() {
        syncing = true;
        styling.stop();
        screen = (TvScreen) displays.getSelectedItem();
        live.selected(screen);
        playlist = CUSTOM;
        if (screen != null && screen.playlistId() != null) {
            for (int i = 1; i < playlists.getItemCount(); i++) {
                if (screen.playlistId().equals(playlists.getItemAt(i).id())) playlist = playlists.getItemAt(i);
            }
            if (playlist == CUSTOM) {
                loaded = false;
                syncing = false;
                message("The playlist library changed. Refresh for the latest assignments.");
                updateControls();
                return;
            }
        }
        label.setText(screen == null ? "" : screen.label());
        seconds.setValue(screen == null ? 10 : screen.seconds());
        appearance.setStyle(screen == null ? DeckersTvStyle.DEFAULT : screen.style());
        preview.screen(screen == null || screen.now() == null ? 16.0 / 9 : screen.now().aspect());
        List<Integer> ids = screen == null ? List.of() : playlist == CUSTOM ? screen.ids() : playlist.ids();
        setPlaylist(playlist, ids);
        play.setText(screen != null && screen.main() ? "Play on main screen…"
                : screen != null && screen.enabled() ? "Update screen" : "Save and play");
        stop.setText(screen != null && screen.main() ? "Use as till" : "Save stopped");
        displays.setToolTipText(screen == null ? "Select a store screen" : screen.toString());
        message(screen == null ? "Connect a TV in Extend mode, then refresh."
                : !editable ? "View only. An inventory editor can save changes."
                : screen.main() ? screen.enabled() ? "Main screen in use. Esc on that PC pauses ads." : "Main screen reserved for the till."
                : !screen.online() ? "Offline. Saved changes will apply when it reconnects."
                : screen.enabled() ? "Auto-start is on for this screen." : "Save and play enables automatic startup.");
        views.setSelectedComponent(screen != null && screen.enabled() ? live : preview);
    }

    private void choosePlaylist(TvPlaylist next) {
        if (next == null) return;
        if (next != CUSTOM && productsChanged() && JOptionPane.showConfirmDialog(this,
                "Replace the unsaved product selection?", "Deckers TV", JOptionPane.YES_NO_OPTION)
                != JOptionPane.YES_OPTION) {
            syncing = true;
            playlists.setSelectedItem(playlist);
            syncing = false;
            return;
        }
        setPlaylist(next, next == CUSTOM ? products.ids() : next.ids());
        views.setSelectedComponent(preview);
        message(next == CATALOG ? "Only approved ads in stock at this store will play."
                : next == CUSTOM ? "Products apply only to the selected screen."
                : "Update shared changes the products on every linked TV.");
    }

    private void setPlaylist(TvPlaylist next, List<Integer> ids) {
        syncing = true;
        automatic.stop();
        playlist = next;
        playlists.setSelectedItem(next);
        playlists.setToolTipText(next.name());
        products.select(ids);
        edit.removeAll();
        if (next == CATALOG) edit.addTab("Approved ads", automatic);
        else {
            edit.addTab("Products", products.browse);
            edit.addTab("Order", products.order);
        }
        appearance.setCatalog(next == CATALOG);
        edit.addTab("Appearance", appearance);
        if (next != CATALOG && !ids.isEmpty()) edit.setSelectedComponent(products.order);
        syncing = false;
        if (next == CATALOG) automatic.load(preview.format());
        else manualPreview();
        updateControls();
    }

    private void selectionChanged() {
        if (syncing || busy) return;
        manualPreview();
        views.setSelectedComponent(preview);
        updateControls();
    }

    private void manualPreview() {
        var items = products.ads();
        eligibleCount = items.size();
        preview.contents(items, appearance.value(), seconds(), products.ids().isEmpty()
                ? "Select a product to preview" : "No products in stock");
    }

    private void approved(List<TvAd> ads, String emptyText) {
        if (playlist != CATALOG || stopped) return;
        eligibleCount = ads.size();
        preview.contents(ads, appearance.value(), seconds(), emptyText);
        updateControls();
    }

    private void formatChanged(String format) {
        if (!syncing && playlist == CATALOG) automatic.load(format);
    }

    private void inspect(TvAd item) {
        if (busy || syncing) return;
        views.setSelectedComponent(preview);
        preview.select(item);
    }

    private void appearanceChanged() {
        if (syncing) return;
        views.setSelectedComponent(preview);
        styling.restart();
        updateControls();
    }

    private void applyStyle() {
        preview.appearance(appearance.value(), seconds());
    }

    private int seconds() { return (int)seconds.getValue(); }

    private boolean productsChanged() {
        List<Integer> initial = playlist == CUSTOM && screen != null ? screen.ids() : playlist.ids();
        return !initial.equals(products.ids());
    }

    private boolean screenChanged() {
        return screen != null && (!screen.label().equals(label.getText().strip())
                || screen.seconds() != seconds() || !screen.style().equals(appearance.value())
                || !Objects.equals(screen.playlistId(), playlist.id()));
    }

    private boolean discardChanges() {
        if (!editable || !loaded || !productsChanged() && !screenChanged()) return true;
        return JOptionPane.showConfirmDialog(this, "Discard the unsaved changes to this screen?",
                "Deckers TV", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION;
    }

    private void options() {
        var popup = new JPopupMenu();
        var empty = popup.add("Start an empty playlist");
        empty.addActionListener(e -> {
            if (productsChanged() && JOptionPane.showConfirmDialog(this, "Clear the unsaved product selection?",
                    "Deckers TV", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
            setPlaylist(CUSTOM, List.of());
            views.setSelectedComponent(preview);
            message("Choose products, then Save as… to name the playlist.");
        });
        if (shared()) {
            var detach = popup.add("Keep products on this screen only");
            detach.addActionListener(e -> choosePlaylist(CUSTOM));
            var rename = popup.add("Rename or update shared…");
            rename.setEnabled(update.isEnabled());
            rename.addActionListener(e -> savePlaylist(false));
            popup.addSeparator();
            long links = linkedScreens();
            var delete = popup.add(links == 0 ? "Delete unused playlist…" : "In use by " + links
                    + (links == 1 ? " screen" : " screens"));
            delete.setEnabled(links == 0);
            delete.addActionListener(e -> deletePlaylist());
        }
        popup.show(more, 0, more.getHeight());
    }

    private boolean shared() { return playlist != CUSTOM && playlist != CATALOG; }

    private long linkedScreens() {
        int count = 0;
        for (int i = 0; i < displays.getItemCount(); i++)
            if (Objects.equals(playlist.id(), displays.getItemAt(i).playlistId())) count++;
        return count;
    }

    private void deletePlaylist() {
        if (!shared() || linkedScreens() != 0) return;
        if (JOptionPane.showConfirmDialog(this, "Delete “" + playlist.name() + "” from the store library?",
                "Delete playlist", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
        var removing = playlist;
        request("Removing playlist…", () -> {
            LanApiClient.deleteTvPlaylist(removing);
            return removing;
        }, deleted -> {
            syncing = true;
            playlists.removeItem(deleted);
            setPlaylist(CUSTOM, products.ids());
            message("Removed from the library. The draft still contains your products.");
        }, "Could not delete the playlist. Check assignments and refresh.");
    }

    private void savePlaylist(boolean create) {
        String prompt = create ? "New playlist name"
                : "Update this playlist for all linked screens (" + linkedScreens() + ")?\nPlaylist name";
        String name = (String)JOptionPane.showInputDialog(this, prompt, "Deckers TV", JOptionPane.PLAIN_MESSAGE,
                null, null, create ? "" : playlist.name());
        if (name == null) return;
        if (name.isBlank() || name.strip().length() > 64) {
            message("Enter a playlist name of 1 to 64 characters.");
            return;
        }
        var selection = new TvPlaylist(create ? null : playlist.id(), name.strip(), products.ids(),
                create ? 0 : playlist.revision());
        request("Saving playlist…", () -> LanApiClient.saveTvPlaylist(selection), saved -> {
            syncing = true;
            if (!create) playlists.removeItem(playlist);
            playlist = saved;
            playlists.addItem(saved);
            playlists.setSelectedItem(saved);
            playlists.setToolTipText(saved.name());
            syncing = false;
            message(create ? "Saved. Select Assign screens or save this screen."
                    : "Shared playlist updated on all linked screens.");
        }, "Playlist not saved. Refresh and check your access.");
    }

    private boolean validTiming() {
        try {
            seconds.commitEdit();
            if (seconds() >= 3 && seconds() <= 120) return true;
        } catch (java.text.ParseException invalid) {
            // Show the same message for an invalid value and an out-of-range value.
        }
        message("Enter 3 to 120 seconds.");
        return false;
    }

    private void assignScreens() {
        if (!validTiming()) return;
        var choices = new LinkedHashMap<JCheckBox, TvScreen>();
        JPanel list = new JPanel(new GridLayout(0, 1, 0, 6));
        for (int i = 0; i < displays.getItemCount(); i++) {
            TvScreen target = displays.getItemAt(i);
            if (target.main()) continue;
            var check = new JCheckBox(target.toString() + "  ·  " + target.seconds() + "s");
            check.putClientProperty("html.disable", Boolean.TRUE);
            choices.put(check, target);
            list.add(check);
        }
        if (choices.isEmpty()) {
            message("Select a main screen individually to confirm playback.");
            return;
        }
        var scroll = new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(Math.min(720, getWidth() - 110), Math.min(300, 40 * choices.size() + 24)));
        var copy = new JCheckBox("Copy this draft’s appearance and timing (" + seconds() + "s) to checked TVs");
        Object[] prompt = {"Play “" + playlist.name() + "” on the checked screens?",
                "Unchecked screens keep their playlists. Main screens require individual confirmation.", scroll,
                copy, "Leave off to keep each TV’s saved look and timing. Screen names stay unchanged."};
        if (JOptionPane.showConfirmDialog(this, prompt, "Assign screens",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return;
        var targets = choices.entrySet().stream().filter(e -> e.getKey().isSelected())
                .map(java.util.Map.Entry::getValue).toList();
        if (targets.isEmpty()) return;
        boolean pending = !screen.label().equals(label.getText().strip()) || !copy.isSelected()
                && (!appearance.value().equals(screen.style()) || seconds() != screen.seconds());
        if (pending && JOptionPane.showConfirmDialog(this, "Discard screen edits that are outside this assignment?",
                "Assign screens", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        var assignments = targets.stream().map(t -> new TvSettings(t.id(), t.label(), List.of(),
                copy.isSelected() ? seconds() : t.seconds(), true, t.revision(), false, playlist.id(), playlist.revision(),
                copy.isSelected() ? appearance.value() : null)).toList();
        request("Assigning screens…", () -> {
            LanApiClient.assignTvPlaylist(assignments);
            return targets;
        }, saved -> {
            for (var target : saved) if (target.local()) DeckersTvPlayer.refresh(target.output());
            load(false, saved.get(0));
        }, "Could not confirm assignments. Refresh before retrying.");
    }

    private void save(boolean enabled) {
        if (!validTiming()) return;
        if (label.getText().strip().length() > 64 || products.ids().size() > DeckersTvProducts.LIMIT) {
            message("Use up to 64 characters and 200 products.");
            return;
        }
        boolean main = enabled && screen.main();
        if (main && JOptionPane.showOptionDialog(this,
                "Use the main screen of " + screen.computer() + (screen.local() ? " (this PC)" : "")
                        + " for ads?\nThis covers the till and resumes when SmartStock starts."
                        + "\nPress Esc on that computer to pause. Choose Use as till to turn off auto-start.",
                "Play on main screen", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE,
                null, new String[]{"Play ads", "Cancel"}, "Cancel") != 0) return;
        var settings = new TvSettings(screen.id(), label.getText().strip(), products.ids(), seconds(),
                enabled, screen.revision(), main, playlist.id(), playlist.revision(), appearance.value());
        request("Saving screen…", () -> {
            LanApiClient.saveTv(settings);
            return settings;
        }, saved -> {
            if (screen.local()) DeckersTvPlayer.refresh(screen.output());
            if (enabled && screen.main() && screen.local()) close.run();
            else load(false);
        }, "Save failed. Check access and refresh.");
    }

    private void onReports(List<TvScreen> screens) {
        reported = List.copyOf(screens);
        connectionCount();
        if (busy || syncing || screen == null || !loaded) return;
        // Never replace a working draft just because another register has published a change.
        var latest = reported.stream().filter(s -> s.id().equals(screen.id())).findFirst().orElse(null);
        if (latest == null || latest.revision() != screen.revision())
            message("This screen changed elsewhere. Refresh to load the latest version.");
    }

    private void connectionCount() {
        long online = reported.stream().filter(TvScreen::online).count();
        int count = Math.max(0, playlists.getItemCount() - 2);
        connections.setText("  " + online + " of " + reported.size() + " online   ·   "
                + count + (count == 1 ? " saved playlist" : " saved playlists"));
    }

    private void message(String text) {
        status.setText(text);
        status.setToolTipText(text);
    }

    private void updateDraft() {
        if (syncing) return;
        String text = views.getSelectedComponent() == live ? "Store displays" : "On this computer";
        if (editable && loaded && (productsChanged() || screenChanged())) text += "   ·   Unsaved changes";
        else if (views.getSelectedComponent() == preview) text = "Private preview   ·   Playback is unchanged";
        else text += "   ·   Player reports";
        draft.setText(text);
    }

    private void updateControls() {
        if (loaded) connectionCount();
        boolean catalog = playlist == CATALOG;
        boolean changed = shared() && productsChanged();
        boolean editAllowed = !busy && loaded && editable;
        boolean ready = editAllowed && screen != null;
        int size = products.ids().size();
        if (!catalog) {
            int orderTab = edit.indexOfComponent(products.order);
            if (orderTab >= 0) edit.setTitleAt(orderTab, "Order (" + size + ")");
        }
        summary.setText(catalog ? "Automatic rotation   ·   " + eligibleCount + " eligible in this preview"
                : changed ? "Save shared edits or save a copy."
                : size == 0 ? "Tick products to add them to the playlist."
                : eligibleCount + " ready   ·   " + (size - eligibleCount) + " skipped"
                + (appearance.value().shuffle() ? "   ·   Shuffle" : ""));
        summary.setToolTipText(summary.getText());
        products.editable(editAllowed);
        edit.setEnabled(!busy);
        if (busy && edit.getSelectedComponent() == appearance) {
            styling.stop();
            edit.setSelectedIndex(0);
        }
        playlists.setEnabled(!busy && loaded);
        saveAs.setEnabled(editAllowed && !catalog && size > 0 && size <= DeckersTvProducts.LIMIT);
        more.setEnabled(editAllowed);
        update.setVisible(shared());
        update.setEnabled(shared() && saveAs.isEnabled());
        assign.setVisible(playlist != CUSTOM);
        assign.setEnabled(ready && playlist != CUSTOM && !changed);
        reload.setEnabled(!busy);
        displays.setEnabled(!busy && loaded);
        label.setEnabled(ready);
        seconds.setEnabled(ready);
        stop.setEnabled(ready && !changed);
        play.setEnabled(ready && !changed && (catalog || size > 0));
        updateDraft();
    }

    private static final class PlaylistRenderer extends DefaultListCellRenderer {
        PlaylistRenderer() { putClientProperty("html.disable", true); }
    }

    private static final class ScreenRenderer extends DefaultListCellRenderer {
        ScreenRenderer() { putClientProperty("html.disable", true); }
        @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                boolean selected, boolean focus) {
            super.getListCellRendererComponent(list, value, index, selected, focus);
            if (value instanceof TvScreen screen) {
                String name = screen.label().isBlank() ? screen.output() : screen.label() + "  ·  " + screen.output();
                setText("  " + name + "  ·  " + screen.computer() + (screen.local() ? " (this PC)" : "")
                        + (screen.online() ? "" : "  ·  Offline"));
                setToolTipText(screen.toString());
            }
            return this;
        }
    }
}
