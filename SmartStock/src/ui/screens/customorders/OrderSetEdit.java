package ui.screens.customorders;

import services.CustomOrderDataService.VariantOption;
import ui.screens.customorders.CustomOrders.CartLine;
import ui.screens.customorders.OrderItemPicker.Choice;

import javax.swing.table.DefaultTableModel;
import java.math.BigDecimal;
import java.util.*;

/** Detached picker rows. A copied card inherits its template, never its physical pieces. */
final class OrderSetEdit extends DefaultTableModel {
    static final int ORIGINAL=9;
    final List<Choice> choices=new ArrayList<>();
    private final Map<Choice,List<CartLine>> sources=new IdentityHashMap<>();
    private final List<CartLine> selected;

    OrderSetEdit(List<CartLine> selected,List<VariantOption> variants){
        super(0,10);
        this.selected=List.copyOf(selected);
        var groups=OrderPieces.group(selected).values().iterator().next();
        var byVariant=new LinkedHashMap<Long,List<List<CartLine>>>();
        for(var entry:groups.entrySet())
            byVariant.computeIfAbsent(entry.getKey().variantId(),id->new ArrayList<>()).add(entry.getValue());
        var item=selected.get(0).item();
        for(var sets:byVariant.values())for(var members:sets){
            var first=members.get(0);
            var r=first.request();
            boolean area="AREA".equals(r.pricingType());
            var rate=Objects.requireNonNullElse(area?r.areaPrice():r.baseItemPrice(),BigDecimal.ZERO);
            var choice=new Choice(first.item(),first.variant(),members.size(),rate,r.orderInstructions());
            choices.add(choice);
            sources.put(choice,members);
            addRow(new Object[]{r.itemName(),r.itemColor(),r.itemSize(),rate,members.size(),r.orderInstructions(),
                    r.widthValue(),r.lengthValue(),area?CustomOrders.designOrientation(r.customizationDetails()):null,true});
        }
        for(var v:variants)if(!byVariant.containsKey(v.variantId())){
            var rate=v.fixedPrice()!=null?v.fixedPrice():"AREA".equals(item.pricingType())?item.areaPrice():item.fixedPrice();
            choices.add(new Choice(item,v,0,rate));
            addRow(new Object[]{item.name(),v.effectiveColor(),v.effectiveSize(),rate,0,""});
        }
    }

    List<CartLine> apply(List<CartLine> cart,boolean pending){
        var values=OrderItemPicker.read(this,choices,false,pending,true).iterator();
        var retained=new HashMap<String,CartLine>();
        var additions=new ArrayList<CartLine>();
        for(int i=0;i<choices.size();i++){
            if(Integer.parseInt(getValueAt(i,4).toString().strip())==0)continue;
            var choice=values.next();
            var source=sources.get(choices.get(i));
            if(source==null){
                choice.append(additions);
                continue;
            }
            int keep=Boolean.TRUE.equals(getValueAt(i,ORIGINAL))?Math.min(source.size(),choice.quantity()):0;
            for(int n=0;n<keep;n++){
                var line=source.get(n);
                retained.put(line.identity().id(),updated(line,choice));
            }
            for(int n=keep;n<choice.quantity();n++)additions.add(updated(OrderPieces.another(source),choice));
        }
        var ids=new HashSet<String>();
        for(var line:selected)ids.add(line.identity().id());
        var result=new ArrayList<CartLine>();
        for(var line:cart){
            String id=line.identity().id();
            if(!ids.remove(id))result.add(line);
            else{
                if(retained.containsKey(id))result.add(retained.get(id));
                if(ids.isEmpty())result.addAll(additions);
            }
        }
        if(!ids.isEmpty())throw new IllegalArgumentException("Order items changed. Reopen the set.");
        return result;
    }

    private static CartLine updated(CartLine line,Choice choice){
        var r=line.request();
        var d=choice.design();
        if(d!=null && (!d.width().equals(r.widthValue()) || !d.length().equals(r.lengthValue())
                || !d.orientation().equals(CustomOrders.designOrientation(r.customizationDetails()))))
            return OrderPieces.resizeDesign(line,choice);
        if(choice.notes().equals(OrderPieces.clean(r.orderInstructions())))return line;
        return OrderPieces.withNotes(List.of(line),Set.of(line.identity().id()),choice.notes()).get(0);
    }
}
