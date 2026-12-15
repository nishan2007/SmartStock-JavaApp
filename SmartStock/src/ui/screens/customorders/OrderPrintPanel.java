package ui.screens.customorders;

import services.CustomOrderDataService;
import services.CustomOrderDataService.*;
import ui.design.DeckersPalette;
import ui.design.DeckersSwing;
import ui.screens.customorders.CustomOrders.CartLine;

import javax.swing.*;
import java.awt.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import static ui.screens.customorders.OrderPieces.*;

final class OrderPrintPanel extends JPanel {
    private final JComboBox<PrintMaterialOption> material=new JComboBox<>();
    private final JComboBox<PrintSizePresetOption> preset=new JComboBox<>();
    private final JComboBox<String> placement=new JComboBox<>();
    private final JTextField price=new JTextField("0"),color=new JTextField(),count=new JTextField("1"),manual=new JTextField();
    private final JTextArea instructions=new JTextArea(2,16);
    private final CustomOrderPrintLines wording=new CustomOrderPrintLines(c->DeckersSwing.styleField((JTextField)c));
    private final JLabel selection=new JLabel(),cost=new JLabel(),summary=new JLabel();
    private final JButton apply=new JButton(),cancel=new JButton("Cancel edit"),individual=new JButton("Names / numbers");
    private final JPanel applied=new JPanel(new BorderLayout());
    private final JPanel manualField, countField;
    private final Consumer<List<CartLine>> replace,choose;
    private final Map<String,String> names=new LinkedHashMap<>();
    private final Map<Long,List<PrintSizePresetOption>> cache=new HashMap<>();
    private final PrintMaterialOption manualOption=new PrintMaterialOption(null,"Manual add-on");
    private final PrintSizePresetOption custom=new PrintSizePresetOption(null,null,"Custom price","FIXED_PRESET",null);
    private List<CartLine> pieces=List.of(),selected=List.of();
    private boolean pending,loading,updating;
    private int generation;
    private String editing;

    OrderPrintPanel(Consumer<List<CartLine>> replace,Consumer<List<CartLine>> choose){
        super(new BorderLayout());
        this.replace=replace;this.choose=choose;
        setOpaque(false);
        for(var f:List.of(price,color,count,manual)) DeckersSwing.styleField(f);
        placement.setEditable(true);
        instructions.setLineWrap(true);instructions.setWrapStyleWord(true);
        instructions.setBackground(DeckersPalette.fieldBackground());instructions.setForeground(DeckersPalette.text());
        selection.setFont(selection.getFont().deriveFont(Font.BOLD,14f));
        selection.setForeground(DeckersPalette.text());summary.setForeground(DeckersPalette.muted());
        var scope=OrderWorkspaceLayout.stack(selection,summary);
        scope.setBorder(BorderFactory.createEmptyBorder(9,10,9,10));
        scope.setOpaque(true);scope.setBackground(DeckersPalette.tileFill(DeckersPalette.PURPLE));
        manualField=field("Material name",manual);
        countField=field("Print lines",count);
        manualField.setVisible(false);countField.setVisible(false);
        DeckersSwing.styleUtilityButton(apply,DeckersPalette.PURPLE);
        apply.setBackground(DeckersPalette.PURPLE);apply.setForeground(Color.WHITE);
        apply.setPreferredSize(new Dimension(180,36));
        applied.setOpaque(false);
        cancel.setText("Clear print fields");
        add(OrderWorkspaceLayout.section("Print add-ons",scope,
                pair(field("Material",material),field("Print size",preset)),manualField,
                pair(field("Placement",placement),field("Price each (G$)",price)),
                pair(field("Print color",color),countField),wording,
                OrderWorkspaceLayout.grow(field("Wording or instructions",new JScrollPane(instructions))),
                individual,cost,apply,cancel,OrderWorkspaceLayout.grow(applied)));
        material.addActionListener(e->{if(!updating)loadPresets(null);});
        preset.addActionListener(e->{if(!updating)updateRate();});
        count.getDocument().addDocumentListener(listener(this::updateRate));
        price.getDocument().addDocumentListener(listener(this::updateCost));
        apply.addActionListener(e->commit());
        cancel.addActionListener(e->clear());
        individual.addActionListener(e->individualText());
        refresh(List.of(),false);
    }

