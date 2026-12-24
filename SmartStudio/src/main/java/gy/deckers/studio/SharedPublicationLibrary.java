package gy.deckers.studio;

import com.google.gson.*;
import data.DatabaseConfig;
import services.LanApiClient;
import publishing.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Server-owned business-card/label templates with hash-verified local caches. */
final class SharedPublicationLibrary {
    interface Transport {JsonObject send(JsonObject body)throws Exception;}
    private final Path folder;
    private final String kind;
    private final Transport transport;
    volatile boolean online;
    volatile boolean smartDrive;
    volatile String status="OFFLINE â€” cached templates; server saves unavailable.";
    volatile String migrationProgress="";
    final StoreTemplateFolders stores;
    private JsonArray catalog=new JsonArray();
    SharedPublicationLibrary(boolean labels){this(labels,false);}
    SharedPublicationLibrary(boolean labels,boolean billBooks){
        this(billBooks?"BILL_BOOKS":labels?"LABELS":"BUSINESS_CARDS",billBooks?"bill-books":labels?"labels":"business-cards");
    }
    SharedPublicationLibrary(String kind,String directory){
        this(Path.of(System.getProperty("user.home"),"shared-publication-cache",UUID.nameUUIDFromBytes(
                (LanApiClient.baseUri()+"/"+DatabaseConfig.load().locationId()).getBytes(StandardCharsets.UTF_8)).toString(),directory),
                kind,LanApiClient::studioTemplates);
    }
    SharedPublicationLibrary(Path folder,String kind,Transport transport){this.folder=folder.toAbsolutePath().normalize();this.kind=kind;this.transport=transport;this.stores=new StoreTemplateFolders(this.folder);}
    void requireUniqueName(String name,Path except)throws Exception{
        for(Path file:files())if(!file.equals(except)){var row=stores.metadata(file);if(row.has("name")&&row.get("name").getAsString().equalsIgnoreCase(name))throw new java.io.IOException("A shared template with that name already exists. Choose a different name.");}
    }
    Path folder(){return folder;}
    boolean contains(Path file){return file!=null&&folder.equals(file.toAbsolutePath().normalize().getParent());}
    private JsonObject request(String action){var r=new JsonObject();r.addProperty("action",action);r.addProperty("kind",kind);return r;}
    private JsonObject send(JsonObject r)throws Exception{return transport.send(r);}
    private Path meta(Path file){return file.resolveSibling(file.getFileName()+".meta.json");}
    private void atomic(Path file,byte[] data)throws Exception{Files.createDirectories(folder);Path temp=Files.createTempFile(folder,".template-",".tmp");try{Files.write(temp,data);Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(temp);}}
    List<Path> files()throws IOException{if(smartDrive||!Files.isDirectory(folder))return List.of();try(var files=Files.list(folder)){return files.filter(Files::isRegularFile).filter(p->p.toString().endsWith(".sspub")&&Files.isRegularFile(meta(p))).filter(stores::visible).sorted().toList();}}
    String label(Path file){try{return stores.label(file,JsonParser.parseString(Files.readString(meta(file))).getAsJsonObject().get("name").getAsString());}catch(Exception ex){return file.getFileName().toString();}}
    private static String digest(byte[] bytes)throws Exception{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}
    synchronized void refresh()throws Exception{
        try{
            JsonObject response=send(allStoresRequest());
            smartDrive=response.has("smartDrive")&&response.get("smartDrive").getAsBoolean();
            if(smartDrive){online=false;status="SmartDrive shared library â€¢ Open a shared file to edit and save directly.";return;}
            if(!response.has("kind")||!kind.equals(response.get("kind").getAsString()))throw new IOException("Update the SmartStock server to enable this shared template library.");
            stores.accept(response);JsonArray rows=response.getAsJsonArray("templates");if(rows.size()>10000)throw new IOException("Shared template list exceeds 10000 designs.");int pending=0;Set<Path> retained=new HashSet<>();
            for(var entry:rows){var row=entry.getAsJsonObject();String id=UUID.fromString(row.get("id").getAsString()).toString(),hash=row.get("sha256").getAsString();long size=row.get("size").getAsLong();
                if(!hash.matches("[a-f0-9]{64}")||size<1||size>PublicationLargeFiles.sharedLimit(kind))throw new IOException("Invalid shared template metadata.");
                if(!row.get("backedUp").getAsBoolean())pending++;
                Path file=stores.file(row,".sspub");retained.add(meta(file));
                if(!Files.isRegularFile(file)||!Files.isRegularFile(meta(file))||!BadgeTemplateLibrary.fingerprint(file).equals(hash)){
                    Files.createDirectories(file.getParent());
                    Path temp = Files.createTempFile(file.getParent(), ".download-", ".tmp");
                    try {
                        try (var output = Files.newOutputStream(temp)) {
                            long offset = 0;
                            while (offset < size) {
                                JsonObject read = request("READ");
                                stores.target(read,row);
                                read.addProperty("id",id);
                                read.addProperty("sha256",hash);
                                read.addProperty("offset",offset);
                                var chunk=send(read);
                                if(chunk.get("size").getAsLong()!=size||!hash.equals(chunk.get("sha256").getAsString()))
                                    throw new IOException("Template changed during download.");
                                byte[] block=Base64.getDecoder().decode(chunk.get("bytes").getAsString());
                                if(block.length<1||block.length>524288||offset+block.length>size)
                                    throw new IOException("Invalid template download chunk.");
                                output.write(block);
                                offset+=block.length;
                            }
                        }
                        if(!BadgeTemplateLibrary.fingerprint(temp).equals(hash))throw new IOException("Shared template SHA-256 mismatch.");
                        PublicationLargeFiles.verifyTemplate(temp, null);
                        Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        Files.deleteIfExists(temp);
                    }
                }
                atomic(meta(file),row.toString().getBytes(StandardCharsets.UTF_8));
            }
            if(Files.isDirectory(folder))try(var cached=Files.list(folder)){for(Path metadata:cached.filter(p->p.toString().endsWith(".sspub.meta.json")).toList())if(!retained.contains(metadata))Files.deleteIfExists(metadata);}
            catalog=rows.deepCopy();online=true;status="ONLINE â€” server template library â€¢ "+rows.size()+" templates â€¢ "+pending+" OneDrive backups pending"+(response.has("backupError")&&response.get("backupError").getAsBoolean()?" â€¢ OneDrive needs attention":response.has("backupCatalogPending")&&response.get("backupCatalogPending").getAsBoolean()?" â€¢ backup index pending":"");
        }catch(Exception ex){online=false;status="OFFLINE / SERVER UNAVAILABLE â€” "+(ex.getMessage()!=null&&ex.getMessage().startsWith("Update the SmartStock")?ex.getMessage():"cached templates; reconnect to save.");throw ex;}
    }

