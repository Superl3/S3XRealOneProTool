package io.github.superl3.puckbridge;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import android.view.*;
import android.widget.*;

public final class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status, config;
    private Button start;
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            SocksRelay r = BridgeService.relay;
            status.setText(BridgeService.status + (r == null ? "" : "\nTCP connections: " + r.tcp.get()
                + " | UDP associations: " + r.udp.get() + "\nForwarded bytes: " + r.bytes.get()
                + " | Rejected: " + r.rejected.get() + " | Errors: " + r.errors.get()));
            config.setText(BridgeService.config);
            start.setEnabled(!BridgeService.running);
            handler.postDelayed(this, 750);
        }
    };
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = (int)(20 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, pad);
        scroll.addView(layout);
        TextView title = new TextView(this); title.setText("PUCK Wireless Bridge / alpha"); title.setTextSize(24);
        layout.addView(title);
        TextView instructions = new TextView(this);
        instructions.setText("Phone host only. Enable mobile data and Wi-Fi, then start. No system tethering, no USB.\n"
            + "On PUCK: join the generated DIRECT Wi-Fi in Settings (stay connected even without internet). "
            + "Install SocksTun 8.0 from its official GitHub release. Select Global, IPv4, UDP over UDP, "
            + "remote DNS off, DNS 1.1.1.1, enter SOCKS5 details below and approve VPN. "
            + "If IPv6 is needed, enable its route and test separately. Stop other VPNs first.\n"
            + "Credentials change on every start. Never share them. Internet data charges may apply.");
        layout.addView(instructions);
        start = new Button(this); start.setText("Start wireless bridge"); start.setOnClickListener(v -> permissionAndStart());
        layout.addView(start);
        Button stop = new Button(this); stop.setText("Stop bridge"); stop.setOnClickListener(v -> {
            BridgeService.status = "Stopped"; stopService(new Intent(this, BridgeService.class)); });
        layout.addView(stop);
        status = new TextView(this); status.setTextSize(16); layout.addView(status);
        config = new TextView(this); config.setTextSize(16); config.setTextIsSelectable(true); layout.addView(config);
        setContentView(scroll);
    }
    private String wifiPermission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.NEARBY_WIFI_DEVICES : Manifest.permission.ACCESS_FINE_LOCATION;
    }
    private void permissionAndStart() {
        if (checkSelfPermission(wifiPermission()) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{wifiPermission()}, 10); return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 11); return;
        }
        launch();
    }
    private void launch() {
        try { startForegroundService(new Intent(this, BridgeService.class)); }
        catch (RuntimeException e) { BridgeService.status = "Cannot start: " + e.getClass().getSimpleName(); }
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == 10 && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) permissionAndStart();
        else if (request == 11) launch();
        else BridgeService.status = "Nearby Wi-Fi / location permission required";
    }
    @Override protected void onResume() { super.onResume(); handler.post(refresh); }
    @Override protected void onPause() { handler.removeCallbacks(refresh); super.onPause(); }
}
