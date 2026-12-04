package io.github.superl3.puckbridge;

import android.app.*;
import android.content.*;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import java.io.*;
import java.util.concurrent.*;

/** Client role lives in :vpn. Native engine and process network binding never affect phone role. */
public final class PuckVpnService extends VpnService {
    static final String STATUS_PERMISSION="io.github.superl3.puckbridge.STATUS_PERMISSION";
    static final String ACTION_STATUS="io.github.superl3.puckbridge.VPN_STATUS";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback callback;
    private Network wifi;
    private PairingProfile profile;
    private ParcelFileDescriptor tun;
    private boolean stopping, started, probing, manual, foreground;
    private int generation;
    private int failedProbes;
    private String status="Idle";
    private long lastProbe=-1;
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i!=null&&"STOP".equals(i.getAction())){finish("VPN stopped");return START_NOT_STICKY;}
        if(foreground){publish(status);return START_NOT_STICKY;}
        try{
            profile=PairingProfile.parse(i==null?null:i.getStringExtra("pair"));
            manual=i.getBooleanExtra("manual",false);
            cm=getSystemService(ConnectivityManager.class);
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("vpn","PUCK VPN",NotificationManager.IMPORTANCE_LOW));
            PendingIntent stop=PendingIntent.getService(this,21,new Intent(this,PuckVpnService.class).setAction("STOP"),PendingIntent.FLAG_IMMUTABLE);
            startForeground(22,new Notification.Builder(this,"vpn").setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("PUCK Bridge VPN").setContentText("Private phone connection")
                .addAction(new Notification.Action.Builder(null,"Disconnect",stop).build()).setOngoing(true).build());
            foreground=true;
            requestWifi();
            main.postDelayed(this::tick,2000);
        }catch(Exception e){finish("VPN startup: "+e.getClass().getSimpleName());}
        return START_NOT_STICKY;
    }
    private void requestWifi(){
        if(stopping)return;
        if(callback!=null)try{cm.unregisterNetworkCallback(callback);}catch(RuntimeException ignored){}
        wifi=null; generation++;
        int epoch=generation;
        NetworkRequest.Builder b=new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        if(!manual)b.setNetworkSpecifier(new WifiNetworkSpecifier.Builder().setSsid(profile.ssid).setWpa2Passphrase(profile.pass).build());
        class WifiCallback extends ConnectivityManager.NetworkCallback {
            WifiCallback(){super();}
            @android.annotation.TargetApi(31) WifiCallback(int flags){super(flags);}
            private void selected(Network n){
                if(stopping||epoch!=generation||n.equals(wifi))return;
                wifi=n;failedProbes=0;probe();
            }
            @Override public void onAvailable(Network n){
                if(!manual)main.post(()->selected(n));
            }
            @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){
                if(manual)main.post(()->{
                    if(stopping||epoch!=generation)return;
                    if(matchesJoinedWifi(caps))selected(n);
                    else if(n.equals(wifi)){wifi=null;publish("Wi-Fi no longer matches paired SSID; waiting");}
                });
            }
            @Override public void onLost(Network n){main.post(()->{
                if(stopping||epoch!=generation||!n.equals(wifi))return;
                wifi=null;publish("Wi-Fi lost; waiting for reconnect; VPN remains closed to upstream");
                main.postDelayed(()->{if(!stopping&&epoch==generation&&wifi==null)requestWifi();},5000);
            });}
            @Override public void onUnavailable(){main.post(()->{
                if(stopping||epoch!=generation)return;
                publish("Wi-Fi request unavailable; approve connection or use manual Wi-Fi");
                if(!started)finish("Wi-Fi unavailable; use manual connection or retry");
                else main.postDelayed(()->{if(!stopping&&epoch==generation&&wifi==null)requestWifi();},15000);
            });}
        }
        callback=Build.VERSION.SDK_INT>=31&&manual?new WifiCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO):new WifiCallback();
        try{
            if(manual)cm.registerNetworkCallback(b.build(),callback);
            else cm.requestNetwork(b.build(),callback,30000);
            publish(manual?"Waiting for matching joined Wi-Fi":"Requesting paired DIRECT Wi-Fi; approve system prompt");
        }catch(RuntimeException e){finish("Wi-Fi request: "+e.getClass().getSimpleName());}
    }
    private boolean matchesJoinedWifi(NetworkCapabilities caps){
        // Fail closed if SSID is redacted. No credential probe against unknown Wi-Fi.
        if(caps==null||!(caps.getTransportInfo() instanceof WifiInfo))return false;
        WifiInfo info=(WifiInfo)caps.getTransportInfo();
        return ("\""+profile.ssid+"\"").equals(info.getSSID())||profile.ssid.equals(info.getSSID());
    }
    private void probe(){
        if(stopping||probing||wifi==null)return;
        Network target=wifi;
        int epoch=generation;
        probing=true;
        worker.execute(()->{
            long ms=-1;
            try{ms=SocksProbe.test(()->target.getSocketFactory().createSocket(),profile);}catch(IOException|RuntimeException ignored){}
            long result=ms;
            main.post(()->{
                probing=false;
                if(stopping||epoch!=generation||!target.equals(wifi))return;
                if(result<0){
                    failedProbes++;publish("Phone relay unavailable; retrying ("+failedProbes+")");
                    return;
                }
                failedProbes=0;lastProbe=result;
                // Native sockets are created in this dedicated process. Bind before starting them.
                if(!cm.bindProcessToNetwork(target)){publish("Failed to bind VPN upstream; retrying");return;}
                if(tun!=null)setUnderlyingNetworks(new Network[]{target});
                if(!started)establishTunnel(target);
                else publish("Relay authenticated; TCP CONNECT "+lastProbe+" ms; VPN engine running");
            });
        });
    }
    private void establishTunnel(Network target){
        if(stopping||started)return;
        try{
            // Exclusion prevents recursive routing for the tunnel process. IPv6 is routed too,
            // so unsupported traffic is not silently sent via the default network.
            Builder builder=new Builder().setSession("PUCK Wireless Bridge").setMtu(1400)
                .addAddress("198.18.0.1",30).addRoute("0.0.0.0",0).addDnsServer("1.1.1.1")
                .addAddress("fc00::1",64).addRoute("::",0)
                .addDisallowedApplication(getPackageName()).setUnderlyingNetworks(new Network[]{target})
                .setBlocking(false);
            tun=builder.establish();
            if(tun==null){finish("VPN permission denied or revoked");return;}
            int fd=tun.getFd();
            String config="tunnel:\n  mtu: 1400\n  ipv4: 198.18.0.1\n  ipv6: 'fc00::1'\n  icmp: 'off'\n"
                +"socks5:\n  port: 1080\n  address: '"+profile.host+"'\n  udp: 'udp'\n  username: 'puck'\n  password: '"+profile.token+"'\n"
                +"misc:\n  max-session-count: 64\n  connect-timeout: 10000\n  tcp-read-write-timeout: 180000\n  udp-read-write-timeout: 60000\n  log-level: error\n";
            started=true;publish("Relay authenticated; TCP CONNECT "+lastProbe+" ms; starting VPN engine");
            Thread engine=new Thread(()->{
                int code=-999;
                try{code=NativeTunnel.run(config,fd);}catch(Throwable ignored){}
                int rc=code;
                main.post(()->{if(!stopping)finish("Native VPN engine exited: "+rc);});
            },"PuckNativeVpn");
            engine.start();
        }catch(Exception e){finish("VPN establish: "+e.getClass().getSimpleName());}
    }
    private long nextProbe;
    private void tick(){
        if(stopping)return;
        if(wifi!=null && SystemClock.elapsedRealtime()>=nextProbe){
            nextProbe=SystemClock.elapsedRealtime()+(failedProbes>0?5000:30000);probe();
        }
        if(started&&wifi!=null&&failedProbes==0)publish(status);
        main.postDelayed(this::tick,5000);
    }
    private void publish(String s){
        status=s;
        String detail=s;
        if(started)try{
            long[] v=NativeTunnel.stats();
            if(v!=null&&v.length==4)detail+="\nVPN TX "+v[1]+" B | RX "+v[3]+" B";
        }catch(Throwable ignored){}
        sendBroadcast(new Intent(ACTION_STATUS).setPackage(getPackageName()).putExtra("status",detail),STATUS_PERMISSION);
    }
    private void finish(String s){
        if(stopping)return;
        stopping=true;publish(s);stopSelf();
    }
    @Override public void onRevoke(){finish("VPN revoked by Android");super.onRevoke();}
    @Override public void onDestroy(){
        stopping=true;main.removeCallbacksAndMessages(null);
        if(cm!=null&&callback!=null)try{cm.unregisterNetworkCallback(callback);}catch(RuntimeException ignored){}
        worker.shutdownNow();
        if(tun!=null)try{tun.close();}catch(IOException ignored){}
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
        // Native upstream quit can wait indefinitely on failed init. The engine is isolated
        // in :vpn; terminating only this process releases all its descriptors and threads.
        android.os.Process.killProcess(android.os.Process.myPid());
    }
}
