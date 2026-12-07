package io.github.superl3.puckbridge;

import android.app.*;
import android.content.*;
import android.net.*;
import android.net.wifi.WifiManager;
import android.location.LocationManager;
import java.util.concurrent.*;
import android.net.wifi.p2p.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** Phone role. Keep the private group while recovering cellular; never fall back to default uplink. */
public final class BridgeService extends Service {
    static volatile String status="Stopped", config="", pairingCode="";
    static volatile String wifiStage="대기", cellularStage="대기", relayStage="대기";
    static volatile boolean wifiReady, cellularReady;
    private final ExecutorService validationWorker=Executors.newSingleThreadExecutor();
    private final Runnable validateTask=this::validateCellular;
    private boolean validationInFlight, frameworkValidated;
    private int cellularEpoch, validationFailures;
    private long cellularDeadline;
    private long groupDeadline, createDeadline;
    private int createEpoch, queryFailures, bindFailures;
    private boolean removingLegacy;
    private String lastWifiFailure="";
    static volatile SocksRelay relay;
    static volatile boolean running;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback callback;
    private WifiP2pManager p2p;
    private WifiP2pManager.Channel channel;
    private Network mobile;
    private PairingProfile profile;
    private String legacySsid;
    private InetAddress local;
    private PowerManager.WakeLock wake;
    private boolean stopping, validated, creating, keepAwake;
    private long retryAfter;
    private int retries, frequency;
    private boolean prefer5, registered, polling;
    private int pollEpoch;
    private final Runnable pollTask = this::poll;
    private final BroadcastReceiver p2pEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            // Broadcast is a hint only; trust the framework query, not untrusted extras.
            schedulePoll(0);
        }
    };
    private void schedulePoll(long delay) {
        if (stopping) return;
        handler.removeCallbacks(pollTask);
        handler.postDelayed(pollTask, delay);
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id) {
        if(i!=null && "STOP".equals(i.getAction())) {status="Stopped"; stopSelf();return START_NOT_STICKY;}
        if(running)return START_NOT_STICKY;
        running=true; stopping=false; status="Starting phone bridge"; config=""; pairingCode="";
        wifiStage="Wi-Fi Direct 준비";cellularStage="모바일 데이터 요청";relayStage="대기";wifiReady=false;cellularReady=false;
        long now=SystemClock.elapsedRealtime();groupDeadline=now+60000;cellularDeadline=now+60000;
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("bridge","Wireless bridge",NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,BridgeService.class).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE);
        startForeground(1,new Notification.Builder(this,"bridge").setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("XREAL Bridge / phone").setContentText("Private wireless sharing")
            .addAction(new Notification.Action.Builder(null,"Stop",stop).build()).setOngoing(true).build());
        try {
            WifiManager wm=getApplicationContext().getSystemService(WifiManager.class);
            if(wm==null||!wm.isWifiEnabled()){fatal("Wi-Fi is disabled. Enable Wi-Fi in Settings.");return START_NOT_STICKY;}
            profile=PairingProfile.load(this,"phone");
            if(profile==null||profile.legacy()){
                if(profile!=null)legacySsid=profile.ssid;
                profile=PairingProfile.fresh(); PairingProfile.save(this,"phone",profile);
            }
            keepAwake=i!=null && i.getBooleanExtra("awake",false);
            prefer5=i!=null && i.getBooleanExtra("prefer5",false);
            if(keepAwake){
                wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PuckBridge:active");
                wake.setReferenceCounted(false);
            }
            cm=getSystemService(ConnectivityManager.class);
            callback=new ConnectivityManager.NetworkCallback(){
                @Override public void onAvailable(Network n){handler.post(()->{
                    if(stopping)return;
                    // requestNetwork selects the cellular network; never use the default Wi-Fi.
                    if(!n.equals(mobile)){
                        if(mobile!=null)dropRelay("Cellular network changed");
                        mobile=n;cellularEpoch++;validationInFlight=false;validationFailures=0;
                        frameworkValidated=false;validated=false;cellularReady=false;
                        cellularDeadline=SystemClock.elapsedRealtime()+60000;
                    }
                    observeCellular(n,cm.getNetworkCapabilities(n));
                });}
                @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities c){handler.post(()->{
                    if(!stopping&&n.equals(mobile))observeCellular(n,c);
                });}
                @Override public void onLost(Network n){handler.post(()->{
                    if(stopping||!n.equals(mobile))return;
                    cellularEpoch++;mobile=null;validated=false;frameworkValidated=false;cellularReady=false;validationInFlight=false;
                    handler.removeCallbacks(validateTask);cellularStage="모바일 데이터 연결 끊김 · 복구 대기";
                    cellularDeadline=SystemClock.elapsedRealtime()+60000;dropRelay("Cellular lost; waiting for recovery");
                    schedulePoll(1000);
                });}
                @Override public void onUnavailable(){handler.post(()->{
                    if(!stopping){cellularStage="모바일 데이터 요청 실패";fatal("Cellular unavailable. Check mobile data and SIM.");}
                });}
            };
            cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),callback);
            p2p=getSystemService(WifiP2pManager.class);
            if(p2p==null){fatal("Wi-Fi Direct unavailable");return START_NOT_STICKY;}
            channel=p2p.initialize(this,getMainLooper(),()->fatal("P2P channel disconnected; restart"));
            if(channel==null){fatal("P2P initialization failed");return START_NOT_STICKY;}
            IntentFilter events = new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
            events.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(p2pEvents, events, Context.RECEIVER_EXPORTED);
            else registerReceiver(p2pEvents, events);
            registered = true;
            poll();
        }catch(Exception e){fatal("Startup: "+e.getClass().getSimpleName());}
        return START_NOT_STICKY;
    }
    private void observeCellular(Network n,NetworkCapabilities caps){
        if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)||!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)){
            if(validated)cellularDeadline=SystemClock.elapsedRealtime()+60000;
            validated=false;frameworkValidated=false;cellularReady=false;cellularStage="셀룰러 인터넷 대기";dropRelay("Cellular Internet capability missing");return;
        }
        boolean os=caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        if(os){frameworkValidated=true;validated=true;cellularReady=true;cellularStage="모바일 데이터 연결됨";handler.removeCallbacks(validateTask);maybeStart();return;}
        if(frameworkValidated||(validated&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL))){
            frameworkValidated=false;validated=false;cellularReady=false;dropRelay("Cellular validation lost");
            cellularDeadline=SystemClock.elapsedRealtime()+60000;validationFailures=0;
        }
        if(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)){
            cellularStage="모바일 데이터 로그인/인증 필요";handler.removeCallbacks(validateTask);return;
        }
        if(validated){cellularStage="모바일 데이터 연결됨 (직접 검사)";maybeStart();return;}
        cellularStage="모바일 데이터 인터넷 확인 중";
        if(!validationInFlight&&!handler.hasCallbacks(validateTask))handler.postDelayed(validateTask,1500);
    }
    private void validateCellular(){
        if(stopping||validated||mobile==null||validationInFlight)return;
        Network n=mobile;int epoch=cellularEpoch;validationInFlight=true;
        validationWorker.execute(()->{
            boolean ok=false;HttpURLConnection conn=null;
            try{
                conn=(HttpURLConnection)n.openConnection(new URL("https://connectivitycheck.gstatic.com/generate_204"));
                conn.setConnectTimeout(5000);conn.setReadTimeout(5000);conn.setInstanceFollowRedirects(false);
                ok=conn.getResponseCode()==204;
            }catch(IOException|RuntimeException ignored){}finally{if(conn!=null)conn.disconnect();}
            boolean pass=ok;handler.post(()->{
                if(stopping||epoch!=cellularEpoch||!n.equals(mobile))return;
                validationInFlight=false;
                if(validated)return;
                NetworkCapabilities current=cm.getNetworkCapabilities(n);
                if(pass&&current!=null&&current.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)&&!current.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)){validated=true;cellularReady=true;cellularStage="모바일 데이터 연결됨 (직접 검사)";validationFailures=0;maybeStart();}
                else{cellularStage="모바일 데이터 인터넷 확인 실패 ("+(++validationFailures)+")";handler.postDelayed(validateTask,Math.min(30000,3000L<<Math.min(validationFailures-1,3)));}
            });
        });
    }
    private void poll(){
        if(stopping)return;
        long now=SystemClock.elapsedRealtime();
        if(!wifiReady&&now>=groupDeadline){fatal("Wi-Fi Direct timeout: "+(lastWifiFailure.isEmpty()?wifiStage:lastWifiFailure));return;}
        if(!cellularReady&&now>=cellularDeadline){fatal("Mobile data timeout: "+cellularStage);return;}
        if(creating&&now>=createDeadline){creating=false;createEpoch++;retries++;lastWifiFailure="Group creation callback timeout";wifiStage="그룹 생성 응답 없음 · 재시도";retryAfter=now+1500;}
        if(polling){schedulePoll(1000);return;}
        polling=true;
        int epoch=++pollEpoch;
        handler.postDelayed(()->{
            if(!stopping&&polling&&pollEpoch==epoch){polling=false;pollEpoch++;queryFailures++;lastWifiFailure="Group query timeout ("+queryFailures+")";wifiStage="Wi-Fi Direct 조회 응답 없음 · 재시도";schedulePoll(3000);}
        },10000);
        try{
            p2p.requestGroupInfo(channel,g->{
                if(stopping||pollEpoch!=epoch)return;
                polling=false;queryFailures=0;
                boolean ours=g!=null && g.isGroupOwner() && profile.ssid.equals(g.getNetworkName());
                if(ours){
                    creating=false; retries=0; frequency=g.getFrequency();wifiStage="무선 그룹 생성됨 · IP 확인";
                    InetAddress found=null;
                    try {
                        NetworkInterface ni=NetworkInterface.getByName(g.getInterface());
                        if(ni!=null)for(InetAddress a:Collections.list(ni.getInetAddresses()))
                            if(a instanceof Inet4Address && PairingProfile.privateIpv4(a.getHostAddress())){found=a;break;}
                    }catch(SocketException ignored){}
                    if(found!=null){
                        if(!found.equals(local)){dropRelay("Group address changed");local=found;}
                        wifiReady=true;wifiStage="Wi-Fi Direct 연결 준비 ("+frequency+" MHz)";maybeStart();
                    }else{
                        // An existing relay with a temporarily redacted interface is rechecked against
                        // the framework's group-owner address; never bind to a guessed interface.
                        p2p.requestConnectionInfo(channel,info->{
                            if(stopping || pollEpoch!=epoch)return;
                            if(info==null||!info.groupFormed||!info.isGroupOwner||!(info.groupOwnerAddress instanceof Inet4Address)
                                    || !PairingProfile.privateIpv4(info.groupOwnerAddress.getHostAddress())){
                                if(wifiReady){wifiReady=false;groupDeadline=SystemClock.elapsedRealtime()+60000;local=null;dropRelay("Group address unavailable");}
                                schedulePoll(2000);return;
                            }
                            if(!info.groupOwnerAddress.equals(local)){dropRelay("Group address changed");local=info.groupOwnerAddress;}
                            wifiReady=true;wifiStage="Wi-Fi Direct 연결 준비 ("+frequency+" MHz)";maybeStart();
                        });
                    }
                }else{
                    if(local!=null||wifiReady){groupDeadline=SystemClock.elapsedRealtime()+60000;wifiReady=false;}
                    if(local!=null || relay!=null){dropRelay("Group lost; recovering");local=null;}
                    if(g!=null&&g.isGroupOwner()&&legacySsid!=null&&legacySsid.equals(g.getNetworkName())){
                        wifiStage="이전 공유 그룹 정리 중";status="Removing previous bridge group";
                        if(!removingLegacy){removingLegacy=true;p2p.removeGroup(channel,new WifiP2pManager.ActionListener(){
                            @Override public void onSuccess(){removingLegacy=false;schedulePoll(1000);}
                            @Override public void onFailure(int reason){removingLegacy=false;lastWifiFailure="Old group removal failed: "+reason;schedulePoll(2000);}
                        });handler.postDelayed(()->{removingLegacy=false;},6000); }
                    }else if(g!=null){wifiStage="다른 Wi-Fi Direct 연결을 먼저 끊으세요";lastWifiFailure="Another P2P group is active";status=lastWifiFailure;}
                    else if(!creating && SystemClock.elapsedRealtime()>=retryAfter)createGroup();
                }
                if(!stopping) schedulePoll(relay!=null?60000:Math.max(1000,Math.min(5000,retryAfter-SystemClock.elapsedRealtime())));
            });
        }catch(RuntimeException e){fatal("P2P query: "+e.getClass().getSimpleName());}
    }
    private void createGroup(){
        creating=true;int epoch=++createEpoch;createDeadline=SystemClock.elapsedRealtime()+12000;
        try{
            WifiP2pConfig.Builder builder=new WifiP2pConfig.Builder().setNetworkName(profile.ssid).setPassphrase(profile.pass);
            // Auto is default; after a failure explicitly try 2.4 GHz for maximum compatibility.
            String band="자동";
            if(prefer5&&retries==0){builder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ);band="5GHz";}
            else if(retries>=2&&retries%2==0){builder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ);band="2.4GHz";}
            WifiP2pConfig cfg=builder.build();wifiStage="무선 그룹 생성 중 ("+band+", "+(retries+1)+"회)";
            p2p.createGroup(channel,cfg,new WifiP2pManager.ActionListener(){
                @Override public void onSuccess(){
                    if(stopping){removeOwnGroup();return;}
                    if(epoch!=createEpoch)return;
                    // Action success only means the request was accepted, not group/IP readiness.
                    wifiStage="그룹 요청 성공 · 실제 그룹 확인";schedulePoll(800);
                }
                @Override public void onFailure(int reason){
                    if(stopping||epoch!=createEpoch)return;creating=false;retries++;
                    String why=reason==WifiP2pManager.BUSY?"BUSY":reason==WifiP2pManager.P2P_UNSUPPORTED?"P2P_UNSUPPORTED":reason==WifiP2pManager.ERROR?"ERROR":"code "+reason;
                    lastWifiFailure=why;wifiStage="그룹 생성 실패 ("+why+")";
                    if(reason==WifiP2pManager.P2P_UNSUPPORTED){fatal("Wi-Fi Direct unsupported by firmware");return;}
                    retryAfter=SystemClock.elapsedRealtime()+Math.min(8000,1000L<<Math.min(retries,3));
                    schedulePoll(Math.max(1000,retryAfter-SystemClock.elapsedRealtime()));
                }
            });
        }catch(RuntimeException e){creating=false;lastWifiFailure=e.getClass().getSimpleName();fatal("P2P creation: "+lastWifiFailure);}
    }
    private void maybeStart(){
        if(stopping || relay!=null)return;
        if(local==null||mobile==null||!validated||!wifiReady){relayStage="Wi-Fi 및 모바일 데이터 대기";return;}
        relayStage="인터넷 전달 서비스 시작 중";
        Network network=mobile;
        try{
            relay=new SocksRelay(local,1080,"puck",profile.token,new SocksRelay.Dialer(){
                @Override public InetAddress resolve(String host)throws IOException{
                    for(InetAddress ip:network.getAllByName(host))if(SocksRelay.publicDestination(ip))return ip;
                    throw new IOException("non-public/unsupported destination");
                }
                @Override public Socket connect(InetAddress ip,int port)throws IOException{
                    Socket s=network.getSocketFactory().createSocket();
                    try{s.connect(new InetSocketAddress(ip,port),10000);return s;}
                    catch(IOException|RuntimeException e){s.close();throw e;}
                }
                @Override public Socket connectHost(String host,int port)throws IOException{
                    InetAddress[] choices=network.getAllByName(host);
                    long deadline=SystemClock.elapsedRealtime()+9000;
                    IOException failure=new IOException("No public reachable address");
                    int attempts=0;
                    for(InetAddress ip:choices){
                        if(!SocksRelay.publicDestination(ip))continue;
                        long remaining=deadline-SystemClock.elapsedRealtime();
                        if(remaining<=0||attempts++>=3)break;
                        Socket s=network.getSocketFactory().createSocket();
                        try{s.connect(new InetSocketAddress(ip,port),(int)Math.min(3000,remaining));return s;}
                        catch(IOException e){failure=e;s.close();}
                        catch(RuntimeException e){s.close();throw e;}
                    }
                    throw failure;
                }
                @Override public DatagramSocket udp()throws IOException{
                    DatagramSocket d=new DatagramSocket(null);
                    try{network.bindSocket(d);d.bind(new InetSocketAddress(0));return d;}
                    catch(IOException|RuntimeException e){d.close();throw e;}
                }
            });
            PairingProfile current=profile.withHost(local.getHostAddress());
            pairingCode=current.code();
            config="Wi-Fi: "+current.ssid+"\n비밀번호: "+current.pass;
            status="Relay listening | "+frequency+" MHz | PUCK internet not verified";relayStage="인터넷 공유 준비 완료";bindFailures=0;
            if(wake!=null&&!wake.isHeld())wake.acquire(30*60*1000L);
        }catch(Exception e){dropRelay("Relay bind failed: "+e.getClass().getSimpleName());relayStage="공유 포트 시작 실패 ("+(++bindFailures)+"/3)";if(bindFailures>=3)fatal("Relay bind failed: "+e.getClass().getSimpleName());else schedulePoll(2000);}
    }
    private void dropRelay(String reason){
        SocksRelay r=relay;relay=null;if(r!=null)r.close();status=reason;config="";pairingCode="";relayStage="인터넷 전달 대기";
        if(wake!=null&&wake.isHeld())wake.release();
    }
    private void fatal(String s){if(stopping)return;status=s;relayStage="공유 실패 · 진단 확인";stopping=true;stopSelf();}
    private void removeOwnGroup(){
        if(p2p==null || channel==null || profile==null)return;
        try{p2p.requestGroupInfo(channel,g->{
            if(!running&&g!=null&&g.isGroupOwner()&&profile.ssid.equals(g.getNetworkName()))
                p2p.removeGroup(channel,null);
        });}catch(RuntimeException ignored){}
    }
    @Override public void onDestroy(){
        stopping=true;handler.removeCallbacksAndMessages(null);
        if(registered){try{unregisterReceiver(p2pEvents);}catch(RuntimeException ignored){} registered=false;}
        String reason=status;dropRelay(reason);if(!"Stopped".equals(reason))relayStage="공유 중단";else{relayStage="대기";wifiStage="대기";cellularStage="대기";}wifiReady=false;cellularReady=false;running=false;
        validationWorker.shutdownNow();
        if(cm!=null&&callback!=null)try{cm.unregisterNetworkCallback(callback);}catch(RuntimeException ignored){}
        removeOwnGroup();
        // Close after async removal had an opportunity to complete, without deleting other groups.
        if(channel!=null){WifiP2pManager.Channel ch=channel;new Handler(getMainLooper()).postDelayed(ch::close,3000);}
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();
    }
}
