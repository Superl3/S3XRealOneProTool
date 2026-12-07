package io.github.superl3.puckbridge;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.net.*;
import java.util.concurrent.atomic.AtomicInteger;
public class RelayOptimizationTest {
    @Test public void headerValidationAndCache() {
        byte[] ipv4={0,0,0,1,1,1,1,1,0,53,8};
        assertEquals(10,SocksRelay.udpHeaderLength(ipv4,ipv4.length));
        assertEquals(-1,SocksRelay.udpHeaderLength(ipv4,9));
        assertTrue(SocksRelay.sameHeader(java.util.Arrays.copyOf(ipv4,10),ipv4,10));
        ipv4[2]=1; assertEquals(-1,SocksRelay.udpHeaderLength(ipv4,ipv4.length));
        byte[] ipv6=new byte[22];ipv6[3]=4;assertEquals(22,SocksRelay.udpHeaderLength(ipv6,22));
        byte[] domain={0,0,0,3,3,'a','b','c',0,53};assertEquals(10,SocksRelay.udpHeaderLength(domain,10));
        assertEquals(-1,SocksRelay.udpHeaderLength(domain,9));
        domain[4]=0;assertEquals(-1,SocksRelay.udpHeaderLength(domain,10));
    }
    @Test public void healthNeverDialsUplink() throws Exception {
        InetAddress loop=InetAddress.getByName("127.0.0.1");
        AtomicInteger calls=new AtomicInteger();
        try(SocksRelay relay=new SocksRelay(loop,0,"puck","secret",new SocksRelay.Dialer(){
            public InetAddress resolve(String h)throws IOException{calls.incrementAndGet();throw new IOException();}
            public Socket connect(InetAddress a,int p)throws IOException{calls.incrementAndGet();throw new IOException();}
            public DatagramSocket udp()throws IOException{calls.incrementAndGet();throw new IOException();}
        });Socket s=new Socket(loop,relay.port())){
            s.setSoTimeout(3000);
            DataInputStream in=new DataInputStream(s.getInputStream());
            DataOutputStream out=new DataOutputStream(s.getOutputStream());
            out.write(new byte[]{5,1,2});out.flush();assertEquals(5,in.readUnsignedByte());assertEquals(2,in.readUnsignedByte());
            out.writeByte(1);out.writeByte(4);out.writeBytes("puck");out.writeByte(6);out.writeBytes("secret");out.flush();
            assertEquals(1,in.readUnsignedByte());assertEquals(0,in.readUnsignedByte());
            out.write(new byte[]{5,(byte)0xf0,0,1,0,0,0,0,0,0});out.flush();
            assertEquals(5,in.readUnsignedByte());assertEquals(0,in.readUnsignedByte());
            assertEquals(0,calls.get());assertEquals(0,relay.tcp.get());assertEquals(0,relay.udp.get());
        }
    }
}
