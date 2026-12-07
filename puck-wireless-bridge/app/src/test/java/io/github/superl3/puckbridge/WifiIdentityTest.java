package io.github.superl3.puckbridge;
import org.junit.Test;
import static org.junit.Assert.*;
public class WifiIdentityTest {
    @Test public void noUsbEthernetOrVpnAsPuckWifiUpstream(){
        assertTrue(WifiIdentity.eligibleTransport(true,false));
        assertFalse(WifiIdentity.eligibleTransport(false,false));
        assertFalse(WifiIdentity.eligibleTransport(false,true));
        assertFalse(WifiIdentity.eligibleTransport(true,true));
    }
    @Test public void exactSsidOnly(){
        assertTrue(WifiIdentity.sameSsid("DIRECT-PB-Puck-0123","DIRECT-PB-Puck-0123"));
        assertTrue(WifiIdentity.sameSsid("DIRECT-PB-Puck-0123","\"DIRECT-PB-Puck-0123\""));
        assertFalse(WifiIdentity.sameSsid("DIRECT-PB-Puck-0123","DIRECT-PB-Puck-0124"));
        assertFalse(WifiIdentity.sameSsid("DIRECT-PB-Puck-0123","<unknown ssid>"));
        assertTrue(WifiIdentity.redacted("<unknown ssid>"));
        assertTrue(WifiIdentity.redacted(null));
    }
}
