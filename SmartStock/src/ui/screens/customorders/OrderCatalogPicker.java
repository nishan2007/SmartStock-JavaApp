package ui.screens.customorders;

import services.CustomOrderDataService;
import services.CustomOrderDataService.CustomItemOption;
import services.CustomOrderDataService.VariantOption;
import ui.design.DeckersSwing;
import ui.helpers.ResponsiveTask;
import ui.screens.customorders.OrderItemPicker.Choice;
import utils.ImageCacheManager;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.List;
import static ui.screens.customorders.OrderPieces.clean;
import static ui.design.DeckersPalette.*;

/** The catalogue picker edits one row per set. Only positive quantities enter the cart. */
final class OrderCatalogPicker extends JPanel {
    private final List<Choice> choices;
    private final DefaultTableModel model;
    private final boolean pending;
    private final JPanel content=panel(new BorderLayout(0,16));
    private final JPanel footer=panel(new BorderLayout());
    private final JLabel total=label("",18,true);
    private final JButton confirm=button("Add to order");
    private final Map<String,Icon> photos=new HashMap<>();
    private final Map<String,List<JLabel>> loading=new HashMap<>();
    private final Map<Integer,JLabel> counts=new HashMap<>();
    private final Map<Integer,JLabel> amounts=new HashMap<>();
    private final Map<Integer,JTextArea> notes=new HashMap<>();
    private final Map<Integer,JLabel> previews=new HashMap<>();
    private CardGrid cards;
    private List<Choice> result=List.of();
    private int active;
    private boolean editing;
    private boolean confirmed;

    OrderCatalogPicker(OrderSetEdit edit,boolean pending){
        this(edit.choices,edit,pending);
        editing=true;
        confirm.setText("Save changes");
        select(0);
    }

    boolean editSets(Component parent){
        showDialog(parent,List.of());
        return confirmed;
    }

    static List<Choice> scannedItem(Component parent,Choice choice,boolean pending){
        var model=new DefaultTableModel(0,9);
        var choices=new ArrayList<Choice>();
        choices.add(choice);
        var item=choice.item();
        var variant=choice.variant();
        model.addRow(new Object[]{item.name(),variant==null?item.color():variant.effectiveColor(),
                variant==null?item.size():variant.effectiveSize(),choice.price(),1,choice.notes()});
        var picker=new OrderCatalogPicker(choices,model,pending);
        picker.select(0);
        return picker.showDialog(parent,List.of());
    }

