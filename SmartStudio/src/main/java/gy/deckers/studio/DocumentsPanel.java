package gy.deckers.studio;

import com.google.gson.*;
import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.datatransfer.*;
import java.awt.event.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;
import publishing.PublicationFiles;
import static gy.deckers.studio.SharedDocumentLibrary.*;

/** One editable document, independent of the publication and PDF workspaces. */
final class DocumentsPanel extends JPanel implements WordCanvas.Host {
    static final String NAME="Documents";
    private final SharedDocumentLibrary library;
    private final StudioRibbon ribbon=new StudioRibbon();
    private final WordCanvas canvas=new WordCanvas(this);
    private final JScrollPane scroll=new JScrollPane(canvas);
    private final JComponent ruler=canvas.ruler();
    private final JLabel status=new JLabel(), position=new JLabel(), words=new JLabel();
    private final CardLayout views=new CardLayout();
    private final JPanel body=new JPanel(views);
    private final ExecutorService queue=Executors.newSingleThreadExecutor(r->{
        Thread thread=new Thread(r,"SmartStudio Documents");thread.setDaemon(true);return thread;});
    private final javax.swing.Timer refresh=new javax.swing.Timer(35,e->canvas.refresh());
    private final javax.swing.Timer poll=new javax.swing.Timer(180,e->poll());
    private final Map<String,JButton> styles=new HashMap<>();
    private final JComboBox<String> font=new JComboBox<>(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
    private final JComboBox<String> size=new JComboBox<>("8 9 10 11 12 14 16 18 20 22 24 26 28 32 36 48 60 72".split(" "));
    private boolean synchronizing;
    private WordEngine engine;
    private Entry current;
    // A template or history copy has no save destination yet, but still requires source access.
    private Entry source;
    private final javax.swing.Timer accessTimer=new javax.swing.Timer(30000,e->checkAccess());
    private boolean checkingAccess,closingForAccess;
    private DocumentPreview preview;
    private JDialog prompt;
    private String title="Untitled";
    private boolean busy,dirty,rendering,redraw,polling;
    private volatile int generation;
    private int zoom=100;
    private DocumentDrafts drafts;
    private Path draft;
    private final javax.swing.Timer autosave=new javax.swing.Timer(12000,e->snapshot());
    private long edits,snapshotAt;
    private boolean savingDraft,failed;

    DocumentsPanel(){this(new SharedDocumentLibrary());}
    DocumentsPanel(SharedDocumentLibrary library){
        super(new BorderLayout(6,6));
        this.library=library;
        refresh.setRepeats(false);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(StudioVisuals.BACKGROUND);
        scroll.getViewport().addChangeListener(e->refresh.restart());
        JPanel welcome=new JPanel(new GridBagLayout());
        welcome.setBackground(StudioVisuals.BACKGROUND);
        JPanel actions=new JPanel(new GridLayout(0,1,8,10));
        actions.setOpaque(false);
        JLabel heading=new JLabel("Word documents");
        heading.setFont(StudioVisuals.font(Font.BOLD,24));
        heading.setForeground(StudioVisuals.INK);
        actions.add(heading);
        actions.add(StudioRibbon.button("Blank document",this::blank));
        actions.add(StudioRibbon.button("Open shared document",this::browse));
        actions.add(StudioRibbon.button("Recent documents",()->browse(true)));
        actions.add(StudioRibbon.button("Import Word file…",this::importWord));
        actions.add(StudioRibbon.button("Document Queue…",this::chooseQueued));
        actions.add(StudioRibbon.button("Recover local draft",this::recover));
        welcome.add(actions);
        body.add(welcome,"start");body.add(scroll,"edit");add(body);
        body.add(new JLabel("Sign out and sign in again to use Documents.",SwingConstants.CENTER),"locked");
        buildRibbon();add(ribbon,BorderLayout.NORTH);
        JPanel info=new JPanel(new BorderLayout(12,0));
        info.setBorder(BorderFactory.createEmptyBorder(4,12,6,12));
        info.add(status);info.add(words,BorderLayout.WEST);info.add(position,BorderLayout.EAST);
        add(info,BorderLayout.SOUTH);
        addHierarchyListener(e->{if(isShowing()){poll.start();refresh.restart();}else poll.stop();});
        reset();
    }

    void signedIn(services.LanApiClient.User user){
        reset();
        drafts=new DocumentDrafts(Path.of(System.getProperty("user.home"),".smartstudio","document-drafts"),
                services.LanApiClient.baseUri().toString(),user.locationId(),user.userId());
    }
    void signedOut(){reset();drafts=null;}
    private DocumentDrafts.Metadata metadata(){return new DocumentDrafts.Metadata(title,current,source);}
    private static boolean denied(Exception ex){
        return ex instanceof services.LanApiClient.LanApiException api&&
                (api.statusCode()==401||api.statusCode()==403);
    }
    void checkAccess(){
        Entry protectedBy=metadata().protectedBy();
        if(!ready()||checkingAccess||protectedBy==null)return;
        checkingAccess=true;
        int token=generation;
        WordEngine opened=engine;
        CompletableFuture.supplyAsync(()->{
            try{library.latest(protectedBy);return (Exception)null;}
            catch(Exception ex){return ex;}
        }).thenAccept(problem->SwingUtilities.invokeLater(()->{
            if(token!=generation)return;
            checkingAccess=false;
            // A temporary outage leaves editing and draft recovery available.
            if(engine==opened&&ready()&&protectedBy.equals(metadata().protectedBy())&&denied(problem))
                closeForAccess((services.LanApiClient.LanApiException)problem);
        }));
    }
    private void closeForAccess(services.LanApiClient.LanApiException denial){
        if(closingForAccess)return;
        boolean sessionLost=!"PERMISSION_DENIED".equals(denial.code());
        closingForAccess=true;
        accessTimer.stop();autosave.stop();refresh.stop();
        busy=true;canvas.setEnabled(false);ribbon.setVisible(false);
        dismissContent();
        views.show(body,"locked");canvas.clear();words.setText("");position.setText("");
        status.setText("Access changed. Closing document…");
        int token=generation;
        WordEngine opened=engine;
        var storage=drafts;
        var meta=metadata();
        boolean preserve=dirty&&opened!=null&&storage!=null;
        Path target=preserve&&draft==null?storage.create():draft;
        // Drain already accepted keystrokes before saving. Never send this snapshot to the server.
        queue.execute(()->{
            String result="Document access changed.";
            if(preserve)try{
                storage.write(target,meta,opened.request("docx").data());
                result="Access changed. Recover the local draft after access is restored.";
            }catch(Exception ex){
                result="Access changed. The last edits could not be saved. Check for an earlier draft.";
            }
            String message=result;
            SwingUtilities.invokeLater(()->{
                if(token!=generation)return;
                draft=null;
                reset();
                if(sessionLost){drafts=null;views.show(body,"locked");}
                status.setText(message);
            });
        });
    }
    private void snapshot(){
        if(!ready()||drafts==null||!dirty||edits==snapshotAt||savingDraft)return;
        if(draft==null)draft=drafts.create();
        var path=draft;
        var storage=drafts;
        var metadata=metadata();
        long version=edits;
        savingDraft=true;
        run(()->{
            storage.write(path,metadata,engine.request("docx").data());
            return version;
        },saved->{savingDraft=false;if(path.equals(draft)){snapshotAt=saved;label();}});
    }
    private void clearDraft(){
        Path path=draft;draft=null;snapshotAt=0;edits=0;savingDraft=false;
        autosave.stop();
        if(path!=null&&!failed)queue.execute(()->{
            try{Files.deleteIfExists(path);}catch(IOException ex){System.err.println("Could not remove a saved document draft.");}
        });
    }
    private void recover(){
        if(drafts==null||busy||!discard())return;
        work("Looking for drafts",drafts::list,paths->{
            if(paths.isEmpty()){JOptionPane.showMessageDialog(this,"No local drafts for this account.");return;}
            JComboBox<String> choice=new JComboBox<>();
            for(Path path:paths)choice.addItem(new Date(path.toFile().lastModified()).toString());
            if(!confirm("Recover document",new Object[]{"Draft saved on this computer",choice}))return;
            Path path=paths.get(choice.getSelectedIndex());
            work("Recovering draft",()->{
                var recovered=drafts.read(path);
                Entry source=recovered.metadata().protectedBy();
                if(source!=null)library.latest(source);
                return recovered;
            },data->load(data::content,false,data.metadata().entry(),data.metadata().title(),path,data.metadata().source()));
        });
    }

    private void tool(String tab,String group,String label,Runnable run){
        ribbon.add(tab,group,StudioRibbon.button(label,()->{if(!busy)run.run();}));
    }
    private void commands(String tab,String group,String... names){
        for(int i=0;i<names.length;i+=2){
            String command=names[i+1];
            JButton button=StudioRibbon.button(names[i],()->command(command,Map.of()));
            styles.put(command,button);
            ribbon.add(tab,group,button);
        }
    }
    private void buildRibbon(){
        // Keep File and editing commands inline on typical laptop displays.
        ribbon.addComponentListener(new ComponentAdapter(){
            @Override public void componentResized(ComponentEvent event){
                ribbon.autoCompact(getWidth()<800||getHeight()<480);
            }
        });
        JPanel quick=new JPanel(new FlowLayout(FlowLayout.RIGHT,4,0));quick.setOpaque(false);
        quick.add(StudioRibbon.button("Save",()->save(false)));
        quick.add(StudioRibbon.button("Print",this::printDocument));
        ribbon.outputActions(quick);
        tool("File","Documents","New",this::blank);
        tool("File","Documents","Open shared",this::browse);
        tool("File","Documents","Recent",()->browse(true));
        tool("File","Documents","Import Word",this::importWord);
        tool("File","Documents","Document Queue",this::chooseQueued);
        tool("File","Library","Save",()->save(false));
        tool("File","Library","Save As",()->save(true));
        tool("File","Library","History",this::history);
        tool("File","Library","Recover",this::recover);
        tool("File","Export","Word copy",()->export("docx"));
        tool("File","Export","PDF",()->export("pdf"));
        tool("File","Export","Print preview",this::printDocument);
        tool("File","Documents","Close",()->{if(discard())reset();});
        commands("Home","Edit","Undo","Undo","Redo","Redo");
        tool("Home","Clipboard","Cut",()->copy(true));
        tool("Home","Clipboard","Copy",()->copy(false));
        tool("Home","Clipboard","Paste",()->paste(false));
        tool("Home","Clipboard","Paste text",()->paste(true));
        tool("Home","Styles","Copy format",()->edit("copyFormat",false));
        tool("Home","Styles","Apply format",()->edit("applyFormat",true));
        font.setSelectedItem("Liberation Serif");
        font.addActionListener(e->{if(!synchronizing)command("CharFontName",arg("CharFontName.FamilyName","string",font.getSelectedItem()));});
        size.setEditable(true);size.setSelectedItem("12");
        size.addActionListener(e->{try{
            if(synchronizing)return;
            double n=Double.parseDouble(String.valueOf(size.getSelectedItem()));
            if(n>=1&&n<=999)command("FontHeight",arg("FontHeight.Height","float",n));
        }catch(NumberFormatException ignored){}});
        JPanel formatting=new JPanel(new FlowLayout(FlowLayout.LEFT,5,2));
        formatting.putClientProperty("studio.ribbon.keepInline",true);
        formatting.setOpaque(false);
        formatting.add(StudioRibbon.field("Font",font,165));
        formatting.add(StudioRibbon.field("Size",size,76));
        for(String name:List.of("Bold","Italic","Underline")){
            JButton b=StudioRibbon.button(name.substring(0,1),()->command(name,Map.of()));
            b.setToolTipText(name);b.getAccessibleContext().setAccessibleName(name);
            b.setPreferredSize(new Dimension(42,38));b.setFocusable(false);
            b.setFont(StudioVisuals.font(name.equals("Italic")?Font.ITALIC:Font.BOLD,17));
            if(name.equals("Underline"))b.setText("<html><u>U</u></html>");
            styles.put(name,b);formatting.add(b);
        }
        ribbon.add("Home","Font",formatting);
        commands("Home","Text","Strike","Strikeout",
                "Superscript","SuperScript","Subscript","SubScript","Clear","ResetAttributes");
        tool("Home","Text","Colour",()->colour("Color"));
        tool("Home","Text","Highlight",()->colour("CharBackColor"));
        commands("Home","Paragraph","Left","LeftPara","Centre","CenterPara","Right","RightPara","Justify","JustifyPara",
                "Bullets","DefaultBullet","Numbering","DefaultNumbering","Indent","IncrementIndent","Outdent","DecrementIndent");
        commands("Home","Spacing","Single","SpacePara1","1.5","SpacePara15","Double","SpacePara2");
        for(String style:List.of("Normal","Heading 1","Heading 2","Heading 3","Title"))
            tool("Home","Styles",style,()->{
                var args=arg("Style","string",style.equals("Normal")?"Default Paragraph Style":style);
                args.putAll(arg("FamilyName","string","ParagraphStyles"));command("StyleApply",args);
            });
        tool("Insert","Content","Picture",this::picture);
        tool("Insert","Content","Table",this::table);
        tool("Insert","Content","Link",()->{
            JTextField url=new JTextField("https://",30),text=new JTextField();
            if(confirm("Insert hyperlink",new Object[]{"Address",url,"Display text if nothing is selected",text}))
                edit("hyperlink",true,"url",url.getText().strip(),"text",text.getText());
        });
        tool("Insert","Content","Symbol",()->{
            Object symbol=JOptionPane.showInputDialog(this,"Symbol",NAME,JOptionPane.PLAIN_MESSAGE,null,
                    "© ® ™ ° ± × ÷ € £ ¥ • … – — ✓ ★ → ← ↔ ½ ¼ ¾ § ¶ µ Ω α β π".split(" "),"©");
            if(symbol!=null)insert("text/plain;charset=utf-8",symbol.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        });
        tool("Insert","Page","Header",()->edit("header",true));
        tool("Insert","Page","Footer",()->edit("footer",true));
        commands("Insert","Tables","Row below","InsertRowsAfter","Column right","InsertColumnsAfter",
                "Delete row","DeleteRows","Delete column","DeleteColumns","Merge cells","MergeCells");
        tool("Insert","Tables","Cell colour",()->{
            Color fill=JColorChooser.showDialog(this,"Cell shading",Color.WHITE);
            if(fill!=null)edit("cell",true,"colour",fill.getRGB()&0xffffff);
        });
        tool("Insert","Tables","Cell borders",()->{
            Color line=JColorChooser.showDialog(this,"Cell border colour",Color.BLACK);
            if(line!=null)edit("cell",true,"border",line.getRGB()&0xffffff,"weight",22);
        });
        commands("Insert","Page","Page break","InsertPagebreak","Page number","InsertPageNumberField","Date","InsertDateField");
        tool("Layout","Page","Page setup",()->{
            if(ready())work("Reading layout",()->engine.request("layout").header(),info->{
                var layout=WordPageSetup.show(this,info);
                if(layout!=null)edit("applyLayout",true,"args",layout);
            });
        });
        tool("Layout","Page","Paragraph",()->{
            var args=WordPageSetup.paragraph(this);
            if(args!=null)edit("paragraph",true,"args",args);
        });
        commands("Layout","Page","Rotate page","ToggleOrientation","Column break","InsertColumnBreak");
        tool("Layout","Page","New section",()->edit("section",true));
        tool("Layout","Picture","Size and crop",this::formatPicture);
        commands("Layout","Picture","In line","SetAnchorToChar","Wrap","WrapOn","No wrap","WrapOff");
        tool("Review","Text","Find",()->find(false));
        tool("Review","Text","Replace all",()->find(true));
        commands("Review","Proofing","Spellcheck","SpellOnline");
        tool("Review","Proofing","Check word",this::spell);
        tool("Review","Proofing","Word count",()->{
            if(ready())work("Counting words",()->engine.request("stats").header(),info->
                    JOptionPane.showMessageDialog(this,info.get("words")+" words, "+info.get("characters")+" characters"));
        });
        for(int n:new int[]{75,100,125,150,200})tool("View","Zoom",n+"%",()->zoom(n));
        tool("View","Zoom","Page width",()->zoom(canvas.fit(false)));
        tool("View","Zoom","Whole page",()->zoom(canvas.fit(true)));
        tool("View","Pages","Previous",()->canvas.go(canvas.currentPage()-1));
        tool("View","Pages","Next",()->canvas.go(canvas.currentPage()+1));
        tool("View","Pages","Print preview",this::printDocument);
        tool("View","Pages","Ruler",()->scroll.setColumnHeaderView(ruler.getParent()==null?ruler:null));
    }

    private static Map<String,Object> arg(String name,String type,Object value){
        Map<String,Object> args=new LinkedHashMap<>();
        args.put(name,Map.of("type",type,"value",String.valueOf(value)));
        return args;
    }
    private void zoom(int percent){if(ready()){zoom=percent;canvas.zoom(percent);}}
    private void colour(String property){
        Color selected=JColorChooser.showDialog(this,"Text colour",Color.BLACK);
        if(selected!=null)command(property,arg(property,"long",selected.getRGB()&0xffffff));
    }
    private void table(){
        var cols=new JSpinner(new SpinnerNumberModel(3,1,50,1));
        var rows=new JSpinner(new SpinnerNumberModel(3,1,200,1));
        if(!confirm("Insert table",new Object[]{"Columns",cols,"Rows",rows}))return;
        var args=arg("Columns","short",cols.getValue());args.putAll(arg("Rows","short",rows.getValue()));
        command("InsertTable",args);
    }
    private void find(boolean replace){
        var search=new JTextField(24);var text=new JTextField(24);
        if(!confirm(replace?"Replace all":"Find",replace?new Object[]{"Find",search,"Replace with",text}:new Object[]{"Find",search})||search.getText().isEmpty())return;
        if(replace){edit("replace",true,"search",search.getText(),"text",text.getText());return;}
        var args=arg("SearchItem.SearchString","string",search.getText());
        args.putAll(arg("SearchItem.Command","unsigned short",0));
        command("ExecuteSearch",args,false);
    }
    private void spell(){
        if(ready())work("Checking spelling",()->engine.request("spell").header(),result->{
            String word=result.get("word").getAsString();
            if(result.get("valid").getAsBoolean()){JOptionPane.showMessageDialog(this,"Spelling looks correct for “"+word+"”.");return;}
            var suggestions=new JComboBox<String>();
            for(var item:result.getAsJsonArray("suggestions"))suggestions.addItem(item.getAsString());
            suggestions.setEditable(true);
            if(confirm("Spelling",new Object[]{"Replace “"+word+"” with",suggestions})&&suggestions.getSelectedItem()!=null)
                insert("text/plain;charset=utf-8",suggestions.getSelectedItem().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        });
    }
    private record ClipboardText(String text,String html) implements Transferable {
        @Override public DataFlavor[] getTransferDataFlavors(){
            return new DataFlavor[]{DataFlavor.stringFlavor,DataFlavor.allHtmlFlavor};
        }
        @Override public boolean isDataFlavorSupported(DataFlavor flavor){
            return DataFlavor.stringFlavor.equals(flavor)||DataFlavor.allHtmlFlavor.equals(flavor);
        }
        @Override public Object getTransferData(DataFlavor flavor)throws UnsupportedFlavorException{
            if(!isDataFlavorSupported(flavor))throw new UnsupportedFlavorException(flavor);
            return DataFlavor.stringFlavor.equals(flavor)?text:html;
        }
    }
    private void copy(boolean cut){
        if(!ready())return;
        work("Copying",()->engine.request("copy").header(),result->{
            String text=result.get("text").getAsString();
            if(!text.isEmpty()){
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new ClipboardText(text,result.get("html").getAsString()),null);
                if(cut)command("Delete",Map.of());
            }
        });
    }
    private void paste(boolean plain){
        if(!ready())return;
        try{
            Transferable clip=Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null);
            if(!plain&&clip.isDataFlavorSupported(DataFlavor.allHtmlFlavor)){
                String html=(String)clip.getTransferData(DataFlavor.allHtmlFlavor);
                if(!html.isBlank()&&!html.toLowerCase(Locale.ROOT).matches("(?s).*(<img|<object|<script|<link|<iframe|url\\(|@import).*")){
                    insert("text/html",html.getBytes(java.nio.charset.StandardCharsets.UTF_8));return;
                }
            }
            String text=(String)clip.getTransferData(DataFlavor.stringFlavor);
            insert("text/plain;charset=utf-8",text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }catch(Exception e){error(e);}
    }
    private void formatPicture(){
        if(!ready())return;
        work("Finding pictures",()->engine.request("images").header(),images->{
            var names=new ArrayList<String>();
            images.getAsJsonArray("names").forEach(item->names.add(item.getAsString()));
            if(names.isEmpty()){JOptionPane.showMessageDialog(this,"Insert a picture first.");return;}
            String selected=images.get("selected").getAsString();
            Object name=names.size()==1?names.get(0):JOptionPane.showInputDialog(this,"Picture",NAME,
                    JOptionPane.PLAIN_MESSAGE,null,names.toArray(),names.contains(selected)?selected:names.get(0));
            if(name!=null)work("Reading picture",()->engine.request("imageInfo","image",name).header(),data->{
                var values=WordPageSetup.image(this,data);
                if(values!=null)edit("imageFormat",true,"image",name,"args",values);
            });
        });
    }
    private void picture(){
        if(!ready())return;
        JFileChooser chooser=new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("Pictures","png","jpg","jpeg"));
        if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        Path file=chooser.getSelectedFile().toPath();
        run(()->readFile(file),bytes->insert(file.toString().toLowerCase(Locale.ROOT).endsWith(".png")?"image/png":"image/jpeg",bytes));
    }
    private void insert(String type,byte[] bytes){
        edit("paste",true,"mime",type,"data",Base64.getEncoder().encodeToString(bytes));
    }
    private void command(String name,Map<String,Object> args){command(name,args,true);}
    private void command(String name,Map<String,Object> args,boolean change){edit("command",change,"name",name,"args",args);}
    private void edit(String op,boolean change,Object... args){
        if(!ready())return;
        if(change){dirty=true;edits++;if(!autosave.isRunning())autosave.start();label();}
        canvas.requestFocusInWindow();
        run(()->engine.request(op,args),ignored->refresh.restart());
    }
    @Override public void input(String op,int[] args,boolean change){
        edit(op,change,"args",op.equals("key")?new int[][]{args}:args);
    }
    @Override public void shortcut(int key,boolean shift){
        switch(key){
            case KeyEvent.VK_S->save(shift);
            case KeyEvent.VK_P->printDocument();
            case KeyEvent.VK_O->browse();
            case KeyEvent.VK_N->blank();
            case KeyEvent.VK_C->copy(false);
            case KeyEvent.VK_X->copy(true);
            case KeyEvent.VK_V->paste(shift);
            case KeyEvent.VK_A->command("SelectAll",Map.of(),false);
            case KeyEvent.VK_F->find(false);
            case KeyEvent.VK_H->find(true);
            case KeyEvent.VK_B->command("Bold",Map.of());
            case KeyEvent.VK_I->command("Italic",Map.of());
            case KeyEvent.VK_U->command("Underline",Map.of());
            case KeyEvent.VK_L->command(shift?"DefaultBullet":"LeftPara",Map.of());
            case KeyEvent.VK_E->command("CenterPara",Map.of());
            case KeyEvent.VK_R->command("RightPara",Map.of());
            case KeyEvent.VK_J->command("JustifyPara",Map.of());
            case KeyEvent.VK_M->command(shift?"DecrementIndent":"IncrementIndent",Map.of());
            case KeyEvent.VK_1->command("SpacePara1",Map.of());
            case KeyEvent.VK_2->command("SpacePara2",Map.of());
            case KeyEvent.VK_5->command("SpacePara15",Map.of());
            case KeyEvent.VK_SPACE->command("ResetAttributes",Map.of());
            case KeyEvent.VK_W->{if(discard())reset();}
            case KeyEvent.VK_Z->command(shift?"Redo":"Undo",Map.of());
            case KeyEvent.VK_Y->command("Redo",Map.of());
        }
    }
    private void update(JsonObject events){
        canvas.update(events);
        if(events.has("0")||events.has("13"))refresh.restart();
        for(var e:events.entrySet()){
            if(!e.getKey().startsWith(".uno:"))continue;
            String value=e.getValue().getAsString();
            String state=value.substring(value.indexOf('=')+1);
            String name=e.getKey().substring(5);
            synchronizing=true;
            try{
                if(name.equals("CharFontName"))font.setSelectedItem(state);
                if(name.equals("FontHeight"))size.setSelectedItem(state);
            }finally{synchronizing=false;}
            if(name.equals("StateWordCount"))words.setText(state);
            JButton button=styles.get(name);
            if(button!=null)button.setSelected("true".equals(state));
        }
    }
    private void poll(){
        if(!ready()||polling||!isShowing())return;
        polling=true;
        run(()->engine.request("poll"),v->polling=false);
    }
    @Override public void render(Rectangle r,double scale){
        if(!ready())return;
        if(rendering){redraw=true;return;}
        rendering=true;
        run(()->{
            var page=engine.request("page").header();
            var image=engine.render((int)(r.x/scale),(int)(r.y/scale),(int)Math.round(r.width/scale),
                    (int)Math.round(r.height/scale),r.width,r.height);
            return (Runnable)()->{
                canvas.layoutPage(page);
                canvas.rendered(image,r,scale);
                position.setText("Page "+canvas.currentPage()+" of "+canvas.count()+"    "+zoom+"%");
            };
        },done->{rendering=false;done.run();if(redraw){redraw=false;refresh.restart();}});
    }

    private boolean ready(){return engine!=null&&!busy&&!failed;}
    private void dismissContent(){
        if(preview!=null)preview.dismiss();
        if(prompt!=null)prompt.dispose();
    }
    private boolean confirm(String caption,Object controls){
        int token=generation;
        var choices=new JOptionPane(controls,JOptionPane.PLAIN_MESSAGE,JOptionPane.OK_CANCEL_OPTION);
        prompt=choices.createDialog(this,caption);
        try{prompt.setVisible(true);}
        finally{prompt.dispose();prompt=null;}
        return token==generation&&!closingForAccess&&Integer.valueOf(JOptionPane.OK_OPTION).equals(choices.getValue());
    }
    private void label(){
        status.setText(engine==null?"Open a shared document or start a new one.":title+
                (current==null?"":"  •  "+current.store().name())+(dirty?edits==snapshotAt?"  •  Local draft only":"  •  Unsaved changes":current==null?"  •  Local":"  •  Saved to shared library  •  "+current.savedAt()));
    }
    private void error(Throwable ex){
        JOptionPane.showMessageDialog(this,ex.getMessage()==null?"Document operation failed.":ex.getMessage(),NAME,JOptionPane.ERROR_MESSAGE);
    }
    private <T> void run(Callable<T> task,Consumer<T> done){
        int token=generation;
        queue.execute(()->{
            if(token!=generation)return;
            try{
                T result=task.call();
                SwingUtilities.invokeLater(()->{
                    if(token==generation&&!closingForAccess)done.accept(result);
                    else if(result instanceof WordEngine unused)CompletableFuture.runAsync(unused::close);
                });
            }catch(Exception ex){
                SwingUtilities.invokeLater(()->{
                    if(token!=generation||closingForAccess)return;
                    if(denied(ex)&&(!"PERMISSION_DENIED".equals(((services.LanApiClient.LanApiException)ex).code())||
                            metadata().protectedBy()!=null)){
                        closeForAccess((services.LanApiClient.LanApiException)ex);
                        return;
                    }
                    if(failed&&!busy)return;
                    if(engine!=null&&!engine.alive()){
                        failed=true;autosave.stop();
                    }
                    if(savingDraft){savingDraft=false;autosave.stop();}
                    busy=false;canvas.setEnabled(!failed);label();
                    if(ready()&&current!=null&&ex instanceof services.LanApiClient.LanApiException api&&"TEMPLATE_CONFLICT".equals(api.code())){
                        resolveConflict(current);
                    }else error(ex);
                });
            }
        });
    }
    private void resolveConflict(Entry original){
        int token=generation;
        work("Checking the latest revision",()->library.latest(original),latest->{
            int choice=JOptionPane.showOptionDialog(this,
                    new Object[]{"Your changes haven’t been saved to the library.",
                            "Staff "+latest.editor()+" saved the shared document on "+latest.savedAt()+".",
                            "Save a separate copy to keep both versions."},
                    "Document changed",JOptionPane.DEFAULT_OPTION,JOptionPane.WARNING_MESSAGE,null,
                    new Object[]{"Save a copy","Reopen latest","Keep editing"},"Keep editing");
            if(token!=generation||closingForAccess)return;
            if(choice==0)save(true);
            if(choice==1&&discard()&&token==generation)
                load(()->library.open(latest,()->token==generation),false,latest,latest.name());
        });
    }
    private <T> void work(String message,Callable<T> task,Consumer<T> done){
        if(busy)return;
        busy=true;canvas.setEnabled(false);status.setText(message+"…");
        run(task,value->{
            busy=false;canvas.setEnabled(true);label();done.accept(value);refresh.restart();
            if(ready()&&canvas.isShowing())canvas.requestFocusInWindow();
        });
    }
    private static byte[] readFile(Path path)throws IOException{
        if(Files.size(path)>PublicationFiles.MAX_BYTES)throw new IOException("Choose a file up to 48 MiB.");
        return Files.readAllBytes(path);
    }
    private void blank(){if(discard())load(()->null,false,null,"Untitled");}
    private void importWord(){
        if(!discard())return;
        JFileChooser chooser=new JFileChooser();
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.setFileFilter(new FileNameExtensionFilter("Word documents","doc","docx"));
        if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        openWordCopy(chooser.getSelectedFile().toPath());
    }
    private void chooseQueued(){
        var files=StudioDocumentQueuePanel.pick(this,DocumentQueueFiles.Item::word,false);
        if(!files.isEmpty())importQueued(files.get(0).path());
    }
    void importQueued(Path file){if(discard())openWordCopy(file);}
    private void openWordCopy(Path file){
        String name=file.getFileName().toString();
        if(!name.matches("(?i).+\\.docx?")){error(new IOException("Choose a DOC or DOCX file."));return;}
        if(!confirm("Import a copy","Word layout and review features can change during conversion.\nKeep the original and review the preview before printing."))return;
        load(()->readFile(file),name.toLowerCase(Locale.ROOT).endsWith(".doc"),null,name.replaceFirst("(?i)\\.docx?$",""));
    }
    private void load(Callable<byte[]> bytes,boolean legacy,Entry entry,String name){
        load(bytes,legacy,entry,name,null,null);
    }
    private void load(Callable<byte[]> bytes,boolean legacy,Entry entry,String name,Path recovered,Entry origin){
        int token=generation;
        work("Opening document",()->new WordEngine(bytes.call(),legacy,events->SwingUtilities.invokeLater(()->{
            if(token==generation&&!closingForAccess)update(events);
        })),opened->{
            WordEngine prior=engine;
            if(prior!=null)queue.execute(prior::close);
            if(!Objects.equals(draft,recovered))clearDraft();
            engine=opened;current=entry;title=name;dirty=recovered!=null;failed=false;draft=recovered;
            source=origin;
            if(metadata().protectedBy()==null)accessTimer.stop();else accessTimer.restart();
            remember(entry);
            canvas.setEnabled(true);polling=false;rendering=false;
            synchronizing=true;
            try{
                Object selected=font.getSelectedItem();
                font.setModel(new DefaultComboBoxModel<>(publishing.PublicationFonts.names()));
                font.setSelectedItem(selected);
            }finally{synchronizing=false;}
            canvas.clear();canvas.layoutPage(opened.initial());canvas.update(opened.initial().getAsJsonObject("events"));
            views.show(body,"edit");ribbon.setVisible(true);ribbon.select("Home");
            scroll.getViewport().setViewPosition(new Point());
            canvas.requestFocusInWindow();label();refresh.restart();
            if(opened.initial().getAsJsonObject("events").has("fontErrors"))
                JOptionPane.showMessageDialog(this,"Some shared fonts could not be loaded. Check page breaks in Print preview.");
        });
    }
    private void remember(Entry entry){
        DocumentDrafts storage=drafts;
        if(storage!=null&&entry!=null)queue.execute(()->{
            try{storage.remember(entry);}catch(IOException ignored){/* The server save already succeeded. */}
        });
    }
    private void browse(){browse(false);}
    private void browse(boolean recent){
        if(busy)return;
        work("Opening shared library",()->{
            List<Entry> authorized=library.list().entries();
            return recent&&drafts!=null?drafts.recent(authorized):authorized;
        },entries->{
            Entry selected=pick(recent?"Recent documents":"Shared documents",entries);
            if(selected==null||!discard())return;
            int choice=selected.template()?JOptionPane.showOptionDialog(this,"Use this template for a new document?",
                    NAME,JOptionPane.DEFAULT_OPTION,JOptionPane.QUESTION_MESSAGE,null,
                    new Object[]{"New from template","Edit template"},"New from template"):1;
            if(choice<0)return;
            boolean copy=choice==0;
            int token=generation;
            load(()->library.open(selected,()->token==generation),false,copy?null:selected,selected.name(),null,copy?selected:null);
        });
    }
    private Entry pick(String caption,List<Entry> entries){
        if(entries.isEmpty()){JOptionPane.showMessageDialog(this,"No saved documents here yet.",caption,JOptionPane.INFORMATION_MESSAGE);return null;}
        JTextField search=new JTextField();
        DefaultListModel<Entry> model=new DefaultListModel<>();
        JList<Entry> list=new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setVisibleRowCount(10);
        Runnable filter=()->{
            String term=search.getText().strip().toLowerCase(Locale.ROOT);
            model.clear();
            for(Entry entry:entries)if(entry.toString().toLowerCase(Locale.ROOT).contains(term))model.addElement(entry);
            if(!model.isEmpty())list.setSelectedIndex(0);
        };
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener(){
            public void insertUpdate(javax.swing.event.DocumentEvent e){filter.run();}
            public void removeUpdate(javax.swing.event.DocumentEvent e){filter.run();}
            public void changedUpdate(javax.swing.event.DocumentEvent e){filter.run();}
        });
        filter.run();
        var pane=new JScrollPane(list);pane.setPreferredSize(new Dimension(540,280));
        return confirm(caption,new Object[]{"Search by name or store",search,pane})?list.getSelectedValue():null;
    }
    private void history(){
        if(current==null||!ready())return;
        Entry head=current;
        work("Loading versions",()->library.history(head),entries->{
            Entry version=pick("Previous versions",entries);
            if(version==null||!discard())return;
            int token=generation;
            int choice=JOptionPane.showOptionDialog(this,"Restore the selected version of "+head.name()+"?",
                    "Document history",JOptionPane.DEFAULT_OPTION,JOptionPane.QUESTION_MESSAGE,null,
                    new Object[]{"Open a copy","Restore to library","Cancel"},"Open a copy");
            if(choice==0)load(()->library.open(version,()->token==generation),false,null,version.name()+" restored",null,version);
            if(choice==1)work("Restoring version",()->{
                byte[] data=library.open(version,()->token==generation);
                Entry saved=library.save(data,head,head.store(),head.name(),head.template(),()->token==generation);
                return (Runnable)()->load(()->data,false,saved,saved.name());
            },Runnable::run);
        });
    }
    private void save(boolean copy){
        if(!ready())return;
        if(!copy&&current!=null){commit(current,current.store(),title,current.template());return;}
        work("Loading stores",library::list,catalog->{
            JTextField name=new JTextField(title,25);
            JComboBox<Store> stores=new JComboBox<>(catalog.stores().toArray(Store[]::new));
            for(Store store:catalog.stores())if(store.id()==catalog.defaultStore())stores.setSelectedItem(store);
            JCheckBox template=new JCheckBox("Reusable template");
            if(confirm("Save to shared library",new Object[]{"Name",name,"Store",stores,template}))
                commit(null,(Store)stores.getSelectedItem(),name.getText(),template.isSelected());
        });
    }
    private void commit(Entry previous,Store store,String name,boolean template){
        if(!ready())return;
        int token=generation;
        work("Saving to shared library",()->library.save(engine.request("docx").data(),previous,store,name,template,
                ()->token==generation),saved->{current=saved;source=null;accessTimer.restart();title=saved.name();dirty=false;clearDraft();remember(saved);label();});
    }
    private void export(String format){
        if(!ready())return;
        JFileChooser chooser=new JFileChooser();
        chooser.setSelectedFile(new File(title+"."+format));
        if(chooser.showSaveDialog(this)!=JFileChooser.APPROVE_OPTION)return;
        Path file=chooser.getSelectedFile().toPath().toAbsolutePath();
        if(!file.toString().toLowerCase(Locale.ROOT).endsWith("."+format))file=Path.of(file+"."+format);
        Path target=file;
        if(Files.exists(target)&&!confirm("Replace file?","Replace "+target.getFileName()+"?"))return;
        work("Exporting",()->{
            byte[] data=engine.request(format).data();
            Path tmp=Files.createTempFile(target.getParent(),".studio-export-",".tmp");
            try{
                Files.write(tmp,data);
                Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }finally{Files.deleteIfExists(tmp);}
            return target;
        },path->status.setText("Exported local copy  •  "+path.getFileName()+(dirty?"  •  Unsaved changes":"")));
    }
    void printDocument(){
        if(ready()&&preview==null)work("Preparing print preview",()->engine.request("pdf").data(),pdf->{
            preview=new DocumentPreview();
            try{preview.show(this,pdf);}finally{preview=null;}
        });
    }
    boolean discard(){
        if(busy){JOptionPane.showMessageDialog(this,"Wait for the document operation to finish.");return false;}
        return !dirty||confirm("Unsaved document","Discard unsaved changes to "+title+"?");
    }
    void reset(){
        generation++;
        dismissContent();
        accessTimer.stop();checkingAccess=false;closingForAccess=false;source=null;
        clearDraft();failed=false;
        WordEngine prior=engine;
        engine=null;current=null;title="Untitled";busy=false;dirty=false;rendering=false;polling=false;redraw=false;
        if(prior!=null)queue.execute(prior::close);
        canvas.clear();views.show(body,"start");ribbon.setVisible(false);label();words.setText("");position.setText("");
    }
    void shutdown(){
        if(queue.isShutdown())return;
        poll.stop();refresh.stop();reset();queue.shutdown();
        // A daemon editor queue alone can leave a session alive when the last window closes.
        Thread cleanup=new Thread(()->{
            try{if(!queue.awaitTermination(10,TimeUnit.SECONDS))queue.shutdownNow();}
            catch(InterruptedException ex){Thread.currentThread().interrupt();}
        },"Finish document cleanup");
        cleanup.setDaemon(false);
        cleanup.start();
    }
}
