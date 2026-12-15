package ui.screens.customorders;

import services.CustomOrderDataService;
import services.CustomOrderDataService.*;
import ui.design.DeckersSwing;
import ui.helpers.ResponsiveTask;
import ui.screens.customorders.CustomOrders.CartLine;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.*;

final class OrderItemPicker {
    private OrderItemPicker(){}
    record Choice(CustomItemOption item,VariantOption variant,int quantity,BigDecimal price) {
        void append(List<CartLine> result){
            String size=variant==null?item.size():variant.effectiveSize();
            String color=variant==null?item.color():variant.effectiveColor();
            BigDecimal zero=BigDecimal.ZERO;
            String details=item.customItemId()==null?"Manual entry | Color: "+OrderPieces.clean(color)+" | Size: "+OrderPieces.clean(size):"";
            var request=new OrderLineRequest(item.customItemId(),variant==null?null:variant.variantId(),item.name(),
                    variant==null?null:variant.name(),item.pricingType(),utils.CurrencyFormatter.normalize(price),details,"",
                    null,null,item.dimensionUnit(),null,item.areaPriceUnit(),price,price,null,null,null,null,
                    zero,0,price,zero,zero,null,null,null,zero,price,null,null,null,null,List.of(),null,null,size,color,null,null);
            for(int n=0;n<quantity;n++)result.add(new CartLine(request,new ArrayList<>(),item,variant));
        }
    }

