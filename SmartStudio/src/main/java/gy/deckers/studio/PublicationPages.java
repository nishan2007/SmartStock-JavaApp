package gy.deckers.studio;

import publishing.*;
import ui.design.*;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.function.IntConsumer;
import java.util.function.BiConsumer;

/** Scrollable page navigation with bounded, background-rendered thumbnails. */
final class PublicationPages extends JPanel {
    private record Entry(int page,String subPage){}
    private final java.util.List<Entry> entries=new ArrayList<>();
    private BiConsumer<Integer,String> risoSelected=(page,sub)->{};
    void setRisoSelection(BiConsumer<Integer,String> listener){risoSelected=listener;}
    final JList<String> list=new JList<>(new DefaultListModel<>());
    private final JScrollPane scroll=new JScrollPane(list);
    private final JPanel pageCommands=new JPanel(new GridLayout(1,2,4,0));
    void setPageActions(AbstractButton add,AbstractButton delete){
        pageCommands.removeAll();
        for(AbstractButton source:new AbstractButton[]{add,delete}){JButton button=StudioRibbon.shortcut(source,source.getText());StudioVisuals.ribbonButton(button);pageCommands.add(button);}
        pageCommands.setVisible(true);setVisible(true);revalidate();
    }
    private final Map<Integer,BufferedImage> images=new LinkedHashMap<>(){
        protected boolean removeEldestEntry(Map.Entry<Integer,BufferedImage> entry){return size()>64;}
    };
    private Publication document;
    private PublicationPages subPages;
    private int activePage=-1;
    private int generation;
    private boolean updating;
    private record Thumbnail(int index,BufferedImage image){}
    private record PreviewIcon(BufferedImage image,int width,int height) implements Icon {
        public int getIconWidth(){return width;}
        public int getIconHeight(){return height;}
        public void paintIcon(Component component,Graphics graphics,int x,int y){
            var g=(Graphics2D)graphics.create();
            try{
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(image,x,y,width,height,null);
            }finally{g.dispose();}
        }
    }
    private SwingWorker<Void,Thumbnail> worker;
    private boolean refreshPending;
    private final javax.swing.Timer refresh=new javax.swing.Timer(180,e->renderVisible());
    PublicationPages(IntConsumer selected){this(selected,true);}
    private PublicationPages(IntConsumer selected,boolean main){
        super(new BorderLayout(4,4));setOpaque(false);setMinimumSize(new Dimension(110,100));setPreferredSize(new Dimension(180,400));
        JPanel top=DeckersSwing.panel();top.setLayout(new BorderLayout());top.add(new JLabel(main?"Pages":"Riso sub-pages"),BorderLayout.NORTH);
        JSlider size=new JSlider(80,240,130);size.setToolTipText("Page preview size");top.add(size);pageCommands.setOpaque(false);pageCommands.setVisible(false);top.add(pageCommands,BorderLayout.SOUTH);add(top,BorderLayout.NORTH);add(scroll);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);list.setFixedCellHeight(166);list.setBackground(DeckersPalette.background());
        list.setCellRenderer((items,value,index,isSelected,focus)->{
            JLabel label=new JLabel(value,SwingConstants.CENTER);label.setHorizontalTextPosition(SwingConstants.CENTER);label.setVerticalTextPosition(SwingConstants.BOTTOM);label.setOpaque(true);label.setBackground(isSelected?DeckersPalette.PURPLE:DeckersPalette.background());label.setForeground(isSelected?Color.WHITE:Color.BLACK);
            BufferedImage image=images.get(index);if(image!=null){int bound=Math.max(50,Math.min(size.getValue(),list.getWidth()-20));double factor=Math.min(bound/(double)image.getWidth(),size.getValue()/(double)image.getHeight());label.setIcon(new PreviewIcon(image,Math.max(1,(int)(image.getWidth()*factor)),Math.max(1,(int)(image.getHeight()*factor))));}
            if(image==null&&images.containsKey(index))label.setText(value+" · Preview unavailable");
            label.setBorder(BorderFactory.createEmptyBorder(6,6,6,6));return label;
        });
        list.setFixedCellWidth(150);
        refresh.setRepeats(false);scroll.getViewport().addChangeListener(e->{
            int width=scroll.getViewport().getExtentSize().width;
            if(width>0&&width!=list.getFixedCellWidth())list.setFixedCellWidth(width);
            refresh.restart();
        });
        addHierarchyListener(e->{
            if((e.getChangeFlags()&java.awt.event.HierarchyEvent.SHOWING_CHANGED)!=0){
                if(isShowing())refresh.restart();
                else{
                    refresh.stop();images.clear();generation++;
                    if(worker!=null)worker.cancel(true);
                }
            }
        });
        size.addChangeListener(e->{list.setFixedCellHeight(size.getValue()+36);list.repaint();refresh.restart();});
        list.addListSelectionListener(e->{if(!updating&&!e.getValueIsAdjusting()&&list.getSelectedIndex()>=0){var entry=entries.get(list.getSelectedIndex());if(entry.subPage()==null){showSubPages(entry.page());selected.accept(entry.page());}else risoSelected.accept(entry.page(),entry.subPage());}});
        if(main){
            JPanel mainColumn=new JPanel(new BorderLayout(4,4));mainColumn.setOpaque(false);remove(top);remove(scroll);mainColumn.add(top,BorderLayout.NORTH);mainColumn.add(scroll);
            add(mainColumn);
            subPages=new PublicationPages(i->{},false);subPages.risoSelected=(page,id)->risoSelected.accept(page,id);
            subPages.setPreferredSize(new Dimension(180,400));subPages.setVisible(false);add(subPages,BorderLayout.EAST);
        }
    }
    void update(Publication source,int selected){
        useSnapshot(source.copy(),selected);
    }

    // History owns these immutable pages. Identity survives edits on other pages,
    // including several edits coalesced before the thumbnail timer runs.
    void useSnapshot(Publication source,int selected){
        if(document==source)return;
        var old=document;
        document=source;
        generation++;
        if(worker!=null)worker.cancel(true);
        boolean downstream=old!=null&&(!old.stories.equals(source.stories)||old.width!=source.width
                ||old.height!=source.height||old.mirrorTransfer!=source.mirrorTransfer);
        boolean refreshChild=false;
        updating=true;
        try{
            var model=(DefaultListModel<String>)list.getModel();
            int count=source.pages.size();
            if(entries.size()>count){
                model.setSize(count);
                entries.subList(count,entries.size()).clear();
                images.keySet().removeIf(i->i>=count);
            }
            for(int i=0;i<count;i++){
                var page=source.pages.get(i);
                var prior=old!=null&&i<old.pages.size()?old.pages.get(i):null;
                if(page!=prior){
                    String label=(i+1)+" · "+page.name;
                    if(i>=entries.size()){entries.add(new Entry(i,null));model.addElement(label);}
                    else if(!label.equals(model.get(i)))model.set(i,label);
                    if(prior!=null&&(prior.reference!=page.reference||linked(prior)||linked(page)))downstream=true;
                }
                if(page!=prior||downstream){
                    images.remove(i);
                    if(i==selected)refreshChild=true;
                }
            }
            if(list.getSelectedIndex()!=selected){
                list.setSelectedIndex(selected);
                list.ensureIndexIsVisible(selected);
            }
        }finally{updating=false;}
        if(refreshChild)activePage=-1;
        showSubPages(selected);
        // Keep navigation space reserved for editors with page controls. Hiding a
        // single-page template lets JSplitPane collapse this side, and showing
        // it again does not restore the divider when a multi-page file opens.
        setVisible(pageCommands.isVisible()||entries.size()>1||(subPages!=null&&subPages.isVisible()));list.repaint();refresh.restart();
    }
    private static boolean linked(Publication.Page page){
        return page.objects.stream().anyMatch(e->!e.story.isBlank());
    }
    private void showSubPages(int page){
        if(subPages==null||document==null||page<0||page>=document.pages.size()||activePage==page)return;
        activePage=page;var child=subPages;
        boolean samePage=!child.entries.isEmpty()&&child.entries.get(0).page()==page;
        Point position=samePage?child.scroll.getViewport().getViewPosition():new Point();
        int selection=samePage?child.list.getSelectedIndex():-1;
        child.document=document;child.generation++;child.images.clear();if(child.worker!=null)child.worker.cancel(true);
        child.updating=true;try{var model=(DefaultListModel<String>)child.list.getModel();model.clear();child.entries.clear();
            for(var sub:document.pages.get(page).risoPages){child.entries.add(new Entry(page,sub.id));model.addElement(sub.name);}
            if(!child.entries.isEmpty()){int count=LinkedRiso.visible(document,page,LinkedRiso.UNASSIGNED).size();if(count>0){child.entries.add(new Entry(page,LinkedRiso.UNASSIGNED));model.addElement("Unassigned ("+count+")");}}
            if(selection>=0&&selection<model.size())child.list.setSelectedIndex(selection);
        }finally{child.updating=false;}
        child.scroll.getViewport().setViewPosition(position);child.setVisible(!child.entries.isEmpty());
        setPreferredSize(new Dimension(child.isVisible()?364:180,400));revalidate();child.refresh.restart();
    }
    JList<String> subPageList(){return subPages.list;}
    private int mainRow(int page){for(int i=0;i<entries.size();i++)if(entries.get(i).page()==page&&entries.get(i).subPage()==null)return i;return -1;}
    void select(int index){updating=true;try{int row=mainRow(index);list.setSelectedIndex(row);if(row>=0)list.ensureIndexIsVisible(row);}finally{updating=false;}showSubPages(index);if(subPages!=null)subPages.list.clearSelection();refresh.restart();}
    private void renderVisible(){
        if(document==null||!isShowing())return;
        if(worker!=null&&!worker.isDone()){refreshPending=true;return;}
        refreshPending=false;
        int first=Math.max(0,list.getFirstVisibleIndex()),last=list.getLastVisibleIndex();if(last<first)last=Math.min(first+3,entries.size()-1);
        java.util.List<Integer> pending=new ArrayList<>();for(int i=first;i<=last;i++)if(!images.containsKey(i))pending.add(i);if(pending.isEmpty())return;
        int selected=list.getSelectedIndex();
        if(selected>=first&&selected<=last)pending.sort(Comparator.comparingInt(i->Math.abs(i-selected)));
        Publication snapshot=document;int revision=generation;var rows=java.util.List.copyOf(entries);
        worker=new SwingWorker<>(){
            protected Void doInBackground(){
                for(int index:pending){
                    if(isCancelled())break;
                    var row=rows.get(index);
                    try{
                        BufferedImage image=row.subPage()==null
                            ?PublicationTemplateLibrary.preview(snapshot,row.page())
                            :LinkedRiso.preview(snapshot,row.page(),row.subPage(),240);
                        publish(new Thumbnail(index,thumbnail(image,240)));
                    }catch(RuntimeException ex){
                        if(!isCancelled())publish(new Thumbnail(index,null));
                    }
                }
                return null;
            }
            protected void process(java.util.List<Thumbnail> results){
                if(revision!=generation||isCancelled())return;
                for(var result:results)images.put(result.index(),result.image());
                list.repaint();
            }
            protected void done(){
                if(revision==generation&&refreshPending)refresh.restart();
            }
        };worker.execute();
    }
    static BufferedImage thumbnail(BufferedImage image,int bound){
        double factor=(double)bound/Math.max(image.getWidth(),image.getHeight());
        if(factor==1)return image;
        var thumb=new BufferedImage(Math.max(1,(int)(image.getWidth()*factor)),Math.max(1,(int)(image.getHeight()*factor)),BufferedImage.TYPE_INT_RGB);
        var graphics=thumb.createGraphics();
        try{
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(image,0,0,thumb.getWidth(),thumb.getHeight(),null);
        }finally{graphics.dispose();}
        return thumb;
    }
}
