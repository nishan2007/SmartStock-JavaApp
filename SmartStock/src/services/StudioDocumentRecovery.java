package services;

import com.google.gson.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Offline recovery into an empty, separate store folder. Never replaces live heads. */
public final class StudioDocumentRecovery {
    private StudioDocumentRecovery() {}

    public static void main(String[] args)throws Exception{
        if(args.length!=3)throw new IllegalArgumentException("Provide a backup catalog, downloaded revision folder and new output folder.");
        Path downloads=Path.of(args[1]);
        restore(Path.of(args[0]),Path.of(args[2]),id->Files.readAllBytes(downloads.resolve(id+".json")));
    }

    interface Backup {byte[] read(String id)throws IOException;}

    static void restore(Path catalog,Path output,Backup backup)throws Exception{
        if(Files.exists(output,LinkOption.NOFOLLOW_LINKS))throw new IOException("Choose a new recovery directory.");
        JsonArray rows=JsonParser.parseString(Files.readString(catalog)).getAsJsonArray();
        Path destination=output.toAbsolutePath().normalize();
        Path staged=Files.createTempDirectory(destination.getParent(),".documents-recovery-");
        try{
            for(JsonElement item:rows){
                JsonObject row=item.getAsJsonObject();
                String id=UUID.fromString(row.get("id").getAsString()).toString();
                if(row.has("versions")){
                    for(JsonElement value:row.remove("versions").getAsJsonArray())
                        revision(staged,backup,id,value.getAsJsonObject(),false);
                }
                revision(staged,backup,id,row,true);
            }
            Files.move(staged,destination,StandardCopyOption.ATOMIC_MOVE);
        }finally{
            if(Files.exists(staged))try(var files=Files.walk(staged)){
                for(Path path:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }

    private static void revision(Path folder,Backup backup,String id,JsonObject row,boolean head)throws Exception{
        String backupId=UUID.fromString(row.remove("backupId").getAsString()).toString();
        byte[] payload=backup.read(backupId);
        JsonObject envelope=JsonParser.parseString(new String(payload,java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        byte[] bytes=Base64.getDecoder().decode(envelope.remove("contentBase64").getAsString());
        String digest=StudioTemplateStore.hash(bytes);
        if(bytes.length>publishing.PublicationFiles.MAX_BYTES||!row.equals(envelope)||!id.equals(row.get("id").getAsString())
                ||!"DOCUMENTS".equals(row.get("kind").getAsString())||!digest.equals(row.get("sha256").getAsString())
                ||bytes.length!=row.get("size").getAsInt())throw new IOException("Invalid document backup.");
        StudioWordPackage.validate(bytes);
        Path document=folder.resolve(digest+".docx");
        if(!Files.exists(document))Files.write(document,bytes,StandardOpenOption.CREATE_NEW);
        Path metadata=head?folder.resolve(id+".head.json"):
                Files.createDirectories(folder.resolve(id+".history")).resolve(StudioTemplateStore.revisionKey(row)+".json");
        Files.writeString(metadata,row.toString(),StandardOpenOption.CREATE_NEW);
        if(!head)Files.write(metadata.resolveSibling(digest+".available"),new byte[0]);
        Files.write(folder.resolve(StudioTemplateStore.pendingName(row)),payload);
        Files.writeString(folder.resolve("catalog.pending"),UUID.randomUUID().toString());
    }
}
