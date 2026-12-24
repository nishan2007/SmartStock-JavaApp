package ui.screens.customorders;

import services.CustomOrderDataService.*;
import ui.design.DeckersSwing;
import ui.screens.customorders.CustomOrders.CartLine;

import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.*;

final class OrderItemPicker {
    private OrderItemPicker(){}
    record Design(BigDecimal width,BigDecimal length,String orientation,BigDecimal area) {
        static Design read(DefaultTableModel model,int row,CustomItemOption item){
            BigDecimal width=dimension(value(model,row,6)),length=dimension(value(model,row,7));
            String orientation=value(model,row,8);
            if(!List.of("Portrait","Landscape").contains(orientation))
                throw new IllegalArgumentException("Select portrait or landscape.");
            return new Design(width,length,orientation,CustomOrders.billableArea(width,length,item.maxWidth(),
                    item.dimensionUnit(),item.areaPriceUnit()));
        }
        private static BigDecimal dimension(String text){
            if(!text.matches("[0-9]*\\.?[0-9]+")||new BigDecimal(text).signum()<=0)
                throw new IllegalArgumentException("Enter positive dimensions.");
            return new BigDecimal(text);
        }
        BigDecimal base(BigDecimal rate){return area.multiply(rate).setScale(2,java.math.RoundingMode.HALF_UP);}
        String charged(CustomItemOption item){
            return CustomOrders.billingWidth(width,item.maxWidth())+" x "+length+" "+item.dimensionUnit()
                    +" = "+area.stripTrailingZeros().toPlainString()+" "+item.areaPriceUnit();
        }
        String details(CustomItemOption item){
            return "Orientation: "+orientation+" | Design: "+width+" x "+length+" "+item.dimensionUnit()
                    +" | Charged area: "+charged(item);
        }
    }
    record Choice(CustomItemOption item,VariantOption variant,int quantity,BigDecimal price,String notes,Design design) {
        Choice(CustomItemOption item,VariantOption variant,int quantity,BigDecimal price,String notes){
            this(item,variant,quantity,price,notes,null);
        }
        Choice(CustomItemOption item,VariantOption variant,int quantity,BigDecimal price){
            this(item,variant,quantity,price,"");
        }
        void append(List<CartLine> result){
            String size=variant==null?item.size():variant.effectiveSize();
            String color=variant==null?item.color():variant.effectiveColor();
            BigDecimal zero=BigDecimal.ZERO;
            String details=item.customItemId()==null?"Manual entry | Color: "+OrderPieces.clean(color)+" | Size: "+OrderPieces.clean(size):"";
            if("AREA".equals(item.pricingType())&&design==null)throw new IllegalArgumentException("Enter size and orientation.");
            BigDecimal base=design==null?price:design.base(price);
            if(design!=null)details=design.details(item);
            var request=new OrderLineRequest(item.customItemId(),variant==null?null:variant.variantId(),item.name(),
                    variant==null?null:variant.name(),item.pricingType(),utils.CurrencyFormatter.normalize(base),details,notes,
                    design==null?null:design.width(),design==null?null:design.length(),item.dimensionUnit(),
                    design==null?null:design.area(),item.areaPriceUnit(),price,base,null,null,null,null,
                    zero,0,base,zero,zero,null,null,null,zero,price,null,null,null,null,List.of(),null,null,size,color,null,null);
            for(int n=0;n<quantity;n++)result.add(new CartLine(request,new ArrayList<>(),item,variant));
        }
    }

    static List<Choice> show(Component parent,List<CustomItemOption> catalog,boolean manual,boolean pending){
        var choices=new ArrayList<Choice>();
        var model=new DefaultTableModel(new String[]{"Product","Color","Size / variation","Price each","Qty","Description / notes"},0);
        if(!manual)return new OrderCatalogPicker(choices,model,pending).showDialog(parent,catalog);
        return manualItems(parent,model,pending);
    }

