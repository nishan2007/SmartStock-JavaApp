package services;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StoreNetworkProvisioningTest {
    @Test void addressChangesFollowTheChosenAdapter(){
        var chosen=new StoreNetworkProvisioning.NetworkChoice("192.168.4.8","Store Ethernet","001122334455");
        var other=new StoreNetworkProvisioning.NetworkChoice("10.0.0.2","Other network","66778899aabb");
        assertEquals(chosen.address(),StoreNetworkProvisioning.selectAddress(List.of(other,chosen),"192.168.3.8",chosen.adapter()));
        assertThrows(IllegalStateException.class,()->StoreNetworkProvisioning.selectAddress(List.of(other),chosen.address(),chosen.adapter()));
        assertThrows(IllegalStateException.class,()->StoreNetworkProvisioning.selectAddress(List.of(other,chosen),"",""));
        assertEquals(other.address(),StoreNetworkProvisioning.selectAddress(List.of(other),"",""));
        assertThrows(IllegalStateException.class,()->StoreNetworkProvisioning.selectAddress(List.of(other),chosen.address(),""));
    }
    @Test void managedWorkspaceLinksCannotSelectAnotherStoreOrSpoofTheOrigin(){
        assertEquals("https://store-7-web.deckers.gy/employees/mobile-management/",DeckersWorkspace.workspaceHome("https://store-7-web.deckers.gy",7));
        assertEquals(DeckersWorkspace.HOME,DeckersWorkspace.workspaceHome("https://store-8-web.deckers.gy",7));
        assertFalse(DeckersWorkspace.managedOrigin("https://store-7-web.deckers.gy.evil.example",7));
        assertFalse(DeckersWorkspace.managedOrigin("https://store-7-web.deckers.gy:443",7));
        assertFalse(DeckersWorkspace.managedOrigin("https://store-7-web.deckers.gy",null));
    }
    @Test void signedPayloadCanonicalizationHasStableUtf8Digest()throws Exception{
        assertEquals("POST\n/v1/provision\n1795440000000\nnonce\n44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a",
            StoreNetworkProvisioning.canonical("/v1/provision","1795440000000","nonce","{}"));
    }
}
