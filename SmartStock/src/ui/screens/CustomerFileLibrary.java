package ui.screens;

import com.google.gson.*;
import services.CustomerFiles;
import services.LanApiClient;
import ui.helpers.ResponsiveTask;
import ui.helpers.SessionDataCache;
import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/** Account-scoped originals. Never use an image preview for a download or order. */
public final class CustomerFileLibrary extends JPanel {
    record Entry(String id,String name,long size,String date,String hash,boolean preview,boolean profile){
        public String toString(){return name+"   ·   "+String.format(Locale.ROOT,"%.2f MB",size/1048576d)+"   ·   "+date.substring(0,10)+(profile?"   ·   Profile":"");}
    }
    private final DefaultListModel<Entry> model=new DefaultListModel<>();
    private final JList<Entry> list=new JList<>(model);
    private final JTextField search=new JTextField();
    private final JLabel notice=new JLabel();
    private final Map<String,Icon> icons=new HashMap<>();
    private final Consumer<String> changed;
    private Entry[] entries={};
    private int customer;
    private volatile int version;
    private boolean busy;
    private final Map<Path,String> pending=new HashMap<>();

    CustomerFileLibrary(Consumer<String> changed){
        super(new BorderLayout(6,6));
        this.changed=changed;
        setBorder(BorderFactory.createEmptyBorder(10,10,10,10));
        var top=new JPanel(new BorderLayout(6,6));
        top.add(search);search.putClientProperty("JTextField.placeholderText","Search files");
        search.setToolTipText("Search by filename");
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener(){
            public void insertUpdate(javax.swing.event.DocumentEvent e){filter();}
            public void removeUpdate(javax.swing.event.DocumentEvent e){filter();}
            public void changedUpdate(javax.swing.event.DocumentEvent e){filter();}
        });
        var add=new JButton("Add files…");
        add.addActionListener(e->{
            if(customer==0||busy)return;
            var picker=new JFileChooser();picker.setMultiSelectionEnabled(true);
            if(picker.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)upload(Arrays.asList(picker.getSelectedFiles()));
        });
        top.add(add,BorderLayout.EAST);top.add(notice,BorderLayout.SOUTH);add(top,BorderLayout.NORTH);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(52);
        list.setCellRenderer(new DefaultListCellRenderer(){
            public Component getListCellRendererComponent(JList<?> l,Object value,int index,boolean selected,boolean focus){
                super.getListCellRendererComponent(l,value,index,selected,focus);
                if(value instanceof Entry file)setIcon(icons.getOrDefault(file.id(),UIManager.getIcon("FileView.fileIcon")));
                return this;
            }
        });
        var scroll=new JScrollPane(list);add(scroll);
        var drop=new TransferHandler(){
            public boolean canImport(TransferSupport s){return customer!=0&&!busy&&s.isDataFlavorSupported(DataFlavor.javaFileListFlavor);}
            public boolean importData(TransferSupport s){
                if(!canImport(s))return false;
                try{
                    List<?> items=(List<?>)s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
                    upload(items.stream().map(File.class::cast).toList());return true;
                }catch(Exception ex){notice.setText(ex.getMessage());return false;}
            }
        };
        list.setTransferHandler(drop);scroll.setTransferHandler(drop);
        var actions=new JPanel(new GridLayout(0,2,4,4));
        for(String action:List.of("Preview","Download original","Set as photo","Remove photo","Rename","Delete")){
            var button=new JButton(action);button.addActionListener(e->action(action));actions.add(button);
        }
        add(actions,BorderLayout.SOUTH);
        select(null);
    }
    private static JsonObject call(int account,String op,String id,Object... pairs)throws Exception{
        var body=new JsonObject();body.addProperty("customerId",account);body.addProperty("op",op);
        if(id!=null)body.addProperty("id",id);
        for(int i=0;i<pairs.length;i+=2)body.addProperty((String)pairs[i],pairs[i+1].toString());
        return LanApiClient.customerFiles(body);
    }
    private static Entry[] entries(JsonObject response){
        return new Gson().fromJson(response.get("files"),Entry[].class);
    }
    private static byte[] read(JsonObject result){return Base64.getDecoder().decode(result.get("bytes").getAsString());}
    private void filter(){
        String query=search.getText().strip().toLowerCase(Locale.ROOT);
        model.clear();
        for(var f:entries)if(f.name().toLowerCase(Locale.ROOT).contains(query))model.addElement(f);
    }
    void select(Integer id){
        int account=id==null?0:id;
        if(account!=customer){synchronized(pending){pending.clear();}search.setText("");}
        customer=account;
        int generation=++version;
        icons.clear();entries=new Entry[0];filter();
        notice.setText(account==0?"Save the account to add files.":"Loading files…");
        if(account==0)return;
        new SwingWorker<JsonObject,Void>(){
            protected JsonObject doInBackground()throws Exception{return call(account,"list",null);}
            protected void done(){
                if(generation!=version)return;
                try{
                    var data=get();entries=entries(data);filter();
                    notice.setText(entries.length+" files · Drop files here · 500 MB each");
                    loadIcons(account,generation,entries);
                }catch(Exception e){notice.setText(e.getCause()==null?e.getMessage():e.getCause().getMessage());}
            }
        }.execute();
    }
    private void loadIcons(int account,int generation,Entry[] files){
        new SwingWorker<Void,Void>(){
            protected Void doInBackground(){
                for(var f:files){
                    if(generation!=version)break;
                    if(f.preview())try{
                        var icon=fit(read(call(account,"preview",f.id())),44);
                        SwingUtilities.invokeLater(()->{if(version==generation){icons.put(f.id(),icon);list.repaint();}});
                    }catch(Exception ignored){/* retain file icon */}
                }
                return null;
            }
        }.execute();
    }
    private static Icon fit(byte[] bytes,int size){
        var icon=new ImageIcon(bytes);
        double ratio=Math.min(1d,(double)size/Math.max(icon.getIconWidth(),icon.getIconHeight()));
        return new ImageIcon(icon.getImage().getScaledInstance(Math.max(1,(int)(icon.getIconWidth()*ratio)),Math.max(1,(int)(icon.getIconHeight()*ratio)),Image.SCALE_SMOOTH));
    }
    private void upload(List<File> files){
        int account=customer;
        if(busy||account==0)return;
        busy=true;
        new SwingWorker<Void,String>(){
            protected Void doInBackground()throws Exception{
                for(File file:files){
                    Path path=file.toPath();
                    String id=UUID.randomUUID().toString();
                    synchronized(pending){id=pending.computeIfAbsent(path,k->UUID.randomUUID().toString());}
                    send(account,path,id,msg->publish(msg));
                    synchronized(pending){pending.remove(path);}remaining--;
                }
                return null;
            }
            protected void process(List<String> changes){if(customer==account)notice.setText(changes.get(changes.size()-1));}
            protected void done(){
                busy=false;
                if(customer==account)select(account);
                try{get();}catch(Exception e){
                    if(JOptionPane.showConfirmDialog(CustomerFileLibrary.this,e.getCause().getMessage()+"\nRetry remaining uploads?","Customer files",JOptionPane.YES_NO_OPTION)==0&&account==customer)
                        upload(files.subList(files.size()-remaining,files.size()));
                }
            }
            int remaining=files.size();
        }.execute();
    }
    static void send(int account,Path path,String id,Consumer<String> progress)throws Exception{
        long size=Files.size(path);
        String name=CustomerFiles.validate(path.getFileName().toString(),size);
        long offset=call(account,"begin",id,"name",name,"size",size).get("offset").getAsLong();
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(path)){
            for(long pos=0;pos<size;pos+=CustomerFiles.CHUNK){
                byte[] part=in.readNBytes(CustomerFiles.CHUNK);
                digest.update(part);
                if(pos>=offset)call(account,"chunk",id,"offset",pos,"bytes",Base64.getEncoder().encodeToString(part));
                progress.accept(name+" · "+((pos+part.length)*100/size)+"%");
            }
        }
        String hash=HexFormat.of().formatHex(digest.digest());
        if(!hash.equals(call(account,"finish",id,"hash",hash).get("hash").getAsString()))throw new IOException("Original verification failed.");
    }
    static void savePhoto(int customer,String input,String key)throws Exception{
        if(input==null||input.isBlank()||utils.ImageCacheManager.isRemoteImageUrl(input))return;
        String id=UUID.nameUUIDFromBytes(("customer-photo-"+key).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        try{
            send(customer,Path.of(input),id,msg->{});
            call(customer,"photo",id);
        }catch(Exception e){throw new IOException("Account saved. Photo could not be set. "+e.getMessage(),e);}
    }
    static String existing(String input){
        return input==null||input.isBlank()||utils.ImageCacheManager.isRemoteImageUrl(input)?input:null;
    }
    private static Path download(int account,Entry file,Path target)throws Exception{
        Path temp=Files.createTempFile(target.getParent(),"original-", ".part");
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            try(var out=Files.newOutputStream(temp)){
                for(long offset=0;offset<file.size();offset+=CustomerFiles.CHUNK){
                    byte[] data=read(call(account,"read",file.id(),"offset",offset));
                    digest.update(data);out.write(data);
                }
            }
            if(Files.size(temp)!=file.size()||!HexFormat.of().formatHex(digest.digest()).equals(file.hash()))throw new IOException("Download verification failed.");
            return Files.move(temp,target,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(temp);}
    }
    private void action(String action){
        int account=customer;
        if(busy||account==0)return;
        var file=list.getSelectedValue();
        if(file==null&&!action.equals("Remove photo")){notice.setText("Select a file first.");return;}
        try{
            if(action.equals("Download original")){
                var chooser=new JFileChooser();chooser.setSelectedFile(new File(file.name()));
                if(chooser.showSaveDialog(this)!=JFileChooser.APPROVE_OPTION)return;
                Path target=chooser.getSelectedFile().toPath().toAbsolutePath();
                if(Files.exists(target)&&JOptionPane.showConfirmDialog(this,"Replace "+target+"?","Download",JOptionPane.YES_NO_OPTION)!=0)return;
                ResponsiveTask.await(this,"Downloading original…",()->download(account,file,target));return;
            }
            if(action.equals("Preview")){
                var icon=ResponsiveTask.await(this,"Loading preview…",()->fit(read(call(account,"preview",file.id())),320));
                JOptionPane.showMessageDialog(this,new JLabel(icon),file.name(),JOptionPane.PLAIN_MESSAGE);return;
            }
            String op=switch(action){case "Rename"->"rename";case "Delete"->"delete";case "Remove photo"->"clear";default->"photo";};
            if(op.equals("delete")&&JOptionPane.showConfirmDialog(this,"Delete "+file.name()+" permanently?","Delete original",JOptionPane.YES_NO_OPTION)!=0)return;
            String name=op.equals("rename")?JOptionPane.showInputDialog(this,"Filename",file.name()):"";
            if(name==null)return;
            var response=ResponsiveTask.await(this,"Updating customer…",()->call(account,op,file==null?null:file.id(),"name",name));
            SessionDataCache.invalidate("customer-account:"+account);SessionDataCache.invalidate("customer-accounts:");
            if(account==customer){
                if(response.has("photo"))changed.accept(response.get("photo").getAsString());
                else if(op.equals("delete")&&file.profile())changed.accept("");
                select(account);
            }
        }catch(Exception e){JOptionPane.showMessageDialog(this,e.getMessage());}
    }
    public static Path choose(Component parent,int account)throws Exception{
        var options=ResponsiveTask.await(parent,"Loading customer files…",()->entries(call(account,"list",null)));
        if(options.length==0)throw new IOException("This customer has no saved files.");
        var file=(Entry)JOptionPane.showInputDialog(parent,"Choose an original","Customer files",JOptionPane.PLAIN_MESSAGE,null,options,options[0]);
        if(file==null)return null;
        return ResponsiveTask.await(parent,"Preparing attachment…",()->{
            Path folder=Files.createTempDirectory("customer-order-");
            folder.toFile().deleteOnExit();
            Path result=download(account,file,folder.resolve(file.name()));
            result.toFile().deleteOnExit();return result;
        });
    }
}