    static List<Choice> show(Component parent,List<CustomItemOption> catalog,boolean manual,boolean pending){
        var choices=new ArrayList<Choice>();
        var model=new DefaultTableModel(new String[]{"Product","Color","Size / variation","Price each","Qty"},0){
            @Override public boolean isCellEditable(int row,int col){
                return manual||col==4||(col==3 && choices.get(row).price()==null);
            }
        };
        JTable table=new JTable(model);
        DeckersSwing.styleTable(table);
        table.setSurrendersFocusOnKeystroke(true);
        table.putClientProperty("terminateEditOnFocusLost",true);
        table.getColumnModel().getColumn(0).setPreferredWidth(220);
        table.getColumnModel().getColumn(4).setPreferredWidth(55);
        JPanel panel=new JPanel(new BorderLayout(8,8));
        var scroll=new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(720,manual?220:320));
        panel.add(scroll);
        if (manual){
            Runnable add=()->model.addRow(new Object[]{"","","","",1});
            add.run();
            var bar=new JPanel(new FlowLayout(FlowLayout.LEADING));
            JButton plus=new JButton("Add row"),duplicate=new JButton("Duplicate"),remove=new JButton("Remove");
            plus.addActionListener(e->add.run());
            duplicate.addActionListener(e->{
                if(table.isEditing())table.getCellEditor().stopCellEditing();
                int i=table.getSelectedRow();
                if(i>=0)model.addRow(model.getDataVector().get(i).toArray());
            });
            remove.addActionListener(e->{
                if(table.isEditing())table.getCellEditor().stopCellEditing();
                int i=table.getSelectedRow();
                if(i>=0)model.removeRow(i);
            });
            bar.add(plus);bar.add(duplicate);bar.add(remove);panel.add(bar,BorderLayout.SOUTH);
        }else{
            var search=new OrderProductSearch(catalog,CustomOrderDataService::searchCustomItems,(item,variantId,scan)->{
                if(table.isEditing()&&!table.getCellEditor().stopCellEditing())return;
                if("AREA".equals(item.pricingType()))
                    throw new IllegalArgumentException("Use Item details for dimensions and area pricing: "+item.name());
                boolean loaded=choices.stream().anyMatch(c->c.item().customItemId().equals(item.customItemId()));
                List<VariantOption> variants=loaded?List.of():item.hasVariants()?ResponsiveTask.await(panel,"Loading sizes…",
                        ()->CustomOrderDataService.listActiveVariants(item.customItemId())):Collections.singletonList(null);
                int row=addProduct(choices,model,item,variants,variantId,scan);
                table.setRowSelectionInterval(row,row);
                table.scrollRectToVisible(table.getCellRect(row,4,true));
            });
            panel.add(search,BorderLayout.NORTH);
        }
        while(JOptionPane.showConfirmDialog(parent,panel,manual?"Manual items":"Custom items",JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION){
            if(table.isEditing())table.getCellEditor().stopCellEditing();
            try{
                var result=new ArrayList<Choice>();
                for(int i=0;i<model.getRowCount();i++){
                    int n=Integer.parseInt(value(model,i,4));
                    if(!manual&&n==0)continue;
                    if(n<1||n>10000)throw new IllegalArgumentException("Enter 1 to 10,000 pieces on row "+(i+1));
                    String name=value(model,i,0);
                    if(name.isBlank()||name.length()>200)throw new IllegalArgumentException("Enter a product name of up to 200 characters.");
                    String raw=value(model,i,3);
                    var price=raw.isEmpty()&&pending?BigDecimal.ZERO:new BigDecimal(raw);
                    if(price.signum()<0||manual&&price.stripTrailingZeros().scale()>0)throw new IllegalArgumentException("Check the price on row "+(i+1));
                    var item=manual?new CustomItemOption(null,name,value(model,i,2),value(model,i,1),null,
                            "SERVICE","FIXED",null,false,null,null,null,null,null):choices.get(i).item();
                    result.add(new Choice(item,manual?null:choices.get(i).variant(),n,price));
                }
                if(result.isEmpty())throw new IllegalArgumentException("Add products and enter at least one quantity.");
                return result;
            }catch(NumberFormatException ex){JOptionPane.showMessageDialog(panel,"Enter valid prices and whole quantities.");}
            catch(IllegalArgumentException ex){JOptionPane.showMessageDialog(panel,ex.getMessage());}
        }
        return List.of();
    }
    static int addProduct(List<Choice> choices,DefaultTableModel model,CustomItemOption item,
                          List<VariantOption> variants,Long variantId,boolean scan){
        int first=-1,target=-1,count=0;
        for(int i=0;i<choices.size();i++){
            var choice=choices.get(i);
            if(!item.customItemId().equals(choice.item().customItemId()))continue;
            if(first<0)first=i;
            count++;
            if(choice.variant()!=null&&choice.variant().variantId().equals(variantId))target=i;
        }
        if(first<0){
            if(variants.isEmpty())throw new IllegalArgumentException("No active variations for "+item.name());
            if(variantId!=null&&variants.stream().noneMatch(v->v!=null&&variantId.equals(v.variantId())))
                throw new IllegalArgumentException("This variation is unavailable. Refresh the catalogue.");
            first=choices.size();
            count=variants.size();
            for(var variant:variants){
                if(variant!=null&&variant.variantId().equals(variantId))target=choices.size();
                var price=variant!=null&&variant.fixedPrice()!=null?variant.fixedPrice():item.fixedPrice();
                String label=variant==null?item.size():variant.effectiveSize();
                if(variant!=null&&!OrderPieces.clean(variant.name()).isEmpty()&&!variant.name().equalsIgnoreCase(label))
                    label=OrderPieces.clean(label)+" "+variant.name();
                choices.add(new Choice(item,variant,0,price));
                model.addRow(new Object[]{item.name(),variant==null?item.color():variant.effectiveColor(),
                        label,price==null?"":price.toPlainString(),0});
            }
        }
        if(variantId!=null&&target<0)throw new IllegalArgumentException("This variation is unavailable. Refresh the catalogue.");
        if(target<0&&count==1)target=first;
        if(target<0)return first; // A parent code cannot tell us which size the customer wants.
        int current;
        try{current=Integer.parseInt(value(model,target,4));}
        catch(NumberFormatException e){throw new IllegalArgumentException("Check the quantity on row "+(target+1));}
        if(current<0||current>10000||(scan&&current==10000))throw new IllegalArgumentException("Check the quantity on row "+(target+1));
        model.setValueAt(scan?current+1:Math.max(1,current),target,4);
        return target;
    }
    private static String value(DefaultTableModel model,int i,int j){return Objects.toString(model.getValueAt(i,j),"").strip();}
}
