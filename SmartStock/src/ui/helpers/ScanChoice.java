package ui.helpers;

import services.BarcodeNormalizer;
import services.LanApiClient;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.function.Function;

/** An explicit choice, even if only one owner of an old label is currently eligible. */
public final class ScanChoice {
    private ScanChoice() {}

    public record Row(String name, String color, String size, String sku, Object price, Object stock, String image) {
        public static Row product(LanApiClient.CatalogProduct p) {
            return new Row((p.productId()<0 ? "Custom · " : "Product · ") + p.name() + (p.variant()==null ? "" : " / " + p.variant().label()),
                    p.color(),p.size(),p.sku(),utils.CurrencyFormatter.format(p.price()),p.quantityOnHand(),p.imageUrl());
        }
        @Override public String toString() {
            return java.util.stream.Stream.of(name,color,size,sku,price==null?null:"Price "+price,
                    stock==null?null:"Stock "+stock).filter(s->s!=null && !s.isBlank())
                    .collect(java.util.stream.Collectors.joining("   ·   "));
        }
    }

    public static services.CustomOrderDataService.ItemSearchOption custom(Component owner,String code,
            List<services.CustomOrderDataService.ItemSearchOption> matches) {
        var exact = matches.stream().filter(services.CustomOrderDataService.ItemSearchOption::exactCode).toList();
        if (!exact.isEmpty()) matches = exact;
        if (matches.size()==1 && !BarcodeNormalizer.reusedLabel(code)) return matches.get(0);
        return select(owner,code,matches,m->new Row(m.label(),null,null,null,null,null,m.imageUrl()));
    }

    public static <T> T select(Component owner,String code,List<T> options,Function<T,Row> describe) {
        if (options.isEmpty()) return null;
        var rows = options.stream().map(describe).toArray(Row[]::new);
        var list = new JList<>(rows);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setVisibleRowCount(Math.min(9,rows.length));
        list.setFixedCellHeight(44);
        list.putClientProperty("html.disable",Boolean.TRUE);
        var renderer = new DefaultListCellRenderer();
        renderer.putClientProperty("html.disable",Boolean.TRUE);
        list.setCellRenderer(renderer);
        var confirm = new JButton("Select item");
        DeckersSwing.styleUtilityButton(confirm,DeckersPalette.PURPLE);
        confirm.setEnabled(false);
        list.addListSelectionListener(e->confirm.setEnabled(list.getSelectedIndex()>=0));
        var cancel = new JButton("Cancel");
        var dialog = new JDialog(SwingUtilities.getWindowAncestor(owner),"Choose item for "+code,
                Dialog.ModalityType.APPLICATION_MODAL);
        var panel = new JPanel(new BorderLayout(8,10));
        panel.setBorder(BorderFactory.createEmptyBorder(14,14,14,14));
        panel.add(new JLabel(BarcodeNormalizer.reusedLabel(code)
                ? "This code was reused. Check the item before selecting. Only available choices are shown."
                : "Select the correct item. Hover over a row to preview its photo."),BorderLayout.NORTH);
        panel.add(new JScrollPane(list));
        var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(cancel);
        actions.add(confirm);
        panel.add(actions,BorderLayout.SOUTH);
        dialog.setContentPane(panel);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        int[] choice = {-1};
        confirm.addActionListener(e->{choice[0]=list.getSelectedIndex();dialog.dispose();});
        cancel.addActionListener(e->dialog.dispose());
        panel.registerKeyboardAction(e->dialog.dispose(),KeyStroke.getKeyStroke("ESCAPE"),JComponent.WHEN_IN_FOCUSED_WINDOW);
        var cleanup = TableImageHoverPreview.install(list,row->new TableImageHoverPreview.Picture(row.image(),row.name()));
        try {
            dialog.pack();
            dialog.setSize(Math.min(Math.max(680,dialog.getWidth()),owner.getGraphicsConfiguration().getBounds().width-40),dialog.getHeight());
            dialog.setLocationRelativeTo(owner);
            dialog.setVisible(true);
            return choice[0]<0 ? null : options.get(choice[0]);
        } finally {
            cleanup.run();
            dialog.dispose();
        }
    }
}
