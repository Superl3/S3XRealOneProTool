package io.github.superl3.puckbridge;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
public class BluetoothPairingTest {
    @Test public void diagnosticRedactsAddressAndProfile(){
        String detail=BluetoothPairing.detail("connect",new IOException("socket 12:34:56:78:9a:bc PB2:private-data\nread failed"));
        assertTrue(detail.contains("connect"));assertTrue(detail.contains("read failed"));
        assertFalse(detail.contains("12:34:56"));assertFalse(detail.contains("private-data"));assertFalse(detail.contains("\n"));
    }
}
