package io.github.superl3.puckbridge;
import org.junit.Test;
import static org.junit.Assert.*;
public class WifiIdentityTest {
    @Test public void exactSsidOnly(){
        assertTrue(WifiIdentity.sameSsid("DIRECT-PB-Puck-0123","DIRECT-PB-Puck-0123"));
        assertTrue(WifiIdentity.sameSsid("DIRECT-PB-Puck-0123","\"DIRECT-PB-Puck-0123\""));
        assertFalse(WifiIdentity.sameSsid("DIRECT-PB-Puck-0123","DIRECT-PB-Puck-0124"));
        assertFalse(WifiIdentity.sameSsid("DIRECT-PB-Puck-0123","<unknown ssid>"));
        assertTrue(WifiIdentity.redacted("<unknown ssid>"));
        assertTrue(WifiIdentity.redacted(null));
    }
}
