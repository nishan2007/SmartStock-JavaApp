package gy.deckers.studio;

import com.google.gson.*;
import services.LanApiClient;
import javax.swing.*;
import javax.swing.Timer;
import javax.swing.table.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;
import static gy.deckers.studio.DocumentQueueFiles.*;
import static gy.deckers.studio.StudioWorkspaceShell.button;

/** A store-scoped staff inbox. The same surface can select assets inside an existing design. */
final class StudioDocumentQueuePanel extends JPanel {
    static final String NAME="Document Queue";
    private static final String[] FILTERS={"All submissions","Inbox","In progress","Completed","Expiring soon","Archived"};
    private static final String[] KEYS={"ALL","INBOX","IN_PROGRESS","COMPLETED","EXPIRING","ARCHIVED"};
    private static final DateTimeFormatter DATE=DateTimeFormatter.ofPattern("dd MMM yyyy, h:mm a",Locale.ENGLISH).withZone(ZoneId.of("America/Guyana"));
    private static String date(long time){return DATE.format(Instant.ofEpochMilli(time));}
    private static final int PAGE_SIZE=40;
    private final List<JsonObject> jobs=new ArrayList<>();
    private final List<Item> files=new ArrayList<>();
    private final JTable submissions=table("Customer","Uploaded","Status","Retention");
    private final JTable attachments=table("Files","Size");
    private final JList<String> filters=new JList<>(FILTERS);
    private final JComboBox<String> compactFilters=new JComboBox<>(FILTERS);
    private final JTextField search=new JTextField();
    private final JLabel store=label("Receiving store"),status=label("Select a submission to see its files."),page=label(""),pageNumber=label("");
    private final JLabel warning=label("");
    private final JTextArea details=area(),info=area();
    private final SheetPreview preview=new SheetPreview();
    private final JPanel viewer=new JPanel(new CardLayout());
    private final JPanel body=new JPanel(new BorderLayout(8,8));
    private final JPanel left=new JPanel(new BorderLayout(6,6));
    private final JSplitPane split,tables;
    private final JPanel pages=new JPanel(new FlowLayout(FlowLayout.CENTER,7,0));
    private final Timer refresh=new Timer(15000,e->reload(false));
    private final Timer debounce=new Timer(350,e->restart());
    private final JButton previous=button("Previous",()->move(-1)),next=button("Next",()->move(1));
    private final JButton back=button("‹",()->showPage(-1)),forward=button("›",()->showPage(1));
    private final Consumer<List<Local>> open;
    private final BiConsumer<String,List<Local>> send;
    private final Predicate<Item> accepts;
    private final boolean picker;
    private int offset,generation,previewVersion,previewPage,pageCount;
    private boolean loading,busy,updating;
    private SwingWorker<?,?> loadingPreview,operation;
    private String listing="";
    private Set<String> lastIds=Set.of();

