package services;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class StudioDocumentsTest {
    @TempDir Path root;
    private final String id = UUID.randomUUID().toString();

    private JsonObject request(String action) {
        var r = new JsonObject();
        r.addProperty("action", action);
        r.addProperty("id", id);
        r.addProperty("storageStoreId", 1);
        r.addProperty("kind", "DOCUMENTS");
        return r;
    }

    private byte[] docx(String text) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write(("<Types><Override PartName='/word/document.xml' ContentType='application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml'/></Types>").getBytes());
            zip.putNextEntry(new ZipEntry("_rels/.rels"));
            zip.write("<Relationships><Relationship Target='word/document.xml'/></Relationships>".getBytes());
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(("<document xmlns='http://schemas.openxmlformats.org/wordprocessingml/2006/main'><body><p><r><t>"+text+"</t></r></p></body></document>").getBytes());
        }
        return bytes.toByteArray();
    }

    private JsonObject save(StudioTemplateLibraryRouter client, String expected, byte[] bytes) throws Exception {
        var begin = request("BEGIN");
        begin.addProperty("name", "Letter");
        begin.addProperty("expected", expected);
        begin.addProperty("sha256", StudioTemplateStore.hash(bytes));
        begin.addProperty("size", bytes.length);
        var upload = ((Map<?,?>)client.execute(begin)).get("uploadId").toString();
        var chunk = request("CHUNK");
        chunk.addProperty("uploadId", upload);
        chunk.addProperty("offset", 0);
        chunk.addProperty("bytes", Base64.getEncoder().encodeToString(bytes));
        client.execute(chunk);
        var finish = request("FINISH");
        finish.addProperty("uploadId", upload);
        var saved=(JsonObject)client.execute(finish);
        assertEquals(upload,saved.get("revision").getAsString());
        return saved;
    }

    @Test void reopenAcrossClientsWithRevisionAndStoreChecks() throws Exception {
        var cloud = new StudioPublicationTemplateStoreTest.Cloud();
        var store = new StudioPublicationTemplateStore(root, cloud, "DOCUMENTS");
        var locations = Map.of(1,"A",2,"B");
        var a = new StudioTemplateLibraryRouter(locations,Set.of(1),1,(s,r)->store.execute(s,4,r));
        var b = new StudioTemplateLibraryRouter(locations,Set.of(1,2),2,(s,r)->store.execute(s,5,r));
        var other = new StudioTemplateLibraryRouter(locations,Set.of(2),2,(s,r)->store.execute(s,6,r));
        byte[] original = docx("First");
        var created=save(a,"",original);
        String revision=created.get("revision").getAsString();
        var list = request("LIST");
        list.addProperty("viewStoreId",0);
        assertEquals(1,((JsonObject)b.execute(list)).getAsJsonArray("templates").size());
        assertEquals(0,((JsonObject)other.execute(list)).getAsJsonArray("templates").size());
        var read = request("READ");
        read.addProperty("offset",0);
        read.add("sha256",created.get("sha256"));
        assertArrayEquals(original,Base64.getDecoder().decode(((Map<?,?>)b.execute(read)).get("bytes").toString()));
        var updated = save(b,revision,docx("Second"));
        assertEquals(5,updated.get("editorId").getAsInt());
        assertThrows(StudioTemplateStore.Conflict.class,()->save(a,revision,docx("Stale")));
        assertThrows(SecurityException.class,()->other.execute(read));
        assertThrows(SecurityException.class,()->other.execute(request("HISTORY")));
        assertEquals(1,((JsonObject)a.execute(request("HISTORY"))).getAsJsonArray("versions").size());
        assertArrayEquals(original,Base64.getDecoder().decode(((Map<?,?>)a.execute(read)).get("bytes").toString()));
        assertThrows(IllegalArgumentException.class,()->save(b,updated.get("revision").getAsString(),new byte[]{1,2,3}));
        store.backupPending();
        assertFalse(cloud.files.isEmpty());
        Path recovery=root.resolve("restored");
        Files.createDirectory(recovery);
        Path catalog=root.resolve("store-1/backup-catalog.json");
        StudioDocumentRecovery.restore(catalog,recovery.resolve("store-1"),cloud.files::get);
        var recovered=new StudioPublicationTemplateStore(recovery,cloud,"DOCUMENTS");
        assertArrayEquals(original,Base64.getDecoder().decode(((Map<?,?>)recovered.execute(1,5,read)).get("bytes").toString()));
        read.add("sha256",updated.get("sha256"));
        assertArrayEquals(docxText(updated,root),Base64.getDecoder().decode(((Map<?,?>)recovered.execute(1,5,read)).get("bytes").toString()));
        assertThrows(IOException.class,()->StudioDocumentRecovery.restore(catalog,recovery.resolve("store-1"),cloud.files::get));
    }
    @Test void losingStoreAccessBetweenUploadAndCommitKeepsThePreviousVersion()throws Exception{
        var store=new StudioPublicationTemplateStore(root,new StudioPublicationTemplateStoreTest.Cloud(),"DOCUMENTS");
        var locations=Map.of(1,"A",2,"B");
        var client=new StudioTemplateLibraryRouter(locations,Set.of(1,2),2,(s,r)->store.execute(s,4,r));
        var revoked=new StudioTemplateLibraryRouter(locations,Set.of(2),2,(s,r)->store.execute(s,4,r));
        var other=new StudioTemplateLibraryRouter(locations,Set.of(1),1,(s,r)->store.execute(s,5,r));
        var original=save(client,"",docx("Original"));
        byte[] changed=docx("Changed");
        var begin=request("BEGIN");
        begin.addProperty("name","Letter");
        begin.add("expected",original.get("revision"));
        begin.addProperty("sha256",StudioTemplateStore.hash(changed));
        begin.addProperty("size",changed.length);
        String upload=((Map<?,?>)client.execute(begin)).get("uploadId").toString();
        var chunk=request("CHUNK");
        chunk.addProperty("uploadId",upload);
        chunk.addProperty("offset",0);
        chunk.addProperty("bytes",Base64.getEncoder().encodeToString(changed));
        client.execute(chunk);
        var finish=request("FINISH");
        finish.addProperty("uploadId",upload);
        assertThrows(IllegalArgumentException.class,()->other.execute(finish));
        assertThrows(SecurityException.class,()->revoked.execute(finish));
        var abort=request("ABORT");
        abort.addProperty("uploadId",upload);
        revoked.execute(abort);
        assertEquals(original.get("revision"),((JsonObject)other.execute(request("GET"))).get("revision"));
        assertTrue(((JsonObject)other.execute(request("HISTORY"))).getAsJsonArray("versions").isEmpty());
    }

    @Test void restoringTheSameContentPreservesEveryBackupEnvelope()throws Exception{
        var cloud=new StudioPublicationTemplateStoreTest.Cloud();
        var store=new StudioPublicationTemplateStore(root,cloud,"DOCUMENTS");
        var client=new StudioTemplateLibraryRouter(Map.of(1,"A"),Set.of(1),1,(s,r)->store.execute(s,4,r));
        byte[] first=docx("original"),second=docx("changed");
        var a=save(client,"",first);
        var b=save(client,a.get("revision").getAsString(),second);
        store.backupPending();
        var restored=save(client,b.get("revision").getAsString(),first);
        assertNotEquals(a.get("revision"),restored.get("revision"));
        assertEquals(a.get("sha256"),restored.get("sha256"));
        assertThrows(StudioTemplateStore.Conflict.class,()->save(client,a.get("revision").getAsString(),second));
        assertThrows(StudioTemplateStore.Conflict.class,()->save(client,StudioTemplateStore.hash(first),second));
        store.backupPending();
        var target=root.resolve("recovered");
        Files.createDirectory(target);
        StudioDocumentRecovery.restore(root.resolve("store-1/backup-catalog.json"),target.resolve("store-1"),cloud.files::get);
        var recovered=new StudioPublicationTemplateStore(target,cloud,"DOCUMENTS");
        var history=((JsonObject)recovered.execute(1,4,request("HISTORY"))).getAsJsonArray("versions");
        assertEquals(2,history.size());
        assertEquals(Set.of(a.get("revision"),b.get("revision")),Set.of(
                history.get(0).getAsJsonObject().get("revision"),history.get(1).getAsJsonObject().get("revision")));
        var read=request("READ");
        read.addProperty("offset",0);
        read.add("sha256",b.get("sha256"));
        assertArrayEquals(second,Base64.getDecoder().decode(((Map<?,?>)recovered.execute(1,4,read)).get("bytes").toString()));
        var head=(JsonObject)recovered.execute(1,4,request("GET"));
        assertEquals(restored.get("revision"),head.get("revision"));
    }
    private byte[] docxText(JsonObject head,Path folder)throws IOException{
        return Files.readAllBytes(folder.resolve("store-1/"+head.get("sha256").getAsString()+".docx"));
    }
}