    record Job(String id, int store, String storeName, String name, String revision, int size) {
        @Override public String toString() { return name + "  â€¢  " + storeName; }
    }

    static final class DesignSpaceServerUpdateRequired extends IOException {
        DesignSpaceServerUpdateRequired() {
            super("This SmartStock server needs an update to support shared Design Space jobs.");
        }
    }

    List<Job> jobs() throws Exception {
        online=false;
        JsonObject result;
        try {
            result=send(allStoresRequest());
        } catch (LanApiClient.LanApiException ex) {
            if("VALIDATION_ERROR".equals(ex.code())
                    && "Unknown template category.".equals(ex.getMessage())) {
                throw new DesignSpaceServerUpdateRequired();
            }
            throw ex;
        }
        if(!result.has("kind")||!kind.equals(result.get("kind").getAsString()))
            throw new DesignSpaceServerUpdateRequired();
        var rows=result.getAsJsonArray("templates");
        if(rows.size()>10000)throw new IOException("The shared job list exceeds 10000 entries.");
        var jobs=new ArrayList<Job>();
        for(var entry:rows){
            JsonObject row=entry.getAsJsonObject();
            String id=UUID.fromString(row.get("id").getAsString()).toString();
            String revision=row.get("sha256").getAsString();
            int size=row.get("size").getAsInt();
            if(!revision.matches("[a-f0-9]{64}")||size<1||size>PublicationFiles.MAX_BYTES)
                throw new IOException("Invalid shared job metadata.");
            jobs.add(new Job(id,row.get("storageStoreId").getAsInt(),row.get("ownerStoreName").getAsString(),
                    row.get("name").getAsString(),revision,size));
        }
        online=true;
        jobs.sort(Comparator.comparing(Job::name,String.CASE_INSENSITIVE_ORDER).thenComparing(Job::storeName));
        return List.copyOf(jobs);
    }

