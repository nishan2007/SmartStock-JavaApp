package services;

import com.google.gson.*;
import data.*;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static services.StorefrontService.*;
import static services.StudioUploadTransfer.*;

/** Background delivery and retention continue even if no workstation has the queue open. */
final class StudioDocumentService implements AutoCloseable {
    private final ScheduledExecutorService workers=Executors.newScheduledThreadPool(3,r->{
        var thread=new Thread(r,"studio-document-service");thread.setDaemon(true);return thread;
    });
    private final StudioDocumentQueue queue=new StudioDocumentQueue(EnvironmentProfile.active().file("studio-document-queue"),Clock.systemUTC());
    private volatile String intakeWarning="",archiveWarning="";
    private volatile boolean started;
    void start(){
        if(started)return;
        started=true;
        workers.scheduleWithFixedDelay(this::pull,0,20,TimeUnit.SECONDS);
        workers.scheduleWithFixedDelay(this::archivePending,0,10,TimeUnit.SECONDS);
        workers.scheduleWithFixedDelay(this::expire,0,1,TimeUnit.HOURS);
    }
    private boolean primary(){return started&&ServerRoleGuard.state()==ServerRoleGuard.State.PRIMARY;}
    private static void retry(String label,Exception e){
        System.err.println("Document "+label+" will retry: "+e.getClass().getSimpleName());
    }
    private void pull(){
        if(!primary())return;
        StorefrontConfig config=StorefrontRuntime.uploadConfig();
        if(config==null){intakeWarning="Online uploads are not enabled on this server.";return;}
        try{
            int store=DatabaseConfig.load().locationId();
            Path scanner=StudioUploadScanner.configured();
            if(scanner==null){intakeWarning="Document scanner unavailable. Online files are waiting for verification.";return;}
            var transfer=new StudioUploadTransfer(config,store);
            var jobs=transfer.call("pending",null).getAsJsonArray("jobs");
            boolean failed=false;
            for(var entry:jobs){
                if(!primary()||Thread.currentThread().isInterrupted())return;
                try{
                    UUID id=UUID.fromString(entry.getAsString());
                    boolean received;
                    try(Connection c=DB.getConnection()){received=queue.contains(c,store,id);}
                    if(!received){
                        var batch=parse(transfer.call("manifest",id),id,store,queue.clock);
                        var checks=receive(queue.root,batch,queue.clock,(index,part,size)->{
                            StorefrontRuntime.requirePrimary();return transfer.read(id,index,part,size);
                        },(file,name)->StudioUploadScanner.clean(scanner,file,name));
                        transaction(c->{queue.accept(c,batch,checks);return null;});
                    }
                    StorefrontRuntime.requirePrimary();
                    transfer.call("received",id);
                }catch(InterruptedException e){Thread.currentThread().interrupt();return;}
                catch(Exception e){failed=true;retry("transfer",e);}
            }
            intakeWarning=failed?"Some uploads are still waiting for delivery or scanning. Retrying automatically.":"";
        }catch(Exception e){intakeWarning="Online delivery is unavailable. Retrying automatically.";retry("delivery",e);}
    }
    @FunctionalInterface interface Change<T> {T run(Connection c)throws Exception;}
    private <T> T transaction(Change<T> change)throws Exception{
        try(Connection c=DB.getConnection()){
            c.setAutoCommit(false);
            try{
                StorefrontRuntime.requirePrimary();
                T result=change.run(c);
                if(!primary())throw new IllegalStateException("Delivery paused.");
                c.commit();
                return result;
            }catch(Exception error){c.rollback();throw error;}
        }
    }
    private void archivePending(){
        if(!primary())return;
        try{
            int store=DatabaseConfig.load().locationId();JsonArray pending;
            try(Connection c=DB.getConnection()){
                pending=rows(c,"SELECT id,status FROM studio_intake.submissions WHERE store_id=? AND status IN ('ARCHIVING','DELETING')",store);
            }
            boolean failed=false,delete=false;
            for(var entry:pending){
                var row=entry.getAsJsonObject();
                if(text(row,"status").equals("DELETING")){delete=true;continue;}
                UUID id=UUID.fromString(text(row,"id"));
                try{
                    if(transaction(c->queue.finishArchive(c,store,id)))remove(queue.path(store,false,id));
                }catch(Exception e){failed=true;retry("archive",e);}
            }
            archiveWarning=failed?"Archive verification pending. Check server disk space.":"";
            if(delete)expire();
        }catch(Exception e){retry("archive",e);}
    }
    private void expire(){
        if(!primary())return;
        try{transaction(c->{queue.cleanup(c,DatabaseConfig.load().locationId());return null;});}
        catch(Exception e){retry("cleanup",e);}
    }
    JsonObject request(Connection c,int store,int user,JsonObject input)throws Exception{
        if(!started)throw new IllegalStateException("This store server is not configured for documents.");
        String action=text(input,"action");
        if(action.equals("QR")){
            var config=StorefrontRuntime.uploadConfig();
            if(config==null||StudioUploadScanner.configured()==null)throw new IllegalStateException("Configure online uploads and the document scanner first.");
            var response=new StudioUploadTransfer(config,store).call("qr",null);
            if(!text(response,"url").matches("https://upload[.]deckers[.]gy/#pass=[a-f0-9-]{72}"))throw new IOException("Invalid QR link.");
            StudioDocumentQueue.audit(c,store,null,user,"GUEST_QR");
            return response;
        }
        JsonObject result=queue.request(c,store,user,input);
        if(action.equals("LIST"))result.addProperty("warning",(intakeWarning+" "+archiveWarning).strip());
        return result;
    }
    public void close(){started=false;workers.shutdownNow();}
}
