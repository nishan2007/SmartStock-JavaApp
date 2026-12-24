package ui.screens.customorders;

import services.CustomOrderDataService.OrderLineRequest;
import services.CustomOrderDataService.PrintAddonRequest;
import ui.screens.customorders.CustomOrders.CartLine;
import utils.CurrencyFormatter;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** The UI groups rows. Pricing, files and print instructions always belong to physical pieces. */
final class OrderPieces {
    private OrderPieces() {}

    record Identity(String id, List<String> prints) {
        static Identity create(OrderLineRequest request, CustomOrderShirtText.Saved saved) {
            // Older holds predate assignment IDs. Reconstruct shared templates, keeping duplicate occurrences distinct.
            var templates=saved==null?addons(request):saved.sharedAddons();
            var ids=new ArrayList<String>();
            var counts=new HashMap<PrintAddonRequest,Integer>();
            for(var a:templates) {
                String key=a.toString()+"#"+counts.merge(a,1,Integer::sum);
                ids.add(UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString());
            }
            return new Identity(UUID.randomUUID().toString(),List.copyOf(ids));
        }
    }

    record Product(String source,Long catalogId,String name,String color) {
        String label(){
            return color.isBlank()||name.toLowerCase(Locale.ROOT).contains(color.toLowerCase(Locale.ROOT))
                    ? name : color+" "+name;
        }
    }
    record Variation(Product product,Long variantId,Integer inventoryId,String size,String variant,
                     BigDecimal base,String details,String notes) {
        String label(){
            String type=!size.isBlank()?size:variant;
            if(notes.isBlank())return type.isBlank()?"Standard":type;
            return (type.isBlank()?"":type+" — ")+notes.replace("\n"," / ");
        }
    }
    static Variation variation(CartLine line) {
        var r=line.request();
        String source=r.quickPick()!=null?"Quick pick":r.customerItem()!=null?"Customer":
                r.inventoryProductId()!=null?"Inventory":r.customItemId()!=null?"Custom":"Manual";
        Product p=new Product(source,r.customItemId(),Objects.toString(r.itemName(),""),clean(r.itemColor()));
        String size=clean(r.itemSize());
        if("AREA".equals(r.pricingType())&&r.widthValue()!=null&&r.lengthValue()!=null){
            String label=r.widthValue()+" × "+r.lengthValue()+" "+clean(r.dimensionUnit())+" · "+CustomOrders.designOrientation(r.customizationDetails());
            size=size.isBlank()?label:size+" · "+label;
        }
        return new Variation(p,r.customVariantId(),r.inventoryProductId(),size,clean(r.variantName()),
                r.baseItemPrice(),r.customizationDetails(),clean(r.orderInstructions()));
    }
    static Map<Product,Map<Variation,List<CartLine>>> group(List<CartLine> lines){
        Map<Product,Map<Variation,List<CartLine>>> result=new LinkedHashMap<>();
        for(var line:lines){
            var v=variation(line);
            result.computeIfAbsent(v.product(),k->new LinkedHashMap<>()).computeIfAbsent(v,k->new ArrayList<>()).add(line);
        }
        return result;
    }
    /** Number within the same variation, just as in the expanded cart. */
    static Map<CartLine,String> reviewPositions(List<CartLine> lines){
        var positions=new LinkedHashMap<CartLine,String>();
        for(var product:group(lines).values())for(var variation:product.values()){
            if(variation.size()<2 || !editable(variation.get(0)))continue;
            var rows=new LinkedHashMap<CartLine,StringJoiner>();
            for(int i=0;i<variation.size();i++)
                rows.computeIfAbsent(variation.get(i).displayKey(),k->new StringJoiner(", ")).add("#"+(i+1));
            if(rows.size()>1)rows.forEach((key,numbers)->positions.put(key,numbers.toString()));
        }
        return positions;
    }
    static String clean(String s){return Objects.toString(s,"").strip();}
    static List<CartLine> withNotes(List<CartLine> lines,Set<String> ids,String notes){
        String description=clean(notes);
        return lines.stream().map(line->{
            if(!ids.contains(line.identity().id()))return line;
            var r=line.request();
            var updated=new OrderLineRequest(r.customItemId(),r.customVariantId(),r.itemName(),r.variantName(),
                    r.pricingType(),r.unitPrice(),r.customizationDetails(),description,r.widthValue(),r.lengthValue(),
                    r.dimensionUnit(),r.areaValue(),r.areaUnit(),r.areaPrice(),r.baseItemPrice(),r.printMaterialId(),
                    r.printMaterialName(),r.printSizePresetId(),r.printSizeName(),r.printCharge(),r.printLineCount(),
                    r.originalLineTotal(),r.lineDiscountPercent(),r.lineDiscountAmount(),r.lineDiscountByUserId(),
                    r.lineDiscountByName(),r.lineDiscountReason(),r.minimumDepositPercent(),r.originalBasePrice(),
                    r.priceOverridePrice(),r.priceOverrideReason(),r.priceOverrideByUserId(),r.priceOverrideByName(),
                    r.printAddons(),r.lineDiscountApprovalToken(),r.priceOverrideApprovalToken(),r.itemSize(),
                    r.itemColor(),r.customerItem(),r.inventoryProductId(),r.quickPick());
            return new CartLine(updated,line.pendingFiles(),line.item(),line.variant(),line.setId(),line.personalization(),line.identity());
        }).toList();
    }
    static List<PrintAddonRequest> addons(OrderLineRequest r){return r.printAddons()==null?List.of():r.printAddons();}
    static int quantity(CartLine l){return l.request().quickPick()==null?1:l.request().quickPick().quantity();}
    static boolean editable(CartLine l){return l.request().quickPick()==null;}
    static List<PrintAddonRequest> templates(CartLine l){
        return l.personalization()==null?addons(l.request()):l.personalization().sharedAddons();
    }
    static String text(CartLine l,int i){return l.personalization()==null?"":l.personalization().texts().get(i);}

