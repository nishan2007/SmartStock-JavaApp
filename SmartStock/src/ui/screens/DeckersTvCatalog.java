package ui.screens;

import services.LanApiClient;
import services.LanApiClient.TvAd;
import ui.design.DeckersSwing;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static ui.design.DeckersPalette.*;
import static ui.screens.DeckersTvUi.*;

/** Reads the same eligible set as the player, including when simulating another orientation. */
final class DeckersTvCatalog extends JPanel {
    private final JLabel count = DeckersSwing.metaLabel("");
    private final JList<TvAd> list = new JList<>();
    private final BiConsumer<List<TvAd>, String> result;
    private SwingWorker<List<TvAd>, Void> request;
    private String format;

    DeckersTvCatalog(Consumer<TvAd> preview, BiConsumer<List<TvAd>, String> result) {
        super(new BorderLayout(7, 9));
        this.result = result;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(10, 8, 6, 8));
        var header = bar();
        header.add(count);
        var refresh = icon(Control.REFRESH, "Recheck eligible ads");
        refresh.addActionListener(e -> load(format));
        header.add(refresh, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);
        list.setFixedCellHeight(34);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setBackground(surface());
        list.setForeground(text());
        list.setSelectionBackground(tilePressed(PURPLE));
        list.setSelectionForeground(text());
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                var ad = (TvAd)value;
                putClientProperty("html.disable", true);
                return super.getListCellRendererComponent(list, "   " + (index+1) + "    " + ad.name()
                        + (ad.size() == null || ad.size().isBlank() ? "" : "  ·  " + ad.size()), index, selected, focus);
            }
        });
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && list.getSelectedValue() != null) preview.accept(list.getSelectedValue());
        });
        add(scroll(list));
        var help = row(new GridLayout(0, 1, 0, 4));
        help.add(hint("Only approved artwork for in-stock products plays."));
        help.add(hint("Each TV uses its own format. Restocks join automatically."));
        add(help, BorderLayout.SOUTH);
    }

    void stop() {
        if (request != null) request.cancel(false);
        request = null;
    }

    void load(String requestedFormat) {
        stop();
        format = requestedFormat;
        String name = switch (format) {
            case "ad_square" -> "square";
            case "ad_story" -> "story";
            case "ad_portrait" -> "portrait";
            default -> "landscape";
        };
        count.setText("Checking " + name + " artwork…");
        list.setListData(new TvAd[0]);
        result.accept(List.of(), count.getText());
        request = new SwingWorker<>() {
            @Override protected List<TvAd> doInBackground() throws Exception {
                return LanApiClient.tvCatalogPreview(requestedFormat);
            }
            @Override protected void done() {
                if (isCancelled() || request != this) return;
                request = null;
                try {
                    var ads = get();
                    count.setText(ads.size() + " approved " + name + (ads.size() == 1 ? " ad" : " ads"));
                    list.setListData(ads.toArray(TvAd[]::new));
                    result.accept(ads, "No eligible " + name + " artwork");
                } catch (Exception unavailable) {
                    count.setText("Preview unavailable. Try again.");
                    result.accept(List.of(), "Artwork preview unavailable");
                }
            }
        };
        request.execute();
    }
}
