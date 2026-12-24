package ui.screens.customorders;

import ui.helpers.ScanChoice;

import services.BarcodeNormalizer;
import services.CustomOrderDataService.CustomItemOption;
import services.CustomOrderDataService.ItemSearchOption;
import ui.design.DeckersSwing;
import ui.design.DeckersPalette;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.concurrent.ExecutionException;

/** Browse the local product list and resolve scanner codes against the store's active catalogue. */
final class OrderProductSearch extends JPanel {
    interface Lookup { List<ItemSearchOption> find(String term) throws Exception; }
    interface Add { void accept(CustomItemOption item,Long variant,boolean scan) throws Exception; }

    final JTextField query=new JTextField(){
        @Override protected void paintComponent(Graphics g){
            super.paintComponent(g);
            if(getText().isEmpty()){
                g.setColor(DeckersPalette.muted());
                var fm=g.getFontMetrics();
                g.drawString("Name, brand, color, size, SKU or barcode",getInsets().left+2,
                        (getHeight()-fm.getHeight())/2+fm.getAscent());
            }
        }
    };
    final DefaultListModel<ItemSearchOption> results=new DefaultListModel<>();
    private final JList<ItemSearchOption> items=new JList<>(results);
    private final JButton add=new JButton("Add selected products");
    private final JButton browseButton=new JButton("Hide list");
    private final JPanel matchesPanel=new JPanel(new BorderLayout(0,6));
    private final JLabel status=new JLabel();
    private final Map<Long,CustomItemOption> catalog=new LinkedHashMap<>();
    private final Lookup lookup;
    private final Add append;
    private final javax.swing.Timer delay=new javax.swing.Timer(220,e->search(false));
    private int generation;

    OrderProductSearch(List<CustomItemOption> products,Lookup lookup,Add append){
        super(new BorderLayout(0,8));
        setOpaque(false);
        this.lookup=lookup;
        this.append=append;
        for(var product:products)if(product.customItemId()!=null)catalog.put(product.customItemId(),product);
        items.setVisibleRowCount(4);
        items.setFixedCellHeight(29);
        items.setFont(new Font("Segoe UI",Font.PLAIN,15));
        items.setBackground(DeckersPalette.surface());
        items.setForeground(DeckersPalette.text());
        items.setSelectionBackground(DeckersPalette.tilePressed(DeckersPalette.PURPLE));
        items.setSelectionForeground(DeckersPalette.text());
        DeckersSwing.styleField(query);
        var caption=DeckersSwing.totalLabel("Custom items",true);
        caption.setIcon(OrdersIcons.icon("file",DeckersPalette.PURPLE,23));
        caption.setIconTextGap(10);
        caption.setLabelFor(query);
        query.setToolTipText("Name, brand, color, size, SKU or barcode");
        query.getAccessibleContext().setAccessibleName(query.getToolTipText());
        var top=new JPanel(new BorderLayout(16,0));top.setOpaque(false);
        top.add(caption,BorderLayout.WEST);top.add(query);
        DeckersSwing.styleUtilityButton(browseButton,DeckersPalette.PURPLE);
        browseButton.addActionListener(e->showMatches(!matchesPanel.isVisible()));
        top.add(browseButton,BorderLayout.EAST);
        add(top,BorderLayout.NORTH);
        var list=new JScrollPane(items);
        list.setBorder(BorderFactory.createLineBorder(DeckersPalette.border()));
        matchesPanel.setOpaque(false);
        matchesPanel.add(list);
        var actions=new JPanel(new BorderLayout(8,0));actions.setOpaque(false);
        status.setForeground(DeckersPalette.muted());
        DeckersSwing.styleUtilityButton(add,DeckersPalette.PURPLE);
        actions.add(status);actions.add(add,BorderLayout.EAST);
        matchesPanel.add(actions,BorderLayout.SOUTH);
        add(matchesPanel);
        delay.setRepeats(false);
        query.getDocument().addDocumentListener(new DocumentListener(){
            public void insertUpdate(DocumentEvent e){changed();}
            public void removeUpdate(DocumentEvent e){changed();}
            public void changedUpdate(DocumentEvent e){changed();}
            private void changed(){
                showMatches(true);
                generation++;
                delay.stop();
                results.clear();
                add.setEnabled(false);
                if(query.getText().isBlank())browse();
                else {status.setText("Searching…");delay.restart();}
            }
        });
        query.addActionListener(e->search(true));
        add.addActionListener(e->choose(items.getSelectedValuesList(),false));
        items.addMouseListener(new java.awt.event.MouseAdapter(){
            @Override public void mouseClicked(java.awt.event.MouseEvent e){
                if(e.getClickCount()==2&&items.locationToIndex(e.getPoint())>=0)add.doClick();
            }
        });
        browse();
    }

