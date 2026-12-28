package ui.screens.customorders;

import ui.helpers.ScanChoice;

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
            if(stock!=null)return stockLabel(stock);
            return "Custom · "+item+(variant==null?"":" / "+variant);
        }

        ScanChoice.Row row() {
            if(stock!=null)return ScanChoice.Row.product(stock);
            if(variant==null)return new ScanChoice.Row("Custom · "+item.name(),item.color(),item.size(),item.sku(),
                    item.fixedPrice()==null?item.areaPrice():item.fixedPrice(),null,item.imageUrl());
            return new ScanChoice.Row("Custom · "+item.name()+" / "+variant.name(),variant.effectiveColor(),
                    variant.effectiveSize(),variant.sku(),variant.fixedPrice()==null?item.fixedPrice():variant.fixedPrice(),
                    null,variant.imageUrl()==null?item.imageUrl():variant.imageUrl());
        }
        OrderItemPicker.Choice choice(){
            var price=variant!=null&&variant.fixedPrice()!=null?variant.fixedPrice():
                    "AREA".equals(item.pricingType())?item.areaPrice():item.fixedPrice();
            return new OrderItemPicker.Choice(item,variant,1,price);
        }
    }
    record Result(List<Match> options,boolean choose,List<ItemSearchOption> suggestions) {
        Result(List<Match> options,boolean choose){this(options,choose,List.of());}
    }
    private record Request(String text,ItemSearchOption selected) {}
    private static String stockLabel(CatalogProduct product){
        return CustomOrderInventoryBatch.typeLabel(product.productType())+" · "+CustomOrderInventoryBatch.label(product)
                +(product.brandName()==null||product.brandName().isBlank()?"":" · "+product.brandName());
    }

    static List<ItemSearchOption> suggestions(String term,List<ItemSearchOption> custom,List<CatalogProduct> stock){
        var regular=stock.stream().filter(CustomOrderInventoryBatch::supported)
                .filter(p->p.searchableText()==null || services.CustomCatalogSearch.wordsMatch(p.searchableText(),term))
                .limit(20).toList();
        var rows=new ArrayList<ItemSearchOption>();
        // Interleave so both catalogues are visible without scrolling.
        for(int i=0;i<Math.max(custom.size(),regular.size());i++){
            if(i<custom.size()){
                var hit=custom.get(i);
                rows.add(new ItemSearchOption(hit.customItemId(),hit.customVariantId(),"Custom · "+hit.label(),
                        hit.imageUrl(),hit.exactCode()));
            }
            if(i<regular.size()){
                var p=regular.get(i);
                rows.add(new ItemSearchOption(null,null,stockLabel(p),p.imageUrl(),false,p));
            }
        }
        return rows;
    }

    static Result selected(ItemSearchOption option,List<CustomItemOption> catalog)throws Exception{
        if(option.stock()!=null)return new Result(List.of(new Match(null,null,option.stock())),false);
        var hit=new ItemSearchOption(option.customItemId(),option.customVariantId(),option.label(),option.imageUrl(),true);
        return resolve(new LanApiClient.CatalogIdentifierLookup("NONE","",List.of()),
                List.of(hit),catalog,CustomOrderDataService::listActiveVariants);
    }
    interface Lookup { Result find(String code) throws Exception; }
    interface Add { void accept(Match match); }

    static Result lookup(String code,List<CustomItemOption> catalog)throws Exception{
        var stock=LanApiClient.lookupCatalogIdentifier(code);
        var custom=CustomOrderDataService.searchCustomItems(code);
        if(CustomOrderInventoryBatchPicker.inventoryMatches(stock).products().isEmpty()
                && custom.stream().noneMatch(ItemSearchOption::exactCode)){
            return new Result(List.of(),true,suggestions(code,custom,LanApiClient.searchCatalog(services.CustomCatalogSearch.inventoryQuery(code))));
        }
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
        boolean choose=hits.size()>1||BarcodeNormalizer.reusedLabel(stock.normalizedIdentifier())||suggestions||(!inventory.products().isEmpty()&&!inventory.exact());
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
            if(found.size()==before && hits.size()==1 && inventory.products().isEmpty())throw new IllegalArgumentException("No active size for "+item.name()+".");
        }
        var options=found.stream().distinct().toList();
        return new Result(options,choose||options.size()>1);
    }

    final JTextField field=new JTextField(15);
    private final JButton add=new JButton("Add");
    private final ArrayDeque<Request> queue=new ArrayDeque<>();
    private final CustomOrderItemSearch search;
    private final java.util.function.Supplier<List<CustomItemOption>> catalog;
    private final Lookup lookup;
    private final Add append;
    private int generation;

    OrderCartScan(Lookup lookup,Add append,java.util.function.Supplier<List<CustomItemOption>> catalog){
        super(new BorderLayout(6,0));
        this.lookup=lookup;
        this.catalog=catalog;
        this.append=append;
        setOpaque(false);
        var caption=new JLabel("Search / Scan");
        caption.setLabelFor(field);
        DeckersSwing.styleField(field);
        field.setToolTipText("Search inventory and custom items by name, brand, color or size. Scan a barcode or SKU and press Enter.");
        DeckersSwing.styleUtilityButton(add,DeckersPalette.PURPLE);
        add(caption,BorderLayout.WEST);
        add(field);
        add(add,BorderLayout.EAST);
        search=new CustomOrderItemSearch(field,this::submit,()->submit(null),
                term->suggestions(term,CustomOrderDataService.searchCustomItems(term),LanApiClient.searchCatalog(services.CustomCatalogSearch.inventoryQuery(term))),true);
        add.addActionListener(e->search.lookup());
        field.addHierarchyListener(e->{
            if((e.getChangeFlags()&java.awt.event.HierarchyEvent.SHOWING_CHANGED)!=0&&field.isShowing())
                SwingUtilities.invokeLater(field::requestFocusInWindow);
        });
    }

    boolean pending(){return !queue.isEmpty();}
    void reset(){
        generation++;
        queue.clear();
        search.dismiss();
        field.setText("");
        add.setText("Add");
    }
    @Override public void removeNotify(){reset();super.removeNotify();}

    private void submit(ItemSearchOption selected){
        String code=field.getText().strip();
        field.requestFocusInWindow();
        if(BarcodeNormalizer.normalize(code).isEmpty())return;
        field.setText("");
        queue.add(new Request(code,selected));
        if(queue.size()==1)next();
    }

    private void next(){
        var entry=queue.element();
        String code=entry.text();
        int request=generation;
        add.setText("…");
        new SwingWorker<Result,Void>(){
            @Override protected Result doInBackground()throws Exception{return entry.selected()==null?lookup.find(code):selected(entry.selected(),catalog.get());}
            @Override protected void done(){
                if(request!=generation)return;
                ItemSearchOption choice=null;
                try{
                    var result=get();
                    var owner=CustomOrders.ownerOf(OrderCartScan.this);
                    if(owner!=null) result=new Result(result.options().stream().filter(m->m.stock()!=null
                            ?owner.allowsProduct(m.stock().productId())
                            :owner.allowsOption(new ItemSearchOption(m.item().customItemId(),m.variant()==null?null:m.variant().variantId(),"")))
                            .toList(),result.choose(),result.suggestions().stream().filter(owner::allowsOption).toList());
                    if(!result.suggestions().isEmpty()){
                        var choices=result.suggestions();
                        choice=(ItemSearchOption)JOptionPane.showInputDialog(OrderCartScan.this,
                                "Choose the item for "+code,"Add to order",JOptionPane.QUESTION_MESSAGE,
                                null,choices.toArray(),choices.get(0));
                        return;
                    }
                    var options=result.options();
                    if(options.isEmpty())throw new IllegalArgumentException("No active item found for "+code+".");
                    Match selected=options.size()==1&&!result.choose()?options.get(0):
                            ScanChoice.select(OrderCartScan.this,code,options,Match::row);
                    if(selected!=null&&request==generation)append.accept(selected);
                }catch(InterruptedException|ExecutionException|IllegalArgumentException ex){
                    Throwable reason=ex instanceof ExecutionException?ex.getCause():ex;
                    JOptionPane.showMessageDialog(OrderCartScan.this,reason.getMessage(),"Could not add "+code,JOptionPane.WARNING_MESSAGE);
                    if(field.getText().isEmpty()&&queue.size()==1){field.setText(code);field.selectAll();}
                }finally{
                    if(request==generation){
                        queue.remove();
                        if(choice!=null)queue.addFirst(new Request(code,choice));
                        if(pending())next();
                        else add.setText("Add");
                    }
                }
            }
        }.execute();
    }
}
