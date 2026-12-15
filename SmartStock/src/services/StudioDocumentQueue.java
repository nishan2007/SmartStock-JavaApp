package services;

import com.google.gson.*;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import static services.StorefrontService.*;
import static services.StudioUploadTransfer.*;

/** Store-local queue. Server time and the authenticated store scope all reads and changes. */
final class StudioDocumentQueue {
    static final String PATH="/v1/studio/document-queue";
    static final int PAGE_SIZE=40;
    final Path root;
    final Clock clock;
    StudioDocumentQueue(Path root,Clock clock){this.root=root;this.clock=clock;}
    private Timestamp now(){return Timestamp.from(clock.instant());}
    static void audit(Connection c,int store,UUID id,Integer user,String operation)throws SQLException{
        execute(c,"INSERT INTO studio_intake.events(submission_id,store_id,actor,action) VALUES(?,?,?,?)",id,store,user,operation);
    }
    boolean contains(Connection c,int store,UUID id)throws SQLException{
        return !rows(c,"SELECT 1 FROM studio_intake.submissions WHERE id=? AND store_id=?",id,store).isEmpty();
    }
    void accept(Connection c,Batch batch,List<Checked> checks)throws SQLException{
        if(c.getAutoCommit()||checks.size()!=batch.files().size()||batch.expires()<=clock.millis())
            throw new IllegalStateException("Cannot receive this submission.");
        int created=execute(c,"""
            INSERT INTO studio_intake.submissions(id,store_id,submitted_at,expires_at,sender,notes)
            VALUES(?,?,?,?,?::jsonb,?) ON CONFLICT(id) DO NOTHING
            """,batch.id(),batch.store(),new Timestamp(batch.submitted()),new Timestamp(batch.expires()),batch.sender().toString(),batch.notes());
        if(created==0){
            if(!contains(c,batch.store(),batch.id()))throw new IllegalStateException("Submission belongs to another store.");
            return;
        }
        for(int i=0;i<checks.size();i++){
            Checked file=checks.get(i);
            execute(c,"""
                INSERT INTO studio_intake.files(submission_id,position,filename,byte_count,sha256,blocked)
                VALUES(?,?,?,?,?,?)
                """,batch.id(),i,file.name(),file.size(),file.sha256(),file.blocked());
        }
        audit(c,batch.store(),batch.id(),null,"RECEIVED");
    }
    private JsonObject list(Connection c,int store,JsonObject input)throws SQLException{
        String filter=text(input,"filter");
        String clause=switch(filter){
            case "","ALL" -> "s.status<>'ARCHIVED'";
            case "INBOX","IN_PROGRESS","COMPLETED","ARCHIVED" -> "s.status='"+filter+"'";
            case "EXPIRING" -> "s.status NOT IN ('ARCHIVING','ARCHIVED') AND s.expires_at<=?::timestamptz";
            default -> throw new IllegalArgumentException("Choose a queue filter.");
        };
        String query=text(input,"query").strip();
        if(query.length()>150)throw new IllegalArgumentException("Use a shorter search.");
        int offset=integer(input,"offset");
        if(offset<0)throw new IllegalArgumentException("Invalid page.");
        var args=new ArrayList<Object>(List.of(store,now()));
        if(filter.equals("EXPIRING"))args.add(Timestamp.from(clock.instant().plus(Duration.ofDays(3))));
        args.add(query);args.add(PAGE_SIZE+1);args.add(offset);
        var entries=rows(c,"""
            SELECT s.id,s.store_id AS "storeId",s.status,s.revision,s.notes,s.sender,
              (extract(epoch FROM s.submitted_at)*1000)::bigint AS "submittedAt",
              (extract(epoch FROM s.expires_at)*1000)::bigint AS "expiresAt",
              (SELECT jsonb_agg(jsonb_build_object('index',position,'name',filename,'size',byte_count,
                'sha256',sha256,'blocked',blocked) ORDER BY position)
                FROM studio_intake.files WHERE submission_id=s.id) AS files
            FROM studio_intake.submissions s
            WHERE s.store_id=? AND s.status<>'DELETING'
              AND (s.status IN ('ARCHIVED','ARCHIVING') OR s.expires_at>?) AND
            """+clause+"""
              AND strpos(lower(concat_ws(' ',s.id,s.sender->>'name',s.sender->>'accountName',s.sender->>'email',
                s.sender->>'phone',to_char(s.submitted_at AT TIME ZONE 'America/Guyana','YYYY-MM-DD'),
                (SELECT string_agg(filename,' ') FROM studio_intake.files WHERE submission_id=s.id))),lower(?))>0
            ORDER BY s.submitted_at DESC,s.id LIMIT ? OFFSET ?
            """,args.toArray());
        var result=new JsonObject();
        result.addProperty("more",entries.size()>PAGE_SIZE);
        if(entries.size()>PAGE_SIZE)entries.remove(PAGE_SIZE);
        result.add("items",entries);result.addProperty("storeId",store);
        result.addProperty("storeName",text(one(rows(c,"SELECT name FROM locations WHERE location_id=?",store)),"name"));
        result.addProperty("now",clock.millis());
        return result;
    }
    JsonObject request(Connection c,int store,int user,JsonObject input)throws Exception{
        if(c.getAutoCommit())throw new IllegalStateException("Document queue requires a transaction.");
        String action=text(input,"action");
        if(action.equals("LIST"))return list(c,store,input);
        UUID id=UUID.fromString(text(input,"id"));
        boolean reading=action.equals("READ");
        var row=one(rows(c,"""
            SELECT status,revision FROM studio_intake.submissions WHERE store_id=? AND id=?
              AND status<>'DELETING' AND (status IN ('ARCHIVED','ARCHIVING') OR expires_at>?)
            """+(reading?" FOR SHARE":" FOR UPDATE"),store,id,now()));
        if(!row.has("status"))throw new IllegalStateException("This submission has expired or is unavailable.");
        String status=text(row,"status");
        if(reading){
            if(!input.has("index")||!input.has("offset"))throw new IllegalArgumentException("Choose a file.");
            int index=integer(input,"index");long offset=input.get("offset").getAsLong();
            var f=one(rows(c,"SELECT byte_count FROM studio_intake.files WHERE submission_id=? AND position=? AND NOT blocked",id,index));
            if(!f.has("byte_count"))throw new IllegalStateException("This file is blocked or unavailable.");
            if(offset==0)audit(c,store,id,user,"READ_"+index);
            return chunk(folder(root,store,status.equals("ARCHIVED"),id),index,f.get("byte_count").getAsLong(),offset);
        }
        if(!text(row,"revision").equals(text(input,"revision")))throw new IllegalStateException("The submission changed. Refresh the queue.");
        String next=switch(action){
            case "STATUS" -> {
                String requested=text(input,"status");
                if(!Set.of("INBOX","IN_PROGRESS","COMPLETED").contains(requested))throw new IllegalArgumentException("Invalid queue status.");
                yield requested;
            }
            case "ARCHIVE" -> "ARCHIVING";
            case "DELETE_ARCHIVE" -> "DELETING";
            default -> throw new IllegalArgumentException("Unknown queue operation.");
        };
        if(status.equals("ARCHIVING")||status.equals("ARCHIVED")!=action.equals("DELETE_ARCHIVE"))
            throw new IllegalStateException("This operation is not available for that submission.");
        execute(c,"UPDATE studio_intake.submissions SET status=?,revision=revision+1 WHERE store_id=? AND id=?",next,store,id);
        audit(c,store,id,user,next);
        var response=new JsonObject();response.addProperty("status",next);return response;
    }
    Path path(int store,boolean archive,UUID id){
        return root.resolve("store-"+store).resolve(archive?"archive":"temporary").resolve(id.toString());
    }
    boolean finishArchive(Connection c,int store,UUID id)throws Exception{
        if(c.getAutoCommit())throw new IllegalStateException("Archive requires a transaction.");
        if(rows(c,"SELECT 1 FROM studio_intake.submissions WHERE store_id=? AND id=? AND status='ARCHIVING' FOR UPDATE SKIP LOCKED",store,id).isEmpty())return false;
        Path original=folder(root,store,false,id),destination=folder(root,store,true,id);
        for(var entry:rows(c,"SELECT position,sha256 FROM studio_intake.files WHERE submission_id=? AND NOT blocked",id)){
            var file=entry.getAsJsonObject();
            archive(original,destination,integer(file,"position"),text(file,"sha256"));
        }
        execute(c,"UPDATE studio_intake.submissions SET status='ARCHIVED',archived_at=now(),revision=revision+1 WHERE store_id=? AND id=?",store,id);
        audit(c,store,id,null,"ARCHIVED");
        return true;
    }
    void cleanup(Connection c,int store)throws Exception{
        if(c.getAutoCommit())throw new IllegalStateException("Cleanup requires a transaction.");
        for(var entry:rows(c,"""
            SELECT id,status FROM studio_intake.submissions WHERE store_id=? AND
              (status='DELETING' OR (status NOT IN ('ARCHIVED','ARCHIVING') AND expires_at<=?))
              FOR UPDATE SKIP LOCKED
            """,store,now())){
            var row=entry.getAsJsonObject();UUID id=UUID.fromString(text(row,"id"));
            remove(path(store,false,id));
            boolean archived=text(row,"status").equals("DELETING");
            if(archived)remove(path(store,true,id));
            execute(c,"DELETE FROM studio_intake.submissions WHERE store_id=? AND id=?",store,id);
            audit(c,store,id,null,archived?"ARCHIVE_DELETED":"EXPIRED");
        }
        // A crash between a download and its INSERT leaves only an opaque job folder and deadline.
        Path temporary=root.resolve("store-"+store).resolve("temporary");
        if(!Files.isDirectory(temporary,LinkOption.NOFOLLOW_LINKS))return;
        try(var folders=Files.list(temporary)){
            for(Path dir:folders.toList()){
                if(!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS))continue;
                UUID id;
                try{id=UUID.fromString(dir.getFileName().toString());}catch(IllegalArgumentException invalid){continue;}
                Path marker=dir.resolve("deadline");
                if(!Files.isRegularFile(marker,LinkOption.NOFOLLOW_LINKS))continue;
                long expires;
                try{expires=Long.parseLong(Files.readString(marker));}catch(NumberFormatException invalid){continue;}
                if(expires>clock.millis())continue;
                String status=text(one(rows(c,"SELECT status FROM studio_intake.submissions WHERE id=? AND store_id=?",id,store)),"status");
                if(status.isBlank()||status.equals("ARCHIVED"))remove(dir);
            }
        }
    }
}
