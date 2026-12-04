package io.github.superl3.puckbridge;

import android.app.*;
import android.content.*;
import android.net.*;
import android.net.wifi.p2p.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.util.*;

/** Phone role. Keep the private group while recovering cellular; never fall back to default uplink. */
public final class BridgeService extends Service {
    static volatile String status="Stopped", config="", pairingCode="";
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
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("bridge","Wireless bridge",NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,BridgeService.class).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE);
        startForeground(1,new Notification.Builder(this,"bridge").setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("PUCK Bridge / phone").setContentText("Private wireless sharing")
            .addAction(new Notification.Action.Builder(null,"Stop",stop).build()).setOngoing(true).build());
        try {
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
                    if(!n.equals(mobile)){if(mobile!=null)dropRelay("Cellular network changed");mobile=n;NetworkCapabilities c=cm.getNetworkCapabilities(n);
                        validated=c!=null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);maybeStart();}
                });}
                @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities c){handler.post(()->{
                    if(stopping)return;
                    boolean v=c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                    if(mobile==null && v) mobile=n;
                    if(n.equals(mobile)){validated=v;if(!v)dropRelay("Waiting for validated cellular");else maybeStart();}
                });}
                @Override public void onLost(Network n){handler.post(()->{
                    if(stopping || !n.equals(mobile))return;
                    mobile=null; validated=false; dropRelay("Cellular lost; waiting for recovery");
                });}
            };
            cm.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),callback);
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
    private void poll(){
        if(stopping)return;
        if(polling){schedulePoll(1000);return;}
        polling=true;
        int epoch=++pollEpoch;
        handler.postDelayed(()->{
            if(!stopping&&polling&&pollEpoch==epoch){polling=false;pollEpoch++;schedulePoll(5000);}
        },10000);
        try{
            p2p.requestGroupInfo(channel,g->{
                if(stopping||pollEpoch!=epoch)return;
                polling=false;
                boolean ours=g!=null && g.isGroupOwner() && profile.ssid.equals(g.getNetworkName());
                if(ours){
                    creating=false; retries=0; frequency=g.getFrequency();
                    InetAddress found=null;
                    try {
                        NetworkInterface ni=NetworkInterface.getByName(g.getInterface());
                        if(ni!=null)for(InetAddress a:Collections.list(ni.getInetAddresses()))
                            if(a instanceof Inet4Address && PairingProfile.privateIpv4(a.getHostAddress())){found=a;break;}
                    }catch(SocketException ignored){}
                    if(found!=null){
                        if(!found.equals(local)){dropRelay("Group address changed");local=found;}
                        maybeStart();
                    }else{
                        p2p.requestConnectionInfo(channel,info->{
                            if(stopping || pollEpoch!=epoch || info==null || !info.groupFormed || !info.isGroupOwner
                                    || !(info.groupOwnerAddress instanceof Inet4Address)
                                    || !PairingProfile.privateIpv4(info.groupOwnerAddress.getHostAddress()))return;
                            if(!info.groupOwnerAddress.equals(local)){dropRelay("Group address changed");local=info.groupOwnerAddress;}
                            maybeStart();
                        });
                    }
                }else{
                    if(local!=null || relay!=null){dropRelay("Group lost; recovering");local=null;}
                    if(g!=null&&g.isGroupOwner()&&legacySsid!=null&&legacySsid.equals(g.getNetworkName())){
                        legacySsid=null;status="Removing previous bridge group";
                        p2p.removeGroup(channel,new WifiP2pManager.ActionListener(){
                            @Override public void onSuccess(){schedulePoll(1000);}
                            @Override public void onFailure(int reason){schedulePoll(2000);}
                        });
                    }else if(g!=null){status="Other P2P group active; disconnect it manually"; }
                    else if(!creating && SystemClock.elapsedRealtime()>=retryAfter)createGroup();
                }
                if(!stopping) schedulePoll(relay!=null?60000:local!=null&&!validated?60000:Math.max(2000,Math.min(30000,retryAfter-SystemClock.elapsedRealtime())));
            });
        }catch(RuntimeException e){fatal("P2P query: "+e.getClass().getSimpleName());}
    }
    private void createGroup(){
        creating=true;
        try{
            WifiP2pConfig.Builder builder=new WifiP2pConfig.Builder().setNetworkName(profile.ssid).setPassphrase(profile.pass);
            if(prefer5 && retries==0)builder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ);
            WifiP2pConfig cfg=builder.build();
            p2p.createGroup(channel,cfg,new WifiP2pManager.ActionListener(){
                @Override public void onSuccess(){if(stopping){removeOwnGroup();return;}creating=false;retryAfter=SystemClock.elapsedRealtime()+8000;status="Waiting for private group";schedulePoll(1000);}
                @Override public void onFailure(int reason){if(stopping)return;creating=false;retryAfter=SystemClock.elapsedRealtime()+Math.min(30000,2000L<<Math.min(++retries,4));status="P2P create failed ("+reason+"); retry scheduled (auto band)";schedulePoll(Math.max(2000,retryAfter-SystemClock.elapsedRealtime()));}
            });
        }catch(RuntimeException e){creating=false;fatal("P2P creation: "+e.getClass().getSimpleName());}
    }
    private void maybeStart(){
        if(stopping || relay!=null)return;
        status="Group: "+(local==null?"waiting":"ready")+" | Cellular: "+(validated?"validated":"waiting");
        if(local==null || mobile==null || !validated)return;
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
            status="Relay listening | "+frequency+" MHz | PUCK internet not verified";
            if(wake!=null&&!wake.isHeld())wake.acquire(30*60*1000L);
        }catch(Exception e){dropRelay("Relay bind failed; retrying: "+e.getClass().getSimpleName());}
    }
    private void dropRelay(String reason){
        SocksRelay r=relay;relay=null;if(r!=null)r.close();status=reason;config="";pairingCode="";
        if(wake!=null&&wake.isHeld())wake.release();
    }
    private void fatal(String s){if(stopping)return;status=s;stopping=true;stopSelf();}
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
        String reason=status;dropRelay(reason);running=false;
        if(cm!=null&&callback!=null)try{cm.unregisterNetworkCallback(callback);}catch(RuntimeException ignored){}
        removeOwnGroup();
        // Close after async removal had an opportunity to complete, without deleting other groups.
        if(channel!=null){WifiP2pManager.Channel ch=channel;new Handler(getMainLooper()).postDelayed(ch::close,3000);}
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();
    }
}
