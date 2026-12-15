package services;

import com.google.gson.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import utils.SecureFilePermissions;
import static services.StorefrontService.*;

/** Outbound authenticated pull, independent of the customer website and till request threads. */
final class StudioUploadTransfer {
    static final int CHUNK=8*1024*1024;
    static final long KEEP=Duration.ofDays(14).toMillis();
    static final int LAN_CHUNK=1024*1024;
    record Source(String name,long size,List<String> digests){}
    record Batch(UUID id,int store,long submitted,long expires,JsonObject sender,String notes,List<Source> files){}
    record Checked(String name,long size,String sha256,boolean blocked){}
    @FunctionalInterface interface Reader{byte[] read(int index,int part,int size)throws Exception;}
    @FunctionalInterface interface Scanner{boolean clean(Path file,String name)throws Exception;}
    private static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
        .followRedirects(HttpClient.Redirect.NEVER).build();
    private final StorefrontConfig config;
    private final int store;
    StudioUploadTransfer(StorefrontConfig config,int store){this.config=config;this.store=store;}

    private HttpRequest request(String action,UUID id,int index,int part){
        var body=new JsonObject();body.addProperty("action",action);
        if(id!=null)body.addProperty("id",id.toString());
        if(action.equals("download")){body.addProperty("index",index);body.addProperty("part",part);}
        return HttpRequest.newBuilder(URI.create(config.origin()+"/shop/internal/documents?storeId="+store))
            .timeout(Duration.ofSeconds(action.equals("qr")?10:120))
            .header("Content-Type","application/json").header("X-Storefront-Key",config.edgeKey())
            .header("X-Storefront-Instance",config.instanceId())
            .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
    }
    JsonObject call(String action,UUID id)throws Exception{
        var response=HTTP.send(request(action,id,0,0),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if(response.statusCode()!=200)throw new IOException("Document service unavailable ("+response.statusCode()+").");
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
    byte[] read(UUID id,int index,int part,int expected)throws Exception{
        var response=HTTP.send(request("download",id,index,part),HttpResponse.BodyHandlers.ofByteArray());
        if(response.statusCode()!=200||response.body().length!=expected)throw new IOException("Document part unavailable.");
        return response.body();
    }
    static Batch parse(JsonObject data,UUID id,int store,Clock clock){
        long submitted=data.get("submittedAt").getAsLong(),expires=data.get("expiresAt").getAsLong();
        if(!id.toString().equals(text(data,"id"))||integer(data,"storeId")!=store||integer(data,"chunkSize")!=CHUNK
            ||submitted>clock.millis()+60000||expires<=clock.millis()||expires-submitted!=KEEP)
            throw new IllegalArgumentException("Invalid upload destination or deadline.");
        var sender=data.getAsJsonObject("sender");String notes=text(data,"notes");
        if(sender==null||text(sender,"name").isBlank()||text(sender,"name").length()>150||notes.length()>2000
            ||sender.toString().length()>3000||notes.indexOf(0)>=0)throw new IllegalArgumentException("Invalid contact or instructions.");
        List<Source> files=new ArrayList<>();
        long total=0;
        for(var entry:data.getAsJsonArray("files")){
            var file=entry.getAsJsonObject();
            String name=text(file,"name");StudioUploadScanner.extension(name);
            long size=file.get("size").getAsLong();
            if(size<1||size>2_000_000_000||(total+=size)>5_000_000_000L||files.size()>=100)
                throw new IllegalArgumentException("Invalid file size.");
            var digests=new ArrayList<String>();
            for(var digest:file.getAsJsonArray("digests")){
                if(!digest.getAsString().matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid checksum.");
                digests.add(digest.getAsString());
            }
            if(digests.size()!=(size+CHUNK-1)/CHUNK)throw new IllegalArgumentException("Incomplete file.");
            files.add(new Source(name,size,List.copyOf(digests)));
        }
        if(files.isEmpty()||files.size()!=integer(data,"count"))throw new IllegalArgumentException("Missing documents.");
        return new Batch(id,store,submitted,expires,sender,notes,List.copyOf(files));
    }
    static Path folder(Path root,int store,boolean archived,UUID id)throws IOException{
        if(store<1)throw new IllegalArgumentException("Choose a store.");
        Path base=root.resolve("store-"+store);
        Path group=base.resolve(archived?"archive":"temporary");
        Path directory=group.resolve(id.toString());
        for(Path path:List.of(root,base,group,directory)){
            if(Files.isSymbolicLink(path))throw new IOException("Unsafe document directory.");
            Files.createDirectories(path);SecureFilePermissions.restrictDirectoryToOwner(path);
        }
        return directory;
    }
    static Path file(Path folder,int index)throws IOException{
        if(index<0||index>=100)throw new IllegalArgumentException("Invalid file position.");
        Path path=folder.resolve(index+".bin");
        if(Files.isSymbolicLink(path))throw new IOException("Unsafe document.");
        return path;
    }
    static String sha256(byte[] bytes)throws Exception{
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
    static String sha256(Path file)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(var in=new java.security.DigestInputStream(Files.newInputStream(file),digest)){in.transferTo(OutputStream.nullOutputStream());}
        return HexFormat.of().formatHex(digest.digest());
    }
    static List<Checked> receive(Path root,Batch batch,Clock clock,Reader remote,Scanner scanner)throws Exception{
        var folder=folder(root,batch.store(),false,batch.id());
        var result=new ArrayList<Checked>();
        // An interrupted transfer must still be eligible for cleanup without a database row.
        Path deadline=folder.resolve("deadline");
        if(!Files.exists(deadline))Files.writeString(deadline,Long.toString(batch.expires()),StandardOpenOption.CREATE_NEW);
        for(int index=0;index<batch.files().size();index++){
            Source source=batch.files().get(index);Path path=file(folder,index);
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(var disk=new RandomAccessFile(path.toFile(),"rw")){
                SecureFilePermissions.restrictFileToOwner(path);
                for(int part=0;part<source.digests().size();part++){
                    if(clock.millis()>=batch.expires())throw new IOException("Submission expired.");
                    long offset=(long)part*CHUNK;
                    int size=(int)Math.min(CHUNK,source.size()-offset);
                    String expected=source.digests().get(part);
                    byte[] bytes=null;
                    if(disk.length()>=offset+size){
                        bytes=new byte[size];disk.seek(offset);disk.readFully(bytes);
                        if(!expected.equals(sha256(bytes)))bytes=null;
                    }
                    if(bytes==null){
                        bytes=remote.read(index,part,size);
                        if(bytes.length!=size||!expected.equals(sha256(bytes)))throw new IOException("Document checksum mismatch.");
                        disk.seek(offset);disk.write(bytes);
                    }
                    digest.update(bytes);
                }
                disk.setLength(source.size());disk.getChannel().force(true);
            }
            boolean clean=scanner.clean(path,source.name());
            String checksum=HexFormat.of().formatHex(digest.digest());
            if(clean&&!checksum.equals(sha256(path)))throw new IOException("File changed during scanning.");
            if(!clean)Files.deleteIfExists(path);
            result.add(new Checked(source.name(),source.size(),clean?checksum:null,!clean));
        }
        if(clock.millis()>=batch.expires())throw new IOException("Submission expired.");
        return result;
    }
    static void archive(Path original,Path destination,int index,String hash)throws Exception{
        Path from=file(original,index),to=file(destination,index);
        if(Files.isRegularFile(to)&&hash.equals(sha256(to)))return;
        Path pending=Files.createTempFile(destination,"copy-",".partial");
        try{
            Files.copy(from,pending,StandardCopyOption.REPLACE_EXISTING);
            SecureFilePermissions.restrictFileToOwner(pending);
            try(var channel=FileChannel.open(pending,StandardOpenOption.WRITE)){channel.force(true);}
            if(!hash.equals(sha256(pending)))throw new IOException("Archived file failed verification.");
            Files.move(pending,to,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
        }finally{Files.deleteIfExists(pending);}
    }
    static JsonObject chunk(Path folder,int position,long length,long offset)throws IOException{
        if(offset<0||offset>=length||offset%LAN_CHUNK!=0)throw new IllegalArgumentException("Invalid position.");
        var bytes=new byte[(int)Math.min(LAN_CHUNK,length-offset)];
        try(var in=new RandomAccessFile(file(folder,position).toFile(),"r")){
            if(in.length()!=length)throw new IOException("Incomplete file.");
            in.seek(offset);in.readFully(bytes);
        }
        var response=new JsonObject();
        response.addProperty("bytes",Base64.getEncoder().encodeToString(bytes));
        response.addProperty("offset",offset);return response;
    }
    static void remove(Path folder)throws IOException{
        if(!Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS))return;
        try(var files=Files.list(folder)){
            for(Path file:files.toList()){
                if(!file.getFileName().toString().matches("[0-9]{1,2}\\.bin|deadline|copy-[0-9]+\\.partial"))
                    throw new IOException("Unexpected file in document storage.");
                if(!file.getFileName().toString().equals("deadline"))Files.deleteIfExists(file);
            }
        }
        Files.deleteIfExists(folder.resolve("deadline"));
        Files.deleteIfExists(folder);
    }
}
