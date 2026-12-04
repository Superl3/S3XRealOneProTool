package io.github.superl3.puckbridge;

import android.bluetooth.*;
import android.os.*;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.*;

/** One-time profile transfer over authenticated, encrypted RFCOMM to a selected bonded peer. */
final class BluetoothPairing {
    private static final UUID SERVICE=UUID.fromString("45eac5fe-6bf4-497d-90eb-4848c3482860");
    private final ExecutorService executor=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private Closeable listening, connection;
    private int generation;
    interface Result { void done(String profile,String status); }
    private synchronized int reset(){cancel();return generation;}
    synchronized void cancel(){
        generation++;
        close(listening);close(connection);listening=null;connection=null;
    }
    void destroy(){cancel();executor.shutdownNow();}
    private static void close(Closeable c){if(c!=null)try{c.close();}catch(IOException ignored){}}
    private synchronized boolean track(int epoch,Closeable c,boolean server){
        if(epoch!=generation){close(c);return false;}
        if(server)listening=c;else connection=c;
        return true;
    }
    private synchronized boolean live(int epoch){return epoch==generation;}
    private void complete(int epoch,Result result,String code,String s){
        main.post(()->{
            synchronized(this){if(!live(epoch))return;cancel();}
            result.done(code,s);
        });
    }
    private void timeout(int epoch,Result result){
        main.postDelayed(()->{synchronized(this){if(!live(epoch))return;cancel();}result.done(null,"Bluetooth pairing timed out");},60000);
    }
    void offer(BluetoothAdapter adapter,BluetoothDevice peer,String code,Result result){
        PairingProfile.parse(code);
        int epoch=reset();timeout(epoch,result);
        executor.execute(()->{
            try(BluetoothServerSocket server=adapter.listenUsingRfcommWithServiceRecord("PUCK private pairing",SERVICE)){
                if(!track(epoch,server,true))return;
                while(live(epoch)){
                    try(BluetoothSocket s=server.accept(60000)){
                        if(!track(epoch,s,false))return;
                        if(!peer.getAddress().equals(s.getRemoteDevice().getAddress())||s.getRemoteDevice().getBondState()!=BluetoothDevice.BOND_BONDED)continue;
                        DataInputStream in=new DataInputStream(s.getInputStream());
                        DataOutputStream out=new DataOutputStream(s.getOutputStream());
                        if(in.readInt()!=0x50423101)throw new IOException("Protocol");
                        out.writeUTF(code);out.flush();
                        if(in.readUnsignedByte()!=1)throw new IOException("No acknowledgement");
                        complete(epoch,result,null,"Pairing transferred to selected bonded PUCK");return;
                    }
                }
            }catch(IOException|RuntimeException e){complete(epoch,result,null,"Bluetooth offer failed: "+e.getClass().getSimpleName());}
        });
    }
    void receive(BluetoothDevice peer,Result result){
        int epoch=reset();timeout(epoch,result);
        executor.execute(()->{
            try(BluetoothSocket s=peer.createRfcommSocketToServiceRecord(SERVICE)){
                if(!track(epoch,s,false))return;
                if(peer.getBondState()!=BluetoothDevice.BOND_BONDED)throw new IOException("Not bonded");
                s.connect();
                DataOutputStream out=new DataOutputStream(s.getOutputStream());
                DataInputStream in=new DataInputStream(s.getInputStream());
                out.writeInt(0x50423101);out.flush();
                PairingProfile p=PairingProfile.parse(in.readUTF());
                out.writeByte(1);out.flush();
                complete(epoch,result,p.code(),"Private profile received; connect VPN");
            }catch(IOException|RuntimeException e){complete(epoch,result,null,"Bluetooth receive failed: "+e.getClass().getSimpleName());}
        });
    }
}
