package io.github.superl3.puckbridge;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
/** Authenticated SOCKS handshake and external TCP CONNECT; does not claim VPN or UDP success. */
final class SocksProbe {
    interface SocketProvider { Socket open() throws IOException; }
    static long test(SocketProvider factory,PairingProfile p) throws IOException {
        long start=System.nanoTime();
        try(Socket s=factory.open()){
            s.connect(new InetSocketAddress(p.host,1080),4000);
            s.setSoTimeout(5000);
            DataInputStream in=new DataInputStream(s.getInputStream());
            DataOutputStream out=new DataOutputStream(s.getOutputStream());
            out.write(new byte[]{5,1,2});out.flush();
            if(in.readUnsignedByte()!=5||in.readUnsignedByte()!=2)throw new IOException("Auth method");
            byte[] password=p.token.getBytes(StandardCharsets.US_ASCII);
            out.writeByte(1);out.writeByte(4);out.writeBytes("puck");out.writeByte(password.length);out.write(password);out.flush();
            if(in.readUnsignedByte()!=1||in.readUnsignedByte()!=0)throw new IOException("Auth rejected");
            out.write(new byte[]{5,1,0,1,1,1,1,1});out.writeShort(443);out.flush();
            if(in.readUnsignedByte()!=5||in.readUnsignedByte()!=0||in.readUnsignedByte()!=0)throw new IOException("CONNECT rejected");
            int type=in.readUnsignedByte();
            int len=type==1?4:type==4?16:type==3?in.readUnsignedByte():-1;
            if(len<=0)throw new IOException("Bad reply");
            byte[] address=new byte[len];in.readFully(address);in.readUnsignedShort();
            return (System.nanoTime()-start)/1000000;
        }
    }
}
