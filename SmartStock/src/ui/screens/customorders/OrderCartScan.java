package ui.screens.customorders;

import services.BarcodeNormalizer;
import services.CustomOrderDataService;
import services.CustomOrderDataService.*;
import services.LanApiClient;
import services.LanApiClient.CatalogProduct;
import ui.design.DeckersSwing;
import ui.design.DeckersPalette;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;

/** Resolve each completed scan in order, including repeated codes while a LAN request is outstanding. */
final class OrderCartScan extends JPanel {
    record Match(CustomItemOption item,VariantOption variant,CatalogProduct stock) {
        @Override public String toString(){
            if(stock!=null)return "Inventory · "+CustomOrderInventoryBatch.label(stock);
            return "Custom · "+item+(variant==null?"":" / "+variant);
        }

        OrderItemPicker.Choice choice(){
            var price=variant!=null&&variant.fixedPrice()!=null?variant.fixedPrice():item.fixedPrice();
            return new OrderItemPicker.Choice(item,variant,1,price);
        }
    }
    record Result(List<Match> options,boolean choose) {}
    interface Lookup { Result find(String code) throws Exception; }
    interface Add { void accept(Match match); }

    static Result lookup(String code,List<CustomItemOption> catalog)throws Exception{
        var stock=LanApiClient.lookupCatalogIdentifier(code);
        var custom=CustomOrderDataService.searchCustomItems(code);
        return resolve(stock,custom,catalog,CustomOrderDataService::listActiveVariants);
    }
    interface Sizes { List<VariantOption> get(long itemId)throws Exception; }
    static Result resolve(LanApiClient.CatalogIdentifierLookup stock,List<ItemSearchOption> custom,
                          List<CustomItemOption> catalog,Sizes loadSizes)throws Exception{
        var hits=custom.stream().filter(ItemSearchOption::exactCode).toList();
        // Old store servers do not send the exact-code flag. Confirm their suggestions explicitly.
        var found=new ArrayList<Match>();
        var inventory=CustomOrderInventoryBatchPicker.inventoryMatches(stock);
        boolean suggestions=hits.isEmpty()&&inventory.products().isEmpty()&&!custom.isEmpty();
        if(suggestions)hits=custom;
        for(var product:inventory.products())found.add(new Match(null,null,product));
        boolean choose=suggestions||(!inventory.products().isEmpty()&&!inventory.exact());
        var byId=new java.util.HashMap<Long,CustomItemOption>();
        for(var item:catalog)byId.put(item.customItemId(),item);
        if(hits.stream().anyMatch(hit->!byId.containsKey(hit.customItemId())))
            for(var item:CustomOrderDataService.listActiveItems())byId.put(item.customItemId(),item);
        var variants=new java.util.HashMap<Long,List<VariantOption>>();
        for(var hit:hits){
            var item=byId.get(hit.customItemId());
            if(item==null)throw new IllegalArgumentException("The custom catalogue changed. Refresh and scan again.");
            if(!item.hasVariants()&&hit.customVariantId()==null){
                found.add(new Match(item,null,null));
                continue;
            }
            if(!variants.containsKey(item.customItemId()))
                variants.put(item.customItemId(),loadSizes.get(item.customItemId()));
            var sizes=variants.get(item.customItemId());
            int before=found.size();
            for(var size:sizes)if(hit.customVariantId()==null||hit.customVariantId().equals(size.variantId()))
                found.add(new Match(item,size,null));
            if(found.size()==before)throw new IllegalArgumentException("No active size for "+item.name()+".");
        }
        var options=found.stream().distinct().toList();
        return new Result(options,choose||options.size()>1);
    }

    final JTextField field=new JTextField(15);
    private final JButton add=new JButton("Add");
    private final ArrayDeque<String> queue=new ArrayDeque<>();
    private final Lookup lookup;
    private final Add append;
    private int generation;

    OrderCartScan(Lookup lookup,Add append){
        super(new BorderLayout(6,0));
        this.lookup=lookup;
        this.append=append;
        setOpaque(false);
        var caption=new JLabel("Barcode / SKU");
        caption.setLabelFor(field);
        DeckersSwing.styleField(field);
        field.setToolTipText("Scan or enter a code and press Enter to add one piece");
        DeckersSwing.styleUtilityButton(add,DeckersPalette.PURPLE);
        add(caption,BorderLayout.WEST);
        add(field);
        add(add,BorderLayout.EAST);
        field.addActionListener(e->submit());
        add.addActionListener(e->submit());
        field.addHierarchyListener(e->{
            if((e.getChangeFlags()&java.awt.event.HierarchyEvent.SHOWING_CHANGED)!=0&&field.isShowing())
                SwingUtilities.invokeLater(field::requestFocusInWindow);
        });
    }

    boolean pending(){return !queue.isEmpty();}
    void reset(){
        generation++;
        queue.clear();
        field.setText("");
        add.setText("Add");
    }
    @Override public void removeNotify(){reset();super.removeNotify();}

    private void submit(){
        String code=field.getText().strip();
        field.requestFocusInWindow();
        if(BarcodeNormalizer.normalize(code).isEmpty())return;
        field.setText("");
        queue.add(code);
        if(queue.size()==1)next();
    }

    private void next(){
        String code=queue.element();
        int request=generation;
        add.setText("…");
        new SwingWorker<Result,Void>(){
            @Override protected Result doInBackground()throws Exception{return lookup.find(code);}
            @Override protected void done(){
                if(request!=generation)return;
                try{
                    var result=get();
                    var options=result.options();
                    if(options.isEmpty())throw new IllegalArgumentException("No active item found for "+code+".");
                    Match selected=options.size()==1&&!result.choose()?options.get(0):
                            (Match)JOptionPane.showInputDialog(OrderCartScan.this,"Choose the item for "+code,
                                    "Add to order",JOptionPane.QUESTION_MESSAGE,null,options.toArray(),options.get(0));
                    if(selected!=null&&request==generation)append.accept(selected);
                }catch(InterruptedException|ExecutionException|IllegalArgumentException ex){
                    Throwable reason=ex instanceof ExecutionException?ex.getCause():ex;
                    JOptionPane.showMessageDialog(OrderCartScan.this,reason.getMessage(),"Could not add "+code,JOptionPane.WARNING_MESSAGE);
                    if(field.getText().isEmpty()&&queue.size()==1){field.setText(code);field.selectAll();}
                }finally{
                    if(request==generation){
                        queue.remove();
                        if(pending())next();
                        else add.setText("Add");
                    }
                }
            }
        }.execute();
    }
}
