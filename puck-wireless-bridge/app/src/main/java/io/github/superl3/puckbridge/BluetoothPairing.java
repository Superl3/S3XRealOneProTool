package io.github.superl3.puckbridge;

import android.bluetooth.*;
import android.os.*;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.*;

/** Credentials travel only over secure RFCOMM to an explicitly selected bonded peer. */
final class BluetoothPairing {
    private static final UUID SERVICE=UUID.fromString("45eac5fe-6bf4-497d-90eb-4848c3482860");
    private final ExecutorService executor=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private Closeable listening, connection;
    private int generation;
    interface Result { void done(String profile,String status); }
    interface Progress { void update(String status); }
    private synchronized int reset(){cancel();return generation;}
    synchronized void cancel(){
        generation++;close(listening);close(connection);listening=null;connection=null;
    }
    void destroy(){cancel();executor.shutdownNow();}
    private static void close(Closeable c){if(c!=null)try{c.close();}catch(IOException ignored){}}
    private synchronized boolean track(int epoch,Closeable c,boolean server){
        if(epoch!=generation){close(c);return false;}
        if(server)listening=c;else connection=c;return true;
    }
    private synchronized boolean live(int epoch){return epoch==generation;}
    private void progress(int epoch,Progress callback,String s){
        main.post(()->{if(live(epoch))callback.update(s);});
    }
    private void complete(int epoch,Result result,String code,String s){
        main.post(()->{
            synchronized(this){if(!live(epoch))return;cancel();}
            result.done(code,s);
        });
    }
    private void timeout(int epoch,Result result){
        main.postDelayed(()->{synchronized(this){if(!live(epoch))return;cancel();}result.done(null,"페어링 시간 초과 · 휴대폰 대기 상태 확인 후 다시 시도");},60000);
    }
    private void closeAttempt(int epoch,BluetoothSocket socket){
        synchronized(this){if(live(epoch)&&connection==socket)close(socket);}
    }
    private static void cancelDiscovery(BluetoothAdapter adapter){
        try{if(adapter.isDiscovering())adapter.cancelDiscovery();}catch(RuntimeException ignored){}
    }
    static String detail(String stage,Throwable error){
        String s=error.getMessage();
        if(s==null||s.isEmpty())s=error.getClass().getSimpleName();
        s=s.replaceAll("(?i)(?:[0-9a-f]{2}:){5}[0-9a-f]{2}","[device]").replaceAll("PB[12]:[^\\s]+","[profile]");
        s=s.replaceAll("[\\r\\n]+"," ");
        if(s.length()>160)s=s.substring(0,160);
        return stage+" · "+s;
    }
    void offer(BluetoothAdapter adapter,BluetoothDevice peer,String code,Progress update,Result result){
        PairingProfile.parse(code);listenSecure(adapter,peer,code,update,result);
    }
    void receiveReverse(BluetoothAdapter adapter,BluetoothDevice peer,Progress update,Result result){
        listenSecure(adapter,peer,null,update,result);
    }
    private void listenSecure(BluetoothAdapter adapter,BluetoothDevice peer,String code,Progress update,Result result){
        int epoch=reset();timeout(epoch,result);
        executor.execute(()->{
            String stage="서버 생성";
            try{
                if(peer.getBondState()!=BluetoothDevice.BOND_BONDED)throw new IOException("기기가 등록되지 않음");
                cancelDiscovery(adapter);
                try(BluetoothServerSocket server=adapter.listenUsingRfcommWithServiceRecord("PUCK private pairing",SERVICE)){
                    if(!track(epoch,server,true))return;
                    stage="연결 대기";
                    progress(epoch,update,code!=null?"페어링 대기 중 · 지금 PUCK에서 휴대폰을 선택하세요 (60초)":"PUCK 대기 중 · 휴대폰에서 반대 방향 페어링을 시작하세요 (60초)");
                    while(live(epoch)){
                        BluetoothSocket accepted=server.accept();
                        try(BluetoothSocket s=accepted){
                            if(!track(epoch,s,false))return;
                            BluetoothDevice remote=s.getRemoteDevice();
                            if(remote==null||!peer.getAddress().equals(remote.getAddress())||remote.getBondState()!=BluetoothDevice.BOND_BONDED)continue;
                            Runnable watchdog=()->closeAttempt(epoch,s);main.postDelayed(watchdog,8000);
                            try{
                                progress(epoch,update,"기기 연결 · 암호화된 설정 교환 중");
                                DataInputStream in=new DataInputStream(s.getInputStream());DataOutputStream out=new DataOutputStream(s.getOutputStream());
                                if(code!=null){
                                    if(in.readInt()!=0x50423101)throw new IOException("프로토콜 불일치");
                                    out.writeUTF(code);out.flush();
                                    if(in.readUnsignedByte()!=1)throw new IOException("수신 확인 없음");
                                    complete(epoch,result,null,"PUCK 페어링 완료");
                                }else{
                                    out.writeInt(0x50423101);out.flush();
                                    PairingProfile profile=PairingProfile.parse(in.readUTF());out.writeByte(1);out.flush();
                                    complete(epoch,result,profile.code(),"휴대폰 설정 수신 완료");
                                }return;
                            }catch(IOException e){
                                if(live(epoch))progress(epoch,update,detail("전송 실패 · 다시 대기",e));
                            }finally{main.removeCallbacks(watchdog);}
                        }
                    }
                }
            }catch(IOException|RuntimeException e){complete(epoch,result,null,detail("Bluetooth "+stage+" 실패",e));}
        });
    }
    void receive(BluetoothAdapter adapter,BluetoothDevice peer,Progress update,Result result){
        connectSecure(adapter,peer,null,update,result);
    }
    void offerReverse(BluetoothAdapter adapter,BluetoothDevice peer,String code,Progress update,Result result){
        PairingProfile.parse(code);connectSecure(adapter,peer,code,update,result);
    }
    private void connectSecure(BluetoothAdapter adapter,BluetoothDevice peer,String offerCode,Progress update,Result result){
        int epoch=reset();timeout(epoch,result);
        executor.execute(()->{
            String last="연결되지 않음";
            try{
                if(peer.getBondState()!=BluetoothDevice.BOND_BONDED)throw new IOException("기기가 등록되지 않음");
                cancelDiscovery(adapter);
                for(int attempt=1;attempt<=5&&live(epoch);attempt++){
                    String stage="RFCOMM 연결";
                    progress(epoch,update,(offerCode==null?"휴대폰":"PUCK")+" 연결 시도 "+attempt+"/5 · 상대의 페어링 대기 확인");
                    try(BluetoothSocket socket=peer.createRfcommSocketToServiceRecord(SERVICE)){
                        if(!track(epoch,socket,false))return;
                        Runnable watchdog=()->closeAttempt(epoch,socket);main.postDelayed(watchdog,8000);
                        try{
                            socket.connect();stage="설정 수신";
                            DataOutputStream out=new DataOutputStream(socket.getOutputStream());
                            DataInputStream in=new DataInputStream(socket.getInputStream());
                            if(offerCode==null){
                                out.writeInt(0x50423101);out.flush();
                                PairingProfile p=PairingProfile.parse(in.readUTF());out.writeByte(1);out.flush();
                                complete(epoch,result,p.code(),"휴대폰 설정 수신 완료");
                            }else{
                                if(in.readInt()!=0x50423101)throw new IOException("프로토콜 불일치");
                                out.writeUTF(offerCode);out.flush();
                                if(in.readUnsignedByte()!=1)throw new IOException("수신 확인 없음");
                                complete(epoch,result,null,"PUCK 페어링 완료");
                            }return;
                        }finally{main.removeCallbacks(watchdog);}
                    }catch(IOException|RuntimeException e){
                        last=detail(stage,e);progress(epoch,update,last+" · 재시도");
                        if(attempt<5&&live(epoch))try{Thread.sleep(Math.min(3000,400L<<attempt));}catch(InterruptedException interrupted){Thread.currentThread().interrupt();return;}
                    }
                }
                if(live(epoch))complete(epoch,result,null,"Bluetooth 연결 실패 · "+last+" · 상대 기기의 대기 상태 확인 또는 반대 방향 페어링을 사용하세요");
            }catch(IOException|RuntimeException e){complete(epoch,result,null,detail("Bluetooth 준비 실패",e));}
        });
    }
}
