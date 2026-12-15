package gy.deckers.studio;

import java.awt.GraphicsEnvironment;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.swing.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;
import services.LanApiClient.LanApiException;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class DocumentAccessTest {
    @TempDir Path root;

    private static Object field(DocumentsPanel panel,String name,Object... value)throws Exception{
        var field=DocumentsPanel.class.getDeclaredField(name);
        field.setAccessible(true);
        if(value.length>0)field.set(panel,value[0]);
        return field.get(panel);
    }
    private static <T> T onEdt(Callable<T> action)throws Exception{
        var task=new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }
    private static void until(Callable<Boolean> condition)throws Exception{
        for(int i=0;i<300;i++){
            if(onEdt(condition))return;
            Thread.sleep(100);
        }
        fail("Timed out waiting for the document panel");
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void outageAllowsTypingButRevocationClosesTheSourceAndProtectsPendingEdits()throws Exception{
        assumeTrue(Files.exists(WordEngine.runtime().resolve("python.exe")));
        var source=new SharedDocumentLibrary.Entry(UUID.randomUUID().toString(),
                new SharedDocumentLibrary.Store(1,"Store"),"Private template","b".repeat(64),100,true,
                "2026-01-01T00:00:00Z",4,UUID.randomUUID().toString());
        var storage=new DocumentDrafts(root,"https://test",1,4);
        var attempts=new AtomicInteger();
        var deny=new CountDownLatch(1);
        var pending=new CountDownLatch(1);
        var transport=new SharedDocumentLibrary(request->{
            assertFalse(SwingUtilities.isEventDispatchThread());
            assertEquals("GET",request.get("action").getAsString());
            assertEquals(source.id(),request.get("id").getAsString());
            if(attempts.getAndIncrement()==0)throw new LanApiException("SERVER_UNREACHABLE","Offline",true);
            pending.countDown();
            assertTrue(deny.await(45,TimeUnit.SECONDS),"Preview did not become ready for the revocation check");
            throw new LanApiException("PERMISSION_DENIED","Revoked",false,403);
        });
        var panel=onEdt(()->new DocumentsPanel(transport));
        var editor=new WordEngine(null,false,events->{});
        try{
            onEdt(()->{
                field(panel,"drafts",storage);
                field(panel,"engine",editor);
                field(panel,"source",source);
                field(panel,"title",source.name());
                panel.checkAccess();
                return null;
            });
            until(()->!(boolean)field(panel,"checkingAccess"));
            onEdt(()->{
                assertSame(editor,field(panel,"engine"));
                panel.checkAccess();
                return null;
            });
            assertTrue(pending.await(5,TimeUnit.SECONDS));
            onEdt(()->{
                for(int ch:"Private edits".chars().toArray())panel.input("key",new int[]{ch,0},true);
                return null;
            });
            if(!GraphicsEnvironment.isHeadless()){
                SwingUtilities.invokeLater(panel::printDocument);
                until(()->{
                    Object preview=field(panel,"preview");
                    if(preview==null)return false;
                    var dialog=DocumentPreview.class.getDeclaredField("preview");
                    dialog.setAccessible(true);
                    return dialog.get(preview) instanceof JDialog open&&open.isShowing();
                });
            }
            deny.countDown();
            until(()->field(panel,"engine")==null&&field(panel,"preview")==null);
            assertEquals(2,attempts.get());
            onEdt(()->{
                assertNull(field(panel,"source"));
                assertFalse(((JLabel)field(panel,"status")).getText().contains(source.name()));
                assertFalse(((JComponent)field(panel,"ribbon")).isVisible());
                panel.signedOut();
                return null;
            });
            assertEquals(1,storage.list().size());
            assertTrue(new DocumentDrafts(root,"https://test",1,5).list().isEmpty());
            var draft=storage.read(storage.list().get(0));
            assertNull(draft.metadata().entry(),"Recovery must never overwrite the template");
            assertEquals(source,draft.metadata().protectedBy());
            try(var doc=new org.apache.poi.xwpf.usermodel.XWPFDocument(new java.io.ByteArrayInputStream(draft.content()))){
                assertEquals("Private edits",doc.getParagraphs().get(0).getText());
            }
        }finally{
            deny.countDown();
            onEdt(()->{panel.shutdown();return null;});
        }
    }
}
