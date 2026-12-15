package gy.deckers.studio;

import com.google.gson.*;
import services.LanApiClient;
import utils.SecureFilePermissions;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Read-only originals are fetched in bounded, authenticated chunks. Editors receive independent copies. */
final class DocumentQueueFiles {
    static final int CHUNK=1024*1024;
    static final Set<String> RASTER=Set.of("jpg","jpeg","png","bmp","gif","tif","tiff","heic","heif","webp");
    static final Set<String> OTHER=Set.of("doc","docx","pdf","xlsx","xls","ppt","pptx","odt","ods","odp","rtf","txt",
        "csv","svg","psd","ai","eps","cdr","zip","mp3","wav","m4a","mp4","mov","webm","stl","3mf");
    record Item(UUID id,int index,String name,long size,String digest,boolean blocked,long expiresAt){
        Item{
            String ext=extension(name);
            if(index<0||index>99||size<1||size>2_000_000_000L||name.length()>180||name.lastIndexOf('.')<=0
                ||name.startsWith(".")||!name.strip().equals(name)||name.matches("(?s).*[\\\\/:*?\"<>|\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069].*")
                ||name.matches("(?i)^(con|aux|prn|nul|com\\d|lpt\\d)\\..*")||(!RASTER.contains(ext)&&!OTHER.contains(ext))
                ||!blocked&&!digest.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid document details.");
        }
        String ext(){return extension(name);}
        boolean image(){return RASTER.contains(ext());}
        boolean word(){return ext().equals("docx")||ext().equals("doc");}
        boolean pdf(){return ext().equals("pdf");}
        boolean printable(){return pdf()||image()||word();}
        static Item of(JsonObject job,JsonObject file){
            return new Item(UUID.fromString(job.get("id").getAsString()),file.get("index").getAsInt(),file.get("name").getAsString(),
                file.get("size").getAsLong(),field(file,"sha256"),file.get("blocked").getAsBoolean(),
                job.get("status").getAsString().equals("ARCHIVED")?Long.MAX_VALUE:job.get("expiresAt").getAsLong());
        }
    }
    record Local(Item item,Path path){}
    @FunctionalInterface interface Gateway {JsonObject fetch(JsonObject request)throws Exception;}
    private final Gateway gateway;
    private final Path root;
    private final Clock clock;
    private final Set<Path> active=ConcurrentHashMap.newKeySet();
    private final String session=UUID.randomUUID().toString();
    private volatile int generation;
    DocumentQueueFiles(Path root,Clock clock,Gateway gateway){this.root=root;this.clock=clock;this.gateway=gateway;}
    private static final class Holder {
        static final DocumentQueueFiles INSTANCE=new DocumentQueueFiles(Path.of(System.getProperty("user.home"),"document-queue-cache"),Clock.systemUTC(),LanApiClient::studioDocumentQueue);
        static final ScheduledExecutorService WORKER=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"document-cache-cleanup");t.setDaemon(true);return t;});
        static{WORKER.scheduleWithFixedDelay(()->INSTANCE.cleanup(false),0,1,TimeUnit.HOURS);}
    }
    static DocumentQueueFiles current(){return Holder.INSTANCE;}
    void signedOut(){generation++;Holder.WORKER.execute(()->cleanup(true));}
    static String field(JsonObject data,String name){
        return data.has(name)&&!data.get(name).isJsonNull()?data.get(name).getAsString():"";
    }
    static String extension(String name){return name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);}
    static String size(long bytes){
        return bytes>=1_000_000_000?String.format(Locale.ROOT,"%.2f GB",bytes/1e9):
            bytes>=1_000_000?String.format(Locale.ROOT,"%.1f MB",bytes/1e6):Math.max(1,(bytes+999)/1000)+" KB";
    }
    static JsonObject action(String action,JsonObject job){
        var data=new JsonObject();data.addProperty("action",action);
        if(job!=null){data.add("id",job.get("id"));data.add("revision",job.get("revision"));}
        return data;
    }
    Local fetch(Item item,Consumer<String> status)throws Exception{
        int start=generation;
        if(item.blocked())throw new IOException("This file was blocked during verification.");
        if(item.expiresAt()<=clock.millis())throw new IOException("This upload has expired.");
        if(Files.isSymbolicLink(root))throw new IOException("Check document storage on this workstation.");
        Files.createDirectories(root);SecureFilePermissions.restrictDirectoryToOwner(root);
        long deadline=Math.min(item.expiresAt(),clock.millis()+Duration.ofHours(24).toMillis());
        Path folder=Files.createTempDirectory(root,deadline+"-"+session+"-");active.add(folder);
        boolean success=false;
        try{
            SecureFilePermissions.restrictDirectoryToOwner(folder);
            if(Files.getFileStore(folder).getUsableSpace()<item.size())throw new IOException("Free disk space before opening this file.");
            Path file=folder.resolve(item.name());
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            var request=action("READ",null);
            request.addProperty("id",item.id().toString());request.addProperty("index",item.index());
            try(var out=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)){
                SecureFilePermissions.restrictFileToOwner(file);
                for(long offset=0;offset<item.size();offset+=CHUNK){
                    if(start!=generation||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cancelled.");
                    request.addProperty("offset",offset);
                    var result=gateway.fetch(request);
                    byte[] bytes=Base64.getDecoder().decode(result.get("bytes").getAsString());
                    if(result.get("offset").getAsLong()!=offset||bytes.length!=Math.min(CHUNK,item.size()-offset))
                        throw new IOException("An incomplete document was received. Please retry.");
                    sha.update(bytes);out.write(bytes);
                    status.accept("Receiving "+item.name()+" · "+(offset+bytes.length)*100/item.size()+"%");
                }
            }
            if(!HexFormat.of().formatHex(sha.digest()).equals(item.digest()))throw new IOException("Document verification failed. Please retry.");
            if(start!=generation||deadline<=clock.millis())throw new IOException("This upload is no longer available.");
            success=true;return new Local(item,file);
        }finally{
            active.remove(folder);if(!success)remove(folder);
        }
    }
    /** Never overwrite an existing customer file, even when names collide in an iPhone batch. */
    static Path saveCopy(Local local,Path destination,boolean directory)throws Exception{
        String name=local.item().name();
        Path requested=(directory?destination.resolve(name):destination).toAbsolutePath();
        if(!extension(requested.getFileName().toString()).equals(local.item().ext()))
            throw new IOException("Keep the original file extension when saving.");
        Path pending=Files.createTempFile(requested.getParent(),".deckers-",".partial");
        try{
            var sha=MessageDigest.getInstance("SHA-256");
            try(var input=new java.security.DigestInputStream(Files.newInputStream(local.path()),sha);
                var output=Files.newOutputStream(pending)){
                input.transferTo(output);
            }
            if(!HexFormat.of().formatHex(sha.digest()).equals(local.item().digest()))
                throw new IOException("The file changed before saving. Select it again.");
            int dot=name.lastIndexOf('.');
            for(int copy=1;copy<=1000;copy++){
                Path target=copy==1?requested:requested.resolveSibling(name.substring(0,dot)+" ("+copy+")"+name.substring(dot));
                try{return Files.move(pending,target);}
                catch(FileAlreadyExistsException duplicate){
                    if(!directory)throw new IOException("A file with that name already exists. Choose a new name.");
                }
            }
            throw new IOException("Choose a different destination folder.");
        }finally{Files.deleteIfExists(pending);}
    }
    static void release(Local local){if(local!=null)remove(local.path().getParent());}
    private static boolean temporary(Path folder){
        return folder!=null&&folder.getFileName()!=null&&folder.getFileName().toString().matches("\\d{13}-[0-9a-f-]{36}-\\d+");
    }
    private static void remove(Path folder){
        if(!temporary(folder)||!Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS))return;
        try(var files=Files.list(folder)){
            for(Path path:files.toList())if(!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(path);
            Files.deleteIfExists(folder);
        }catch(IOException ignored){/* An external editor may still hold this file. Retry at the next sweep. */}
    }
    void cleanup(boolean logout){
        if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))return;
        try(var stream=Files.list(root)){
            for(Path folder:stream.toList()){
                String name=folder.getFileName().toString();
                if(!temporary(folder)||active.contains(folder))continue;
                if(Long.parseLong(name.substring(0,13))<=clock.millis()||logout&&name.contains(session))remove(folder);
            }
        }catch(IOException ignored){/* Retry on the next sweep. */}
    }
}