    OrderCatalogPicker(List<Choice> choices,DefaultTableModel model,boolean pending){
        super(new BorderLayout(0,16));
        this.choices=choices;this.model=model;this.pending=pending;
        setBackground(surface());
        setBorder(new EmptyBorder(18,22,18,22));
        add(content);
        content.add(label("Search by name, SKU or barcode to choose a product.",16,false),BorderLayout.NORTH);
        var buttons=panel(new FlowLayout(FlowLayout.RIGHT,10,0));
        var cancel=button("Cancel");
        cancel.addActionListener(e->SwingUtilities.getWindowAncestor(this).dispose());
        confirm.setBackground(PURPLE);confirm.setForeground(Color.WHITE);
        confirm.setFont(confirm.getFont().deriveFont(16f));
        confirm.setPreferredSize(new Dimension(168,44));
        confirm.setEnabled(false);
        confirm.addActionListener(e->{
            try{result=OrderItemPicker.read(model,choices,false,pending,editing);confirmed=true;}
            catch(IllegalArgumentException ex){JOptionPane.showMessageDialog(this,ex.getMessage());return;}
            SwingUtilities.getWindowAncestor(this).dispose();
        });
        buttons.add(cancel);buttons.add(confirm);
        footer.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1,0,0,0,border()),new EmptyBorder(14,0,0,0)));
        footer.add(total);footer.add(buttons,BorderLayout.EAST);add(footer,BorderLayout.SOUTH);
        totals();
    }

    List<Choice> showDialog(Component parent,List<CustomItemOption> catalog){
        var dialog=new JDialog(SwingUtilities.getWindowAncestor(parent),"Custom items",Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        var orders=CustomOrders.ownerOf(parent);
        var search=new OrderProductSearch(catalog,term->CustomOrderDataService.searchCustomItems(term).stream()
                .filter(o->orders==null || orders.allowsOption(o)).toList(),(item,variantId,scan)->{
            boolean loaded=choices.stream().anyMatch(c->c.item().customItemId().equals(item.customItemId()));
            List<VariantOption> variants=loaded?List.of():item.hasVariants()?ResponsiveTask.await(this,"Loading sizes…",
                    ()->CustomOrderDataService.listActiveVariants(item.customItemId()).stream().filter(v->orders==null || orders.allowsVariant(v.variantId())).toList()):Collections.singletonList(null);
            select(OrderItemPicker.addProduct(choices,model,item,variants,variantId,scan));
        });
        if(!catalog.isEmpty())add(search,BorderLayout.NORTH);
        dialog.setContentPane(this);
        dialog.getRootPane().registerKeyboardAction(e->dialog.dispose(),KeyStroke.getKeyStroke("ESCAPE"),WHEN_IN_FOCUSED_WINDOW);
        var config=parent.getGraphicsConfiguration();
        var bounds=config.getBounds();
        var insets=Toolkit.getDefaultToolkit().getScreenInsets(config);
        int width=Math.min(1190,bounds.width-insets.left-insets.right-38);
        int height=Math.min(785,bounds.height-insets.top-insets.bottom-36);
        dialog.setMinimumSize(new Dimension(Math.min(710,width),Math.min(570,height)));
        dialog.setSize(width,height);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        return result;
    }

    private static JPanel panel(LayoutManager layout){
        var p=new JPanel(layout);p.setOpaque(false);return p;
    }
    private static JLabel label(String s,int size,boolean bold){
        var l=new JLabel(s);l.setForeground(text());
        l.setFont(new Font("Segoe UI",bold?Font.BOLD:Font.PLAIN,size));return l;
    }
    private static JButton button(String text){
        var b=new JButton(text);DeckersSwing.styleUtilityButton(b,PURPLE);
        b.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        b.setOpaque(true);
        b.setForeground(dark()?text():PURPLE);
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(sectionBorder(PURPLE),1,true),
                new EmptyBorder(9,16,9,16)));
        return b;
    }
    private static JScrollPane scroll(JComponent child){
        var s=new JScrollPane(child);s.setBorder(null);s.getViewport().setBackground(surface());
        s.getHorizontalScrollBar().setUnitIncrement(64);s.getVerticalScrollBar().setUnitIncrement(25);
        return s;
    }
    private static String money(BigDecimal amount){
        return String.format(Locale.US,"G$%,.0f",amount);
    }
    private String value(int i,int col){return Objects.toString(model.getValueAt(i,col),"").strip();}
    private String size(int i){
        String size=value(i,2);
        var v=choices.get(i).variant();
        if(v!=null&&!clean(v.effectiveSize()).isEmpty())size=clean(v.effectiveSize());
        return size.isEmpty()?value(i,0):size;
    }
    private String description(int i){
        var v=choices.get(i).variant();
        String name=v==null?"":clean(v.name());
        if(name.equalsIgnoreCase(size(i)))name="";
        String color=value(i,1);
        return name.isBlank()?color:color.isBlank()?name:name+" · "+color;
    }
    private boolean sameVariant(int i,int j){
        return Objects.equals(choices.get(i).item().customItemId(),choices.get(j).item().customItemId())
                &&Objects.equals(choices.get(i).variant(),choices.get(j).variant())
                && (choices.get(i).variant()!=null || value(i,2).equals(value(j,2)) && value(i,1).equals(value(j,1)));
    }

    void select(int row){
        active=row;
        previews.clear();counts.clear();amounts.clear();notes.clear();content.removeAll();
        var item=choices.get(row).item();
        var head=panel(new BorderLayout(12,10));
        var title=panel(new BorderLayout(12,0));
        title.add(label(item.name(),21,true));
        var products=new LinkedHashMap<Long,Integer>();
        var tiles=panel(new GridLayout(1,0,12,0));
        var members=new ArrayList<Integer>();
        int selected=0;
        for(int i=0;i<choices.size();i++){
            var id=choices.get(i).item().customItemId();
            products.putIfAbsent(id,i);
            if(!Objects.equals(id,item.customItemId()))continue;
            if(sameVariant(i,row))members.add(i);
            if(i>0&&sameVariant(i,i-1))continue;
            if(sameVariant(i,row))selected=tiles.getComponentCount();
            tiles.add(tile(i,sameVariant(i,row)));
        }
        if(products.size()>1){
            var combo=new JComboBox<String>();
            for(int i:products.values())combo.addItem(value(i,0));
            combo.setSelectedIndex(new ArrayList<>(products.keySet()).indexOf(item.customItemId()));
            combo.addActionListener(e->select(new ArrayList<>(products.values()).get(combo.getSelectedIndex())));
            title.add(combo,BorderLayout.EAST);
        }
        head.add(title,BorderLayout.NORTH);
        var strip=scroll(tiles);
        strip.setPreferredSize(new Dimension(1,getHeight()>0&&getHeight()<705?110:148));
        strip.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
        head.add(strip);content.add(head,BorderLayout.NORTH);
        var current=(JComponent)tiles.getComponent(selected);
        SwingUtilities.invokeLater(()->tiles.scrollRectToVisible(current.getBounds()));
        var body=panel(new BorderLayout(0,12));
        var bar=panel(new BorderLayout(12,0));
        var another=button("Add another set");
        another.setIcon(OrdersIcons.icon("plus",PURPLE,17));
        another.addActionListener(e->{
            int last=members.get(members.size()-1);
            OrderItemPicker.addSet(choices,model,last,false);
            if(value(last,4).equals("0"))model.setValueAt(1,last+1,4);
            select(last+1);
            var field=notes.get(last+1);
            var card=(JComponent)cards.getComponent(cards.getComponentCount()-1);
            SwingUtilities.invokeLater(()->{
                field.requestFocusInWindow();
                card.scrollRectToVisible(new Rectangle(card.getSize()));
            });
        });
        bar.add(label(description(row).isBlank()?size(row):description(row),18,true));
        bar.add(another,BorderLayout.EAST);body.add(bar,BorderLayout.NORTH);
        cards=new CardGrid("AREA".equals(item.pricingType())?430:310);
        for(int i:members)cards.add(card(i,cards.getComponentCount()+1,members.size()));
        body.add(scroll(cards));content.add(body);
        totals();revalidate();repaint();
    }

    private JButton tile(int row,boolean selected){
        var b=new JButton();
        b.setLayout(new BorderLayout(10,0));
        b.setPreferredSize(new Dimension(258,126));
        b.setUI(new javax.swing.plaf.basic.BasicButtonUI());
        b.setBackground(selected?tileFill(PURPLE):surface());
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(selected?PURPLE:border(),selected?2:1,true),
                new EmptyBorder(10,11,10,11)));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        var pic=new JLabel(OrdersIcons.icon("file",muted(),32),SwingConstants.CENTER);
        pic.setPreferredSize(new Dimension(74,90));b.add(pic,BorderLayout.WEST);
        var c=choices.get(row);
        String fallback=billbookArt(c);
        photo(pic,photoReference(c),fallback);
        var info=panel(new GridLayout(3,1,0,0));
        String title=size(row),subtitle=description(row);
        int split=title.indexOf(" (");
        if(!fallback.isEmpty()){
            if(split>0&&title.endsWith(")")){
                subtitle=title.substring(split+2,title.length()-1).toLowerCase(Locale.ROOT).replace("3per","3 per");
                title=title.substring(0,split);
            }else if(subtitle.equalsIgnoreCase("CARBONLESS BILLBOOK"))subtitle="Carbonless billbook";
            title=title.replaceAll("(?<=\\d)[xX](?=\\d)"," × ");
        }
        var name=label(title,16,true);
        if(selected){name.setIcon(OrdersIcons.icon("check",PURPLE,15));name.setHorizontalTextPosition(SwingConstants.LEFT);}
        info.add(name);
        var detail=label(subtitle,14,false);detail.setForeground(muted());info.add(detail);
        var amount=label("",14,true);counts.put(row,amount);info.add(amount);
        b.add(info);
        String tooltip=value(row,2)+" "+value(row,1);
        b.setToolTipText(tooltip);b.getAccessibleContext().setAccessibleName(tooltip);
        b.addActionListener(e->{
            if(!editing&&value(row,4).equals("0"))model.setValueAt(1,row,4);
            select(row);
        });
        return b;
    }

    static String photoReference(Choice choice){
        String ref=choice.variant()==null?"":clean(choice.variant().imageUrl());
        if(!ref.isEmpty())return ref;
        String art=billbookArt(choice);
        return art.isEmpty()||art.equals("billbook")?clean(choice.item().imageUrl()):"";
    }

    static String billbookArt(Choice choice){
        if(!clean(choice.item().name()).replace(" ","").equalsIgnoreCase("BILLBOOK"))return "";
        var v=choice.variant();
        String spec=v==null?"":(v.effectiveSize()+" "+v.name()).replace(" ","").toUpperCase(Locale.ROOT);
        for(int n:new int[]{3,4,6})if(spec.matches(".*(?<![0-9])"+n+"PERSHEET.*"))return n+"-per-sheet";
        return spec.replace('×','X').contains("5.5X8.5")?"half-letter":"billbook";
    }

    private void photo(JLabel pic,String ref,String fallback){
        if(ref.isEmpty()&&fallback.isEmpty())return;
        String key=ref+"|"+fallback;
        if(photos.containsKey(key)){pic.setIcon(photos.get(key));return;}
        var waiting=loading.computeIfAbsent(key,k->new ArrayList<>());
        waiting.add(pic);
        if(waiting.size()>1)return;
        new SwingWorker<Icon,Void>(){
            protected Icon doInBackground()throws Exception{
                var im=ref.isEmpty()?null:ImageCacheManager.loadImage(ref);
                if(im==null&&!fallback.isEmpty())im=javax.imageio.ImageIO.read(getClass().getResource("/Images/billbooks/"+fallback+".png"));
                if(im==null)return null;
                double scale=Math.min(74d/im.getWidth(),88d/im.getHeight());
                return new ImageIcon(im.getScaledInstance(Math.max(1,(int)(im.getWidth()*scale)),Math.max(1,(int)(im.getHeight()*scale)),Image.SCALE_SMOOTH));
            }
            protected void done(){
                loading.remove(key);
                try{var icon=get();if(icon!=null){photos.put(key,icon);waiting.forEach(l->l.setIcon(icon));}}
                catch(Exception ignored){/* Keep the document icon for an unreadable image. */}
            }
        }.execute();
    }

    private JPanel card(int row,int number,int count){
        var card=panel(new BorderLayout(0,10));
        card.setBorder(BorderFactory.createLineBorder(border(),1,true));
        var head=panel(new BorderLayout());
        head.setBorder(new EmptyBorder(8,14,8,14));head.setOpaque(true);head.setBackground(tileFill(PURPLE));
        head.add(label("Set "+number,18,true));
        if(count>1 || editing && choices.get(row).quantity()>0){
            var remove=button("Remove");remove.setBorder(new EmptyBorder(3,10,3,10));
            remove.addActionListener(e->{
                if(!value(row,5).isEmpty()&&JOptionPane.showConfirmDialog(this,"Remove set "+number+" and its notes?",
                        "Remove set",JOptionPane.OK_CANCEL_OPTION)!=JOptionPane.OK_OPTION)return;
                if(count==1){
                    model.setValueAt(0,row,4);
                    model.setValueAt("",row,5);
                    select(row);
                }else{
                    choices.remove(row);model.removeRow(row);select(row-number+1);
                }
            });
            head.add(remove,BorderLayout.EAST);
        }
        card.add(head,BorderLayout.NORTH);
        var center=panel(new BorderLayout(0,12));center.setBorder(new EmptyBorder(0,14,0,14));
        var fields=panel(new BorderLayout(8,0));
        var item=panel(new GridLayout(3,1));
        item.add(label("Item / variation",13,false));item.add(label(size(row),16,true));
        var sub=label(description(row),13,false);sub.setToolTipText(description(row));item.add(sub);
        fields.add(item);
        var controls=panel(new FlowLayout(FlowLayout.RIGHT,12,0));
        var quantity=panel(new BorderLayout(0,6));
        var qty=new JTextField(value(row,4),4);DeckersSwing.styleField(qty);qty.setHorizontalAlignment(JTextField.CENTER);
        var stepper=panel(new BorderLayout());
        var minus=button("−");var plus=button("+");
        for(var b:List.of(minus,plus)){
            b.setBorder(BorderFactory.createLineBorder(border()));b.setPreferredSize(new Dimension(32,36));
            b.addActionListener(e->{
                try{int n=Integer.parseInt(qty.getText().strip());qty.setText(""+Math.max(0,Math.min(10000,n+(b==plus?1:-1))));}
                catch(NumberFormatException ex){qty.requestFocusInWindow();qty.selectAll();}
            });
        }
        stepper.add(minus,BorderLayout.WEST);stepper.add(qty);stepper.add(plus,BorderLayout.EAST);
        var caption=label("Qty",13,false);caption.setLabelFor(qty);quantity.add(caption,BorderLayout.NORTH);
        quantity.add(stepper);controls.add(quantity);bind(qty,row,4);
        var product=choices.get(row).item();
        boolean byArea="AREA".equals(product.pricingType());
        var price=panel(new BorderLayout(0,6));
        price.add(label(byArea?"Per "+product.areaPriceUnit():"Price each",13,false),BorderLayout.NORTH);
        var fixed=choices.get(row).price();
        if(fixed==null){
            var input=new JTextField(value(row,3),6);DeckersSwing.styleField(input);bind(input,row,3);
            input.getAccessibleContext().setAccessibleName("Price each");price.add(input);
        }else price.add(label(byArea?"G$"+fixed.stripTrailingZeros().toPlainString():money(fixed),15,true));
        price.setPreferredSize(new Dimension(100,60));controls.add(price);
        fields.add(controls,BorderLayout.EAST);center.add(fields,BorderLayout.NORTH);
        var entry=panel(new BorderLayout(0,6));
        var area=new JTextArea(Objects.toString(model.getValueAt(row,5),""),3,16);area.setLineWrap(true);area.setWrapStyleWord(true);
        area.setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS,
                KeyboardFocusManager.getCurrentKeyboardFocusManager().getDefaultFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS));
        area.setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS,
                KeyboardFocusManager.getCurrentKeyboardFocusManager().getDefaultFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS));
        area.setFont(new Font("Segoe UI",Font.PLAIN,16));area.setBackground(fieldBackground());area.setForeground(text());
        area.setMargin(new Insets(7,9,7,9));notes.put(row,area);bind(area,row,5);
        var title=label("Description / notes",14,false);title.setLabelFor(area);
        var pane=new JScrollPane(area);pane.setBorder(BorderFactory.createLineBorder(border(),1,true));
        entry.add(title,BorderLayout.NORTH);entry.add(pane);
        if(byArea){
            var design=panel(new BorderLayout(0,8));
            var inputs=panel(new GridLayout(1,3,10,0));
            for(int col=6;col<=7;col++){
                var field=new JTextField(value(row,col));DeckersSwing.styleField(field);bind(field,row,col);
                inputs.add(labeled((col==6?"Width":"Length")+" ("+product.dimensionUnit()+")",field));
            }
            var orientation=new JComboBox<>(new String[]{"Select orientation","Portrait","Landscape"});
            if(!value(row,8).isBlank())orientation.setSelectedItem(value(row,8));
            orientation.addActionListener(e->{model.setValueAt(orientation.getSelectedItem(),row,8);totals();});
            inputs.add(labeled("Orientation",orientation));
            design.add(inputs);
            var preview=label("",14,false);previews.put(row,preview);
            design.add(preview,BorderLayout.SOUTH);
            var stack=panel(new BorderLayout(0,10));stack.add(design,BorderLayout.NORTH);stack.add(entry);
            center.add(stack);
        }else center.add(entry);
        card.add(center);
        var subtotal=panel(new BorderLayout());subtotal.setOpaque(true);subtotal.setBackground(background());
        subtotal.setBorder(new EmptyBorder(10,14,10,14));
        subtotal.add(label("Subtotal",15,false));
        var amount=label("",17,true);amounts.put(row,amount);subtotal.add(amount,BorderLayout.EAST);
        card.add(subtotal,BorderLayout.SOUTH);
        return card;
    }

    private static JPanel labeled(String caption,JComponent field){
        var group=panel(new BorderLayout(0,6));
        var title=label(caption,13,false);title.setLabelFor(field);
        group.add(title,BorderLayout.NORTH);group.add(field);
        return group;
    }

    private void bind(JTextComponent field,int row,int col){
        field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener(){
            private void update(){
                model.setValueAt(field.getText(),row,col);
                if(col!=5)totals();
            }
            public void insertUpdate(javax.swing.event.DocumentEvent e){update();}
            public void removeUpdate(javax.swing.event.DocumentEvent e){update();}
            public void changedUpdate(javax.swing.event.DocumentEvent e){update();}
        });
    }

    private void totals(){
        long pieces=0;BigDecimal sum=BigDecimal.ZERO;
        boolean valid=true;
        JLabel tile=null;
        int tileQty=0;
        for(int i=0;i<choices.size();i++){
            if(counts.containsKey(i)){tile=counts.get(i);tileQty=0;}
            if(!Objects.equals(choices.get(i).item().customItemId(),choices.get(active).item().customItemId()))tile=null;
            var amount=amounts.get(i);
            try{
                int n=Integer.parseInt(value(i,4));
                if(n<0||n>10000)throw new NumberFormatException();
                pieces+=n;tileQty+=n;
                var price=value(i,3).isEmpty()&&(pending||n==0)?BigDecimal.ZERO:new BigDecimal(value(i,3));
                if(price.signum()<0)throw new NumberFormatException();
                var item=choices.get(i).item();
                boolean byArea="AREA".equals(item.pricingType());
                if(tile!=null){
                    var fixed=choices.get(i).price();
                    String rate=fixed==null?"Custom price":byArea?"G$"+fixed.stripTrailingZeros().toPlainString()+" / "+item.areaPriceUnit():money(fixed);
                    tile.setText(rate+(tileQty>0?"  × "+tileQty:byArea?"":" each"));
                }
                var preview=previews.get(i);
                if(preview!=null)preview.setText(" ");
                if(byArea&&n>0){
                    var design=OrderItemPicker.Design.read(model,i,item);
                    price=utils.CurrencyFormatter.normalize(design.base(price));
                    if(preview!=null)preview.setText("Charged area: "+design.charged(item)+(pending?"":"  ·  "+money(price)+" each"));
                }
                var subtotal=price.multiply(BigDecimal.valueOf(n));sum=sum.add(subtotal);
                if(amount!=null)amount.setText(pending?"Pending":money(subtotal));
            }catch(IllegalArgumentException e){
                valid=false;if(amount!=null)amount.setText("Check entry");
                if(previews.containsKey(i))previews.get(i).setText(e instanceof NumberFormatException?"Check quantity and rate.":e.getMessage());
            }
        }
        total.setText(valid?pieces+(pieces==1?" piece":" pieces")+"    |    "+(pending?"Price pending":money(sum)):"Check item details");
        confirm.setEnabled(valid&&(editing||pieces>0));
    }

    private static final class CardGrid extends JPanel implements Scrollable{
        private final int height;
        CardGrid(int height){super(null);this.height=height;setOpaque(false);}
        private int columns(){return getWidth()>=920?2:1;}
        @Override public void doLayout(){
            int cols=columns(),width=(getWidth()-16*(cols-1))/cols;
            for(int i=0;i<getComponentCount();i++)getComponent(i).setBounds((i%cols)*(width+16),i/cols*(height+16),width,height);
        }
        @Override public Dimension getPreferredSize(){return new Dimension(450,(height+16)*((getComponentCount()+columns()-1)/columns())-16);}
        public Dimension getPreferredScrollableViewportSize(){return getPreferredSize();}
        public int getScrollableUnitIncrement(Rectangle r,int direction,int sign){return 24;}
        public int getScrollableBlockIncrement(Rectangle r,int direction,int sign){return height+16;}
        public boolean getScrollableTracksViewportWidth(){return true;}
        public boolean getScrollableTracksViewportHeight(){return false;}
    }
}
