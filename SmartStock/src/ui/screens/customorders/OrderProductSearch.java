package ui.screens.customorders;

import services.BarcodeNormalizer;
import services.CustomOrderDataService.CustomItemOption;
import services.CustomOrderDataService.ItemSearchOption;
import ui.design.DeckersSwing;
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

    final JTextField query=new JTextField();
    final DefaultListModel<ItemSearchOption> results=new DefaultListModel<>();
    private final JList<ItemSearchOption> items=new JList<>(results);
    private final JButton add=new JButton("Add selected products");
    private final JLabel status=new JLabel();
    private final Map<Long,CustomItemOption> catalog=new LinkedHashMap<>();
    private final Lookup lookup;
    private final Add append;
    private final javax.swing.Timer delay=new javax.swing.Timer(220,e->search(false));
    private int generation;

    OrderProductSearch(List<CustomItemOption> products,Lookup lookup,Add append){
        super(new BorderLayout());
        this.lookup=lookup;
        this.append=append;
        for(var product:products)if(product.customItemId()!=null)catalog.put(product.customItemId(),product);
        items.setVisibleRowCount(5);
        DeckersSwing.styleField(query);
        var caption=new JLabel("Search by name, SKU or barcode · Scan or press Enter");
        caption.setLabelFor(query);
        add(OrderWorkspaceLayout.stack(caption,query,new JScrollPane(items),add,status));
        delay.setRepeats(false);
        query.getDocument().addDocumentListener(new DocumentListener(){
            public void insertUpdate(DocumentEvent e){changed();}
            public void removeUpdate(DocumentEvent e){changed();}
            public void changedUpdate(DocumentEvent e){changed();}
            private void changed(){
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
        status.setText("Ctrl or Shift to select multiple products. Enter quantities below. Zero skips a size.");
    }

    private void search(boolean enter){
        delay.stop();
        String term=query.getText().strip();
        if(term.isEmpty())return;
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
                    if(enter&&matches.size()==1)choose(matches,true);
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
        // Older servers do not mark exact matches. Retain local SKU matching and full name browsing.
        String key=BarcodeNormalizer.normalize(term);
        var local=new ArrayList<ItemSearchOption>();
        var sku=new ArrayList<ItemSearchOption>();
        for(var item:catalog){
            var option=new ItemSearchOption(item.customItemId(),null,item.toString());
            if(!key.isEmpty()&&key.equals(BarcodeNormalizer.normalize(item.sku())))sku.add(option);
            if(item.toString().toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT)))local.add(option);
        }
        if(!sku.isEmpty())return sku;
        if(local.isEmpty())return remote;
        var parents=new HashSet<Long>();
        local.forEach(i->parents.add(i.customItemId()));
        for(var match:remote)if(!parents.contains(match.customItemId()))local.add(match);
        return local;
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
            status.setText("Check quantities below. Scan again to increase a quantity, or enter sizes for a product.");
        }catch(Exception e){
            status.setText(Objects.toString(e.getMessage(),"Could not add this item."));
            query.selectAll();
        }
        query.requestFocusInWindow();
    }
}