    static CartLine edited(CartLine before,CartLine after){
        var originals=new ArrayList<>(templates(before));
        var ids=new ArrayList<>(before.identity().prints());
        var updated=new ArrayList<String>();
        for(var template:templates(after)){
            int index=originals.indexOf(template);
            if(index<0)updated.add(UUID.randomUUID().toString());
            else{
                originals.remove(index);
                updated.add(ids.remove(index));
            }
        }
        return new CartLine(after.request(),after.pendingFiles(),after.item(),after.variant(),after.setId(),
                after.personalization(),new Identity(before.identity().id(),List.copyOf(updated)));
    }

    record Assignment(String id, PrintAddonRequest template, List<CartLine> lines) {}
    static Collection<Assignment> assignments(List<CartLine> lines){
        Map<String,Assignment> result=new LinkedHashMap<>();
        for(var line:lines) if(editable(line)){
            for(int i=0;i<line.identity().prints().size();i++){
                String id=line.identity().prints().get(i);
                var template=templates(line).get(i);
                result.computeIfAbsent(id,k->new Assignment(k,template,new ArrayList<>())).lines().add(line);
            }
        }
        return result.values();
    }

    /** Build the entire replacement first so a bad price or entry cannot partially change the cart. */
    static List<CartLine> assign(List<CartLine> lines,Set<String> targets,String printId,
                                 PrintAddonRequest print,Map<String,String> names) {
        if(print!=null && (print.printCharge()==null || print.printCharge().signum()<0 || print.printLineCount()<1))
            throw new IllegalArgumentException("Check the print charge and number of lines.");
        var result=new ArrayList<CartLine>();
        for(var line:lines){
            String id=line.identity().id();
            int previous=line.identity().prints().indexOf(printId);
            boolean apply=print!=null && targets.contains(id);
            if(!editable(line)||(!apply&&previous<0)){result.add(line);continue;}
            var keys=new ArrayList<>(line.identity().prints());
            var shared=new ArrayList<>(templates(line));
            var texts=new ArrayList<String>();
            for(int i=0;i<shared.size();i++)texts.add(text(line,i));
            if(previous>=0){keys.remove(previous);shared.remove(previous);texts.remove(previous);}
            if(apply){
                int index=previous<0?keys.size():previous;
                keys.add(index,printId);
                shared.add(index,print);
                texts.add(index,clean(names.get(id)));
            }
            result.add(rebuild(line,new Identity(id,List.copyOf(keys)),shared,texts));
        }
        return result;
    }

