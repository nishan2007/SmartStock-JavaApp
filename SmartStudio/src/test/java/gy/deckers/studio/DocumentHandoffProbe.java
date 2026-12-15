package gy.deckers.studio;

import com.google.gson.JsonObject;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;
import java.util.concurrent.*;
import javax.swing.SwingUtilities;
import services.LanApiClient;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/** Launch with the packaged runtime and the current server test fixture on the classpath. */
public final class DocumentHandoffProbe {
    @SuppressWarnings("unchecked")
    private static SharedDocumentLibrary client(Object server,int staff,int location,Set<Integer> allowed)throws Exception{
        if(server==null)return new SharedDocumentLibrary();
        var method=server.getClass().getMethod("client",int.class,int.class,Set.class);
        var transport=(Function<JsonObject,JsonObject>)method.invoke(server,staff,location,allowed);
        return new SharedDocumentLibrary(transport::apply);
    }
    private static void check(boolean pass,String reason){if(!pass)throw new AssertionError(reason);}
    public static void main(String[] args)throws Exception{
        boolean single=args.length==0;
        String phase=single?"all":args[0];
        Path root=single?Files.createTempDirectory("documents-handoff-"):Path.of(args[1]);
        boolean https=args.length==3&&args[2].equals("https");
        if(https){
            var input=new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
            for(String field:List.of("cachedBaseUri","cachedFingerprint","cachedDeviceToken","cachedEmployeeSession")){
                var target=LanApiClient.class.getDeclaredField(field);
                target.setAccessible(true);
                String value=Objects.requireNonNull(input.readLine());
                target.set(null,field.equals("cachedBaseUri")?java.net.URI.create(value):value);
            }
        }
        if(phase.equals("create"))Files.createDirectory(root);
        try{
            check(WordEngine.runtime().equals(Path.of(System.getProperty("java.home")).resolveSibling("documents/program")),
                    "The engine must come from the app image");
            Object server=https?null:Class.forName("services.DocumentStoreFixture").getConstructor(Path.class).newInstance(root);
            var first=client(server,4,1,Set.of(1));
            if(phase.equals("blocked")){
                try{first.list();throw new AssertionError("Blocked device retained access");}
                catch(LanApiClient.LanApiException ex){if(!"STUDIO_ACCESS_DENIED".equals(ex.code()))throw ex;}
                return;
            }
            var library=first.list();
            if(phase.equals("revoke")){
                revokeWhileEditing(first,library.entries().get(0),root);
                return;
            }
            if(phase.equals("denied")){
                check(library.entries().isEmpty(),"Unauthorized listing");
                var request=new JsonObject();
                request.addProperty("kind","DOCUMENTS");
                request.addProperty("storageStoreId",1);
                request.addProperty("id",Files.readString(root.resolve("created.id")));
                for(String action:List.of("GET","READ","HISTORY")){
                    request.addProperty("action",action);
                    try{LanApiClient.studioTemplates(request);throw new AssertionError("Unauthorized "+action);}
                    catch(LanApiClient.LanApiException ex){if(!"PERMISSION_DENIED".equals(ex.code()))throw ex;}
                }
                return;
            }
            var store=library.stores().get(0);
            if(phase.equals("template")){
                verifyTemplate(first,store);
                return;
            }
            if(single||phase.equals("create"))try(var writer=new WordEngine(null,false,events->{})){
                writer.request("key","args","First draft".chars().mapToObj(c->new int[]{c,0}).toList());
                writer.request("page");
                if(https){
                    var interrupted=new SharedDocumentLibrary(request->{
                        var result=LanApiClient.studioTemplates(request);
                        if("CHUNK".equals(request.get("action").getAsString()))throw new java.io.IOException("Interrupted chunk");
                        return result;
                    });
                    try{interrupted.save(writer.request("docx").data(),null,store,"Partial",false,()->true);
                        throw new AssertionError("Interrupted save succeeded");}
                    catch(java.io.IOException ex){if(!"Interrupted chunk".equals(ex.getMessage()))throw ex;}
                    check(first.list().entries().isEmpty(),"Incomplete upload was published");
                    first=new SharedDocumentLibrary(request->{
                        var result=LanApiClient.studioTemplates(request);
                        if("FINISH".equals(request.get("action").getAsString()))throw new java.io.IOException("Lost reply");
                        return result;
                    });
                }
                var saved=first.save(writer.request("docx").data(),null,store,"Letter",false,()->true);
                Files.writeString(root.resolve("created.id"),saved.id());
                Files.writeString(root.resolve("original.hash"),saved.hash());
                Files.writeString(root.resolve("original.revision"),saved.revision());
            }
            if(phase.equals("create"))return;
            if(single||phase.equals("revise"))revise(server,store);
            if(phase.equals("revise"))return;
            if(phase.equals("restore")){
                var head=library.entries().get(0);
                var old=first.history(head).get(0);
                var restored=first.save(first.open(old,()->true),head,store,"Letter",false,()->true);
                check(restored.hash().equals(old.hash())&&!restored.revision().equals(old.revision()),
                        "Restore must produce a new revision");
                try{
                    first.save(first.open(head,()->true),old,store,"Letter",false,()->true);
                    throw new AssertionError("Obsolete session overwrote restored file");
                }catch(LanApiClient.LanApiException ex){if(!"TEMPLATE_CONFLICT".equals(ex.code()))throw ex;}
                check(first.latest(old).equals(restored)&&first.history(restored).size()==2,"Unexpected restore history");
                System.out.println("PASS restored identical content rejected stale editor");
                return;
            }
            if(https){
                var latest=library.entries().get(0);
                var stale=new SharedDocumentLibrary.Entry(latest.id(),store,latest.name(),
                        Files.readString(root.resolve("original.hash")),latest.size(),false,latest.updated(),4,
                        Files.readString(root.resolve("original.revision")));
                byte[] original=first.open(first.history(latest).get(0),()->true);
                try{first.save(original,stale,store,"Letter",false,()->true);throw new AssertionError("Stale save accepted");}
                catch(LanApiClient.LanApiException ex){if(!"TEMPLATE_CONFLICT".equals(ex.code()))throw ex;}
            }
            verify(first,Files.readString(root.resolve("created.id")));
        }finally{
            if(single)try(var paths=Files.walk(root)){
                for(Path file:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(file);
            }
        }
    }
    private static <T> T onEdt(Callable<T> action)throws Exception{
        var task=new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }

    private static void revokeWhileEditing(SharedDocumentLibrary library,SharedDocumentLibrary.Entry entry,Path root)throws Exception{
        var user=new LanApiClient.User(5,"editor","Test Editor","","",2,"Second store","America/Guyana");
        var engine=DocumentsPanel.class.getDeclaredField("engine");
        engine.setAccessible(true);
        var panel=onEdt(()->new DocumentsPanel(library));
        try{
            var open=DocumentsPanel.class.getDeclaredMethod("load",Callable.class,boolean.class,SharedDocumentLibrary.Entry.class,String.class);
            open.setAccessible(true);
            onEdt(()->{
                panel.signedIn(user);
                open.invoke(panel,(Callable<byte[]>)()->library.open(entry,()->true),false,entry,entry.name());
                return null;
            });
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
            while(onEdt(()->engine.get(panel)==null)&&System.nanoTime()<deadline)Thread.sleep(100);
            var opened=onEdt(()->{
                var live=(WordEngine)engine.get(panel);
                check(live!=null,"Document failed to open");
                panel.shortcut(java.awt.event.KeyEvent.VK_A,false);
                for(int ch:"Unpublished changes".chars().toArray())panel.input("key",new int[]{ch,0},true);
                return live;
            });
            Files.createFile(root.resolve("open-and-edited"));
            deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(65);
            while((opened.alive()||onEdt(()->engine.get(panel)!=null))&&System.nanoTime()<deadline)Thread.sleep(200);
            check(!opened.alive()&&onEdt(()->engine.get(panel)==null),"Revoked document remained open");
            var storage=new DocumentDrafts(Path.of(System.getProperty("user.home"),".smartstudio","document-drafts"),
                    LanApiClient.baseUri().toString(),2,5);
            check(storage.list().size()==1,"Expected one recovery draft");
            var recovered=storage.read(storage.list().get(0));
            check(entry.equals(recovered.metadata().protectedBy()),"Draft lost source identity");
            try(var doc=new org.apache.poi.xwpf.usermodel.XWPFDocument(new java.io.ByteArrayInputStream(recovered.content()))){
                check("Unpublished changes".equals(doc.getParagraphs().get(0).getText()),"Unsaved text lost");
            }
            try{library.latest(entry);throw new AssertionError("Source access retained");}
            catch(LanApiClient.LanApiException ex){if(!"PERMISSION_DENIED".equals(ex.code()))throw ex;}
            System.out.println("PASS open document closed after assignment removal, private draft preserved");
        }finally{onEdt(()->{panel.shutdown();return null;});}
    }

    private static void verifyTemplate(SharedDocumentLibrary library,SharedDocumentLibrary.Store store)throws Exception{
        // A deterministic, incompressible picture forces both reads and writes across chunk boundaries.
        var image=new java.awt.image.BufferedImage(720,600,java.awt.image.BufferedImage.TYPE_3BYTE_BGR);
        new Random(1).nextBytes(((java.awt.image.DataBufferByte)image.getRaster().getDataBuffer()).getData());
        var png=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image,"png",png);
        byte[] original;
        try(var writer=new WordEngine(null,false,events->{})){
            writer.request("key","args","Template letter".chars().mapToObj(c->new int[]{c,0}).toList());
            writer.request("paste","mime","image/png","data",Base64.getEncoder().encodeToString(png.toByteArray()));
            original=writer.request("docx").data();
        }
        check(original.length>1048576,"Expected at least three chunks");
        int initial=library.list().entries().size();
        var interrupted=new SharedDocumentLibrary(request->{
            var response=LanApiClient.studioTemplates(request);
            if("CHUNK".equals(request.get("action").getAsString())&&request.get("offset").getAsInt()==524288)
                throw new java.io.IOException("Interrupted second chunk");
            return response;
        });
        try{
            interrupted.save(original,null,store,"Partial template",true,()->true);
            throw new AssertionError("Partial template saved");
        }catch(java.io.IOException ex){if(!"Interrupted second chunk".equals(ex.getMessage()))throw ex;}
        check(library.list().entries().size()==initial,"Partial template was published");
        var template=library.save(original,null,store,"Letterhead",true,()->true);
        check(template.template(),"Template flag was lost");
        var received=library.open(template,()->true);
        check(Arrays.equals(original,received),"Template bytes changed during transfer");
        try(var editor=new WordEngine(received,false,events->{})){
            editor.request("replace","search","Template letter","text","Customer copy");
            var copy=library.save(editor.request("docx").data(),null,store,"Customer letter",false,()->true);
            check(!copy.template()&&!copy.id().equals(template.id()),"Template was overwritten");
            try(var doc=new org.apache.poi.xwpf.usermodel.XWPFDocument(new java.io.ByteArrayInputStream(library.open(copy,()->true)))){
                check(doc.getAllPictures().size()==1,"Picture lost in copy");
                check(doc.getParagraphs().stream().anyMatch(p->p.getText().contains("Customer copy")),"Copy lost edits");
            }
        }
        check(library.latest(template).equals(template)&&library.history(template).isEmpty(),"Template changed after Save As");
        System.out.println("PASS interrupted second chunk, editable picture template and independent copy");
    }
    private static void revise(Object server,SharedDocumentLibrary.Store store)throws Exception{
            var second=client(server,5,2,Set.of(1,2));
            var entry=second.list().entries().get(0);
            if(server!=null)check(client(server,6,2,Set.of(2)).list().entries().isEmpty(),"Unauthorized listing");
            byte[] received=second.open(entry,()->true);
            try(var parsed=new org.apache.poi.xwpf.usermodel.XWPFDocument(new java.io.ByteArrayInputStream(received))){
                String text=parsed.getParagraphs().get(0).getText();
                check("First draft".equals(text),"First DOCX got ["+text+"]");
            }
            try(var editor=new WordEngine(received,false,events->{})){
                editor.request("command","name","SelectAll");
                editor.request("page");
                check(editor.request("selection").header().get("text").getAsString().contains("First draft"),"Missing first edit");
                editor.request("key","args","Revised letter".chars().mapToObj(c->new int[]{c,0}).toList());
                editor.request("page");
                second.save(editor.request("docx").data(),entry,store,"Letter",false,()->true);
            }
    }
    private static void verify(SharedDocumentLibrary first,String id)throws Exception{
            var latest=first.list().entries().get(0);
            check(latest.editor()==5&&latest.id().equals(id),"Wrong document identity");
            check(first.history(latest).size()==1,"Missing history");
            byte[] revised=first.open(latest,()->true);
            try(var parsed=new org.apache.poi.xwpf.usermodel.XWPFDocument(new java.io.ByteArrayInputStream(revised))){
                String text=parsed.getParagraphs().get(0).getText();
                check("Revised letter".equals(text),"Second DOCX got ["+text+"]");
            }
            try(var reader=new WordEngine(revised,false,events->{});
                var pdf=PDDocument.load(reader.request("pdf").data())){
                String printed=new PDFTextStripper().getText(pdf);
                check(printed.contains("Revised letter"),"Missing second edit in print output ["+printed+"]");
            }
            System.out.println("PASS bundled engine, DOCX shared handoff, protected listing, revision history, PDF");
    }
}
