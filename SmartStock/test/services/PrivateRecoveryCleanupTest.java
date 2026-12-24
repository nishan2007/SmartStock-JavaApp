package services;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static services.CustomOrderMediaService.legacyDeleteComplete;

class PrivateRecoveryCleanupTest {
    @Test void acceptsCompletedDeletesAndMissingObjects(){
        assertTrue(legacyDeleteComplete(204,""));
        assertTrue(legacyDeleteComplete(404,null));
        assertTrue(legacyDeleteComplete(400,"{\"code\":\"NoSuchKey\",\"statusCode\":\"404\",\"error\":\"not_found\"}"));
        assertTrue(legacyDeleteComplete(400,"{\"code\":\"NoSuchKey\",\"statusCode\":404}"));
    }

    @Test void retriesBucketErrorsPermissionFailuresAndMalformedResponses(){
        for(String body:new String[]{null,"","not JSON","[]","null","{}","{\"code\":[\"NoSuchKey\"],\"statusCode\":404}",
                "{\"code\":\"NoSuchBucket\",\"statusCode\":404}","{\"code\":\"NoSuchKey\",\"statusCode\":403}"})
            assertFalse(legacyDeleteComplete(400,body));
        for(int status:new int[]{301,401,403,429,500})
            assertFalse(legacyDeleteComplete(status,"{\"code\":\"NoSuchKey\",\"statusCode\":404}"));
    }
}