    private void showMatches(boolean visible){
        matchesPanel.setVisible(visible);
        browseButton.setText(visible?"Hide list":"Browse");
        revalidate();repaint();
    }

    @Override public void addNotify(){
        super.addNotify();
        SwingUtilities.invokeLater(()->query.requestFocusInWindow());
    }
    @Override public void removeNotify(){
        generation++;
        delay.stop();
        super.removeNotify();
    }

    private void browse(){
        results.clear();
        for(var item:catalog.values())results.addElement(new ItemSearchOption(item.customItemId(),null,item.toString()));
        add.setEnabled(!results.isEmpty());
        status.setText("Double-click to add. Use Ctrl or Shift to select several products.");
    }

    private void search(boolean enter){
        delay.stop();
        String term=query.getText().strip();
        if(term.isEmpty())return;
        showMatches(true);
        int request=++generation;
        status.setText("Searching…");
        add.setEnabled(false);
        new SwingWorker<List<ItemSearchOption>,Void>(){
            protected List<ItemSearchOption> doInBackground() throws Exception{return lookup.find(term);}
            protected void done(){
                if(request!=generation)return;
                try{
                    var matches=matches(catalog.values(),term,get());
                    results.clear();
                    matches.forEach(results::addElement);
                    add.setEnabled(!matches.isEmpty());
                    if(matches.size()==1)items.setSelectedIndex(0);
                    status.setText(matches.isEmpty()?"No custom item found. Check the code or try Inventory.":
                            matches.size()==1?"Press Enter to add this result.":"Select the matching products or sizes.");
                    if(enter && !matches.isEmpty() && (services.BarcodeNormalizer.reusedLabel(term)
                            || (matches.size()>1 && matches.stream().anyMatch(ItemSearchOption::exactCode)))) {
                        var selected=ScanChoice.select(OrderProductSearch.this,term,matches,
                                m->new ScanChoice.Row(m.label(),null,null,null,null,null,m.imageUrl()));
                        if(selected!=null && request==generation) choose(List.of(selected),true);
                    } else if(enter&&matches.size()==1)choose(matches,true);
                    else if(enter)query.selectAll();
                }catch(InterruptedException|ExecutionException failure){
                    status.setText("Cannot search the store catalogue. Press Enter to retry.");
                    query.selectAll();
                }
            }
        }.execute();
    }

    static List<ItemSearchOption> matches(Collection<CustomItemOption> catalog,String term,List<ItemSearchOption> remote){
        var exact=remote.stream().filter(ItemSearchOption::exactCode).toList();
        if(!exact.isEmpty())return exact;
        // Preserve variant IDs and brand labels. A local parent must never replace a server match.
        if(!remote.isEmpty())return remote;
        String key=BarcodeNormalizer.normalize(term);
        if(key.isEmpty())return List.of();
        return catalog.stream().filter(item->key.equals(BarcodeNormalizer.normalize(item.sku())))
                .map(item->new ItemSearchOption(item.customItemId(),null,item.toString())).toList();
    }

    private void choose(List<ItemSearchOption> options,boolean scan){
        if(options.isEmpty())return;
        try{
            for(var option:options){
                var item=catalog.get(option.customItemId());
                if(item==null)throw new IllegalArgumentException("Refresh the catalogue to load this item.");
                append.accept(item,option.customVariantId(),scan);
            }
            query.setText("");
            showMatches(false);
        }catch(Exception e){
            showMatches(true);
            status.setText(Objects.toString(e.getMessage(),"Could not add this item."));
            query.selectAll();
        }
        query.requestFocusInWindow();
    }
}
