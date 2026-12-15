package gy.deckers.studio;

import com.google.gson.Gson;
import com.sun.jna.platform.win32.Crypt32Util;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import publishing.PublicationFiles;

/** A local, Windows-protected recovery copy. Never part of the shared catalog. */
final class DocumentDrafts {
    private static final Gson JSON=new Gson();
    private final Path folder;
    record Metadata(String title, SharedDocumentLibrary.Entry entry, SharedDocumentLibrary.Entry source) {
        Metadata(String title,SharedDocumentLibrary.Entry entry){this(title,entry,null);}
        SharedDocumentLibrary.Entry protectedBy(){return entry!=null?entry:source;}
    }
    record Draft(Metadata metadata,byte[] content) {}

    DocumentDrafts(Path root,String server,int location,int staff){
        if(location<=0||staff<=0)throw new IllegalArgumentException("Sign in to recover documents.");
        byte[] scope=(server+"/"+location+"/"+staff).getBytes(StandardCharsets.UTF_8);
        folder=root.resolve(UUID.nameUUIDFromBytes(scope).toString());
    }

    Path create(){return folder.resolve(UUID.randomUUID()+".draft");}
    private String identity(SharedDocumentLibrary.Entry entry){return entry.store().id()+"/"+entry.id();}
    private List<String> recentIds()throws IOException{
        Path file=folder.resolve("recent");
        if(!Files.isRegularFile(file)||Files.size(file)>4096)return List.of();
        return Files.readAllLines(file);
    }
    void remember(SharedDocumentLibrary.Entry entry)throws IOException{
        var ids=new LinkedHashSet<String>();
        ids.add(identity(entry));
        ids.addAll(recentIds());
        Files.createDirectories(folder);
        Files.write(folder.resolve("recent"),ids.stream().limit(20).toList());
    }
    List<SharedDocumentLibrary.Entry> recent(List<SharedDocumentLibrary.Entry> authorized)throws IOException{
        var ids=recentIds();
        return authorized.stream().filter(entry->ids.contains(identity(entry)))
                .sorted(Comparator.comparingInt(entry->ids.indexOf(identity(entry)))).toList();
    }
    List<Path> list()throws IOException{
        if(!Files.isDirectory(folder))return List.of();
        try(Stream<Path> files=Files.list(folder)){
            return files.filter(p->p.toString().endsWith(".draft")&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparingLong((Path p)->p.toFile().lastModified()).reversed()).toList();
        }
    }
    void write(Path path,Metadata meta,byte[] content)throws IOException{
        if(!path.getParent().equals(folder)||content.length>PublicationFiles.MAX_BYTES)throw new IOException("Unable to save local draft.");
        var buffer=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(buffer)){
            out.writeUTF(JSON.toJson(meta));
            out.write(content);
        }
        byte[] encrypted=Crypt32Util.cryptProtectData(buffer.toByteArray());
        Files.createDirectories(folder);
        Path tmp=Files.createTempFile(folder,".saving-",".tmp");
        try{
            Files.write(tmp,encrypted);
            Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(tmp);}
    }
    Draft read(Path path)throws IOException{
        if(!path.getParent().equals(folder)||Files.size(path)>PublicationFiles.MAX_BYTES+1048576)
            throw new IOException("This draft cannot be recovered.");
        byte[] plain=Crypt32Util.cryptUnprotectData(Files.readAllBytes(path));
        try(var in=new DataInputStream(new ByteArrayInputStream(plain))){
            return new Draft(JSON.fromJson(in.readUTF(),Metadata.class),in.readAllBytes());
        }
    }
}
