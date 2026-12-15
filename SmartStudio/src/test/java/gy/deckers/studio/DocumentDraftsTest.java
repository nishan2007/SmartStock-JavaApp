package gy.deckers.studio;

import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DocumentDraftsTest {
    @TempDir Path root;
    @Test @EnabledOnOs(OS.WINDOWS) void recoverEditableDraftAfterNativeWorkerCrash()throws Exception{
        Assumptions.assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        var storage=new DocumentDrafts(root,"https://store",1,5);
        var entry=new SharedDocumentLibrary.Entry(java.util.UUID.randomUUID().toString(),
                new SharedDocumentLibrary.Store(1,"Branch"),"Letter","a".repeat(64),500,false,
                "2026-01-01T00:00:00Z",5,java.util.UUID.randomUUID().toString());
        var path=storage.create();
        try(var editor=new WordEngine(null,false,events->{})){
            editor.request("key","args","Recover my work".chars().mapToObj(c->new int[]{c,0}).toList());
            storage.write(path,new DocumentDrafts.Metadata("Letter",entry),editor.request("docx").data());
            editor.terminate();
            assertThrows(java.io.IOException.class,()->editor.request("page"));
        }
        var restored=new DocumentDrafts(root,"https://store",1,5).read(path);
        assertEquals(entry,restored.metadata().entry());
        try(var editor=new WordEngine(restored.content(),false,events->{})){
            editor.request("command","name","SelectAll");
            assertEquals("Recover my work",editor.request("selection").header().get("text").getAsString().strip());
            editor.request("key","args","Continued".chars().mapToObj(c->new int[]{c,0}).toList());
            try(var doc=new org.apache.poi.xwpf.usermodel.XWPFDocument(new java.io.ByteArrayInputStream(editor.request("docx").data()))){
                assertEquals("Continued",doc.getParagraphs().get(0).getText());
            }
        }
    }
    @Test @EnabledOnOs(OS.WINDOWS) void recoverOnlyInsideCurrentAccountScope()throws Exception{
        var drafts=new DocumentDrafts(root,"https://store",1,5);
        var other=new DocumentDrafts(root,"https://store",1,6);
        var path=drafts.create();
        var meta=new DocumentDrafts.Metadata("Test letter",null);
        drafts.write(path,meta,"Temporary draft".getBytes());
        assertTrue(other.list().isEmpty());
        assertThrows(java.io.IOException.class,()->other.read(path));
        assertFalse(new String(Files.readAllBytes(path)).contains("Temporary draft"));
        drafts.write(path,meta,"Second version".getBytes());
        var recovered=new DocumentDrafts(root,"https://store",1,5).read(path);
        assertEquals(meta,recovered.metadata());
        assertArrayEquals("Second version".getBytes(),recovered.content());
    }
}
