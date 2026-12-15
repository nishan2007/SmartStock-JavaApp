package gy.deckers.studio;

import com.google.gson.*;
import publishing.PublicationFiles;
import services.LanApiClient;
import java.io.IOException;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Editable Word documents share the job transport and never use the template cache. */
final class SharedDocumentLibrary {
    record Store(int id,String name) {
        @Override public String toString(){return name;}
    }
    record Entry(String id,Store store,String name,String hash,int size,boolean template,String updated,int editor,String revision) {
        // Pre-revision drafts and server records only had a content checksum.
        String expected(){return revision==null?hash:revision;}
        String savedAt(){
            var time=java.time.Instant.parse(updated).atZone(java.time.ZoneId.systemDefault());
            return java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm").format(time);
        }
        @Override public String toString(){
            return (template?"Template  •  ":"")+name+"  •  "+store.name()+"  •  "+savedAt()+"  •  Staff "+editor;
        }
    }
    record Catalog(List<Store> stores,List<Entry> entries,int defaultStore) {}
    private final SharedPublicationLibrary.Transport transport;
    private final SharedPublicationLibrary files;

    SharedDocumentLibrary() {
        this(LanApiClient::studioTemplates);
    }

    SharedDocumentLibrary(SharedPublicationLibrary.Transport transport) {
        this.transport=transport;
        files=new SharedPublicationLibrary(java.nio.file.Path.of(System.getProperty("user.home"),"shared-documents"),
                "DOCUMENTS",transport);
    }

    private JsonObject request(String action) {
        var request=new JsonObject();
        request.addProperty("action",action);
        request.addProperty("kind","DOCUMENTS");
        return request;
    }

    private Entry entry(JsonObject row,Store store) throws IOException {
        String hash=row.get("sha256").getAsString();
        int size=row.get("size").getAsInt();
        if(!"DOCUMENTS".equals(row.get("kind").getAsString())||!hash.matches("[a-f0-9]{64}")||
                size<1||size>PublicationFiles.MAX_BYTES||store==null)throw new IOException("Invalid document metadata.");
        return new Entry(UUID.fromString(row.get("id").getAsString()).toString(),store,row.get("name").getAsString(),
                hash,size,row.get("template").getAsBoolean(),row.get("updatedAt").getAsString(),row.get("editorId").getAsInt(),
                row.has("revision")?UUID.fromString(row.get("revision").getAsString()).toString():null);
    }

    Catalog list() throws Exception {
        var query=request("LIST");
        query.addProperty("viewStoreId",0);
        JsonObject response;
        try {response=transport.send(query);}
        catch(LanApiClient.LanApiException ex){
            if("VALIDATION_ERROR".equals(ex.code()))throw new IOException("Update the SmartStock server for shared Documents.",ex);
            throw ex;
        }
        if(!response.has("kind")||!"DOCUMENTS".equals(response.get("kind").getAsString())||
                !response.has("documentRevisions")||!response.get("documentRevisions").getAsBoolean())
            throw new IOException("Update the SmartStock server for shared Documents.");
        var stores=new LinkedHashMap<Integer,Store>();
        for(var value:response.getAsJsonArray("stores")){
            var row=value.getAsJsonObject();
            int id=row.get("id").getAsInt();
            stores.put(id,new Store(id,row.get("name").getAsString()));
        }
        var entries=new ArrayList<Entry>();
        for(var value:response.getAsJsonArray("templates")){
            var row=value.getAsJsonObject();
            entries.add(entry(row,stores.get(row.get("storageStoreId").getAsInt())));
        }
        entries.sort(Comparator.comparing(Entry::updated).reversed());
        return new Catalog(List.copyOf(stores.values()),List.copyOf(entries),response.get("defaultStoreId").getAsInt());
    }

    Entry latest(Entry source) throws Exception {
        var query=request("GET");
        query.addProperty("id",source.id());
        query.addProperty("storageStoreId",source.store().id());
        var row=transport.send(query);
        if(!source.id().equals(row.get("id").getAsString())||
                source.store().id()!=row.get("storageStoreId").getAsInt())
            throw new IOException("Unexpected shared document.");
        return entry(row,source.store());
    }

    List<Entry> history(Entry head) throws Exception {
        var query=request("HISTORY");
        query.addProperty("id",head.id());
        query.addProperty("storageStoreId",head.store().id());
        var entries=new ArrayList<Entry>();
        for(var row:transport.send(query).getAsJsonArray("versions")){
            Entry version=entry(row.getAsJsonObject(),head.store());
            if(!head.id().equals(version.id()))throw new IOException("Unexpected document in history.");
            entries.add(version);
        }
        entries.sort(Comparator.comparing(Entry::updated).reversed());
        return entries;
    }

    byte[] open(Entry file,BooleanSupplier active) throws Exception {
        return files.readArchive(new SharedPublicationLibrary.Job(file.id(),file.store().id(),file.store().name(),
                file.name(),file.hash(),file.size()),active);
    }

    Entry save(byte[] bytes,Entry current,Store store,String name,boolean template,BooleanSupplier active) throws Exception {
        if(current!=null)store=current.store();
        if(store==null||store.id()<=0||name.isBlank()||name.length()>200)throw new IOException("Choose a store and a document name up to 200 characters.");
        var meta=new JsonObject();
        meta.addProperty("storageStoreId",store.id());
        meta.addProperty("template",template);
        var row=files.uploadArchive(bytes,name.strip(),null,current==null?UUID.randomUUID().toString():current.id(),
                current==null?"":current.expected(),active,meta);
        if(row.get("storageStoreId").getAsInt()!=store.id())throw new IOException("Unexpected store in document save.");
        return entry(row,store);
    }
}
