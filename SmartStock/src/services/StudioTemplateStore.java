package services;

import com.google.gson.*;
import data.EnvironmentProfile;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Store-local authority: immutable revisions, atomic heads, durable backup retry. */
public final class StudioTemplateStore {
    private static final Gson JSON=new Gson();
    private static final ScheduledExecutorService BACKUPS=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"studio-template-backup");t.setDaemon(true);return t;});
    private static final StudioTemplateStore CURRENT=new StudioTemplateStore(EnvironmentProfile.active().file("studio-templates"));
    static {BACKUPS.scheduleWithFixedDelay(()->{try{CURRENT.backupPending();}catch(Exception ignored){}},10,60,TimeUnit.SECONDS);}
    private final Path root;
    interface Cloud {void upload(String id,Path path)throws Exception;boolean download(String id,Path target)throws Exception;}
    private final Cloud cloud;
    private final boolean publication;
    private volatile Map<Integer,String> storeNames=Map.of();
    void configureStores(Map<Integer,String> names){storeNames=Map.copyOf(names);}
    StudioTemplateStore(Path root){this(root,new Cloud(){final OneDriveImageCloudProvider provider=new OneDriveImageCloudProvider();public void upload(String id,Path path)throws Exception{provider.uploadPrivateFile(id,path,"application/json");}public boolean download(String id,Path target)throws Exception{return provider.downloadPrivateFile(id,target);}});}
    StudioTemplateStore(Path root,Cloud cloud){this(root,cloud,false);}
    StudioTemplateStore(Path root,Cloud cloud,boolean publication){this.root=root.toAbsolutePath().normalize();this.cloud=cloud;this.publication=publication;}
    public static StudioTemplateStore current(){return CURRENT;}
    Path directory(int location)throws Exception{if(location<=0)throw new IllegalArgumentException("Invalid store");Path p=root.resolve("store-"+location);
        if(!Files.isDirectory(p)&&Files.isDirectory(root)){try(var paths=Files.list(root)){p=paths.filter(Files::isDirectory).filter(path->path.getFileName().toString().startsWith("store-"+location+"-")).sorted().findFirst().orElse(p);}}
        if(!Files.exists(p)&&storeNames.containsKey(location)){String name=storeNames.get(location).replaceAll("[^\\p{L}\\p{N} _-]","_").strip();if(name.length()>80)name=name.substring(0,80);p=root.resolve("store-"+location+"-"+(name.isEmpty()?"Store":name));}
        Files.createDirectories(p);return p;}
    private String id(String id){return UUID.fromString(id).toString();}
    private synchronized String identity()throws Exception{
        Files.createDirectories(root);Path file=root.resolve("library-id.txt");if(!Files.exists(file))atomic(file,UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));return UUID.fromString(Files.readString(file).strip()).toString();
    }
    String catalogBackupId(int location)throws Exception{return UUID.nameUUIDFromBytes(("SmartStudioTemplates/"+identity()+"/store-"+location).getBytes(StandardCharsets.UTF_8)).toString();}
    private String revisionBackupId(Path folder,String pending)throws Exception{return UUID.nameUUIDFromBytes((identity()+"/"+folder.getFileName()+"/"+pending).getBytes(StandardCharsets.UTF_8)).toString();}
    // Restoring an old DOCX reuses its bytes, but the editor, time and backup envelope are new.
    static String revisionKey(JsonObject row){
        if(row.has("revision")&&row.has("kind")&&"DOCUMENTS".equals(row.get("kind").getAsString()))
            return UUID.fromString(row.get("revision").getAsString()).toString();
        return row.get("sha256").getAsString();
    }
    static String pendingName(JsonObject row){return row.get("id").getAsString()+"-"+revisionKey(row)+".pending.json";}
    static String hash(byte[] data)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));}
    private static void atomic(Path path,byte[] bytes)throws Exception{
        Path temp=Files.createTempFile(path.getParent(),".write-",".tmp");
        try{Files.write(temp,bytes);Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(temp);}
    }
    // Presence polls need sharing metadata only, even for multi-megabyte badges.
    synchronized JsonObject liveMetadata(int location,String key)throws Exception{
        Path head=directory(location).resolve(id(key)+".head.json");
        return JsonParser.parseString(Files.readString(head)).getAsJsonObject();
    }
    public synchronized JsonObject execute(int location,JsonObject request)throws Exception{
        return execute(location,request,null);
    }
    synchronized JsonObject saveTemplate(int location, JsonObject request, Path upload) throws Exception {
        if (!publication || !publishing.PublicationLargeFiles.sharedTemplate(request.get("kind").getAsString()))
            throw new IllegalArgumentException("Invalid template category.");
        return execute(location, request, upload);
    }
    private JsonObject execute(int location, JsonObject request, Path upload) throws Exception {
        Path folder=directory(location);String action=request.get("action").getAsString();
        if(action.equals("LIST")){
            JsonArray rows=new JsonArray();try(var files=Files.list(folder)){for(Path file:files.filter(p->p.getFileName().toString().endsWith(".head.json")).sorted().toList()){
                JsonObject row=JsonParser.parseString(Files.readString(file)).getAsJsonObject();row.addProperty("backedUp",Files.exists(folder.resolve(revisionKey(row)+".backed-up")));rows.add(row);
            }}JsonObject response=new JsonObject();response.add("templates",rows);response.addProperty("recoveryCatalogId",catalogBackupId(location));response.addProperty("backupCatalogPending",Files.exists(folder.resolve("catalog.pending")));response.addProperty("backupError",Files.exists(folder.resolve("backup-error.txt")));response.addProperty("backupNote","OneDrive backups run in the background; pending revisions retry every minute.");return response;
        }
        String key=id(request.get("id").getAsString());Path head=folder.resolve(key+".head.json");
        if(action.equals("GET")){
            JsonObject row=JsonParser.parseString(Files.readString(head)).getAsJsonObject();
            if(request.has("sha256")&&!row.get("sha256").getAsString().equals(request.get("sha256").getAsString()))throw new Conflict("Template changed; refresh the library.");
            if(!publication)row.addProperty("content",Files.readString(folder.resolve(row.get("sha256").getAsString()+".sstbadge")));return row;
        }
        if(action.equals("DELETE")){
            JsonObject row=JsonParser.parseString(Files.readString(head)).getAsJsonObject();
            if(!request.has("expected")||!row.get("sha256").getAsString().equals(request.get("expected").getAsString()))throw new Conflict("Template changed. Refresh before deleting.");
            String assignment=row.has("assignmentVersion")?row.get("assignmentVersion").getAsString():"";
            if(!request.has("expectedAssignment")||!assignment.equals(request.get("expectedAssignment").getAsString()))throw new Conflict("Store assignment changed. Refresh before deleting.");
            Path deleted=folder.resolve("deleted");Files.createDirectories(deleted);
            JsonObject record=row.deepCopy();record.addProperty("deletedAt",java.time.Instant.now().toString());
            atomic(deleted.resolve(key+"-"+UUID.randomUUID()+".json"),JSON.toJson(record).getBytes(StandardCharsets.UTF_8));
            atomic(folder.resolve("catalog.pending"),UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
            Files.delete(head);
            atomic(folder.resolve("catalog.pending"),UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
            JsonObject result=new JsonObject();result.addProperty("deleted",true);return result;
        }
        if(action.equals("ASSIGN")){
            JsonObject row=JsonParser.parseString(Files.readString(head)).getAsJsonObject();
            String version=row.has("assignmentVersion")?row.get("assignmentVersion").getAsString():"";
            if(!version.equals(request.get("expectedAssignment").getAsString()))throw new Conflict("Store assignment changed. Refresh before assigning again.");
            int owner=request.get("ownerStoreId").getAsInt();if(owner<=0)throw new IllegalArgumentException("Invalid owner store.");
            JsonArray shares=request.getAsJsonArray("sharedStoreIds");if(shares.size()>1000)throw new IllegalArgumentException("Too many shared stores.");
            TreeSet<Integer> unique=new TreeSet<>();for(var entry:shares){int value=entry.getAsInt();if(value<=0)throw new IllegalArgumentException("Invalid shared store.");if(value!=owner)unique.add(value);}
            JsonArray normalized=new JsonArray();unique.forEach(normalized::add);
            row.addProperty("ownerStoreId",owner);row.add("sharedStoreIds",normalized);row.addProperty("assignmentVersion",UUID.randomUUID().toString());row.addProperty("updatedAt",java.time.Instant.now().toString());
            atomic(folder.resolve("catalog.pending"),UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
            atomic(head,JSON.toJson(row).getBytes(StandardCharsets.UTF_8));atomic(folder.resolve("catalog.pending"),UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));return row;
        }
        if(!action.equals("SAVE"))throw new IllegalArgumentException("Unknown template operation");
        String name=request.get("name").getAsString().strip();
        String content=upload!=null?null:request.get(publication?"contentBase64":"content").getAsString();
        byte[] bytes=upload!=null?null:publication?Base64.getDecoder().decode(content):content.getBytes(StandardCharsets.UTF_8);
        if(name.isBlank()||name.length()>(publication?200:160)||bytes!=null&&bytes.length>(publication?publishing.PublicationFiles.MAX_BYTES:8*1024*1024))throw new IllegalArgumentException("Template exceeds name or file size limits.");
        String contentDigest=null;
        boolean document=publication&&request.has("kind")&&"DOCUMENTS".equals(request.get("kind").getAsString());
        if (upload != null) {
            contentDigest = publishing.PublicationLargeFiles.verifyTemplate(upload, name);
        } else if(document){
            contentDigest=hash(bytes);
            if(!contentDigest.equals(request.get("sha256").getAsString()))throw new IllegalArgumentException("Document upload checksum mismatch.");
            StudioWordPackage.validate(bytes);
        }
        else if(publication){var design=publishing.PublicationFiles.read(bytes);publishing.PublicationTemplates.requireTemplate(design);if(request.has("kind")&&"DESIGN_SPACE".equals(request.get("kind").getAsString())&&(design.designSpaceOutput==null||design.smartDrive!=null||design.sublimationBleed!=null))throw new IllegalArgumentException("Invalid Design Space job archive.");if(!name.equals(design.title))throw new IllegalArgumentException("Template name does not match its archive.");contentDigest=publishing.PublicationTemplates.fingerprint(design);}
        else {
        JsonObject design=JsonParser.parseString(content).getAsJsonObject();
        if(!Set.of("formatVersion","name","widthMm","heightMm","elements","backElements","savePrintRecords").containsAll(design.keySet()))throw new IllegalArgumentException("Only portable template data may be shared.");
        double width=number(design,"widthMm",10,300),height=number(design,"heightMm",10,300);
        if(design.get("formatVersion").getAsInt()!=1||!design.has("elements")||design.getAsJsonArray("elements").size()>64)throw new IllegalArgumentException("Invalid badge template");
        if(design.has("backElements")&&(!design.get("backElements").isJsonArray()||design.getAsJsonArray("backElements").size()>64))throw new IllegalArgumentException("Invalid badge back page");
        var badgeLayers=new JsonArray();badgeLayers.addAll(design.getAsJsonArray("elements"));if(design.has("backElements"))badgeLayers.addAll(design.getAsJsonArray("backElements"));
        // Only template data, never personal records or session photos, may be shared.
        for(JsonElement item:badgeLayers){
            JsonObject e=item.getAsJsonObject();
            if(!Set.of("photoId","label","type","text","field","font","color","image","x","y","width","height","rotation","hidden","transparency","fontMm","bold","italic","underline","strike","textOutline","textOutlineColor","textOutlineWidth","photoBackgroundEnabled","photoOutlineEnabled","photoBackgroundColor","photoOutlineColor","textAlignment","cropX","cropY","cropWidth","cropHeight").containsAll(e.keySet()))throw new IllegalArgumentException("Only reusable template fields may be shared.");
            String type=e.get("type").getAsString();if(!Set.of("TEXT","PHOTO","IMAGE","QR","RECT","ELLIPSE","TRIANGLE","LINE").contains(type))throw new IllegalArgumentException("Invalid layer type");
            if(e.has("textAlignment")&&(!type.equals("TEXT")||!e.get("textAlignment").isJsonPrimitive()||!e.getAsJsonPrimitive("textAlignment").isString()||!Set.of("LEFT","CENTER","RIGHT").contains(e.get("textAlignment").getAsString())))throw new IllegalArgumentException("Invalid text alignment");
            if(type.equals("QR")&&(!e.has("field")||!e.get("field").getAsString().matches("[A-Za-z][A-Za-z0-9_]{0,39}")))throw new IllegalArgumentException("A QR layer requires a data field.");
            double rotation=e.has("rotation")?number(e,"rotation",-360,360):0;
            boolean rotated=Math.abs(Math.sin(Math.toRadians(rotation)))>.001;
            boolean picture = type.equals("IMAGE") || type.equals("PHOTO");
            number(e,"x",-1000,1000);number(e,"y",-1000,1000);number(e,"width",.01,picture?2000:rotated?Math.max(width,height):width);number(e,"height",.01,picture?2000:rotated?Math.max(width,height):height);
            if (e.has("cropX") || e.has("cropY") || e.has("cropWidth") || e.has("cropHeight")) {
                double x=e.has("cropX")?number(e,"cropX",0,1):0, y=e.has("cropY")?number(e,"cropY",0,1):0;
                double w=e.has("cropWidth")?number(e,"cropWidth",0,1):1, h=e.has("cropHeight")?number(e,"cropHeight",0,1):1;
                if (!type.equals("IMAGE") || w <= 0 || h <= 0 || x >= 1 || y >= 1
                        || x+w>1.000001 || y+h>1.000001) throw new IllegalArgumentException("Invalid artwork crop");
            }
            if(e.has("transparency"))number(e,"transparency",0,100);
            if(e.has("hidden")&&(!e.get("hidden").isJsonPrimitive()||!e.getAsJsonPrimitive("hidden").isBoolean()))throw new IllegalArgumentException("Invalid layer visibility");
            if(e.has("text")&&(e.get("text").isJsonNull()||e.get("text").getAsString().length()>1000))throw new IllegalArgumentException("Invalid layer text");
            if(e.has("textOutlineWidth"))number(e,"textOutlineWidth",0,5);
            if(e.has("textOutlineColor")&&!e.get("textOutlineColor").getAsString().matches("#[0-9a-fA-F]{6}"))throw new IllegalArgumentException("Invalid text outline colour");
            if(e.has("image")&&!e.get("image").getAsString().isEmpty()&&!type.equals("IMAGE"))throw new IllegalArgumentException("Only artwork may embed image bytes");
        }
        }
        String expected=request.has("expected")?request.get("expected").getAsString():"";
        JsonObject prior=Files.exists(head)?JsonParser.parseString(Files.readString(head)).getAsJsonObject():new JsonObject();
        String actual=prior.isEmpty()?"":prior.get("sha256").getAsString();
        // Restored content may have exactly the same bytes as an obsolete revision.
        String current=document&&!prior.isEmpty()?revisionKey(prior):actual;
        if(!expected.equals(current))throw new Conflict(document?"Another computer saved this document. Reopen the latest version before saving.":
                "Another computer saved this template. Reopen the latest version before saving.");
        String digest=upload!=null?fileHash(upload):document?contentDigest:hash(bytes);Path revision=folder.resolve(digest+(document?".docx":publication?".sspub":".sstbadge"));
        if (!Files.exists(revision)) {
            if (upload == null) atomic(revision,bytes);
            else Files.move(upload, revision, StandardCopyOption.ATOMIC_MOVE);
        }
        JsonObject row=new JsonObject();row.addProperty("id",key);row.addProperty("name",name);row.addProperty("sha256",digest);row.addProperty("kind",publication?(request.has("kind")?request.get("kind").getAsString():"PUBLICATION"):"BADGE");row.addProperty("size",Files.size(revision));if(publication)row.addProperty("contentSha256",contentDigest);row.addProperty("updatedAt",java.time.Instant.now().toString());
        row.addProperty("createdStoreId",prior.has("createdStoreId")?prior.get("createdStoreId").getAsInt():location);
        row.addProperty("ownerStoreId",prior.has("ownerStoreId")?prior.get("ownerStoreId").getAsInt():location);
        row.add("sharedStoreIds",prior.has("sharedStoreIds")?prior.getAsJsonArray("sharedStoreIds").deepCopy():new JsonArray());
        row.addProperty("assignmentVersion",prior.has("assignmentVersion")?prior.get("assignmentVersion").getAsString():"");
        if(document){
            row.addProperty("revision",id(request.get("revision").getAsString()));
            row.add("editorId",request.get("editorId"));
            row.add("template",request.get("template"));
            if(!prior.isEmpty()){
                Path history=folder.resolve(key+".history");
                Files.createDirectories(history);
                atomic(history.resolve(revisionKey(prior)+".json"),JSON.toJson(prior).getBytes(StandardCharsets.UTF_8));
                atomic(history.resolve(actual+".available"),new byte[0]);
            }
        }
        // Queue the full revision envelope before advancing the head, so crashes cannot lose backup work.
        if (upload != null) queueTemplate(folder, row, revision);
        else {
            JsonObject backup=row.deepCopy();backup.addProperty(publication?"contentBase64":"content",content);
            atomic(folder.resolve(pendingName(row)),JSON.toJson(backup).getBytes(StandardCharsets.UTF_8));
        }
        atomic(head,JSON.toJson(row).getBytes(StandardCharsets.UTF_8));atomic(folder.resolve("catalog.pending"),UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));return row;
    }
    synchronized JsonObject history(int location,String key)throws Exception{
        Path folder=directory(location).resolve(id(key)+".history");
        JsonArray versions=new JsonArray();
        if(Files.isDirectory(folder))try(var files=Files.list(folder)){
            for(Path file:files.filter(p->p.getFileName().toString().endsWith(".json")).toList()){
                versions.add(JsonParser.parseString(Files.readString(file)));
            }
        }
        JsonObject result=new JsonObject();
        result.add("versions",versions);
        return result;
    }
    synchronized Map<String,Object> readChunk(int location,String key,String expected,long offset)throws Exception{
        if(!publication)throw new IllegalArgumentException("Archive reads require a publication library.");
        Path folder=directory(location);JsonObject row=JsonParser.parseString(Files.readString(folder.resolve(id(key)+".head.json"))).getAsJsonObject();
        boolean document=row.has("kind")&&"DOCUMENTS".equals(row.get("kind").getAsString());
        String digest=row.get("sha256").getAsString();
        if(!digest.equals(expected)){
            Path versions=folder.resolve(id(key)+".history");
            if(!document||!expected.matches("[a-f0-9]{64}")||
                    !(Files.isRegularFile(versions.resolve(expected+".available"))||Files.isRegularFile(versions.resolve(expected+".json"))))
                throw new Conflict("File changed. Refresh before downloading.");
            digest=expected;
        }
        Path file=folder.resolve(digest+(document?".docx":".sspub"));long size=Files.size(file);
        if(offset<0||offset>=size||size>publishing.PublicationLargeFiles.sharedLimit(row.has("kind") ? row.get("kind").getAsString() : ""))throw new IllegalArgumentException("Invalid template offset.");
        try(var input=java.nio.channels.FileChannel.open(file,StandardOpenOption.READ)){
            var bytes=java.nio.ByteBuffer.allocate((int)Math.min(524288,size-offset));input.position(offset);while(bytes.hasRemaining())if(input.read(bytes)<0)throw new java.io.IOException("Truncated template.");
            return Map.of("bytes",Base64.getEncoder().encodeToString(bytes.array()),"size",size,"sha256",digest);
        }
    }
    private static double number(JsonObject value,String name,double min,double max){
        if(!value.has(name))throw new IllegalArgumentException("Missing template dimension");double number=value.get(name).getAsDouble();if(!Double.isFinite(number)||number<min||number>max)throw new IllegalArgumentException("Invalid template dimension");return number;
    }
    private static String fileHash(Path path) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var in = new java.security.DigestInputStream(Files.newInputStream(path), digest)) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // Preserve the existing JSON recovery envelope without allocating its Base64 payload.
    private static void queueTemplate(Path folder, JsonObject row, Path revision) throws Exception {
        Path temp = Files.createTempFile(folder, ".backup-", ".tmp");
        try {
            String header = JSON.toJson(row);
            try (var out = new java.io.BufferedOutputStream(Files.newOutputStream(temp))) {
                out.write((header.substring(0, header.length()-1) + ",\"contentBase64\":\"").getBytes(StandardCharsets.UTF_8));
                try (var encoded = Base64.getEncoder().wrap(out)) {
                    Files.copy(revision, encoded);
                }
            }
            Files.writeString(temp, "\"}", StandardOpenOption.APPEND);
            Files.move(temp, folder.resolve(pendingName(row)), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    void backupPending()throws Exception{
        if(!Files.isDirectory(root))return;
        try(var locations=Files.list(root)){for(Path folder:locations.filter(Files::isDirectory).toList()){
            try(var files=Files.list(folder)){for(Path pending:files.filter(p->p.getFileName().toString().endsWith(".pending.json")).toList()){
                try{
                    String backupId=revisionBackupId(folder,pending.getFileName().toString());
                    cloud.upload(backupId,pending);
                    Path check=Files.createTempFile(folder,".verify-",".tmp");try{if(!cloud.download(backupId,check)||Files.mismatch(pending,check)!=-1)throw new java.io.IOException("Backup verification failed");}finally{Files.deleteIfExists(check);}
                    // pendingName is the template UUID followed by its revision key.
                    String name = pending.getFileName().toString();
                    String revision = name.substring(37, name.length()-".pending.json".length());
                    if (!revision.matches("[a-f0-9]{64}")) revision = id(revision);
                    atomic(folder.resolve(revision+".backed-up"),backupId.getBytes(StandardCharsets.UTF_8));Files.deleteIfExists(pending);Files.deleteIfExists(folder.resolve("backup-error.txt"));
                }catch(Exception ex){atomic(folder.resolve("backup-error.txt"),"OneDrive backup pending. Check the store server's OneDrive configuration.".getBytes(StandardCharsets.UTF_8));break;}
            }}
            if(Files.exists(folder.resolve("catalog.pending"))){
                try{
                    String catalogGeneration=Files.readString(folder.resolve("catalog.pending"));
                    JsonArray entries=new JsonArray();try(var heads=Files.list(folder)){for(Path head:heads.filter(p->p.getFileName().toString().endsWith(".head.json")).toList()){
                        JsonObject row=JsonParser.parseString(Files.readString(head)).getAsJsonObject();if(!Files.exists(folder.resolve(revisionKey(row)+".backed-up")))throw new java.io.IOException("Revisions still pending");
                        String pendingName=pendingName(row);
                        row.addProperty("backupId",revisionBackupId(folder,pendingName));
                        if(row.has("kind")&&"DOCUMENTS".equals(row.get("kind").getAsString())){
                            String key=id(row.get("id").getAsString());
                            int location=Integer.parseInt(folder.getFileName().toString().substring(6).split("-",2)[0]);
                            JsonArray versions=history(location,key).getAsJsonArray("versions");
                            for(var version:versions){
                                JsonObject old=version.getAsJsonObject();
                                String pending=pendingName(old);
                                if(Files.exists(folder.resolve(pending))||!Files.isRegularFile(folder.resolve(revisionKey(old)+".backed-up")))
                                    throw new java.io.IOException("Document history backup pending");
                                old.addProperty("backupId",revisionBackupId(folder,pending));
                            }
                            row.add("versions",versions);
                        }
                        entries.add(row);
                    }}
                    String catalogId=catalogBackupId(Integer.parseInt(folder.getFileName().toString().substring(6).split("-",2)[0]));
                    Path catalog=folder.resolve("backup-catalog.json");atomic(catalog,entries.toString().getBytes(StandardCharsets.UTF_8));cloud.upload(catalogId,catalog);
                    Path check=Files.createTempFile(folder,".catalog-check-",".tmp");try{if(!cloud.download(catalogId,check)||!hash(Files.readAllBytes(catalog)).equals(hash(Files.readAllBytes(check))))throw new java.io.IOException("Catalog backup verification failed");}finally{Files.deleteIfExists(check);}
                    synchronized(this){if(Files.exists(folder.resolve("catalog.pending"))&&Files.readString(folder.resolve("catalog.pending")).equals(catalogGeneration))Files.deleteIfExists(folder.resolve("catalog.pending"));}
                }catch(Exception ignored){}
            }
        }}
    }
    public static final class Conflict extends java.io.IOException{public Conflict(String message){super(message);}}
}
