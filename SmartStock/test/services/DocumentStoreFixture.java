package services;

import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

/** In-process store fixture. No live database or cloud credentials are involved. */
public final class DocumentStoreFixture {
    private final StudioPublicationTemplateStore store;
    public DocumentStoreFixture(Path root) {
        store=new StudioPublicationTemplateStore(root,new StudioTemplateStore.Cloud(){
            public void upload(String id,Path path){throw new AssertionError("Unexpected cloud write");}
            public boolean download(String id,Path target){throw new AssertionError("Unexpected cloud read");}
        },"DOCUMENTS");
    }
    public Function<JsonObject,JsonObject> client(int staff,int location,Set<Integer> allowed){
        var router=new StudioTemplateLibraryRouter(Map.of(1,"First store",2,"Second store"),allowed,location,
                (source,request)->store.execute(source,staff,request));
        return request->{
            try{return new Gson().toJsonTree(router.execute(request)).getAsJsonObject();}
            catch(Exception ex){throw new IllegalStateException(ex);}
        };
    }
}
