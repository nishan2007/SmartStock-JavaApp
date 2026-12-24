package services;

import com.google.gson.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StudioPublicationTemplateStoreTest {
 @TempDir Path root;
 @Test void sharedSublimationStreamsLargeArtworkAndEnforcesTenGiBLimit() throws Exception {
  var store = new StudioPublicationTemplateStore(root, new Cloud(), "SUBLIMATION");
  var p = PublicationTemplates.clean(new Publication());
  p.sublimationBleed = 2.0;
  Path artwork = root.resolve("artwork");
  try (var file = new java.io.RandomAccessFile(artwork.toFile(), "rw")) {
   file.setLength(PublicationFiles.MAX_BYTES);
   file.seek(PublicationFiles.MAX_BYTES);
   file.write(42);
  }
  p.assetFiles.put("artwork", artwork);
  assertThrows(java.io.IOException.class, () -> PublicationFiles.archive(p));
  String id = UUID.randomUUID().toString();
  Path source = root.resolve("large.sspub");
  PublicationLargeFiles.write(source, p);
  assertTrue(Files.size(source) > PublicationFiles.MAX_BYTES);
  var start = request("BEGIN");
  start.addProperty("id", id);
  start.addProperty("name", p.title);
  start.addProperty("expected", "");
  start.addProperty("size", Files.size(source));
  String upload = (String)((Map<?,?>)store.execute(1,7,start)).get("uploadId");
  try (var input = Files.newInputStream(source)) {
   for (long offset=0; offset<Files.size(source); offset+=524288) {
    var chunk = request("CHUNK");
    chunk.addProperty("uploadId", upload);
    chunk.addProperty("offset", offset);
    chunk.addProperty("bytes", Base64.getEncoder().encodeToString(input.readNBytes(524288)));
    store.execute(1,7,chunk);
   }
  }
  var finish = request("FINISH");
  finish.addProperty("uploadId",upload);
  var row = (JsonObject)store.execute(1,7,finish);
  Path saved = root.resolve("store-1/"+row.get("sha256").getAsString()+".sspub");
  assertEquals(-1, Files.mismatch(source, saved));
  var reopened = PublicationLargeFiles.read(saved, root.resolve("cache"));
  var read = request("READ");
  read.addProperty("id", id);
  read.add("sha256", row.get("sha256"));
  read.addProperty("offset", Files.size(saved)-1);
  assertEquals(1, Base64.getDecoder().decode((String)((Map<?,?>)store.execute(1,7,read)).get("bytes")).length);
  assertEquals(PublicationTemplates.fingerprint(p), PublicationTemplates.fingerprint(reopened));

  var begin = request("BEGIN");
  begin.addProperty("id", id);
  begin.addProperty("name", p.title);
  begin.addProperty("expected", "");
  begin.addProperty("size", 10L*1024*1024*1024);
  var documents = new StudioPublicationTemplateStore(root.resolve("documents"), new Cloud(), "DOCUMENTS");
  assertThrows(IllegalArgumentException.class, () -> documents.execute(1, 7, begin));
  assertDoesNotThrow(() -> store.execute(1, 7, begin));
  begin.addProperty("size", 10L*1024*1024*1024 + 1);
  assertThrows(IllegalArgumentException.class, () -> store.execute(1, 7, begin));
 }
 @Test void billBooksRemainEditableAndSeparateFromCardsAndLabels()throws Exception{
  var cloud=new Cloud();var bills=new StudioPublicationTemplateStore(root.resolve("bills"),cloud,"BILL_BOOKS");
  Publication p=PublicationTemplates.clean(new Publication());p.title="Bill book";
  var text=new Publication.Element();text.text="Receipt {{number}}";p.pages.get(0).objects.add(text);
  String id=UUID.randomUUID().toString();var saved=save(bills,1,7,id,"",p);
  assertEquals("BILL_BOOKS",saved.get("kind").getAsString());
  var reopened=PublicationFiles.read(Files.readAllBytes(root.resolve("bills/store-1/"+saved.get("sha256").getAsString()+".sspub")));
  assertEquals("TEXT",reopened.pages.get(0).objects.get(0).type);
  assertEquals("Receipt {{number}}",reopened.pages.get(0).objects.get(0).text);
  for(String category:List.of("BUSINESS_CARDS","LABELS")){
   var other=new StudioPublicationTemplateStore(root.resolve(category),cloud,category);
   assertEquals(0,((JsonObject)other.execute(1,7,request("LIST"))).getAsJsonArray("templates").size());
  }
 }
 @Test void designSpaceJobsRestoreRecordsAndRejectStaleOrOutOfStoreOperations()throws Exception{
  var store=new StudioPublicationTemplateStore(root,new Cloud(),"DESIGN_SPACE");
  var locations=Map.of(1,"Skeldon",2,"Rosehall");
  var reader=new StudioTemplateLibraryRouter(locations,Set.of(1),1,(source,r)->store.execute(source,8,r));
  var outsider=new StudioTemplateLibraryRouter(locations,Set.of(2),2,(source,r)->store.execute(source,9,r));
  var job=PublicationTemplates.clean(new Publication());
  job.designSpaceOutput="LARGE";job.title="Certificates";job.width=6200;
  job.mergeColumns.add("name");job.mergeRows.add(Map.of("name","Amélie"));
  String id=UUID.randomUUID().toString();
  var saved=save(store,1,7,id,"",job);
  String revision=saved.get("sha256").getAsString();
  var read=request("READ");read.addProperty("storageStoreId",1);read.addProperty("id",id);
  read.addProperty("sha256",revision);read.addProperty("offset",0);
  var chunk=(Map<?,?>)reader.execute(read);
  var restored=PublicationFiles.read(Base64.getDecoder().decode((String)chunk.get("bytes")));
  assertEquals(job.mergeRows,restored.mergeRows);
  assertEquals("LARGE",restored.designSpaceOutput);
  assertEquals(6200,restored.width);
  assertThrows(SecurityException.class,()->outsider.execute(read));
  assertEquals(0,((JsonObject)outsider.execute(request("LIST"))).getAsJsonArray("templates").size());
  String upload=begin(store,1,7,id,revision,job);
  var finish=request("FINISH");finish.addProperty("uploadId",upload);
  assertThrows(IllegalArgumentException.class,()->store.execute(1,7,finish));
  var abort=request("ABORT");abort.addProperty("uploadId",upload);store.execute(1,7,abort);
  job.mergeRows.add(Map.of("name","Nadia"));
  save(store,1,8,id,revision,job);
  assertThrows(StudioTemplateStore.Conflict.class,()->save(store,1,7,id,revision,job));
  job.designSpaceOutput=null;
  assertThrows(IllegalArgumentException.class,()->save(store,1,7,UUID.randomUUID().toString(),"",job));
 }
 static class Cloud implements StudioTemplateStore.Cloud {
  final Map<String,byte[]> files=new HashMap<>();boolean fail;
  public void upload(String id,Path file)throws Exception{if(fail)throw new java.io.IOException("Offline cloud");files.put(id,Files.readAllBytes(file));}
  public boolean download(String id,Path file)throws Exception{if(!files.containsKey(id))return false;Files.write(file,files.get(id));return true;}
 }
 JsonObject request(String action){var r=new JsonObject();r.addProperty("action",action);return r;}
 String begin(StudioPublicationTemplateStore store,int location,int user,String id,String expected,Publication p)throws Exception{
  var r=request("BEGIN");r.addProperty("id",id);r.addProperty("name",p.title);r.addProperty("expected",expected);r.addProperty("size",PublicationFiles.archive(p).length);
  return (String)((Map<?,?>)store.execute(location,user,r)).get("uploadId");
 }
 JsonObject save(StudioPublicationTemplateStore store,int location,int user,String id,String expected,Publication p)throws Exception{
  byte[] archive=PublicationFiles.archive(p);var begin=request("BEGIN");begin.addProperty("id",id);begin.addProperty("expected",expected);begin.addProperty("name",p.title);begin.addProperty("size",archive.length);
  String upload=(String)((Map<?,?>)store.execute(location,user,begin)).get("uploadId");
  for(int off=0;off<archive.length;off+=524288){var r=request("CHUNK");r.addProperty("uploadId",upload);r.addProperty("offset",off);r.addProperty("bytes",Base64.getEncoder().encodeToString(Arrays.copyOfRange(archive,off,Math.min(archive.length,off+524288))));store.execute(location,user,r);}
  var finish=request("FINISH");finish.addProperty("uploadId",upload);return (JsonObject)store.execute(location,user,finish);
 }
 @Test void archivesLiveOnServerAndVerifiedCloudBackupsRetainCategoryAndStoreIsolation()throws Exception{
  Cloud cloud=new Cloud();var cards=new StudioPublicationTemplateStore(root.resolve("cards"),cloud,"BUSINESS_CARDS");var labels=new StudioPublicationTemplateStore(root.resolve("labels"),cloud,"LABELS");
  Publication p=PublicationTemplates.clean(new Publication());p.title="Ginger label";String id=UUID.randomUUID().toString();
  JsonObject saved=save(labels,1,7,id,"",p);assertEquals("LABELS",saved.get("kind").getAsString());Path file=root.resolve("labels/store-1/"+saved.get("sha256").getAsString()+".sspub");assertTrue(Files.isRegularFile(file));PublicationTemplates.requireTemplate(PublicationFiles.read(Files.readAllBytes(file)));
  assertEquals(0,((JsonObject)cards.execute(1,7,request("LIST"))).getAsJsonArray("templates").size());assertEquals(0,((JsonObject)labels.execute(2,7,request("LIST"))).getAsJsonArray("templates").size());
  cloud.fail=true;labels.backupPending();assertFalse(((JsonObject)labels.execute(1,7,request("LIST"))).getAsJsonArray("templates").get(0).getAsJsonObject().get("backedUp").getAsBoolean());
  cloud.fail=false;labels.backupPending();var catalog=(JsonObject)labels.execute(1,7,request("LIST"));assertTrue(catalog.getAsJsonArray("templates").get(0).getAsJsonObject().get("backedUp").getAsBoolean());assertFalse(catalog.get("backupCatalogPending").getAsBoolean());assertEquals(2,cloud.files.size());
  var read=request("READ");read.addProperty("id",id);read.addProperty("sha256",saved.get("sha256").getAsString());read.addProperty("offset",0);var chunk=(Map<?,?>)labels.execute(1,7,read);assertArrayEquals(Files.readAllBytes(file),Base64.getDecoder().decode((String)chunk.get("bytes")));
 }
 @Test void staleSavesAndDownloadRevisionChangesAreRejected()throws Exception{
  var store=new StudioPublicationTemplateStore(root,new Cloud(),"LABELS");var p=PublicationTemplates.clean(new Publication());String id=UUID.randomUUID().toString();var first=save(store,1,7,id,"",p);
  p.title="New revision";save(store,1,7,id,first.get("sha256").getAsString(),p);
  assertThrows(StudioTemplateStore.Conflict.class,()->save(store,1,7,id,first.get("sha256").getAsString(),p));
  var r=request("READ");r.addProperty("id",id);r.addProperty("sha256",first.get("sha256").getAsString());r.addProperty("offset",0);assertThrows(StudioTemplateStore.Conflict.class,()->store.execute(1,7,r));
 }
 @Test void uploadOwnershipAndChunkOffsetsCannotBeBypassed()throws Exception{
  var store=new StudioPublicationTemplateStore(root,new Cloud(),"LABELS");var p=PublicationTemplates.clean(new Publication());String upload=begin(store,1,7,UUID.randomUUID().toString(),"",p);
  var r=request("CHUNK");r.addProperty("uploadId",upload);r.addProperty("offset",0);r.addProperty("bytes",Base64.getEncoder().encodeToString(new byte[]{1}));
  assertThrows(IllegalArgumentException.class,()->store.execute(1,8,r));assertThrows(Exception.class,()->store.execute(2,7,r));
  store.execute(1,7,r);assertThrows(IllegalArgumentException.class,()->store.execute(1,7,r));
 }
 @Test void namedPartitionsSupportSharingAndRecheckAccessDuringUploads()throws Exception{
  var cloud=new Cloud();var store=new StudioPublicationTemplateStore(root,cloud,"LABELS");store.configureStores(Map.of(1,"Skeldon",2,"Rosehall"));
  var p=PublicationTemplates.clean(new Publication());String id=UUID.randomUUID().toString();JsonObject first=save(store,1,7,id,"",p);
  assertTrue(Files.isDirectory(root.resolve("store-1-Skeldon")));assertFalse(Files.exists(root.resolve("store-1")));store.backupPending();assertEquals(2,cloud.files.size());
  JsonObject assignment=request("ASSIGN");assignment.addProperty("id",id);assignment.addProperty("ownerStoreId",1);assignment.addProperty("expectedAssignment","");JsonArray shared=new JsonArray();shared.add(2);assignment.add("sharedStoreIds",shared);JsonObject assigned=(JsonObject)store.execute(1,7,assignment);
  var rosehall=new StudioTemplateLibraryRouter(Map.of(1,"Skeldon",2,"Rosehall"),Set.of(2),2,(source,r)->store.execute(source,7,r));
  byte[] archive=PublicationFiles.archive(p);JsonObject begin=request("BEGIN");begin.addProperty("storageStoreId",1);begin.addProperty("id",id);begin.addProperty("expected",first.get("sha256").getAsString());begin.addProperty("name",p.title);begin.addProperty("size",archive.length);String upload=(String)((Map<?,?>)rosehall.execute(begin)).get("uploadId");
  JsonObject chunk=request("CHUNK");chunk.addProperty("storageStoreId",1);chunk.addProperty("uploadId",upload);chunk.addProperty("offset",0);chunk.addProperty("bytes",Base64.getEncoder().encodeToString(archive));rosehall.execute(chunk);
  assignment.addProperty("expectedAssignment",assigned.get("assignmentVersion").getAsString());assignment.add("sharedStoreIds",new JsonArray());store.execute(1,7,assignment);
  JsonObject finish=request("FINISH");finish.addProperty("storageStoreId",1);finish.addProperty("uploadId",upload);assertThrows(SecurityException.class,()->rosehall.execute(finish));
 }
 @Test void savedMergeRecordsCanEnterTheLibraryButOrderLinksCannot()throws Exception{
  var store=new StudioPublicationTemplateStore(root,new Cloud(),"LABELS");var p=PublicationTemplates.clean(new Publication());p.mergeRows.add(Map.of("name","private record"));
  assertDoesNotThrow(()->save(store,1,7,UUID.randomUUID().toString(),"",p));p.mergeRows.clear();p.orderId=1L;
  assertThrows(IllegalArgumentException.class,()->save(store,1,7,UUID.randomUUID().toString(),"",p));
 }
 @Test void linkedRisoMembershipsSurviveServerSaveReadAndCloudBackup()throws Exception{
  var cloud=new Cloud();var store=new StudioPublicationTemplateStore(root,cloud,"LABELS");var p=PublicationTemplates.clean(new Publication());p.version=2;var e=new Publication.Element();p.pages.get(0).objects.add(e);var sub=new Publication.RisoPage();sub.name="Green plate";sub.color="#008000";sub.objectIds.add(e.id);p.pages.get(0).risoPages.add(sub);
  var saved=save(store,1,7,UUID.randomUUID().toString(),"",p);Path file=root.resolve("store-1/"+saved.get("sha256").getAsString()+".sspub");var loaded=PublicationFiles.read(Files.readAllBytes(file));assertEquals(2,loaded.version);assertEquals(sub.objectIds,loaded.pages.get(0).risoPages.get(0).objectIds);store.backupPending();assertEquals(2,cloud.files.size());var backup=cloud.files.values().stream().map(bytes->JsonParser.parseString(new String(bytes,java.nio.charset.StandardCharsets.UTF_8))).filter(JsonElement::isJsonObject).map(JsonElement::getAsJsonObject).filter(json->json.has("contentBase64")).findFirst().orElseThrow();var recovered=PublicationFiles.read(Base64.getDecoder().decode(backup.get("contentBase64").getAsString()));assertEquals(sub.objectIds,recovered.pages.get(0).risoPages.get(0).objectIds);
 }
}
