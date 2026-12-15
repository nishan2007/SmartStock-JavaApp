package ui.screens.customorders;

import ui.design.DeckersPalette;
import ui.screens.customorders.CustomOrders.CartLine;
import utils.ImageCacheManager;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.awt.event.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import static ui.screens.customorders.OrderPieces.*;

/** Expansion is independent of print selection. No table row index is kept as a piece identity. */
final class OrderPieceTable extends JPanel {
    private record Row(int depth,Object key,String label,List<CartLine> members) {
        boolean checked(Set<String> selection){
            return members.stream().filter(OrderPieces::editable).allMatch(l->selection.contains(l.identity().id()));
        }
        boolean any(Set<String> selection){
            return members.stream().anyMatch(l->selection.contains(l.identity().id()));
        }
        boolean enabled(){return members.stream().anyMatch(OrderPieces::editable);}
        int count(){return members.stream().mapToInt(OrderPieces::quantity).sum();}
        String url(){
            for(var line:members){
                if(line.variant()!=null&&!clean(line.variant().imageUrl()).isBlank())return line.variant().imageUrl();
                if(line.item()!=null&&!clean(line.item().imageUrl()).isBlank())return line.item().imageUrl();
            }
            return "";
        }
        String status(){
            var a=addons(members.get(0).request());
            if(members.stream().anyMatch(l->!a.equals(addons(l.request()))))return "Mixed";
            if(a.isEmpty())return members.get(0).request().customerItem()!=null?"Needs print":"—";
            var first=a.get(0);
            String detail=clean(first.printDescription());
            if(detail.isEmpty())detail=first.materialName();
            return a.size()>1?a.size()+" add-ons":detail;
        }
    }
    private final List<Row> rows=new ArrayList<>();
    private List<CartLine> pieces=List.of();
    private final Set<Product> collapsed=new HashSet<>();
    private final Set<Variation> expanded=new HashSet<>();
    private final Set<String> selected=new LinkedHashSet<>();
    private final Map<String,ImageIcon> thumbs=new HashMap<>();
    private final Set<String> loading=new HashSet<>();
    private final JCheckBox selectAll=new JCheckBox("All");
    private final JComboBox<String> quick=new JComboBox<>();
    private final List<List<CartLine>> quickSets=new ArrayList<>();
    private final Consumer<List<CartLine>> changed;
    private final BiConsumer<List<CartLine>,Integer> resize;
    private boolean pending,updating;
    private final AbstractTableModel model=new AbstractTableModel(){
        final String[] names={"✓","Item / variation","Qty","Printing","Total G$"};
        public int getRowCount(){return rows.size();}
        public int getColumnCount(){return names.length;}
        public String getColumnName(int i){return names[i];}
        public Object getValueAt(int i,int j){
            Row row=rows.get(i);
            return switch(j){
                case 0 -> row.checked(selected);
                case 1 -> row.label;
                case 2 -> row.count();
                case 3 -> row.status();
                default -> pending?"Pending":String.format(Locale.US,"%,.0f",row.members.stream()
                        .map(l->l.request().unitPrice()).reduce(BigDecimal.ZERO,BigDecimal::add));
            };
        }
        public boolean isCellEditable(int i,int j){return j==2&&rows.get(i).depth==1&&rows.get(i).enabled();}
        public void setValueAt(Object value,int i,int j){
            var members=rows.get(i).members;
            Runnable change=()->{
                try{
                    int count=Integer.parseInt(value.toString().strip());
                    if(count<0)throw new NumberFormatException();
                    if(count!=members.size())resize.accept(members,count);
                }catch(NumberFormatException e){JOptionPane.showMessageDialog(OrderPieceTable.this,"Enter a non-negative whole quantity.");}
            };
            SwingUtilities.invokeLater(change);
        }
    };
    final JTable table=new JTable(model);
    OrderPieceTable(Consumer<List<CartLine>> changed,BiConsumer<List<CartLine>,Integer> resize){
        super(new BorderLayout(0,8));
        this.changed=changed;this.resize=resize;
        setOpaque(false);
        table.setRowHeight(42);
        table.setFont(new Font("Segoe UI",Font.PLAIN,14));
        table.setBackground(DeckersPalette.surface());
        table.setForeground(DeckersPalette.text());
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setShowVerticalLines(false);
        table.setGridColor(DeckersPalette.border());
        table.setFillsViewportHeight(true);
        table.putClientProperty("terminateEditOnFocusLost",true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setPreferredSize(new Dimension(1,32));
        table.setDefaultRenderer(Object.class,new Renderer());
        int[] widths={36,240,58,126,86};
        for(int i=0;i<widths.length;i++){
            var col=table.getColumnModel().getColumn(i);
            col.setPreferredWidth(widths[i]);
            if(i==0||i==2||i==4){col.setMinWidth(widths[i]);col.setMaxWidth(widths[i]);}
        }
        var scroll=new JScrollPane(table);
        scroll.setColumnHeaderView(table.getTableHeader());
        scroll.setBorder(BorderFactory.createLineBorder(DeckersPalette.border()));
        scroll.setPreferredSize(new Dimension(540,313));
        add(scroll);
        table.addMouseListener(new MouseAdapter(){
            @Override public void mouseClicked(MouseEvent e){
                int i=table.rowAtPoint(e.getPoint()),j=table.columnAtPoint(e.getPoint());
                if(i<0||j<0||e.getClickCount()!=1||!SwingUtilities.isLeftMouseButton(e))return;
                Row row=rows.get(i);
                int x=e.getX()-table.getCellRect(i,j,true).x;
                if(j==0) toggle(row);
                else if(j==1 && row.depth==0 && x>=24 && x<66)photo(row);
                else if(j==1)expand(row);
                else if(j==2 && table.editCellAt(i,j) && table.getEditorComponent() instanceof JTextField f){
                    f.requestFocusInWindow();f.selectAll();
                }
            }
        });
        bind("SPACE",this::toggle);
        bind("ENTER",this::expand);
        bind("P",this::photo);
        var tools=new JPanel(new FlowLayout(FlowLayout.LEADING,5,0));
        tools.setOpaque(false);
        selectAll.setOpaque(false);
        selectAll.addActionListener(e->choose(selectAll.isSelected()?pieces:List.of()));
        tools.add(selectAll);
        var clear=new JButton("Clear");
        clear.addActionListener(e->choose(List.of()));
        tools.add(clear);
        quick.setPreferredSize(new Dimension(145,30));
        quick.addActionListener(e->{if(!updating&&quick.getSelectedIndex()>0){
            choose(quickSets.get(quick.getSelectedIndex()-1));quick.setSelectedIndex(0);
        }});
        tools.add(quick);
        var view=new JComboBox<>(new String[]{"View rows","Collapse all","Show sizes","Show pieces"});
        view.addActionListener(e->{
            int choice=view.getSelectedIndex();
            if(choice==0)return;
            collapsed.clear();expanded.clear();
            for(var line:pieces){
                if(choice==1)collapsed.add(variation(line).product());
                if(choice==3)expanded.add(variation(line));
            }
            rebuild();view.setSelectedIndex(0);
        });
        tools.add(view);
        add(tools,BorderLayout.SOUTH);
    }
    private void bind(String key,Consumer<Row> action){
        table.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(key),key);
        table.getActionMap().put(key,new AbstractAction(){
            public void actionPerformed(ActionEvent e){
                int i=table.getSelectedRow();
                if(i>=0&&!table.isEditing())action.accept(rows.get(i));
            }
        });
    }
    List<CartLine> checked(){return pieces.stream().filter(l->selected.contains(l.identity().id())).toList();}
    List<CartLine> highlighted(){int i=table.getSelectedRow();return i<0?List.of():rows.get(i).members;}
    void editNotes(Consumer<List<CartLine>> replace){
        var members=highlighted();
        if(members.isEmpty()||members.stream().anyMatch(l->!editable(l))){
            JOptionPane.showMessageDialog(this,"Highlight an editable item, set or piece first.");
            return;
        }
        var first=variation(members.get(0));
        if(members.stream().anyMatch(l->!first.equals(variation(l)))){
            JOptionPane.showMessageDialog(this,"Expand the item and highlight one set to edit its notes.");
            return;
        }
        var notes=new JTextArea(first.notes(),6,36);
        notes.setLineWrap(true);
        notes.setWrapStyleWord(true);
        notes.setBackground(DeckersPalette.fieldBackground());
        notes.setForeground(DeckersPalette.text());
        if(JOptionPane.showConfirmDialog(this,new Object[]{members.size()+" × "+first.product().label(),new JScrollPane(notes)},
                "Description / notes",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)!=JOptionPane.OK_OPTION)return;
        if(first.notes().equals(notes.getText().strip()))return;
        var ids=new HashSet<String>();
        for(var member:members)ids.add(member.identity().id());
        try{replace.accept(OrderPieces.withNotes(pieces,ids,notes.getText()));}
        catch(IllegalArgumentException e){JOptionPane.showMessageDialog(this,e.getMessage());}
    }
    void choose(Collection<CartLine> lines){
        selected.clear();
        for(var l:lines)if(editable(l))selected.add(l.identity().id());
        notifySelection();
    }
    private void notifySelection(){
        var checked=checked();
        selectAll.setSelected(!checked.isEmpty()&&checked.size()==pieces.stream().filter(OrderPieces::editable).count());
        table.repaint();changed.accept(checked);
    }
    void refresh(List<CartLine> lines,boolean pending){
        this.pending=pending;
        Set<String> old=new HashSet<>();
        for(var line:pieces)old.add(line.identity().id());
        pieces=List.copyOf(lines);
        Set<String> ids=new HashSet<>();
        for(var l:pieces)if(editable(l)){
            String id=l.identity().id();
            ids.add(id);
            if(!old.contains(id))selected.add(id);
        }
        selected.retainAll(ids);
        updating=true;
        quickSets.clear();quick.removeAllItems();quick.addItem("Quick select");
        Map<String,List<CartLine>> groups=new LinkedHashMap<>();
        for(var l:pieces)if(editable(l)){
            var v=variation(l);
            var tags=new LinkedHashSet<>(List.of(v.product().color(),v.size(),v.product().name()));
            if(!v.product().color().isBlank()&&!v.size().isBlank())tags.add(v.product().color()+", "+v.size());
            for(String tag:tags)
                if(!tag.isBlank())groups.computeIfAbsent(tag,k->new ArrayList<>()).add(l);
        }
        groups.forEach((k,v)->{quick.addItem("All "+k);quickSets.add(v);});
        updating=false;
        if(pieces.isEmpty()){expanded.clear();collapsed.clear();thumbs.clear();}
        rebuild();notifySelection();
    }
    private void rebuild(){
        rows.clear();
        group(pieces).forEach((product,variations)->{
            var members=variations.values().stream().flatMap(Collection::stream).toList();
            rows.add(new Row(0,product,product.label(),members));
            if(collapsed.contains(product))return;
            variations.forEach((v,lines)->{
                rows.add(new Row(1,v,v.label(),lines));
                if(expanded.contains(v))for(int i=0;i<lines.size();i++)
                    rows.add(new Row(2,lines.get(i).identity().id(),v.label()+" #"+(i+1),List.of(lines.get(i))));
            });
        });
        model.fireTableDataChanged();
    }
    private void toggle(Row row){
        boolean set=!row.checked(selected);
        for(var l:row.members)if(editable(l)){
            if(set)selected.add(l.identity().id());else selected.remove(l.identity().id());
        }
        notifySelection();
    }
    private void expand(Row row){
        if(row.depth==2)return;
        if(row.key instanceof Product p){if(!collapsed.add(p))collapsed.remove(p);}
        if(row.key instanceof Variation v){if(!expanded.add(v))expanded.remove(v);}
        int index=rows.indexOf(row);
        rebuild();
        table.setRowSelectionInterval(index,index);
    }
    private boolean open(Row row){return row.depth==0?!collapsed.contains(row.key):expanded.contains(row.key);}
    private void chevron(Graphics g,Row row,int x,int y){
        g.setColor(DeckersPalette.muted());
        if(open(row))g.fillPolygon(new int[]{x,x+10,x+5},new int[]{y,y,y+6},3);
        else g.fillPolygon(new int[]{x,x,x+6},new int[]{y-2,y+8,y+3},3);
    }
    private void photo(Row row){
        var urls=new LinkedHashSet<String>();
        for(var l:row.members){
            if(l.variant()!=null&&!clean(l.variant().imageUrl()).isEmpty())urls.add(l.variant().imageUrl());
            if(l.item()!=null&&!clean(l.item().imageUrl()).isEmpty())urls.add(l.item().imageUrl());
        }
        if(urls.isEmpty()){JOptionPane.showMessageDialog(this,"No catalogue photo for this item.");return;}
        var label=new JLabel("Loading…",SwingConstants.CENTER);
        label.setPreferredSize(new Dimension(440,380));
        var container=new JPanel(new BorderLayout());
        container.add(label);
        var pick=new JComboBox<String>();
        var list=List.copyOf(urls);
        for(int i=1;i<=urls.size();i++)pick.addItem("Photo "+i+" of "+urls.size());
        if(urls.size()>1)container.add(pick,BorderLayout.NORTH);
        Runnable load=()->{
            int index=pick.getSelectedIndex();
            label.setIcon(null);label.setText("Loading…");
            loadImage(list.get(index),370,image->{
                if(index!=pick.getSelectedIndex())return;
                label.setIcon(image);label.setText(image==null?"Image unavailable":"");
            });
        };
        pick.addActionListener(e->load.run());load.run();
        JOptionPane.showMessageDialog(this,container,row.label,JOptionPane.PLAIN_MESSAGE);
    }
    private void loadImage(String url,int edge,Consumer<ImageIcon> ready){
        new SwingWorker<ImageIcon,Void>(){
            protected ImageIcon doInBackground(){
                var raw=ImageCacheManager.loadImage(url);
                if(raw==null)return null;
                double scale=(double)edge/Math.max(raw.getWidth(),raw.getHeight());
                return new ImageIcon(raw.getScaledInstance(Math.max(1,(int)(raw.getWidth()*scale)),
                        Math.max(1,(int)(raw.getHeight()*scale)),Image.SCALE_SMOOTH));
            }
            protected void done(){try{ready.accept(get());}catch(Exception ignored){ready.accept(null);}}
        }.execute();
    }
    private class Renderer extends DefaultTableCellRenderer {
        @Override public Component getTableCellRendererComponent(JTable t,Object value,boolean focusRow,boolean focus,int i,int j){
            super.getTableCellRendererComponent(t,value,focusRow,focus,i,j);
            Row row=rows.get(i);
            Color bg=focusRow?DeckersPalette.tileHover(DeckersPalette.PURPLE):
                    row.depth==0?(row.any(selected)?DeckersPalette.tileFill(DeckersPalette.PURPLE):DeckersPalette.tableStripe()):DeckersPalette.surface();
            setBackground(bg);setForeground(DeckersPalette.text());
            setFont(t.getFont().deriveFont(row.depth==0?Font.BOLD:Font.PLAIN));
            setHorizontalAlignment(j==4?RIGHT:j==2?CENTER:LEFT);
            setBorder(BorderFactory.createEmptyBorder(0,j==1?6+row.depth*22:5,0,7));
            setIcon(null);
            setToolTipText(value.toString());
            if(j==0){
                var c=new JCheckBox();
                c.setHorizontalAlignment(CENTER);c.setBackground(bg);c.setEnabled(row.enabled());
                boolean partial=row.any(selected)&&!row.checked(selected);
                c.setSelected(row.enabled()&&row.checked(selected));
                if(partial){
                    c.setIcon(new Icon(){
                        public int getIconWidth(){return 15;}
                        public int getIconHeight(){return 15;}
                        public void paintIcon(Component component,Graphics g,int x,int y){
                            g.setColor(DeckersPalette.PURPLE);g.fillRoundRect(x,y,15,15,5,5);
                            g.setColor(Color.WHITE);g.fillRect(x+3,y+7,9,2);
                        }
                    });
                }
                c.setToolTipText(row.enabled()?"Select for printing":"Quick pick printing is fixed");
                return c;
            }
            if(j==1 && row.depth==1)setIcon(new Icon(){
                public int getIconWidth(){return 14;}
                public int getIconHeight(){return 12;}
                public void paintIcon(Component c,Graphics g,int x,int y){chevron(g,row,x,y+3);}
            });
            if(j==2 && row.depth==1 && row.enabled()){
                setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(6,5,6,5),
                        BorderFactory.createLineBorder(DeckersPalette.border(),1,true)));
                setToolTipText("Click to change quantity");
            }
            if(j==1 && row.depth==0){
                String url=row.url();
                if(!url.isEmpty()){
                    if(!thumbs.containsKey(url)&&loading.add(url))
                        loadImage(url,34,img->{loading.remove(url);thumbs.put(url,img);table.repaint();});
                }
                var image=thumbs.get(url);
                setIcon(new Icon(){
                    public int getIconWidth(){return 60;}
                    public int getIconHeight(){return 36;}
                    public void paintIcon(Component c,Graphics g,int x,int y){
                        chevron(g,row,x+2,y+15);
                        if(image!=null)image.paintIcon(c,g,x+37-image.getIconWidth()/2,y+18-image.getIconHeight()/2);
                        else {
                            Icon fallback=OrdersIcons.icon("file",DeckersPalette.muted(),17);
                            if(fallback!=null)fallback.paintIcon(c,g,x+28,y+9);
                        }
                    }
                });
                setToolTipText(row.label+" · "+((Product)row.key).source()+(url.isEmpty()?" · No photo":" · Click photo to enlarge (P)"));
            }
            return this;
        }
    }
}
