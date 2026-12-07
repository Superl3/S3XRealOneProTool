package io.github.superl3.puckbridge;
import org.junit.Test;
import static org.junit.Assert.*;
import java.net.*;
import java.io.*;
public class SocksRelayTest {
    @Test public void destinationPolicy() throws Exception {
        for (String ip : new String[]{"127.0.0.1","10.0.0.1","192.168.1.1","169.254.1.1","100.64.0.1","::1","fc00::1","224.0.0.1","64:ff9b::a00:1"})
            assertFalse(ip,SocksRelay.publicDestination(InetAddress.getByName(ip)));
        for (String ip : new String[]{"1.1.1.1","8.8.8.8","2606:4700:4700::1111","64:ff9b::808:808"})
            assertTrue(ip,SocksRelay.publicDestination(InetAddress.getByName(ip)));
    }
    @Test public void auraPrivatePeersStayOutsideInternetRelay() throws Exception {
        for(String ip:new String[]{"169.254.1.1","169.254.2.1","169.254.2.10",
                "::ffff:169.254.1.1","::ffff:169.254.2.1",
                "64:ff9b::a9fe:101","64:ff9b::a9fe:201","198.18.0.1","fc00::1",
                "192.168.49.1"}){
            assertFalse(ip,SocksRelay.publicDestination(InetAddress.getByName(ip)));
        }
    }
    @Test public void authenticationAndTcp() throws Exception {
        InetAddress local=InetAddress.getLoopbackAddress();
        try (ServerSocket echo=new ServerSocket(0,1,local);
             SocksRelay relay=new SocksRelay(local,0,"puck","secret",new SocksRelay.Dialer(){
                 public InetAddress resolve(String h) throws IOException { return local; }
                 public Socket connect(InetAddress a,int p) throws IOException { return new Socket(a,p); }
                 public DatagramSocket udp() throws IOException { return new DatagramSocket(); }
             })) {
            Thread worker=new Thread(()->{try(Socket s=echo.accept()){s.getOutputStream().write(s.getInputStream().read());}catch(IOException ignored){}});
            worker.setDaemon(true);worker.start();
            try(Socket c=new Socket(local,relay.port())){
                c.setSoTimeout(3000);DataInputStream in=new DataInputStream(c.getInputStream());DataOutputStream out=new DataOutputStream(c.getOutputStream());
                out.write(new byte[]{5,1,0});out.flush();assertEquals(5,in.readUnsignedByte());assertEquals(255,in.readUnsignedByte());
            }
            try(Socket c=new Socket(local,relay.port())){
                c.setSoTimeout(3000);DataInputStream in=new DataInputStream(c.getInputStream());DataOutputStream out=new DataOutputStream(c.getOutputStream());
                out.write(new byte[]{5,1,2});out.flush();assertEquals(5,in.readUnsignedByte());assertEquals(2,in.readUnsignedByte());
                out.writeByte(1);out.writeByte(4);out.writeBytes("puck");out.writeByte(6);out.writeBytes("secret");out.flush();assertEquals(1,in.readUnsignedByte());assertEquals(0,in.readUnsignedByte());
                out.write(new byte[]{5,1,0,1,127,0,0,1});out.writeShort(echo.getLocalPort());out.flush();
                assertEquals(5,in.readUnsignedByte());assertEquals(0,in.readUnsignedByte());in.readUnsignedByte();int type=in.readUnsignedByte();in.readFully(new byte[type==1?4:16]);in.readUnsignedShort();
                out.writeByte(42);out.flush();assertEquals(42,in.readUnsignedByte());
            }
        }
    }
}
