package io.github.superl3.puckbridge;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

public final class MainActivity extends Activity {
    private final Handler handler=new Handler(Looper.getMainLooper());
    private TextView status, config, vpnStatus, diagnostics;
    private EditText pair;
    private CheckBox awake, manual;
    private Button start, forget;
    private PairingProfile pending;
    private int permissionAction;
    private long lastBytes,lastTime;
    private SocksRelay lastRelay;
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent i){vpnStatus.setText(i.getStringExtra("status"));}
    };
    private final Runnable refresh=new Runnable(){
        @Override public void run(){
            SocksRelay r=BridgeService.relay;
            long now=SystemClock.elapsedRealtime(), bytes=r==null?0:r.bytes.get();
            long rate=(r==lastRelay&&now>lastTime)?Math.max(0,(bytes-lastBytes)*8/(now-lastTime)):0;
            lastRelay=r;lastBytes=bytes;lastTime=now;
            status.setText(BridgeService.status+(r==null?"":"\nTCP "+r.tcp.get()+" | UDP "+r.udp.get()+" | errors "+r.errors.get()
                +"\nForwarded "+bytes+" B | "+rate+" kbit/s"));
            config.setText(BridgeService.config+(BridgeService.pairingCode.isEmpty()?"":"\nPairing code:\n"+BridgeService.pairingCode));
            start.setEnabled(!BridgeService.running);forget.setEnabled(!BridgeService.running);
            handler.postDelayed(this,1500);
        }
    };
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll=new ScrollView(this);
        LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(16*getResources().getDisplayMetrics().density);
        layout.setPadding(pad,pad,pad,pad);scroll.addView(layout);
        title(layout,"PUCK Wireless Bridge 0.2 alpha");
        label(layout,"Select one role per device. The phone shares validated cellular over a private DIRECT group. PUCK uses a VPN. No USB or system hotspot required.");
        title(layout,"1 / Phone host");
        awake=new CheckBox(this);awake.setText("Keep CPU awake for up to 30 min per active relay (battery cost)");layout.addView(awake);
        start=button(layout,"Start phone bridge",()->permissions(1));
        button(layout,"Stop phone bridge",()->{BridgeService.status="Stopped";stopService(new Intent(this,BridgeService.class));});
        forget=button(layout,"Reset phone pairing",()->new AlertDialog.Builder(this).setMessage("Invalidate stored pairing? Disconnect and re-pair PUCK afterwards.")
            .setNegativeButton("Cancel",null).setPositiveButton("Reset",(d,w)->{PairingProfile.forget(this,"phone");BridgeService.status="Pairing reset";}).show());
        status=label(layout,"Stopped");config=label(layout,"");config.setTextIsSelectable(true);
        button(layout,"Copy private pairing code",()->{
            String code=BridgeService.pairingCode;
            if(code.isEmpty()){toast("Start bridge first");return;}
            ClipboardManager clip=getSystemService(ClipboardManager.class);
            ClipData data=ClipData.newPlainText("Private pairing code",code);
            if(Build.VERSION.SDK_INT>=33){PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);data.getDescription().setExtras(extras);}
            clip.setPrimaryClip(data);toast("Private code copied; clear clipboard after transfer");
        });
        title(layout,"2 / PUCK client");
        label(layout,"Enter private pairing code from the phone once. Wi-Fi connection is requested automatically; Android may require approval. Save is encrypted on this device.");
        pair=new EditText(this);pair.setSingleLine(false);pair.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pair.setHint("PB1:DIRECT-...");layout.addView(pair);
        try{PairingProfile saved=PairingProfile.load(this,"puck");if(saved!=null)pair.setText(saved.code());}catch(Exception e){toast("Saved pairing unreadable; enter it again");}
        manual=new CheckBox(this);manual.setText("Use manually joined Wi-Fi (exact SSID must be visible)");layout.addView(manual);
        button(layout,"Wi-Fi settings",()->open(Settings.ACTION_WIFI_SETTINGS));
        button(layout,"Connect VPN / reconnect",()->permissions(2));
        button(layout,"Disconnect VPN",()->stopService(new Intent(this,PuckVpnService.class)));
        button(layout,"Forget PUCK pairing",()->{PairingProfile.forget(this,"puck");pair.setText("");});
        vpnStatus=label(layout,"VPN not verified");
        title(layout,"3 / Bluetooth PAN fallback");
        label(layout,"If Wi-Fi Direct fails: enable Bluetooth tethering in phone Settings, pair PUCK, then enable Internet access in PUCK Bluetooth device settings if exposed. Stop bridge/VPN first. PAN availability depends on both firmware builds; the app cannot enable privileged tethering.");
        button(layout,"Phone tethering settings",()->open(Settings.ACTION_WIRELESS_SETTINGS));
        button(layout,"Bluetooth settings",()->open(Settings.ACTION_BLUETOOTH_SETTINGS));
        button(layout,"Refresh network diagnostics",()->showNetworks());
        diagnostics=label(layout,"No network scan yet");
        setContentView(scroll);
    }
    private void open(String action){try{startActivity(new Intent(action));}catch(ActivityNotFoundException e){toast("Settings unavailable on this firmware");}}
    private void showNetworks(){
        StringBuilder s=new StringBuilder();
        ConnectivityManager cm=getSystemService(ConnectivityManager.class);
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities c=cm.getNetworkCapabilities(n);
            if(c==null)continue;
            s.append(c.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)?"Bluetooth/PAN":c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)?"Wi-Fi":c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)?"Cellular":c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)?"VPN":"Other");
            s.append(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)?" validated":" not validated").append("\n");
        }
        diagnostics.setText(s.length()==0?"No networks visible":s.toString());
    }
    private void title(LinearLayout l,String s){TextView t=label(l,s);t.setTextSize(22);t.setPadding(0,16,0,4);}
    private TextView label(LinearLayout l,String s){TextView t=new TextView(this);t.setText(s);t.setTextSize(15);l.addView(t);return t;}
    private Button button(LinearLayout l,String s,Runnable task){Button b=new Button(this);b.setText(s);b.setOnClickListener(v->task.run());l.addView(b);return b;}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private String wifiPermission(){return Build.VERSION.SDK_INT>=33?Manifest.permission.NEARBY_WIFI_DEVICES:Manifest.permission.ACCESS_FINE_LOCATION;}
    private void permissions(int action){
        permissionAction=action;
        if(checkSelfPermission(wifiPermission())!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{wifiPermission()},10);return;}
        if(action==2&&manual.isChecked()&&checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION},12);return;
        }
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},11);return;
        }
        proceed();
    }
    private void proceed(){
        if(permissionAction==1){
            if(isVpnRunning()){toast("Stop PUCK VPN first");return;}
            try{startForegroundService(new Intent(this,BridgeService.class).putExtra("awake",awake.isChecked()));}catch(RuntimeException e){toast("Host start failed");}
        }else{
            if(BridgeService.running){toast("Stop phone bridge first");return;}
            try{
                pending=PairingProfile.parse(pair.getText().toString());PairingProfile.save(this,"puck",pending);
                Intent consent=VpnService.prepare(this);
                if(consent!=null)startActivityForResult(consent,20);else startVpn();
            }catch(Exception e){toast("Invalid pairing or VPN permission unavailable");}
        }
    }
    @SuppressWarnings("deprecation") private boolean isVpnRunning(){
        for(ActivityManager.RunningServiceInfo i:getSystemService(ActivityManager.class).getRunningServices(Integer.MAX_VALUE))
            if(PuckVpnService.class.getName().equals(i.service.getClassName()))return true;
        return false;
    }
    private void startVpn(){
        if(pending==null)return;
        vpnStatus.setText("Starting client");
        try{startForegroundService(new Intent(this,PuckVpnService.class).putExtra("pair",pending.code()).putExtra("manual",manual.isChecked()));}
        catch(RuntimeException e){vpnStatus.setText("Cannot start VPN service");}
    }
    @Override protected void onActivityResult(int request,int result,Intent i){super.onActivityResult(request,result,i);if(request==20&&result==RESULT_OK)startVpn();else if(request==20)vpnStatus.setText("VPN consent denied");}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){
        super.onRequestPermissionsResult(r,p,g);
        if(r==11)proceed();
        else if((r==10||r==12)&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)permissions(permissionAction);
        else toast("Wi-Fi/location permission required");
    }
    @Override protected void onStart(){
        super.onStart();
        IntentFilter f=new IntentFilter(PuckVpnService.ACTION_STATUS);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(receiver,f);
        handler.post(refresh);
    }
    @Override protected void onStop(){handler.removeCallbacks(refresh);unregisterReceiver(receiver);super.onStop();}
}