    private static List<Choice> manualItems(Component parent,DefaultTableModel model,boolean pending){
        JTable table=new JTable(model);
        DeckersSwing.styleTable(table);
        table.setSurrendersFocusOnKeystroke(true);
        table.putClientProperty("terminateEditOnFocusLost",true);
        table.getColumnModel().getColumn(0).setPreferredWidth(220);
        table.getColumnModel().getColumn(3).setPreferredWidth(96);
        table.getColumnModel().getColumn(4).setPreferredWidth(55);
        table.getColumnModel().getColumn(5).setPreferredWidth(250);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JPanel panel=new JPanel(new BorderLayout(8,8));
        var scroll=new JScrollPane(table);
        scroll.setPreferredSize(new Dimension(850,220));
        panel.add(scroll);
        var bar=new JPanel(new FlowLayout(FlowLayout.LEADING));
        panel.add(bar,BorderLayout.SOUTH);
        JButton another=new JButton("Add another set");
        bar.add(another);
        another.addActionListener(e->{
            if(table.isEditing()&&!table.getCellEditor().stopCellEditing())return;
            int row=table.getSelectedRow();
            if(row<0){JOptionPane.showMessageDialog(panel,"Select an item row first.");return;}
            addSet(List.of(),model,row,true);
            table.changeSelection(row+1,5,false,false);
            if(table.editCellAt(row+1,5))table.getEditorComponent().requestFocusInWindow();
        });

        Runnable add=()->model.addRow(new Object[]{"","","","",1});
        add.run();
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
        bar.add(plus);bar.add(duplicate);bar.add(remove);
        while(JOptionPane.showConfirmDialog(parent,panel,"Manual items",JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION){
            if(table.isEditing())table.getCellEditor().stopCellEditing();
            try{return read(model,List.of(),true,pending);}
            catch(IllegalArgumentException ex){JOptionPane.showMessageDialog(panel,ex.getMessage());}
        }
        return List.of();
    }

    static List<Choice> read(DefaultTableModel model,List<Choice> choices,boolean manual,boolean pending){
        return read(model,choices,manual,pending,false);
    }
    static List<Choice> read(DefaultTableModel model,List<Choice> choices,boolean manual,boolean pending,boolean editing){
        try{
            var result=new ArrayList<Choice>();
            for(int i=0;i<model.getRowCount();i++){
                int n=Integer.parseInt(value(model,i,4));
                if(!manual&&n==0){
                    if(!editing&&!value(model,i,5).isEmpty())throw new IllegalArgumentException("Enter a quantity or clear the notes for "+value(model,i,0)+" "+value(model,i,2)+".");
                    continue;
                }
                if(n<1||n>10000)throw new IllegalArgumentException("Enter 1 to 10,000 pieces on row "+(i+1));
                String name=value(model,i,0);
                if(name.isBlank()||name.length()>200)throw new IllegalArgumentException("Enter a product name of up to 200 characters.");
                String raw=value(model,i,3);
                var price=raw.isEmpty()&&pending?BigDecimal.ZERO:new BigDecimal(raw);
                if(price.signum()<0||manual&&price.stripTrailingZeros().scale()>0)throw new IllegalArgumentException("Check the price on row "+(i+1));
                var item=manual?new CustomItemOption(null,name,value(model,i,2),value(model,i,1),null,
                        "SERVICE","FIXED",null,false,null,null,null,null,null):choices.get(i).item();
                var design="AREA".equals(item.pricingType())?Design.read(model,i,item):null;
                result.add(new Choice(item,manual?null:choices.get(i).variant(),n,price,value(model,i,5),design));
            }
            if(!editing&&result.isEmpty())throw new IllegalArgumentException("Add products and enter at least one quantity.");
            return result;
        }catch(NumberFormatException ex){throw new IllegalArgumentException("Enter valid prices and whole quantities.");}
    }
    static void addSet(List<Choice> choices,DefaultTableModel model,int row,boolean manual){
        Object[] copy=model.getDataVector().get(row).toArray();
        copy[5]="";
        if(model instanceof OrderSetEdit)copy[OrderSetEdit.ORIGINAL]=false;
        if(!manual)choices.add(row+1,choices.get(row));
        model.insertRow(row+1,copy);
    }
    static int addProduct(List<Choice> choices,DefaultTableModel model,CustomItemOption item,
                          List<VariantOption> variants,Long variantId,boolean scan){
        if("AREA".equals(item.pricingType())&&model.getColumnCount()<9)model.setColumnCount(9);
        int first=-1,target=-1;
        var variantsSeen=new HashSet<Long>();
        for(int i=0;i<choices.size();i++){
            var choice=choices.get(i);
            if(!item.customItemId().equals(choice.item().customItemId()))continue;
            if(first<0)first=i;
            Long id=choice.variant()==null?null:choice.variant().variantId();
            if(variantsSeen.add(id)&&Objects.equals(id,variantId))target=i;
        }
        if(first<0){
            if(variants.isEmpty())throw new IllegalArgumentException("No active variations for "+item.name());
            if(variantId!=null&&variants.stream().noneMatch(v->v!=null&&variantId.equals(v.variantId())))
                throw new IllegalArgumentException("This variation is unavailable. Refresh the catalogue.");
            first=choices.size();
            for(var variant:variants){
                variantsSeen.add(variant==null?null:variant.variantId());
                if(variant!=null&&variant.variantId().equals(variantId))target=choices.size();
                var price=variant!=null&&variant.fixedPrice()!=null?variant.fixedPrice():
                        "AREA".equals(item.pricingType())?item.areaPrice():item.fixedPrice();
                String label=variant==null?item.size():variant.effectiveSize();
                if(variant!=null&&!OrderPieces.clean(variant.name()).isEmpty()&&!variant.name().equalsIgnoreCase(label))
                    label=OrderPieces.clean(label)+" "+variant.name();
                choices.add(new Choice(item,variant,0,price));
                model.addRow(new Object[]{item.name(),variant==null?item.color():variant.effectiveColor(),
                        label,price==null?"":price.toPlainString(),0,""});
            }
        }
        if(variantId!=null&&target<0)throw new IllegalArgumentException("This variation is unavailable. Refresh the catalogue.");
        if(target<0&&variantsSeen.size()==1)target=first;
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
