package io.github.superl3.puckbridge;
import org.junit.Test;
import static org.junit.Assert.*;
public class PairingProfileTest {
    @Test public void roundTripAndRotate(){
        PairingProfile a=PairingProfile.fresh();
        PairingProfile b=PairingProfile.parse(a.code());
        assertEquals(a.ssid,b.ssid);assertEquals(a.pass,b.pass);assertEquals(a.token,b.token);
        assertNotEquals(a.token,PairingProfile.fresh().token);
        assertEquals("192.168.43.1",a.withHost("192.168.43.1").host);
    }
    @Test public void rejectMalformedOrNonLocal(){
        PairingProfile a=PairingProfile.fresh();
        for(String host:new String[]{"8.8.8.8","127.0.0.1","169.254.1.2","192.168.1.999","192.168.1.1'","1:2:3"}) {
            try{a.withHost(host);fail(host);}catch(IllegalArgumentException expected){}
        }
        for(String code:new String[]{"",a.code()+":extra",a.code().replace(a.token,"bad"),a.code().replace(a.ssid,"unknown")}){
            try{PairingProfile.parse(code);fail("bad pairing");}catch(IllegalArgumentException expected){}
        }
    }
}