    Publication openJob(Job entry, BooleanSupplier active) throws Exception {
        byte[] archive=readArchive(entry,active);
        Publication job=PublicationFiles.read(archive);
        PublicationTemplates.requireTemplate(job);
        if(job.designSpaceOutput==null)throw new IOException("This archive is missing its Design Space output mode.");
        return job;
    }

    byte[] readArchive(Job entry, BooleanSupplier active) throws Exception {
        if(entry.size()<1||entry.size()>PublicationFiles.MAX_BYTES)throw new IOException("Invalid shared file size.");
        var bytes=new ByteArrayOutputStream();
        while(bytes.size()<entry.size()){
            if(!active.getAsBoolean())throw new IOException("Job open cancelled after sign-out.");
            JsonObject read=request("READ");
            read.addProperty("storageStoreId",entry.store());
            read.addProperty("id",entry.id());
            read.addProperty("sha256",entry.revision());
            read.addProperty("offset",bytes.size());
            JsonObject chunk=send(read);
            if(chunk.get("size").getAsInt()!=entry.size()||!entry.revision().equals(chunk.get("sha256").getAsString()))
                throw new IOException("Job changed during download. Reopen it from the shared jobs list.");
            byte[] block=Base64.getDecoder().decode(chunk.get("bytes").getAsString());
            if(block.length<1||block.length>524288||(long)bytes.size()+block.length>entry.size())
                throw new IOException("Invalid shared job download chunk.");
            bytes.write(block);
        }
        byte[] archive=bytes.toByteArray();
        if(!digest(archive).equals(entry.revision()))throw new IOException("Shared job SHA-256 mismatch.");
        return archive;
    }

    Job saveJob(Publication source, Job current, BooleanSupplier active) throws Exception {
        if(!active.getAsBoolean())throw new IOException("Sign in to save a shared job.");
        jobs();
        var metadata=new JsonObject();
        if(current!=null)metadata.addProperty("storageStoreId",current.store());
        var id=current==null?UUID.randomUUID().toString():current.id();
        Publication job=PublicationTemplates.clean(source);
        JsonObject saved=uploadRevision(job,id,current==null?"":current.revision(),active,metadata);
        return new Job(id,saved.get("storageStoreId").getAsInt(),saved.get("ownerStoreName").getAsString(),
                job.title,saved.get("sha256").getAsString(),saved.get("size").getAsInt());
    }

    record Saved(Path file,String sha256){}
    boolean missingSublimationItem(SublimationItemTemplates.ServerItem item) throws Exception {
        // Only request metadata here. A full refresh downloads designs.
        var list = send(allStoresRequest());
        if (!"SUBLIMATION".equals(list.get("kind").getAsString()) || item.location() <= 0
                || list.get("defaultStoreId").getAsInt() != item.location())
            throw new IOException("Refresh the Sublimation catalog.");
        String id = item.id();
        for (var entry : list.getAsJsonArray("templates")) {
            var row = entry.getAsJsonObject();
            if (id.equals(row.get("id").getAsString()) && row.get("storageStoreId").getAsInt() == item.location())
                return false;
        }
        return true;
    }

    synchronized SublimationItemTemplates.Destination sublimationItem(SublimationItemTemplates.ServerItem item) throws Exception {
        if (!"SUBLIMATION".equals(kind)) throw new IOException("Choose the Sublimation library.");
        refresh();
        if (!online || smartDrive) throw new IOException("Refresh the Sublimation catalog before opening this product.");
        if (item.location() <= 0 || stores.currentStore() != item.location())
            throw new IOException("The active store changed. Refresh the Sublimation catalog.");
        Path path = itemPath(item);
        // A leftover workstation cache file is not evidence of a shared product template.
        for (var entry : catalog) {
            var row = entry.getAsJsonObject();
            if (item.id().equals(row.get("id").getAsString()) && stores.own(row)
                    && path.equals(stores.file(row, ".sspub")))
                return new SublimationItemTemplates.Destination(path, null, item, row.get("sha256").getAsString());
        }
        return new SublimationItemTemplates.Destination(path, null, item, "");
    }

    Path itemPath(SublimationItemTemplates.ServerItem item) {
        var row = new JsonObject();
        row.addProperty("id", item.id());
        row.addProperty("storageStoreId", item.location());
        return stores.file(row, ".sspub");
    }

