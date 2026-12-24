package gy.deckers.studio;

import com.google.gson.JsonObject;
import publishing.StudioDriveIdentity;
import services.LanApiClient;
import javax.swing.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** One participant per open editor. Swing owns editor state, workers own network I/O. */
final class LiveTemplate {
    record Target(String kind,String id,int store) {
        static Target resolve(String kind,Path file,StoreTemplateFolders folders,StudioDriveIdentity drive){
            if(file==null)return null;
            if(drive!=null){
                drive.validate();
                // An exported copy can still have the original identity embedded.
                // Mapped drives and UNC shares both start with the owner store folder.
                Path absolute=file.toAbsolutePath().normalize();
                if(absolute.getNameCount()<2||!absolute.getName(0).toString().matches("[1-9][0-9]{0,8}"))return null;
                return kind.equals(drive.kind)?new Target(kind,drive.id,Integer.parseInt(drive.storageStoreId)):null;
            }
            if(folders==null)return null;
            var row=folders.metadata(file);
            return row.has("id")&&row.has("storageStoreId")
                    ?new Target(kind,row.get("id").getAsString(),row.get("storageStoreId").getAsInt()):null;
        }
    }
    // Capture only immutable inputs on Swing. Each revision is encoded once on a worker.
    static final class Snapshot {
        private Callable<Map<String,String>> encode;
        private Map<String,String> data;
        Snapshot(Callable<Map<String,String>> encode){this.encode=encode;}
        synchronized Map<String,String> read()throws Exception{
            if(data==null){data=encode.call();encode=null;}
            return data;
        }
    }
    interface Update {void apply()throws Exception;}
    interface Editor {
        Snapshot capture() throws Exception;
        Update prepare(Map<String,String> local,Map<String,String> next)throws Exception;
        boolean busy();
        default boolean interacting(){return false;}
    }
    interface Transport { JsonObject send(JsonObject body)throws Exception; }
    private final Editor editor;
    private final JLabel status;
    private final Transport transport;
    private final javax.swing.Timer timer;
    private final Supplier<Path> path;
    private final Supplier<Target> resolve;
    private Path file;
    private Session session;
    private CompletableFuture<?> leaving=CompletableFuture.completedFuture(null);
    private static final Set<CompletableFuture<?>> closing=ConcurrentHashMap.newKeySet();

