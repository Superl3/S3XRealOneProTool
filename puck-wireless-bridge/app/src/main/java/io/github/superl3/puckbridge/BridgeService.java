package io.github.superl3.puckbridge;

import android.app.*;
import android.content.*;
import android.net.*;
import android.net.wifi.p2p.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;

public final class BridgeService extends Service {
    static volatile String status = "Stopped";
    static volatile String config = "";
    static volatile SocksRelay relay;
    static volatile boolean running;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback callback;
    private WifiP2pManager p2p;
    private WifiP2pManager.Channel channel;
    private Network mobile;
    private String ssid, pass, token;
    private boolean ownsGroup, validated, stopping;
    private long deadline;
    private InetAddress local;
    private int missingGroup;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && "STOP".equals(intent.getAction())) {
            status = "Stopped"; stopSelf(); return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        running = true; stopping = false; status = "Starting Wi-Fi Direct and cellular uplink"; config = "";
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("bridge", "Wireless bridge", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, BridgeService.class).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 2, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        startForeground(1, new Notification.Builder(this, "bridge")
                .setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("Puck Wireless Bridge")
                .setContentText("Cellular sharing active or starting").setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build()).setOngoing(true).build());
        ssid = "DIRECT-PB-Puck-" + random(4);
        pass = random(16);
        token = random(24);
        deadline = SystemClock.elapsedRealtime() + 60000;
        try {
            cm = getSystemService(ConnectivityManager.class);
            callback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network n) {
                    handler.post(() -> { if (!stopping && mobile == null) {
                        mobile = n; NetworkCapabilities c = cm.getNetworkCapabilities(n);
                        validated = c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                        maybeStart();
                    } });
                }
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                    handler.post(() -> { if (!stopping && n.equals(mobile)) {
                        validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                        if (!validated && relay != null) fail("Cellular lost validation; restart after restoring data");
                        else maybeStart();
                    } });
                }
                @Override public void onLost(Network n) {
                    handler.post(() -> { if (!stopping && n.equals(mobile)) fail("Cellular network lost; relay stopped"); });
                }
                @Override public void onUnavailable() { handler.post(() -> fail("Cellular network unavailable")); }
            };
            cm.requestNetwork(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback, 45000);
            p2p = getSystemService(WifiP2pManager.class);
            if (p2p == null) { fail("Wi-Fi Direct service unavailable"); return START_NOT_STICKY; }
            channel = p2p.initialize(this, getMainLooper(), () -> fail("Wi-Fi Direct channel disconnected"));
            if (channel == null) { fail("Wi-Fi Direct initialization failed"); return START_NOT_STICKY; }
            p2p.requestGroupInfo(channel, group -> {
                if (stopping) return;
                if (group != null) { fail("Existing Wi-Fi Direct group; disconnect it manually first"); return; }
                try {
                    WifiP2pConfig cfg = new WifiP2pConfig.Builder().setNetworkName(ssid)
                            .setPassphrase(pass).build();
                    p2p.createGroup(channel, cfg, new WifiP2pManager.ActionListener() {
                        @Override public void onSuccess() { if (!stopping) pollGroup(); }
                        @Override public void onFailure(int reason) { fail("Wi-Fi Direct createGroup failed: " + reason); }
                    });
                } catch (RuntimeException e) { fail("Group creation: " + e.getClass().getSimpleName()); }
            });
            handler.postDelayed(() -> { if (!stopping && relay == null) fail("Timeout: no usable group address or validated cellular"); }, 60000);
        } catch (RuntimeException e) { fail("Startup: " + e.getClass().getSimpleName()); }
        return START_NOT_STICKY;
    }

    private static String random(int n) {
        byte[] b = new byte[n]; new SecureRandom().nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte v : b) s.append(String.format(Locale.ROOT, "%02x", v & 255));
        return s.toString();
    }
    private void pollGroup() {
        if (stopping) return;
        try {
            p2p.requestGroupInfo(channel, g -> {
                if (stopping) return;
                if (g != null && g.isGroupOwner() && ssid.equals(g.getNetworkName())) {
                    ownsGroup = true; missingGroup = 0;
                    try {
                        NetworkInterface ni = NetworkInterface.getByName(g.getInterface());
                        if (ni != null) for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                            if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) {
                                if (local != null && !local.equals(a)) { fail("Group address changed"); return; }
                                local = a; break;
                            }
                        }
                    } catch (SocketException ignored) {}
                    if (local == null) p2p.requestConnectionInfo(channel, info -> {
                        if (!stopping && info != null && info.groupFormed && info.isGroupOwner
                                && info.groupOwnerAddress instanceof Inet4Address) {
                            local = info.groupOwnerAddress; maybeStart();
                        }
                    });
                    maybeStart();
                } else if (ownsGroup && ++missingGroup >= 2) { fail("Wi-Fi Direct group disconnected"); return; }
                if (!stopping && relay == null && SystemClock.elapsedRealtime() > deadline) {
                    fail("Timed out waiting for group or cellular"); return;
                }
                if (!stopping) handler.postDelayed(this::pollGroup, relay == null ? 1000 : 3000);
            });
        } catch (RuntimeException e) { fail("Group query: " + e.getClass().getSimpleName()); }
    }
    private void maybeStart() {
        if (stopping || relay != null) return;
        status = "Wi-Fi Direct: " + (local == null ? "waiting" : "ready")
                + " | cellular: " + (validated ? "validated" : "waiting");
        if (local == null || mobile == null || !validated || !ownsGroup) return;
        Network network = mobile;
        try {
            relay = new SocksRelay(local, 1080, "puck", token, new SocksRelay.Dialer() {
                @Override public InetAddress resolve(String host) throws IOException {
                    InetAddress[] ips = network.getAllByName(host);
                    for (InetAddress ip : ips) if (SocksRelay.publicDestination(ip)) return ip;
                    throw new IOException("non-public or unsupported destination");
                }
                @Override public Socket connect(InetAddress ip, int port) throws IOException {
                    Socket s = network.getSocketFactory().createSocket();
                    try { s.connect(new InetSocketAddress(ip, port), 10000); return s; }
                    catch (IOException | RuntimeException e) { s.close(); throw e; }
                }
                @Override public DatagramSocket udp() throws IOException {
                    DatagramSocket d = new DatagramSocket(null);
                    try { network.bindSocket(d); d.bind(new InetSocketAddress(0)); return d; }
                    catch (IOException | RuntimeException e) { d.close(); throw e; }
                }
            });
            config = "Wi-Fi SSID: " + ssid + "\nWi-Fi password: " + pass
                    + "\nSOCKS5 server: " + local.getHostAddress() + "\nPort: 1080"
                    + "\nUsername: puck\nPassword: " + token;
            status = "Relay listening on private Wi-Fi Direct address; PUCK end-to-end NOT VERIFIED";
        } catch (IOException | RuntimeException e) { fail("Relay bind: " + e.getClass().getSimpleName()); }
    }

    private void fail(String reason) {
        if (stopping) return;
        status = reason; stopping = true; stopSelf();
    }
    @Override public void onDestroy() {
        stopping = true;
        handler.removeCallbacksAndMessages(null);
        SocksRelay r = relay; relay = null; if (r != null) r.close();
        config = ""; running = false;
        if (cm != null && callback != null) try { cm.unregisterNetworkCallback(callback); } catch (RuntimeException ignored) {}
        if (p2p != null && channel != null) {
            WifiP2pManager.Channel ch = channel;
            try {
                // Never delete a group we did not create; also handle Stop during startup.
                p2p.requestGroupInfo(ch, g -> {
                    if (g != null && g.isGroupOwner() && ssid != null && ssid.equals(g.getNetworkName())) {
                        p2p.removeGroup(ch, new WifiP2pManager.ActionListener() {
                            @Override public void onSuccess() { ch.close(); }
                            @Override public void onFailure(int reason) { ch.close(); }
                        });
                    } else ch.close();
                });
            } catch (RuntimeException e) { ch.close(); }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