    StudioDocumentQueuePanel(Consumer<List<Local>> open,BiConsumer<String,List<Local>> send){
        this(open,send,null,true);
    }
    private StudioDocumentQueuePanel(Consumer<List<Local>> open,BiConsumer<String,List<Local>> send,Predicate<Item> accepts,boolean multiple){
        super(new BorderLayout(6,6));this.open=open;this.send=send;this.accepts=accepts;picker=accepts!=null;
        setBackground(StudioVisuals.BACKGROUND);setBorder(BorderFactory.createEmptyBorder(4,6,4,6));
        var ribbon=new StudioRibbon();ribbon.responsive();
        ribbon.add("Home","Queue",button("Refresh",()->reload(true)));
        var use=button(picker?"Insert selected":"View / edit",()->use(false));
        ribbon.add("Home","Selection",use);
        if(!picker){
            ribbon.add("Home","Selection",button("Open with app…",()->use(true)));
            var sendButton=button("Send to workspace…",this::send);
            ribbon.add("Home","Selection",sendButton);
            ribbon.add("Home","Output",button("Print…",this::print));
            ribbon.add("Home","Output",button("Save copy…",this::save));
            ribbon.add("Home","Walk-in",button("Guest QR…",this::guestQr));
            for(String key:List.of("INBOX","IN_PROGRESS","COMPLETED"))
                ribbon.add("Manage","Status",button(title(key),()->change("STATUS",key)));
            ribbon.add("Manage","Retention",button("Archive…",()->change("ARCHIVE","")));
            ribbon.add("Manage","Retention",button("Delete archive…",()->change("DELETE_ARCHIVE","")));
            JPanel primary=new JPanel(new FlowLayout(FlowLayout.RIGHT,6,0));primary.setOpaque(false);
            var shortcut=StudioRibbon.shortcut(sendButton,"Send to workspace");
            StudioVisuals.headerButton(shortcut);primary.add(shortcut);ribbon.outputActions(primary);
        }
        add(ribbon,BorderLayout.NORTH);
        submissions.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        attachments.setSelectionMode(multiple?ListSelectionModel.MULTIPLE_INTERVAL_SELECTION:ListSelectionModel.SINGLE_SELECTION);
        submissions.getAccessibleContext().setAccessibleName("Store submissions");
        attachments.getAccessibleContext().setAccessibleName("Uploaded files");
        submissions.getColumnModel().getColumn(1).setPreferredWidth(171);
        submissions.getColumnModel().getColumn(0).setPreferredWidth(147);
        submissions.getColumnModel().getColumn(2).setPreferredWidth(96);
        submissions.getColumnModel().getColumn(3).setPreferredWidth(85);
        attachments.getColumnModel().getColumn(1).setMaxWidth(110);
        submissions.getSelectionModel().addListSelectionListener(e->{if(!updating&&!e.getValueIsAdjusting())selectJob();});
        attachments.getSelectionModel().addListSelectionListener(e->{if(!e.getValueIsAdjusting())preview(0);});
        attachments.addMouseListener(new MouseAdapter(){public void mouseClicked(MouseEvent e){if(e.getClickCount()==2&&attachments.rowAtPoint(e.getPoint())>=0)use(false);}});
        filters.setSelectedIndex(0);filters.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);filters.setFixedCellHeight(43);
        filters.setBorder(BorderFactory.createEmptyBorder(4,7,4,7));filters.setBackground(StudioVisuals.SURFACE);
        filters.setSelectionBackground(StudioVisuals.PURPLE);filters.setSelectionForeground(Color.WHITE);
        filters.setFont(StudioVisuals.font(Font.BOLD,14));
        filters.addListSelectionListener(e->{if(!e.getValueIsAdjusting()&&filters.getSelectedIndex()>=0){
            compactFilters.setSelectedIndex(filters.getSelectedIndex());restart();
        }});
        compactFilters.addActionListener(e->filters.setSelectedIndex(compactFilters.getSelectedIndex()));
        compactFilters.setVisible(false);
        search.getAccessibleContext().setAccessibleName("Search uploads");
        search.setToolTipText("Name, reference, phone, filename or YYYY-MM-DD");
        search.addActionListener(e->restart());
        debounce.setRepeats(false);
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener(){
            public void insertUpdate(javax.swing.event.DocumentEvent e){debounce.restart();}
            public void removeUpdate(javax.swing.event.DocumentEvent e){debounce.restart();}
            public void changedUpdate(javax.swing.event.DocumentEvent e){debounce.restart();}
        });
        var find=new JPanel(new BorderLayout(8,4));find.setOpaque(false);
        find.add(new JLabel("Search"),BorderLayout.WEST);find.add(search);find.add(compactFilters,BorderLayout.EAST);
        find.add(new JLabel("Name, reference, phone, filename or YYYY-MM-DD"),BorderLayout.SOUTH);
        var top=new JPanel(new BorderLayout());top.setOpaque(false);
        store.setFont(StudioVisuals.font(Font.BOLD,16));store.setForeground(StudioVisuals.PLUM);
        top.add(store,BorderLayout.NORTH);top.add(find);
        left.setOpaque(false);left.add(top,BorderLayout.NORTH);
        var pager=new JPanel(new BorderLayout(6,4));pager.setOpaque(false);
        pager.add(previous,BorderLayout.WEST);pager.add(page);page.setHorizontalAlignment(SwingConstants.CENTER);pager.add(next,BorderLayout.EAST);
        var list=new JPanel(new BorderLayout());list.setOpaque(false);
        list.add(tableScroll(submissions));list.add(pager,BorderLayout.SOUTH);
        tables=new JSplitPane(JSplitPane.VERTICAL_SPLIT,list,tableScroll(attachments));
        tables.setResizeWeight(.65);tables.setDividerLocation(265);tables.setBorder(null);left.add(tables);
        var inspector=new JPanel(new BorderLayout(4,4));inspector.setOpaque(false);
        details.setRows(6);details.setFont(StudioVisuals.font(Font.PLAIN,14));
        inspector.add(new JScrollPane(details),BorderLayout.NORTH);
        viewer.add(preview,"image");viewer.add(new JScrollPane(info),"info");inspector.add(viewer);
        pages.setOpaque(false);
        pages.add(back);pages.add(pageNumber);pages.add(forward);inspector.add(pages,BorderLayout.SOUTH);
        split=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,left,inspector);
        split.setResizeWeight(.56);split.setDividerLocation(525);split.setContinuousLayout(true);split.setBorder(null);
        left.setMinimumSize(new Dimension(285,210));inspector.setMinimumSize(new Dimension(200,195));
        body.setOpaque(false);body.add(filters,BorderLayout.WEST);body.add(split);
        var scroll=new JScrollPane(body,ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(null);scroll.getViewport().setBackground(StudioVisuals.BACKGROUND);
        scroll.getVerticalScrollBar().setUnitIncrement(26);add(scroll);
        var footer=new JPanel(new GridLayout(0,1,0,3));footer.setOpaque(false);
        warning.setForeground(StudioVisuals.PLUM);warning.setVisible(false);footer.add(warning);footer.add(status);add(footer,BorderLayout.SOUTH);
        clearPreview("Select a file to preview.");
        addComponentListener(new ComponentAdapter(){public void componentResized(ComponentEvent e){responsive();}});
        addHierarchyListener(e->{if((e.getChangeFlags()&HierarchyEvent.SHOWING_CHANGED)!=0){
            if(isShowing()){responsive();reload(true);refresh.start();}else reset();
        }});
    }
    private static JTextArea area(){
        var t=new JTextArea();t.setEditable(false);t.setLineWrap(true);t.setWrapStyleWord(true);
        t.setMargin(new Insets(9,10,9,10));t.setBackground(StudioVisuals.SURFACE);return t;
    }
    private static JLabel label(String value){var l=new JLabel(value);l.putClientProperty("html.disable",true);return l;}
    private static JScrollPane tableScroll(JTable table){
        var scroll=new JScrollPane(table);
        scroll.setColumnHeaderView(table.getTableHeader());
        scroll.getViewport().setBackground(StudioVisuals.SURFACE);
        scroll.setMinimumSize(new Dimension(150,102));return scroll;
    }
    private static JTable table(String...names){
        var table=new JTable(new DefaultTableModel(names,0){public boolean isCellEditable(int r,int c){return false;}});
        table.setSelectionBackground(StudioVisuals.PURPLE);table.setSelectionForeground(Color.WHITE);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setFont(StudioVisuals.font(Font.BOLD,13));
        table.setFillsViewportHeight(true);table.setRowHeight(34);table.setShowVerticalLines(false);
        table.setDefaultRenderer(Object.class,new DefaultTableCellRenderer(){
            {putClientProperty("html.disable",true);}
            public Component getTableCellRendererComponent(JTable t,Object value,boolean selected,boolean focus,int r,int c){
                super.getTableCellRendererComponent(t,value,selected,focus,r,c);
                setToolTipText(null);
                setFont(t.getFont().deriveFont(t.getColumnCount()==4&&"Inbox".equals(t.getValueAt(r,2))?Font.BOLD:Font.PLAIN));
                if(!selected)setForeground(c==3&&String.valueOf(value).startsWith("Due")?new Color(0xAA3518):StudioVisuals.INK);
                return this;
            }
        });
        return table;
    }
    private void responsive(){
        boolean compact=getWidth()<1030,vertical=getWidth()<715;
        filters.setVisible(!compact);compactFilters.setVisible(compact);
        details.setRows(vertical?4:getHeight()<600?3:6);
        body.setPreferredSize(new Dimension(0,vertical?675:385));
        split.setOrientation(vertical?JSplitPane.VERTICAL_SPLIT:JSplitPane.HORIZONTAL_SPLIT);
        int width=getWidth()-(compact?16:filters.getPreferredSize().width+24);
        int divider=vertical?375:(int)Math.min(width-220,Math.max(500,width*.55));
        split.setDividerLocation(divider);
        tables.setDividerLocation(vertical?172:Math.max(158,(int)((getHeight()-300)*.59)));
        submissions.setAutoResizeMode((vertical?width:divider)<530?JTable.AUTO_RESIZE_OFF:JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);
    }
    private static String title(String key){String value=key.toLowerCase(Locale.ROOT).replace('_',' ');return Character.toUpperCase(value.charAt(0))+value.substring(1);}
    private void restart(){offset=0;lastIds=Set.of();listing="";reload(true);}
    private void move(int direction){offset=Math.max(0,offset+direction*PAGE_SIZE);listing="";reload(true);}
    private void reload(boolean force){
        if(busy||!isShowing()||loading&&!force)return;
        int token=++generation;loading=true;
        var request=DocumentQueueFiles.action("LIST",null);
        request.addProperty("filter",KEYS[Math.max(filters.getSelectedIndex(),0)]);
        request.addProperty("query",search.getText());request.addProperty("offset",offset);
        if(force)status.setText("Refreshing store submissions…");
        new SwingWorker<JsonObject,Void>(){
            protected JsonObject doInBackground()throws Exception{return LanApiClient.studioDocumentQueue(request);}
            protected void done(){
                if(token!=generation)return;loading=false;
                try{showList(get(),force);}
                catch(Exception e){clearRows();status.setText(reason(e));}
            }
        }.execute();
    }
    private String reference(){var row=selected();return row==null?"":field(row,"id");}
    private JsonObject selected(){
        int i=submissions.getSelectedRow();return i<0||i>=jobs.size()?null:jobs.get(i);
    }
    private void clearRows(){
        listing="";jobs.clear();((DefaultTableModel)submissions.getModel()).setRowCount(0);selectJob();
    }
    void showList(JsonObject response,boolean force){
        long serverNow=response.get("now").getAsLong();
        String problem=field(response,"warning");warning.setText(problem);warning.setVisible(!problem.isBlank());
        String location=field(response,"storeName");store.setText(location+" · Document Queue");
        var values=response.getAsJsonArray("items");String key=values.toString();
        if(!force&&listing.equals(key))return;
        if(values.isEmpty()&&offset>0){move(-1);return;}
        listing=key;
        String current=reference(),old=selected()==null?"":selected().toString();
        int restore=-1;updating=true;
        var model=(DefaultTableModel)submissions.getModel();model.setRowCount(0);jobs.clear();
        Set<String> ids=new HashSet<>();int incoming=0;
        for(var item:values){
            JsonObject job=item.getAsJsonObject();String id=field(job,"id");ids.add(id);
            if(!lastIds.isEmpty()&&!lastIds.contains(id))incoming++;
            if(current.equals(id))restore=jobs.size();
            String state=field(job,"status");long remaining=job.get("expiresAt").getAsLong()-serverNow;
            String retention=state.equals("ARCHIVED")?"Saved":state.equals("ARCHIVING")?"Saving":remaining<=3*86400000L?"Due soon":(long)Math.ceil(remaining/86400000.0)+" days";
            model.addRow(new Object[]{field(job.getAsJsonObject("sender"),"name"),date(job.get("submittedAt").getAsLong()),title(state),retention});
            jobs.add(job);
        }
        lastIds=ids;
        if(restore>=0)submissions.setRowSelectionInterval(restore,restore);
        updating=false;
        if(restore<0||!old.equals(selected().toString()))selectJob();
        previous.setEnabled(offset>0);next.setEnabled(response.get("more").getAsBoolean());
        page.setText(jobs.isEmpty()?"No matches":(offset+1)+" – "+(offset+jobs.size()));
        if(incoming>0)status.setText(incoming==1?"1 new submission.":incoming+" new submissions.");
        else if(force)status.setText(jobs.isEmpty()?"No submissions in this view.":"Select a submission. Use Ctrl or Shift to select several files.");
    }
    private void selectJob(){
        files.clear();var model=(DefaultTableModel)attachments.getModel();model.setRowCount(0);
        details.setText("");clearPreview("Select a file to preview.");
        var job=selected();if(job==null)return;
        var sender=job.getAsJsonObject("sender");
        String contact=field(sender,"name")+(sender.get("guest").getAsBoolean()?" (guest)":"");
        if(!field(sender,"accountName").isBlank()&&!field(sender,"accountName").equals(field(sender,"name")))
            contact+=" · "+field(sender,"accountName");
        for(String key:List.of("phone","email"))if(!field(sender,key).isBlank())contact+=" · "+field(sender,key);
        String deadline=field(job,"status").equals("ARCHIVED")?"Archived":field(job,"status").equals("ARCHIVING")?
            "Archive pending verification":"Expires "+date(job.get("expiresAt").getAsLong());
        details.setText(contact+"\n"+date(job.get("submittedAt").getAsLong())+" · "+deadline+"\n"+reference()+
            "\n\n"+(field(job,"notes").isBlank()?"No instructions.":field(job,"notes")));
        details.setCaretPosition(0);
        for(var value:job.getAsJsonArray("files")){
            var item=Item.of(job,value.getAsJsonObject());
            if(picker&&(!accepts.test(item)||item.blocked()))continue;
            files.add(item);model.addRow(new Object[]{item.name(),item.blocked()?"Blocked":DocumentQueueFiles.size(item.size())});
        }
        if(!files.isEmpty())attachments.setRowSelectionInterval(0,0);
        else clearPreview("No compatible files in this submission.");
    }
    private List<Item> selectedFiles(){
        var items=new ArrayList<Item>();
        for(int index:attachments.getSelectedRows())if(index>=0&&index<files.size())items.add(files.get(index));
        return items;
    }
    private void clearPreview(String value){
        previewVersion++;
        if(loadingPreview!=null)loadingPreview.cancel(true);
        loadingPreview=null;preview.setImage(null);info.setText(value);info.setCaretPosition(0);
        ((CardLayout)viewer.getLayout()).show(viewer,"info");
        pages.setVisible(false);pageCount=0;previewPage=0;back.setEnabled(false);forward.setEnabled(false);pageNumber.setText("");
    }
    private void showPage(int step){int next=previewPage+step;if(next>=0&&next<pageCount)preview(next);}
    private void preview(int index){
        var selection=selectedFiles();clearPreview("Select a file to preview.");
        if(selection.isEmpty())return;
        Item item=selection.get(0);
        if(item.blocked()){clearPreview("Blocked during file verification. Ask the customer for a safe copy.");return;}
        if(selection.size()>1&&!DocumentMedia.canPreviewTogether(selection)){
            clearPreview(selection.size()+" files selected. Preview one file or up to six images totalling 64 MiB.");return;
        }
        if(!item.printable()&&!Set.of("txt","csv").contains(item.ext())){
            clearPreview("Use Open with app to view this file in a compatible application.");return;
        }
        if(item.size()>64L*1024*1024){clearPreview("Large file. Use View / edit or Open with app to view it.");return;}
        int token=previewVersion;
        info.setText("Preparing preview…");
        loadingPreview=new SwingWorker<DocumentMedia.Preview,Void>(){
            protected DocumentMedia.Preview doInBackground()throws Exception{
                if(selection.size()>1)return DocumentMedia.previewImages(selection,DocumentQueueFiles.current());
                Local file=DocumentQueueFiles.current().fetch(item,ignored->{});
                try{return DocumentMedia.preview(file,index);}finally{DocumentQueueFiles.release(file);}
            }
            protected void done(){
                if(token!=previewVersion)return;
                try{
                    var view=get();previewPage=index;pageCount=view.pages();
                    if(view.image()!=null){
                        preview.setImage(view.image());((CardLayout)viewer.getLayout()).show(viewer,"image");
                    }else{info.setText(view.text());info.setCaretPosition(0);}
                    back.setEnabled(index>0);forward.setEnabled(index<pageCount-1);
                    pageNumber.setText((index+1)+" / "+pageCount);pages.setVisible(pageCount>1);
                }catch(Exception e){clearPreview(reason(e)+" Use Open with app if needed.");}
            }
        };
        loadingPreview.execute();
    }
    private void change(String action,String next){
        var row=selected();
        if(row==null){status.setText("Choose a submission first.");return;}
        if(action.equals("ARCHIVE")&&!confirm("Archive submission","Keep all verified originals and customer details until staff delete this archive?"))return;
        if(action.equals("DELETE_ARCHIVE")&&!confirm("Delete archive","Permanently delete this archived submission and its files?"))return;
        var request=DocumentQueueFiles.action(action,row);request.addProperty("status",next);
        run("Updating submission…",()->LanApiClient.studioDocumentQueue(request),r->reload(true));
    }
    private boolean confirm(String title,String body){
        return JOptionPane.showConfirmDialog(this,body,title,JOptionPane.YES_NO_OPTION)==JOptionPane.YES_OPTION;
    }
    private static String reason(Exception error){
        Throwable cause=error instanceof ExecutionException&&error.getCause()!=null?error.getCause():error;
        return Objects.toString(cause.getMessage(),"The operation did not complete. Please retry.");
    }
    private <T> void run(String activity,Callable<T> task,Consumer<T> complete){
        if(busy){status.setText("Wait for the current operation.");return;}
        busy=true;loading=false;int token=++generation;status.setText(activity);
        operation=new SwingWorker<T,Void>(){
            protected T doInBackground()throws Exception{return task.call();}
            protected void done(){
                if(token!=generation)return;busy=false;operation=null;
                try{var result=get();status.setText("Ready.");complete.accept(result);}
                catch(Exception error){status.setText(reason(error));}
            }
        };
        operation.execute();
    }
    private boolean check(List<Item> items){
        if(items.isEmpty()){status.setText("Select one or more files.");return false;}
        if(items.stream().anyMatch(Item::blocked)){status.setText("Remove blocked files from your selection.");return false;}
        return true;
    }
    private List<Local> copies(List<Item> items)throws Exception{
        List<Local> local=new ArrayList<>();
        int token=generation;
        try{
            for(Item item:items)local.add(DocumentQueueFiles.current().fetch(item,note->SwingUtilities.invokeLater(()->{
                if(token==generation&&busy)status.setText(note);
            })));
            return local;
        }catch(Exception error){local.forEach(DocumentQueueFiles::release);throw error;}
    }
    private void use(boolean external){
        List<Item> items=selectedFiles();if(!check(items))return;
        if(!picker){
            if(items.size()>1&&!items.stream().allMatch(Item::pdf)){
                status.setText("Open one file, select multiple PDFs, or send images to a workspace.");return;
            }
            external=external||!items.get(0).printable();
        }
        if(external){
            if(items.size()!=1){status.setText("Choose one file to open with an installed application.");return;}
            if(!confirm("Open temporary copy","Open this customer file in your installed application? Use Save As to keep your edits. Do not enable active content."))return;
            run("Opening working copy…",()->{
                if(!Desktop.isDesktopSupported()||!Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
                    throw new IOException("Use Save copy and open it in a compatible application.");
                var copy=copies(items).get(0);
                try{Desktop.getDesktop().open(copy.path().toFile());}
                catch(Exception e){DocumentQueueFiles.release(copy);throw new IOException("No compatible application opened this file. Use Save copy.");}
                return true;
            },ignored->status.setText("Working copy opened. Use Save As to keep changes."));
        }else run("Opening selected files…",()->copies(items),open);
    }
    private void send(){
        List<Item> items=selectedFiles();if(!check(items))return;
        if(items.stream().anyMatch(i->!i.image())){status.setText("Select images to send, or choose View / edit for Word and PDF files.");return;}
        var options=new ArrayList<>(List.of(StudioWorkspaceChooser.LARGE_FORMAT_PRINTING,BusinessCardsPanel.DESIGN_SPACE,
            "Business Cards","Invitations","Labels","Bill Books","Vinyl Cut"));
        if(items.size()==1)options.addAll(List.of("Image Studio","Badge Cards",GreetingCardsPanel.NAME,SublimationPanel.NAME,"PDF Editor","Passport Pictures"));
        String target=(String)JOptionPane.showInputDialog(this,"Choose a workspace for the selected artwork.","Send to workspace",
            JOptionPane.PLAIN_MESSAGE,null,options.toArray(),options.get(0));
        if(target!=null)run("Preparing artwork…",()->copies(items),local->send.accept(target,local));
    }
    void print(){
        if(picker)return;
        List<Item> items=selectedFiles();if(!check(items))return;
        if(items.stream().anyMatch(i->!i.printable())){
            if(items.size()==1)use(true);
            else status.setText("Batch print supports PDFs, Word files and images. Print other formats in their installed applications.");
            return;
        }
        run("Preparing print job…",()->{
            var local=copies(items);
            try(var print=new DocumentMedia.PrintSet()){
                for(var file:local)print.add(file);
                print.print();return true;
            }finally{local.forEach(DocumentQueueFiles::release);}
        },ignored->status.setText("Sent to printer."));
    }
    private void save(){
        List<Item> items=selectedFiles();if(!check(items))return;
        var chooser=new JFileChooser();chooser.setDialogTitle("Save a permanent copy");
        if(items.size()==1)chooser.setSelectedFile(new File(items.get(0).name()));
        else chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if(chooser.showSaveDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        Path destination=chooser.getSelectedFile().toPath();
        run("Saving verified copies…",()->{
            for(Item item:items){
                Local file=copies(List.of(item)).get(0);
                try{DocumentQueueFiles.saveCopy(file,destination,items.size()>1);}finally{DocumentQueueFiles.release(file);}
            }
            return items.size();
        },count->status.setText(count==1?"Saved a permanent copy.":"Saved "+count+" permanent copies. Duplicate names are numbered."));
    }
    private void guestQr(){
        JDialog dialog=new JDialog(SwingUtilities.getWindowAncestor(this),"Guest upload · "+store.getText(),Dialog.ModalityType.APPLICATION_MODAL);
        var qr=label("Preparing a guest code…");qr.setHorizontalAlignment(SwingConstants.CENTER);
        qr.setPreferredSize(new Dimension(350,350));qr.setOpaque(true);qr.setBackground(Color.WHITE);
        var panel=new JPanel(new BorderLayout(12,12));panel.setBorder(BorderFactory.createEmptyBorder(20,24,20,24));
        var title=label("Scan to send files · "+store.getText().replace(" · Document Queue",""));
        title.setFont(StudioVisuals.font(Font.BOLD,19));title.setHorizontalAlignment(SwingConstants.CENTER);
        panel.add(title,BorderLayout.NORTH);panel.add(qr);
        JPanel bottom=new JPanel(new GridLayout(0,1,0,8));
        bottom.add(new JLabel("upload.deckers.gy · Code changes every minute",SwingConstants.CENTER));
        bottom.add(button("Close",dialog::dispose));panel.add(bottom,BorderLayout.SOUTH);
        dialog.setContentPane(panel);dialog.pack();dialog.setLocationRelativeTo(this);dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        Runnable issue=()->{
            qr.setIcon(null);qr.setText("Refreshing code…");
            new SwingWorker<ImageIcon,Void>(){
                protected ImageIcon doInBackground()throws Exception{
                    var data=LanApiClient.studioDocumentQueue(DocumentQueueFiles.action("QR",null));
                    String url=field(data,"url");
                    if(!url.matches("https://upload[.]deckers[.]gy/#pass=[a-f0-9-]{72}"))throw new IOException("Invalid guest link.");
                    var matrix=new com.google.zxing.qrcode.QRCodeWriter().encode(url,com.google.zxing.BarcodeFormat.QR_CODE,350,350);
                    var image=new java.awt.image.BufferedImage(350,350,java.awt.image.BufferedImage.TYPE_INT_RGB);
                    for(int x=0;x<350;x++)for(int y=0;y<350;y++)image.setRGB(x,y,matrix.get(x,y)?0:0xffffff);
                    return new ImageIcon(image);
                }
                protected void done(){
                    if(!dialog.isDisplayable())return;
                    try{qr.setIcon(get());qr.setText("");}catch(Exception e){qr.setText("QR unavailable. Check server settings.");status.setText(reason(e));}
                }
            }.execute();
        };
        Timer rotate=new Timer(60000,e->issue.run());
        try{issue.run();rotate.start();dialog.setVisible(true);}finally{rotate.stop();qr.setIcon(null);dialog.dispose();}
    }
    void reset(){
        generation++;busy=false;loading=false;
        if(operation!=null)operation.cancel(true);
        operation=null;refresh.stop();debounce.stop();clearRows();lastIds=Set.of();
        warning.setVisible(false);status.setText("Choose a submission.");store.setText("Receiving store");
    }
    void signedOut(){
        reset();search.setText("");filters.setSelectedIndex(0);debounce.stop();offset=0;
        DocumentQueueFiles.current().signedOut();
    }
    static List<Local> pick(Component owner,Predicate<Item> accepts,boolean multiple){
        var result=new java.util.concurrent.atomic.AtomicReference<List<Local>>(List.of());
        var dialog=new JDialog(SwingUtilities.getWindowAncestor(owner),"Select from Document Queue",Dialog.ModalityType.APPLICATION_MODAL);
        var panel=new StudioDocumentQueuePanel(files->{result.set(files);dialog.dispose();},null,accepts,multiple);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);dialog.add(panel);
        var screen=GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        dialog.setSize(Math.min(1200,screen.width-40),Math.min(790,screen.height-50));dialog.setLocationRelativeTo(owner);
        try{dialog.setVisible(true);return result.get();}finally{panel.reset();dialog.dispose();}
    }
}