    LiveTemplate(Editor editor,JLabel status,Supplier<Path> path,Supplier<Target> resolve){
        this(editor,status,path,resolve,LanApiClient::studioTemplates);
    }
    LiveTemplate(Editor editor,JLabel status,Supplier<Path> path,Supplier<Target> resolve,Transport transport){
        this.editor=editor;this.status=status;this.path=path;this.resolve=resolve;this.transport=transport;
        timer=new javax.swing.Timer(500,e->tick());
    }
    void start(){timer.start();}
    void stop(){timer.stop();detach();}
    void detach(){
        file=null;
        if(session==null)return;
        Session old=session;
        session=null;
        var leave=old.pending.handleAsync((ignored,error)->{
            try{transport.send(old.request("LIVE_LEAVE"));}catch(Exception unavailable){/* server lease expires */}
            return true;
        });
        leaving=leave;
        closing.add(leave);
        leave.whenComplete((ignored,error)->closing.remove(leave));
        status.setText("Live session closed");
    }
    static void awaitLeaves(){
        try{CompletableFuture.allOf(closing.toArray(CompletableFuture[]::new)).get(2,TimeUnit.SECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(Exception unavailable){/* bounded shutdown */}
    }
    void tick(){
        Path current=path.get();
        if(!Objects.equals(current,file)){
            detach();
            file=current;
            if(current!=null){
                if(!leaving.isDone()){file=null;return;}
                var target=resolve.get();
                if(target!=null){
                    session=new Session(target);
                    status.setText("Joining live template…");
                }
            }
        }
        if(session!=null)session.send();
    }
    private final class Session {
        final Target target;
        final String window=UUID.randomUUID().toString();
        String epoch;
        long version;
        Map<String,String> base=Map.of();
        CompletableFuture<?> pending=CompletableFuture.completedFuture(null);
        boolean waiting,expired;
        long retry;
        Session(Target target){this.target=target;}
        JsonObject request(String action){
            var body=new JsonObject();
            body.addProperty("kind",target.kind());body.addProperty("id",target.id());
            body.addProperty("storageStoreId",target.store());body.addProperty("window",window);
            body.addProperty("action",action);
            return body;
        }
        Snapshot acknowledged,opening;
        long nextIdlePoll;
        record Result(JsonObject reply,Map<String,String> state,Update update){}

        void send(){
            long now=System.currentTimeMillis();
            if(waiting||expired||now<retry)return;
            try{
                boolean joining=epoch==null;
                boolean busy=editor.busy();
                if(joining&&busy)return;
                Snapshot snapshot=busy?acknowledged:editor.capture();
                if(!joining&&snapshot==acknowledged&&now<nextIdlePoll)return;
                if(joining&&opening==null)opening=snapshot;
                var body=request(joining?"LIVE_JOIN":"LIVE_SYNC");
                if(!joining){body.addProperty("version",version);body.addProperty("epoch",epoch);}
                boolean defer=busy||editor.interacting();
                waiting=true;
                pending=CompletableFuture.supplyAsync(()->{
                    try{return exchange(body,snapshot,defer);}catch(Exception e){throw new CompletionException(e);}
                }).whenComplete((result,error)->SwingUtilities.invokeLater(()->{
                    waiting=false;
                    if(session!=this||!Objects.equals(file,path.get()))return;
                    try{
                        if(error!=null)throw new CompletionException(error);
                        receive(snapshot,result);
                    }catch(Exception e){failed(e);}
                }));
            }catch(Exception e){failed(e);}
        }

        private Result exchange(JsonObject body,Snapshot snapshot,boolean defer)throws Exception{
            Map<String,String> sent=snapshot==acknowledged?base:snapshot.read();
            if(sent!=base){
                var changes=new JsonObject();
                sent.forEach((k,v)->{if(!v.equals(base.get(k)))changes.addProperty(k,v);});
                for(String key:base.keySet())if(!sent.containsKey(key))changes.addProperty(key,"");
                if(changes.size()>0)body.add("changes",changes);
            }
            var reply=transport.send(body);
            if(reply.has("expired")||reply.get("accepted").getAsBoolean())return new Result(reply,sent,null);
            if(defer)return null;
            var remote=new LinkedHashMap<>(base);
            reply.getAsJsonObject("changes").entrySet().forEach(e->{
                String data=e.getValue().getAsString();
                if(data.isEmpty())remote.remove(e.getKey());else remote.put(e.getKey(),data);
            });
            var merged=LiveMerge.merge(epoch==null?opening.read():base,sent,remote);
            return new Result(reply,remote,sent.equals(merged)?null:editor.prepare(sent,merged));
        }
        void failed(Exception e){
            retry=System.currentTimeMillis()+2500;
            Throwable cause=e;
            while(cause.getCause()!=null)cause=cause.getCause();
            String message=cause.getMessage();
            if(message!=null&&message.startsWith("Preparing ")){
                retry=0;
                status.setText(message);
            }else status.setText("Live sync paused · "+(message==null?"Check connection":message));
        }
        void receive(Snapshot snapshot,Result result)throws Exception{
            if(result==null)return;
            JsonObject reply=result.reply();
            if(reply.has("expired")){
                expired=true;
                status.setText("Session ended · Reopen to join again");
                return;
            }
            if(reply.get("accepted").getAsBoolean())acknowledged=snapshot;
            else{
                // Never install a prepared remote state over an edit made while it was in flight.
                if(editor.busy()||editor.interacting()||editor.capture()!=snapshot)return;
                if(result.update()!=null)result.update().apply();
                acknowledged=null;
            }
            opening=null;
            base=result.state();
            epoch=reply.get("epoch").getAsString();
            version=reply.get("version").getAsLong();
            int count=reply.get("editors").getAsInt();
            nextIdlePoll=count==1?System.currentTimeMillis()+1800:0;
            String label="Live · "+count+(count==1?" editor":" editors")+" · Save to keep template changes";
            if(!label.equals(status.getText()))status.setText(label);
        }
    }
}
