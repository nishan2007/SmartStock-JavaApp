package gy.deckers.studio;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import publishing.Publication;
import javax.swing.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class LiveTemplatePerformanceTest {
    @Test void pageEditsReuseUnchangedPagesAndSendOneField()throws Exception{
        var publication=new Publication();
        while(publication.pages.size()<500)publication.pages.add(new Publication.Page());
        for(var page:publication.pages)page.objects.add(new Publication.Element());
        var codec=new LivePublication(Set.of());
        var rows=new LivePublication.Rows(List.of(),List.of());
        var before=codec.encode(publication,publication.title,rows,null);
        var edited=publication.copyWithoutPages();
        edited.pages.addAll(publication.pages);
        var last=edited.pages.get(499).copy();
        last.objects.get(0).text="Last page changed";
        edited.pages.set(499,last);
        var after=codec.encode(edited,edited.title,rows,null);
        for(int i=0;i<499;i++)assertSame(before.get("page."+i),after.get("page."+i));
        assertEquals(List.of("page.499"),after.keySet().stream().filter(k->!after.get(k).equals(before.get(k))).toList());
        var decoded=LivePublication.decode(after,before);
        assertEquals(500,decoded.pages.size());
        assertEquals("Last page changed",decoded.pages.get(499).objects.get(0).text);
    }

    @Test void repeatedPollsReuseCapturedStateAndNoticeNewRows()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            var panel=new BusinessCardsPanel();
            var badge=new BadgeCardsPanel();
            var design=panel.capturePublication();
            var first=badge.captureBadge();
            for(int i=0;i<50;i++){
                assertSame(design,panel.capturePublication());
                assertSame(first,badge.captureBadge());
            }
            panel.loadRows(List.of("name"),List.of(Map.of("name","Test")));
            assertNotSame(design,panel.capturePublication());
            panel.signedOut();badge.signedOut();
        });
    }

    @Test void stalledNetworkDoesNotBlockSwingOrQueueDuplicateRequests()throws Exception{
        var started=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        var installed=new CountDownLatch(1);
        var calls=new AtomicInteger();
        var edtWork=new AtomicBoolean();
        var data=new LiveTemplate.Snapshot(()->{
            if(SwingUtilities.isEventDispatchThread())edtWork.set(true);
            return Map.of("values","{}");
        });
        var editor=new LiveTemplate.Editor(){
            public boolean busy(){return false;}
            public LiveTemplate.Snapshot capture(){return data;}
            public LiveTemplate.Update prepare(Map<String,String> local,Map<String,String> next){
                if(SwingUtilities.isEventDispatchThread())edtWork.set(true);
                return ()->{
                    if(!SwingUtilities.isEventDispatchThread())edtWork.set(true);
                    installed.countDown();
                };
            }
        };
        var live=new LiveTemplate(editor,new JLabel(),()->Path.of("test"),()->
                new LiveTemplate.Target("BADGE",UUID.randomUUID().toString(),1),body->{
            if(body.get("action").getAsString().equals("LIVE_LEAVE"))return new JsonObject();
            if(SwingUtilities.isEventDispatchThread())edtWork.set(true);
            calls.incrementAndGet();
            started.countDown();
            if(!resume.await(5,TimeUnit.SECONDS))throw new TimeoutException();
            var response=new JsonObject();
            response.addProperty("accepted",false);
            response.addProperty("epoch","test");response.addProperty("version",2);response.addProperty("editors",2);
            var changes=new JsonObject();changes.addProperty("values","{\"name\":\"Test\"}");
            response.add("changes",changes);
            return response;
        });
        try{
            SwingUtilities.invokeLater(live::tick);
            assertTrue(started.await(5,TimeUnit.SECONDS));
            var input=new CountDownLatch(1);
            SwingUtilities.invokeLater(()->{for(int i=0;i<50;i++)live.tick();input.countDown();});
            assertTrue(input.await(2,TimeUnit.SECONDS));
            assertEquals(1,calls.get());
            resume.countDown();
            assertTrue(installed.await(5,TimeUnit.SECONDS));
            assertFalse(edtWork.get());
        }finally{
            resume.countDown();SwingUtilities.invokeAndWait(live::stop);LiveTemplate.awaitLeaves();
        }
    }
}