    Saved saveSublimationItem(Publication source, SublimationItemTemplates.ServerItem item,
                              String expected, BooleanSupplier active) throws Exception {
        if (!active.getAsBoolean()) throw new IOException("Reconnect before saving shared designs.");
        Path file = sublimationItem(item).file();
        var metadata = new JsonObject();
        metadata.addProperty("storageStoreId", item.location());
        String hash = upload(PublicationTemplates.clean(source), item.id(), expected, active, metadata);
        refresh();
        var saved = stores.metadata(file);
        if (!saved.has("sha256") || !hash.equals(saved.get("sha256").getAsString()))
            throw new IOException("The shared design changed after saving. Reopen the item before editing again.");
        return new Saved(file, hash);
    }
    void delete(Path file)throws Exception{
        if(!online||!contains(file))throw new IOException("Reconnect and select a shared template before deleting.");
        JsonObject row=stores.metadata(file),body=request("DELETE");stores.target(body,row);
        body.add("id",row.get("id"));body.add("expected",row.get("sha256"));
        body.addProperty("expectedAssignment",row.has("assignmentVersion")?row.get("assignmentVersion").getAsString():"");
        JsonObject result=send(body);if(!result.has("deleted")||!result.get("deleted").getAsBoolean())throw new IOException("Server did not confirm deletion.");
        Files.deleteIfExists(meta(file));refresh();
    }
    Saved save(Publication source,Path current,String expected,BooleanSupplier active)throws Exception{
        JsonObject metadata=current!=null&&contains(current)?stores.metadata(current):new JsonObject();
        String id=metadata.has("id")?metadata.get("id").getAsString():UUID.randomUUID().toString();
        String savedHash=upload(PublicationTemplates.clean(source),id,current==null?"":expected,active,metadata);refresh();JsonObject row=metadata.deepCopy();row.addProperty("id",id);if(!row.has("storageStoreId")){for(var entry:catalog){var r=entry.getAsJsonObject();if(r.get("id").getAsString().equals(id)){row=r;break;}}}return new Saved(stores.file(row,".sspub"),savedHash);
    }
    private String upload(Publication p,String id,String expected,BooleanSupplier active)throws Exception{return upload(p,id,expected,active,new JsonObject());}
    private String upload(Publication p,String id,String expected,BooleanSupplier active,JsonObject metadata)throws Exception{
        return uploadRevision(p,id,expected,active,metadata).get("sha256").getAsString();
    }
    private JsonObject uploadRevision(Publication p,String id,String expected,BooleanSupplier active,JsonObject metadata)throws Exception{
        if(!online||!active.getAsBoolean())throw new IOException("Reconnect and sign in before saving templates.");
        if (PublicationLargeFiles.sharedTemplate(kind)) {
            Path archive = Files.createTempFile("studio-template-", ".sspub");
            try {
                PublicationLargeFiles.write(archive,p);
                try (var input = Files.newInputStream(archive)) {
                    return uploadStream(input,Files.size(archive),BadgeTemplateLibrary.fingerprint(archive),
                            p.title,PublicationTemplates.fingerprint(p),id,expected,active,metadata);
                }
            } finally {
                Files.deleteIfExists(archive);
            }
        }
        byte[] archive=PublicationFiles.archive(p);String contentHash=PublicationTemplates.fingerprint(p);
        return uploadArchive(archive,p.title,contentHash,id,expected,active,metadata);
    }

    JsonObject uploadArchive(byte[] archive,String title,String contentHash,String id,String expected,
                             BooleanSupplier active,JsonObject metadata)throws Exception{
        if(!active.getAsBoolean())throw new IOException("Sign in before saving.");
        if(archive.length<1||archive.length>PublicationFiles.MAX_BYTES)throw new IOException("Invalid shared file size.");
        return uploadStream(new ByteArrayInputStream(archive),archive.length,digest(archive),
                title,contentHash,id,expected,active,metadata);
    }