    static CartLine another(List<CartLine> variation){
        CartLine source=variation.get(0);
        if(!editable(source))throw new IllegalArgumentException("Change quick pick quantities in Quick Picks.");
        var keys=new ArrayList<String>();
        var shared=new ArrayList<PrintAddonRequest>();
        for(int i=0;i<source.identity().prints().size();i++){
            String id=source.identity().prints().get(i);
            if(variation.stream().allMatch(l->l.identity().prints().contains(id))){
                keys.add(id);
                shared.add(templates(source).get(i));
            }
        }
        return rebuild(source,new Identity(UUID.randomUUID().toString(),List.copyOf(keys)),shared,
                Collections.nCopies(keys.size(),""));
    }

    private static CartLine rebuild(CartLine line,Identity identity,List<PrintAddonRequest> shared,List<String> texts){
        return rebuild(line,identity,shared,texts,null);
    }

    static CartLine resizeDesign(CartLine line,OrderItemPicker.Choice choice){
        var texts=line.personalization()==null?List.<String>of():line.personalization().texts();
        return rebuild(line,line.identity(),templates(line),texts,choice);
    }

    private static CartLine rebuild(CartLine line,Identity identity,List<PrintAddonRequest> shared,List<String> texts,
                                    OrderItemPicker.Choice choice){
        var r=line.request();
        var design=choice==null?null:choice.design();
        var prints=List.copyOf(shared);
        var charge=CustomOrderInventoryBatch.addOnCharge(prints);
        BigDecimal base=r.baseItemPrice()!=null?r.baseItemPrice():
                Objects.requireNonNullElse(r.originalLineTotal(),r.unitPrice()).subtract(Objects.requireNonNullElse(r.printCharge(),BigDecimal.ZERO));
        if(design!=null)base=design.base(choice.price());
        var original=base.add(charge);
        var discount=CustomOrderCustomerItems.discount(original,Objects.requireNonNullElse(r.lineDiscountPercent(),BigDecimal.ZERO));
        var amount=CurrencyFormatter.normalize(original.subtract(discount).max(BigDecimal.ZERO));
        var request=new OrderLineRequest(r.customItemId(),r.customVariantId(),r.itemName(),r.variantName(),r.pricingType(),
                amount,design==null?r.customizationDetails():design.details(line.item()),choice==null?r.orderInstructions():choice.notes(),
                design==null?r.widthValue():design.width(),design==null?r.lengthValue():design.length(),r.dimensionUnit(),
                design==null?r.areaValue():design.area(),r.areaUnit(),choice==null?r.areaPrice():choice.price(),base,null,null,null,null,charge,
                prints.stream().mapToInt(PrintAddonRequest::printLineCount).sum(),original,r.lineDiscountPercent(),discount,
                r.lineDiscountByUserId(),r.lineDiscountByName(),r.lineDiscountReason(),r.minimumDepositPercent(),
                r.originalBasePrice(),r.priceOverridePrice(),r.priceOverrideReason(),r.priceOverrideByUserId(),
                r.priceOverrideByName(),prints,r.lineDiscountApprovalToken(),r.priceOverrideApprovalToken(),
                r.itemSize(),r.itemColor(),r.customerItem(),r.inventoryProductId());
        CustomOrderShirtText.Saved saved=null;
        if(texts.stream().anyMatch(t->!t.isBlank())){
            var slot=new CustomOrderShirtText.Slot(identity.id(),r.itemSize(),1);
            var applied=CustomOrderShirtText.apply(request,slot,texts.stream().map(t->Map.of(identity.id(),t)).toList());
            request=applied.request();
            saved=applied.saved();
        }
        return new CartLine(request,new ArrayList<>(line.pendingFiles()),line.item(),line.variant(),line.setId(),saved,identity);
    }
}
