package gy.deckers.studio;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.swing.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LiveTemplateTest {
    @TempDir Path dir;

    @Test void simultaneousFieldsObjectsAndTextSurviveRebase(){
        var base=Map.of("values","{\"name\":\"Ann\",\"role\":\"Staff\"}",
                "design","{\"objects\":[{\"id\":1,\"x\":10,\"y\":10}]}");
        var local=Map.of("values","{\"name\":\"Ann Lee\",\"role\":\"Staff\"}",
                "design","{\"objects\":[{\"id\":1,\"x\":20,\"y\":10},{\"id\":2}]}");
        var remote=Map.of("values","{\"name\":\"Dr Ann\",\"role\":\"Manager\"}",
                "design","{\"objects\":[{\"id\":1,\"x\":10,\"y\":30},{\"id\":3}]}");
        var merged=LiveMerge.merge(base,local,remote);
        assertEquals("{\"name\":\"Dr Ann Lee\",\"role\":\"Manager\"}",merged.get("values"));
        assertEquals("{\"objects\":[{\"id\":1,\"x\":20,\"y\":30},{\"id\":2},{\"id\":3}]}",merged.get("design"));
    }

    @Test void filledBadgeMovesBetweenTwoActualEditorsAndStaysOutOfSavedTemplate()throws Exception{
        var design=BadgeTemplate.builtin();
        var photo=design.allElements().stream().filter(e->"PHOTO".equals(e.type)).findFirst().orElseThrow();
        Path file=dir.resolve("sample.sstbadge");design.save(file);
        var image=new BufferedImage(40,40,BufferedImage.TYPE_INT_RGB);
        var frame=new PhotoFraming(image,1.5,0.1,0.2,1);
        String encoded=BadgeCardsPanel.encodeLiveFrame(frame);
        SwingUtilities.invokeAndWait(()->{
            try{
                var staff=new BadgeCardsPanel();var manager=new BadgeCardsPanel();
                staff.openDocument(file);manager.openDocument(file);
                var state=staff.liveBadgeState();
                state.put("values","{\"fullName\":\"Sample Person\"}");
                state.put("photo."+photo.photoId,encoded);
                staff.applyLiveBadge(state);
                manager.applyLiveBadge(staff.liveBadgeState());
                assertEquals(encoded,manager.liveBadgeState().get("photo."+photo.photoId));
                assertTrue(manager.liveBadgeState().get("values").contains("Sample Person"));
                var corrected=manager.liveBadgeState();
                corrected.put("values","{\"fullName\":\"Corrected Person\"}");
                staff.applyLiveBadge(corrected);
                assertTrue(staff.liveBadgeState().get("values").contains("Corrected Person"));
                assertFalse(staff.liveBadgeState().get("design").contains("Corrected Person"));
                assertFalse(Files.readString(file).contains("Sample Person"));
                manager.resetFields();staff.applyLiveBadge(manager.liveBadgeState());
                assertEquals("{}",staff.liveBadgeState().get("values"));
                assertFalse(staff.liveBadgeState().containsKey("photo."+photo.photoId));
                staff.signedOut();manager.signedOut();
            }catch(Exception failure){throw new AssertionError(failure);}
        });
    }

    @Test void publicationEditorsRenderIncomingDesignsAndRecords()throws Exception{
        SwingUtilities.invokeAndWait(()->{
            try{
                for(var panel:List.of(new BusinessCardsPanel(),new BusinessCardsPanel(true),new BusinessCardsPanel(false,false,true))){
                    var state=panel.livePublicationState();
                    var design=JsonParser.parseString(state.get("design")).getAsJsonObject();
                    design.addProperty("title","Synthetic live design");
                    design.add("mergeColumns",JsonParser.parseString("[\"role\"]"));
                    design.add("mergeRows",JsonParser.parseString("[{\"role\":\"Manager\"}]"));
                    state.put("design",design.toString());
                    panel.applyLivePublication(state);
                    var output=panel.output();
                    assertEquals("Synthetic live design",output.title);
                    assertEquals("Manager",output.mergeRows.get(0).get("role"));
                    panel.signedOut();
                }
            }catch(Exception failure){throw new AssertionError(failure);}
        });
    }

    @Test void localFilesDoNotParticipateAndDrivePathsResolveToSameRoom(){
        var id=new publishing.StudioDriveIdentity(UUID.randomUUID().toString(),"5","BADGE");
        assertNull(LiveTemplate.Target.resolve("BADGE",dir.resolve("local"),null,null));
        assertNull(LiveTemplate.Target.resolve("BADGE",dir.resolve("export"),null,id));
        Path root=dir.toAbsolutePath().getRoot().resolve("5");
        var target=LiveTemplate.Target.resolve("BADGE",root.resolve("one"),null,id);
        assertNotNull(target);
        assertEquals(target,LiveTemplate.Target.resolve("BADGE",root.resolve("two"),null,id));
    }
}