    private JsonObject uploadStream(InputStream input,long size,String hash,String title,String contentHash,
                                    String id,String expected,BooleanSupplier active,JsonObject metadata)throws Exception {
        if(!active.getAsBoolean())throw new IOException("Sign in before saving.");
        JsonObject begin=request("BEGIN");stores.target(begin,metadata);
        if(kind.equals("DOCUMENTS")){
            begin.addProperty("sha256",hash);
            begin.add("template",metadata.get("template"));
        }
        begin.addProperty("id",id);begin.addProperty("expected",expected);begin.addProperty("name",title);begin.addProperty("size",size);
        String upload=send(begin).get("uploadId").getAsString();boolean finished=false;
        try{
            for(long offset=0;offset<size;offset+=524288){
                if(!active.getAsBoolean())throw new IOException("Template save cancelled after sign-out.");
                byte[] block=input.readNBytes((int)Math.min(524288,size-offset));
                if(block.length!=Math.min(524288,size-offset))throw new EOFException("Incomplete template.");
                JsonObject chunk=request("CHUNK");
                stores.target(chunk,metadata);
                chunk.addProperty("uploadId",upload);
                chunk.addProperty("offset",offset);
                chunk.addProperty("bytes",Base64.getEncoder().encodeToString(block));
                send(chunk);
            }
            if(!active.getAsBoolean())throw new IOException("Save cancelled after sign-out.");
            JsonObject end=request("FINISH");
            stores.target(end,metadata);
            end.addProperty("uploadId",upload);
            JsonObject row;
            try{row=send(end);}
            catch(Exception failure){
                // A lost reply can follow a successful commit. Never repeat a write to find out.
                boolean interrupted=failure instanceof IOException ||
                        failure instanceof services.LanApiClient.LanApiException api&&"SERVER_UNREACHABLE".equals(api.code());
                if(!kind.equals("DOCUMENTS")||!interrupted||!active.getAsBoolean())throw failure;
                JsonObject check=request("GET");
                stores.target(check,metadata);
                check.addProperty("id",id);
                check.add("sha256",begin.get("sha256"));
                try{row=send(check);}
                catch(Exception unavailable){failure.addSuppressed(unavailable);throw failure;}
                if(!active.getAsBoolean()||!end.get("uploadId").equals(row.get("revision"))||
                        !begin.get("name").equals(row.get("name"))||
                        !begin.get("template").equals(row.get("template"))||
                        !begin.get("sha256").equals(row.get("sha256")))throw failure;
            }
            if(kind.equals("DOCUMENTS")&&!end.get("uploadId").equals(row.get("revision")))
                throw new IOException("The server did not confirm this document revision. Check the shared library before retrying.");
            if(!id.equals(row.get("id").getAsString())||!hash.equals(row.get("sha256").getAsString()))throw new IOException("The store's template acknowledgement does not match the uploaded file. Your draft is still unsaved; export a local template copy before retrying.");
            if(contentHash!=null&&(!row.has("contentSha256")||!contentHash.equals(row.get("contentSha256").getAsString()))){
                // Older servers can omit newer fields from their semantic fingerprint.
                // Verify the committed archive byte for byte before accepting that mismatch.
                var verified=java.security.MessageDigest.getInstance("SHA-256");
                long offset=0;
                while(offset<size){
                    if(!active.getAsBoolean())throw new IOException("Template save cancelled after sign-out.");
                    JsonObject read=request("READ");stores.target(read,metadata);read.addProperty("id",id);read.add("sha256",row.get("sha256"));read.addProperty("offset",offset);
                    JsonObject chunk=send(read);
                    if(chunk.get("size").getAsLong()!=size||!hash.equals(chunk.get("sha256").getAsString()))throw new IOException("Saved template changed during verification. Your draft is still unsaved.");
                    byte[] block=Base64.getDecoder().decode(chunk.get("bytes").getAsString());
                    if(block.length<1||block.length>524288||(long)offset+block.length>size)throw new IOException("Invalid saved template verification chunk. Your draft is still unsaved.");
                    verified.update(block);
                    offset+=block.length;
                }
                if(!hash.equals(HexFormat.of().formatHex(verified.digest())))throw new IOException("Saved template differs from your draft. Your draft is still unsaved.");
            }
            finished=true;return row;
        }finally{if(!finished&&active.getAsBoolean())try{JsonObject abort=request("ABORT");stores.target(abort,metadata);abort.addProperty("uploadId",upload);send(abort);}catch(Exception ignored){}}
    }
    private JsonObject allStoresRequest(){JsonObject r=request("LIST");r.addProperty("viewStoreId",0);return r;}
    void assign(JsonObject body)throws Exception{if(!online)throw new IOException("Reconnect before changing template stores.");body.addProperty("kind",kind);send(body);refresh();}
    String migrate(List<Path> localFiles,BooleanSupplier active)throws Exception{return migrate(localFiles,active,false);}
    String migrate(List<Path> localFiles,BooleanSupplier active,boolean includeNewFiles)throws Exception{
        if(smartDrive)return "Shared designs are stored in SmartDrive.";
        if(!online||!active.getAsBoolean())return "Template migration pending until online sign-in.";
        Path marker=folder.resolve("local-template-migration-v1.json");JsonObject state;
        if(Files.exists(marker)){if(Files.size(marker)>4*1024*1024)throw new IOException("Template migration record is too large.");state=JsonParser.parseString(Files.readString(marker)).getAsJsonObject();if(state.get("finished").getAsBoolean()&&!includeNewFiles)return "Existing templates migrated to the server.";}
        else{if(localFiles.size()>10000)throw new IOException("Too many local templates.");state=new JsonObject();state.addProperty("finished",false);JsonArray files=new JsonArray();for(Path file:localFiles){JsonObject item=new JsonObject();item.addProperty("file",file.toAbsolutePath().toString());item.addProperty("done",false);files.add(item);}state.add("files",files);atomic(marker,state.toString().getBytes(StandardCharsets.UTF_8));}
        if(includeNewFiles){
            Set<String> known=new HashSet<>();for(var item:state.getAsJsonArray("files"))known.add(item.getAsJsonObject().get("file").getAsString());
            for(Path file:localFiles){String path=file.toAbsolutePath().toString();if(known.add(path)){
                if(known.size()>10000)throw new IOException("Too many local templates.");
                JsonObject item=new JsonObject();item.addProperty("file",path);item.addProperty("done",false);state.getAsJsonArray("files").add(item);state.addProperty("finished",false);
            }}
            atomic(marker,state.toString().getBytes(StandardCharsets.UTF_8));
        }
        Set<String> ids=new HashSet<>(),hashes=new HashSet<>();for(var entry:catalog){var row=entry.getAsJsonObject();if(!stores.own(row))continue;ids.add(row.get("id").getAsString());hashes.add(row.get("contentSha256").getAsString());}
        int pending=0,imported=0,processed=0,total=state.getAsJsonArray("files").size();
        migrationProgress="Checking local templates: "+total;
        for(var entry:state.getAsJsonArray("files")){var item=entry.getAsJsonObject();if(item.get("done").getAsBoolean())continue;if(!active.getAsBoolean()){pending++;continue;}
            migrationProgress="Uploading local templates: "+(++processed)+" â€¢ "+imported+" uploaded this pass";
            try{Path file=Path.of(item.get("file").getAsString());if(Files.size(file)>PublicationLargeFiles.MAX_BYTES)throw new IOException("Template exceeds archive limit.");Publication p=PublicationTemplates.clean(PublicationLargeFiles.openVerified(file,PublicationLargeFiles.cache()).document());String hash=PublicationTemplates.fingerprint(p),id=UUID.nameUUIDFromBytes(("smartstudio-template-v1/"+kind+"/"+hash).getBytes(StandardCharsets.UTF_8)).toString();
                if(!ids.contains(id)&&!hashes.contains(hash)){
                    try{upload(p,id,"",active);}
                    catch(Exception ex){if(!active.getAsBoolean())throw ex;JsonObject get=request("GET");get.addProperty("id",id);JsonObject existing=send(get);if(!id.equals(existing.get("id").getAsString()))throw ex;}
                    ids.add(id);hashes.add(hash);imported++;
                }
                item.addProperty("done",true);atomic(marker,state.toString().getBytes(StandardCharsets.UTF_8));
            }catch(Exception ex){pending++;item.addProperty("error",ex.getClass().getSimpleName()+": "+String.valueOf(ex.getMessage()));atomic(marker,state.toString().getBytes(StandardCharsets.UTF_8));}
        }
        if(pending==0&&active.getAsBoolean()){state.addProperty("finished",true);atomic(marker,state.toString().getBytes(StandardCharsets.UTF_8));}
        if(imported>0)refresh();migrationProgress=pending==0?"Local template migration complete":"Template migration pending: "+pending+" file(s); retry is automatic";return pending==0?"Existing templates migrated to the server.":"Template migration pending: "+pending+" file(s). Check connection, save permission and local files; retry is automatic.";
    }
}