    private static javax.swing.event.DocumentListener listener(Runnable r){
        return new javax.swing.event.DocumentListener(){
            public void insertUpdate(javax.swing.event.DocumentEvent e){r.run();}
            public void removeUpdate(javax.swing.event.DocumentEvent e){r.run();}
            public void changedUpdate(javax.swing.event.DocumentEvent e){r.run();}
        };
    }
    private static JPanel field(String label,JComponent c){
        JPanel panel=new JPanel(new BorderLayout(0,4));panel.setOpaque(false);
        JLabel caption=new JLabel(label);
        caption.setLabelFor(c instanceof JScrollPane scroll?scroll.getViewport().getView():c);
        panel.add(caption,BorderLayout.NORTH);panel.add(c);return panel;
    }
    private static JPanel pair(Component a,Component b){
        JPanel panel=new JPanel(new GridLayout(1,2,10,0));panel.setOpaque(false);
        panel.add(a);panel.add(b);return panel;
    }
    void catalog(List<PrintMaterialOption> materials,List<String> placements,boolean manualAllowed){
        updating=true;
        material.removeAllItems();
        materials.stream().filter(m->m.printMaterialId()!=null).forEach(material::addItem);
        if(manualAllowed)material.addItem(manualOption);
        placement.removeAllItems();
        (placements.isEmpty()?List.of("Front","Back","Left Chest","Right Chest","Left Sleeve","Right Sleeve"):placements).forEach(placement::addItem);
        updating=false;
        loadPresets(null);
    }
    private void loadPresets(PrintAddonRequest previous){
        int version=++generation;
        var m=(PrintMaterialOption)material.getSelectedItem();
        manualField.setVisible(m==manualOption);
        updating=true;preset.removeAllItems();preset.addItem(custom);updating=false;
        preset.setEnabled(false);
        loading=m!=null&&m.printMaterialId()!=null;
        updateCost();
        if(!loading){renderPresets(List.of(),previous);return;}
        long id=m.printMaterialId();
        if(cache.containsKey(id)){renderPresets(cache.get(id),previous);return;}
        new SwingWorker<List<PrintSizePresetOption>,Void>(){
            protected List<PrintSizePresetOption> doInBackground() throws Exception{
                return CustomOrderDataService.listActivePrintSizePresets(id);
            }
            protected void done(){
                if(version!=generation)return;
                try{var items=get();cache.put(id,items);renderPresets(items,previous);}
                catch(Exception e){cost.setText("Could not load sizes. Reselect the material.");}
            }
        }.execute();
    }
    private void renderPresets(List<PrintSizePresetOption> items,PrintAddonRequest previous){
        loading=false;updating=true;
        items.forEach(preset::addItem);
        preset.setEnabled(material.getSelectedItem()!=manualOption);
        if(previous!=null&&previous.printSizePresetId()!=null){
            var match=items.stream().filter(p->previous.printSizePresetId().equals(p.printSizePresetId())).findFirst();
            if(match.isPresent())preset.setSelectedItem(match.get());
            else {updating=false;loading=true;apply.setEnabled(false);cost.setText("This size is unavailable. Select another material.");return;}
        }else if(previous==null&&!items.isEmpty())preset.setSelectedIndex(1);
        count.setText(previous==null?"1":String.valueOf(previous.printLineCount()));
        updating=false;
        updateRate();
        if(previous!=null){
            price.setText(previous.printCharge().toPlainString());
            var content=CustomOrderPrintLines.read(previous.printDescription());
            wording.restore(previous.printLineCount(),content.lines());
        }
        updateCost();
    }
    private void updateRate(){
        if(updating)return;
        var p=(PrintSizePresetOption)preset.getSelectedItem();
        boolean per=p!=null&&"PER_LINE".equals(p.pricingMode());
        countField.setVisible(per);
        int n=per?CustomOrderPrintLines.count(count.getText()):1;
        wording.showFields(n);
        if(p!=null&&p.fixedPrice()!=null&&n>0)price.setText(p.fixedPrice().multiply(BigDecimal.valueOf(n)).toPlainString());
        updateCost();revalidate();
    }
    void selected(List<CartLine> selected){
        this.selected=selected;
        long eligible=pieces.stream().filter(OrderPieces::editable).count();
        selection.setText(selected.size()+" of "+eligible+" eligible "+(eligible==1?"piece":"pieces")+" selected");
        String detail=describe(selected);
        summary.setText(detail.isBlank()?"Check items to apply printing":detail);
        summary.setToolTipText(detail);
        updateCost();
    }
    private String describe(List<CartLine> lines){
        return group(lines).entrySet().stream().map(entry->entry.getKey().label()+" · "+
                entry.getValue().entrySet().stream().map(v->v.getKey().label()+" × "+v.getValue().size())
                        .collect(Collectors.joining(", "))).collect(Collectors.joining("  /  "));
    }
    boolean unfinished(){
        return editing!=null || !instructions.getText().isBlank() || !names.isEmpty() ||
                !manual.getText().isBlank() || !color.getText().isBlank() || !wording.describe("").isBlank();
    }
    private void updateCost(){
        apply.setText(editing==null?"Apply to "+selected.size()+(selected.size()==1?" piece":" pieces"):"Save changes");
        apply.setEnabled(!selected.isEmpty()&&!loading&&material.getSelectedItem()!=null);
        individual.setEnabled(!selected.isEmpty());
        individual.setText(names.isEmpty()?"Names / numbers":"Names / numbers ("+names.size()+")");
        if(loading){cost.setText("Loading print sizes…");return;}
        try{
            var amount=new BigDecimal(price.getText().strip());
            cost.setText(pending?"Price pending":selected.size()+" × G$"+amount.toPlainString()+"    =    G$"+amount.multiply(BigDecimal.valueOf(selected.size())).toPlainString());
        }catch(NumberFormatException e){cost.setText("Enter the charge per piece");}
    }
    private void individualText(){
        var slots=new ArrayList<CustomOrderShirtText.Slot>();
        Map<Variation,Integer> numbers=new HashMap<>();
        Set<String> ids=targets();
        for(var l:pieces){
            var v=variation(l);
            int number=numbers.merge(v,1,Integer::sum);
            if(ids.contains(l.identity().id())) slots.add(new CustomOrderShirtText.Slot(l.identity().id(),v.product().label()+" / "+v.label(),number));
        }
        var editor=CustomOrderShirtText.editor(slots,names,"Piece");
        var scroll=new JScrollPane(editor.panel());
        scroll.setPreferredSize(new Dimension(640,Math.min(430,slots.size()*40+45)));
        if(JOptionPane.showConfirmDialog(this,scroll,"Individual names / numbers",JOptionPane.OK_CANCEL_OPTION)==JOptionPane.OK_OPTION){
            names.keySet().removeAll(ids);names.putAll(editor.values());updateCost();
        }
    }
    private Set<String> targets(){return selected.stream().map(l->l.identity().id()).collect(Collectors.toSet());}
    private void commit(){
        try{
            var m=(PrintMaterialOption)material.getSelectedItem();
            var p=(PrintSizePresetOption)preset.getSelectedItem();
            if(m==null||p==null||loading||selected.isEmpty())return;
            int n=countField.isVisible()?CustomOrderPrintLines.count(count.getText()):1;
            if(n<1||n>CustomOrderPrintLines.MAX_COUNT)throw new IllegalArgumentException("Enter 1 to 100 print lines.");
            String name=m==manualOption?manual.getText().strip():m.materialName();
            if(name.isBlank()||name.length()>200)throw new IllegalArgumentException("Enter the material name (up to 200 characters).");
            String body=instructions.getText().strip();
            if(p.printSizePresetId()==null&&body.isBlank())throw new IllegalArgumentException("Enter instructions for a custom price.");
            String location=Objects.toString(placement.getEditor().getItem(),"").strip();
            String desc=String.join(" | ",List.of(location.isEmpty()?"":"Placement: "+location,
                    color.getText().isBlank()?"":"Colour: "+color.getText().strip(),body).stream().filter(s->!s.isBlank()).toList());
            var amount=price.getText().isBlank()&&pending?BigDecimal.ZERO:new BigDecimal(price.getText().strip());
            var print=new PrintAddonRequest(m.printMaterialId(),name,p.printSizePresetId(),p.presetName(),
                    p.pricingMode(),wording.describe(desc),n,amount);
            var targets=targets();
            if(names.entrySet().stream().anyMatch(e->!e.getValue().isBlank()&&!targets.contains(e.getKey()))){
                if(JOptionPane.showConfirmDialog(this,"Discard names or numbers for unchecked pieces?",
                        "Change print selection",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
            }else if(editing!=null&&pieces.stream().anyMatch(l->l.identity().prints().contains(editing)&&!targets.contains(l.identity().id()))
                    && JOptionPane.showConfirmDialog(this,"Remove this add-on from previously assigned pieces that are now unchecked?",
                    "Change print selection",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
            var updated=assign(pieces,targets,editing==null?UUID.randomUUID().toString():editing,print,names);
            replace.accept(updated);clear();
        }catch(NumberFormatException e){JOptionPane.showMessageDialog(this,"Enter a valid price.");}
        catch(IllegalArgumentException e){JOptionPane.showMessageDialog(this,e.getMessage());}
    }
    private void edit(Assignment a){
        if(unfinished()&&JOptionPane.showConfirmDialog(this,"Discard the uncommitted print fields?",
                "Edit print add-on",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
        var t=a.template();
        var match=-1;
        for(int i=0;i<material.getItemCount();i++)if(Objects.equals(material.getItemAt(i).printMaterialId(),t.printMaterialId()))match=i;
        if(match<0){JOptionPane.showMessageDialog(this,"This material is not available.");return;}
        clear();
        editing=a.id();cancel.setText("Cancel edit");
        for(var l:a.lines()){
            String value=text(l,l.identity().prints().indexOf(a.id()));
            if(!value.isBlank())names.put(l.identity().id(),value);
        }
        choose.accept(a.lines());
        updating=true;material.setSelectedIndex(match);updating=false;
        manual.setText(t.materialName());
        String body=CustomOrderPrintLines.read(t.printDescription()).description();
        placement.setSelectedItem("");
        if(body.startsWith("Placement: ")){
            int end=body.indexOf(" | ");
            placement.setSelectedItem(body.substring(11,end<0?body.length():end));body=end<0?"":body.substring(end+3);
        }
        if(body.startsWith("Colour: ")){
            int end=body.indexOf(" | ");
            color.setText(body.substring(8,end<0?body.length():end));body=end<0?"":body.substring(end+3);
        }
        instructions.setText(body);loadPresets(t);
    }
    void clear(){
        editing=null;cancel.setText("Clear print fields");names.clear();instructions.setText("");color.setText("");
        wording.clear();count.setText("1");manual.setText("");updateCost();
    }
    void refresh(List<CartLine> pieces,boolean pending){
        this.pieces=List.copyOf(pieces);this.pending=pending;
        if(pieces.isEmpty()||editing!=null&&pieces.stream().noneMatch(l->l.identity().prints().contains(editing)))clear();
        var list=assignments(pieces);
        ArrayList<Component> cards=new ArrayList<>();
        cards.add(new JLabel("Applied add-ons ("+list.size()+")"));
        if(list.isEmpty()){
            JLabel empty=new JLabel("No print charges yet.");
            empty.setForeground(DeckersPalette.muted());
            cards.add(empty);
        }
        for(var a:list){
            var print=a.template();
            var editButton=new JButton("Edit");
            editButton.addActionListener(e->edit(a));
            var remove=new JButton("Remove");
            remove.addActionListener(e->{
                if(JOptionPane.showConfirmDialog(this,"Remove this print from "+a.lines().size()+" pieces?",
                        "Remove print",JOptionPane.OK_CANCEL_OPTION)==JOptionPane.OK_OPTION)
                    replace.accept(assign(this.pieces,Set.of(),a.id(),null,Map.of()));
            });
            var notes=new JTextArea(print.printDescription(),2,15);
            notes.setEditable(false);notes.setOpaque(false);notes.setLineWrap(true);notes.setWrapStyleWord(true);
            notes.setToolTipText(print.printDescription());
            var coverage=new JLabel(describe(a.lines()));
            coverage.setToolTipText(coverage.getText());
            coverage.setForeground(DeckersPalette.muted());
            cards.add(OrderWorkspaceLayout.stack(new JLabel(print.materialName()+" · "+print.printSizeName()+" × "+a.lines().size()+
                    (pending?"":"    G$"+print.printCharge().multiply(BigDecimal.valueOf(a.lines().size())).toPlainString())),
                    coverage,notes,pair(editButton,remove)));
        }
        applied.removeAll();applied.add(OrderWorkspaceLayout.stack(cards.toArray(Component[]::new)));
        revalidate();repaint();
    }
}
