package publishing;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/** Local and shared ZIP64 templates. Asset bytes never accumulate in a project-sized byte array. */
public final class PublicationLargeFiles {
    public static final long MAX_BYTES=10L*1024*1024*1024;
    private static final Set<String> TEMPLATE_KINDS = Set.of("SUBLIMATION", "BUSINESS_CARDS", "LABELS", "BILL_BOOKS");
    public static boolean sharedTemplate(String kind) {
        return TEMPLATE_KINDS.contains(kind);
    }
    public static long sharedLimit(String kind) {
        return sharedTemplate(kind) ? MAX_BYTES : PublicationFiles.MAX_BYTES;
    }
    public static final long MAX_IMAGE_BYTES=MAX_BYTES;
    public static final int MAX_JSON_BYTES=PublicationFiles.MAX_BYTES;
    public static Path cache(){return Path.of(System.getProperty("user.home"),"banner-asset-cache");}
    public static Path store(InputStream input,Path cache)throws IOException {
        return store(input,cache,MAX_IMAGE_BYTES);
    }
    private static Path store(InputStream input,Path cache,long limit)throws IOException {
        Files.createDirectories(cache);Path partial=Files.createTempFile(cache,"asset-",".partial");
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException ex){throw new IOException(ex);}
        try {
            long size=0;byte[] buffer=new byte[1024*1024];
            try(OutputStream output=new BufferedOutputStream(Files.newOutputStream(partial), 1024*1024)){
                int count;while((count=input.read(buffer))!=-1){if(Thread.currentThread().isInterrupted())throw new IOException("Template operation cancelled.");size+=count;if(size>limit)throw new IOException("Image exceeds the remaining 10 GiB template budget.");digest.update(buffer,0,count);output.write(buffer,0,count);}
            }
            Path target=cache.resolve(HexFormat.of().formatHex(digest.digest()));
            if(!Files.exists(target))try{Files.move(partial,target,StandardCopyOption.ATOMIC_MOVE);}catch(AtomicMoveNotSupportedException ex){Files.move(partial,target,StandardCopyOption.REPLACE_EXISTING);}
            else if(Files.size(target)!=size)throw new IOException("Cached artwork failed its size check.");
            return target;
        }finally{Files.deleteIfExists(partial);}
    }
    public static void write(Path target,Publication publication)throws IOException {
        publication.validate();byte[] json=PublicationPreview.documentJson(publication,publication);
        if(json.length>MAX_JSON_BYTES)throw new IOException("Template metadata exceeds 48 MiB.");
        long expected=json.length;
        for(String id:publication.assetIds()){long size=publication.assetSize(id);if(size<1||size>MAX_IMAGE_BYTES)throw new IOException("Artwork exceeds the 10 GiB template budget.");expected+=size;if(expected>MAX_BYTES)throw new IOException("Template exceeds 10 GiB expanded size.");}
        Path parent=target.toAbsolutePath().getParent();Files.createDirectories(parent);
        Path partial=Files.createTempFile(parent,"banner-",".partial");
        try {
            // Level zero keeps save CPU bounded and avoids pointless recompression of JPEG/PNG.
            try(ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(partial), 1024*1024))) {
                zip.setLevel(0);zip.putNextEntry(new ZipEntry("publication.json"));zip.write(json);zip.closeEntry();
                byte[] buffer=new byte[1024*1024];long total=json.length;
                for(String id:publication.assetIds()) {
                    zip.putNextEntry(new ZipEntry("assets/"+id));long count=0;
                    try(InputStream input=publication.openAsset(id)){int n;while((n=input.read(buffer))!=-1){if(Thread.currentThread().isInterrupted())throw new IOException("Template save cancelled.");count+=n;total+=n;if(count>MAX_IMAGE_BYTES||total>MAX_BYTES)throw new IOException("Artwork changed or exceeds template limits.");zip.write(buffer,0,n);}}
                    if(count!=publication.assetSize(id))throw new IOException("Artwork changed while saving.");zip.closeEntry();
                }
            }
            if(Files.size(partial)>MAX_BYTES)throw new IOException("Template including archive overhead exceeds 10 GiB.");
            try{Files.move(partial,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException ex){Files.move(partial,target,StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(partial);}
    }
    public static Publication read(Path archive,Path cache)throws IOException {
        return read(archive,cache,null);
    }

    public record Opened(Publication document,String revision) {}

    /** Hash the actual stream we parsed, including ZIP directory and trailing bytes.
     * Compare to the current file before handing out an editable snapshot. */
    public static Opened openVerified(Path archive,Path cache)throws IOException {
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IOException(e);}
        Publication document=read(archive,cache,digest);
        String revision=HexFormat.of().formatHex(digest.digest());
        try(var input=new DigestInputStream(Files.newInputStream(archive),digest)){
            drain(input);
        }
        if(!revision.equals(HexFormat.of().formatHex(digest.digest())))
            throw new IOException("Template changed while opening. Refresh and reopen it.");
        return new Opened(document,revision);
    }

    private static void drain(InputStream input)throws IOException{
        byte[] buffer=new byte[256*1024];
        while(input.read(buffer)!=-1)
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Template operation cancelled.");
    }

    private static Publication read(Path archive,Path cache,MessageDigest digest)throws IOException {
        Map<String,Path> files = new LinkedHashMap<>();
        Publication p = scan(archive, (id, input, remaining) -> {
            Path file = store(input, cache, remaining);
            files.put(id, file);
            return Files.size(file);
        },digest);
        p.assetFiles = files;
        p.validate();
        return p;
    }

    /** Validate a shared revision without unpacking a second copy of every image. */
    public static String verifyTemplate(Path archive, String expectedTitle) throws Exception {
        Map<String, byte[]> hashes = new TreeMap<>();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[1024*1024];
        Publication p = scan(archive, (id, input, remaining) -> {
            long size = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Template verification cancelled.");
                size += count;
                if (size > remaining) throw new IOException("Expanded template exceeds 10 GiB.");
                digest.update(buffer, 0, count);
            }
            hashes.put(id, digest.digest());
            return size;
        });
        PublicationTemplates.requireTemplate(p);
        if (expectedTitle != null && !expectedTitle.equals(p.title))
            throw new IllegalArgumentException("Template name does not match its archive.");
        return PublicationTemplates.fingerprint(p, hashes);
    }

    private interface AssetReader {
        long read(String id, InputStream input, long remaining) throws IOException;
    }

    private static Publication scan(Path archive, AssetReader reader) throws IOException {
        return scan(archive,reader,null);
    }

    private static Publication scan(Path archive, AssetReader reader,MessageDigest digest) throws IOException {
        if(Files.size(archive)>MAX_BYTES)throw new IOException("Template exceeds 10 GiB.");
        Set<String> seen=new HashSet<>();byte[] json=null;long total=0;
        try(InputStream raw=Files.newInputStream(archive);
            InputStream stream=digest==null?raw:new DigestInputStream(raw,digest);
            ZipInputStream zip=new ZipInputStream(new BufferedInputStream(stream, 1024*1024))) {
            ZipEntry entry;while((entry=zip.getNextEntry())!=null) {
                String name=entry.getName();
                if(entry.isDirectory()||(!name.equals("publication.json")&&!name.matches("assets/[A-Za-z0-9_-]{1,100}"))||!seen.add(name)||seen.size()>10001)throw new IOException("Unsafe, duplicate or excessive template entries.");
                if(name.equals("publication.json")){json=zip.readNBytes(MAX_JSON_BYTES+1);if(json.length>MAX_JSON_BYTES)throw new IOException("Template metadata exceeds 48 MiB.");total+=json.length;}
                else {
                    long size = reader.read(name.substring(7), zip, MAX_BYTES-total);
                    if (size == 0) throw new IOException("Empty artwork asset.");
                    total += size;
                }
                if(total>MAX_BYTES)throw new IOException("Expanded template exceeds 10 GiB.");zip.closeEntry();
            }
            if(digest!=null)drain(stream);
        }
        return parse(json);
    }

    /** Only for thumbnails. Never save or print this partial document. */
    public static Publication previewPage(Path archive,int index,Path cache)throws IOException {
        if(Files.size(archive)>MAX_BYTES)throw new IOException("Template exceeds 10 GiB.");
        try(ZipFile zip=new ZipFile(archive.toFile())){
            if(zip.size()>10001)throw new IOException("Excessive template entries.");
            var metadata=zip.getEntry("publication.json");
            if(metadata==null)throw new IOException("Missing template document.");
            byte[] json;
            try(var in=zip.getInputStream(metadata)){json=in.readNBytes(MAX_JSON_BYTES+1);}
            if(json.length>MAX_JSON_BYTES)throw new IOException("Template metadata exceeds 48 MiB.");
            var p=parse(json);
            if(index<0||index>=p.pages.size())throw new IOException("Page unavailable.");
            var page=p.pages.get(index);
            Set<String> assets=new LinkedHashSet<>();
            for(var layer:page.objects)if(!layer.hidden)assets.add(layer.asset);
            for(var master:p.masters)if(master.name.equals(page.master))
                for(var layer:master.objects)if(!layer.hidden)assets.add(layer.asset);
            long remaining=MAX_BYTES-json.length;
            for(String id:assets){
                if(!id.matches("[A-Za-z0-9_-]{1,100}"))continue;
                var entry=zip.getEntry("assets/"+id);
                if(entry==null)continue;
                try(var input=zip.getInputStream(entry)){
                    var file=store(input,cache,remaining);
                    remaining-=Files.size(file);
                    p.assetFiles.put(id,file);
                }
            }
            return p;
        }
    }

    private static Publication parse(byte[] json)throws IOException{
        if(json==null)throw new IOException("Template document is missing.");
        try{Publication p=Publication.JSON.fromJson(new String(json,StandardCharsets.UTF_8),Publication.class);if(p==null)throw new IOException("Empty template.");p.assets.clear();p.validate();return p;}catch(RuntimeException ex){throw new IOException("Invalid template.",ex);}
    }
    private PublicationLargeFiles(){}
}
