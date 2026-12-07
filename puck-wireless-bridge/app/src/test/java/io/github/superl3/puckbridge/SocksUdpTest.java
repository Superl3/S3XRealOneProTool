package io.github.superl3.puckbridge;
import org.junit.Test;
import static org.junit.Assert.*;
import java.net.*;
import java.io.*;
public class SocksUdpTest {
    @Test public void udpRoundTripAndControlClose() throws Exception {
        InetAddress local=InetAddress.getByName("127.0.0.1");
        try(DatagramSocket echo=new DatagramSocket(new InetSocketAddress(local,0));
            SocksRelay relay=new SocksRelay(local,0,"puck","secret",new SocksRelay.Dialer(){
                public InetAddress resolve(String h)throws IOException{return local;}
                public Socket connect(InetAddress a,int p)throws IOException{return new Socket(a,p);}
                public DatagramSocket udp()throws IOException{return new DatagramSocket(new InetSocketAddress(local,0));}
            });
            Socket control=new Socket(local,relay.port());
            DatagramSocket client=new DatagramSocket(new InetSocketAddress(local,0))) {
            echo.setSoTimeout(3000);
            Thread worker=new Thread(()->{
                try{
                    DatagramPacket data=new DatagramPacket(new byte[64],64);echo.receive(data);echo.send(data);
                }catch(IOException ignored){}
            });worker.setDaemon(true);worker.start();
            control.setSoTimeout(3000);client.setSoTimeout(3000);
            DataInputStream in=new DataInputStream(control.getInputStream());
            DataOutputStream out=new DataOutputStream(control.getOutputStream());
            out.write(new byte[]{5,1,2});out.flush();assertEquals(5,in.readUnsignedByte());assertEquals(2,in.readUnsignedByte());
            out.writeByte(1);out.writeByte(4);out.writeBytes("puck");out.writeByte(6);out.writeBytes("secret");out.flush();
            assertEquals(1,in.readUnsignedByte());assertEquals(0,in.readUnsignedByte());
            out.write(new byte[]{5,3,0,1,0,0,0,0,0,0});out.flush();
            assertEquals(5,in.readUnsignedByte());assertEquals(0,in.readUnsignedByte());assertEquals(0,in.readUnsignedByte());
            assertEquals(1,in.readUnsignedByte());byte[] address=new byte[4];in.readFully(address);int port=in.readUnsignedShort();
            ByteArrayOutputStream packet=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(packet);
            d.write(new byte[]{0,0,0,1,127,0,0,1});d.writeShort(echo.getLocalPort());d.write(new byte[]{11,22,33});
            byte[] raw=packet.toByteArray();
            client.send(new DatagramPacket(raw,raw.length,InetAddress.getByAddress(address),port));
            DatagramPacket received=new DatagramPacket(new byte[64],64);client.receive(received);
            assertEquals(13,received.getLength());assertEquals(11,received.getData()[10]);assertEquals(22,received.getData()[11]);assertEquals(33,received.getData()[12]);
            assertEquals(1,relay.udp.get());
            control.close();
            client.setSoTimeout(1500);
            Thread.sleep(100);
            client.send(new DatagramPacket(raw,raw.length,InetAddress.getByAddress(address),port));
            try{client.receive(received);fail("UDP association must close with TCP");}catch(SocketTimeoutException expected){}
        }
    }
    @Test public void wrongPasswordRejected() throws Exception {
        InetAddress local=InetAddress.getByName("127.0.0.1");
        try(SocksRelay relay=new SocksRelay(local,0,"puck","secret",new SocksRelay.Dialer(){
            public InetAddress resolve(String h)throws IOException{throw new IOException();}
            public Socket connect(InetAddress a,int p)throws IOException{throw new IOException();}
            public DatagramSocket udp()throws IOException{throw new IOException();}
        });Socket c=new Socket(local,relay.port())){
            c.setSoTimeout(3000);DataInputStream in=new DataInputStream(c.getInputStream());DataOutputStream out=new DataOutputStream(c.getOutputStream());
            out.write(new byte[]{5,1,2});out.flush();assertEquals(5,in.readUnsignedByte());assertEquals(2,in.readUnsignedByte());
            out.writeByte(1);out.writeByte(4);out.writeBytes("puck");out.writeByte(3);out.writeBytes("bad");out.flush();
            assertEquals(1,in.readUnsignedByte());assertEquals(1,in.readUnsignedByte());
        }
    }
}
