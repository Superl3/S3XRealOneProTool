package io.github.superl3.puckbridge;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import java.util.*;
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
    private CheckBox awake, manual, prefer5;
    private Button start, forget;
    private PairingProfile pending;
    private final BluetoothPairing btPairing=new BluetoothPairing();
    private boolean btOffer;
    private TextView btStatus;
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
            handler.postDelayed(this,3000);
        }
    };
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll=new ScrollView(this);
        LinearLayout layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(16*getResources().getDisplayMetrics().density);
        layout.setPadding(pad,pad,pad,pad);scroll.addView(layout);
        title(layout,"PUCK Wireless Bridge 0.3 alpha");
        label(layout,"Select one role per device. The phone shares validated cellular over a private DIRECT group. PUCK uses a VPN. No USB or system hotspot required.");
        title(layout,"1 / Phone host");
        awake=new CheckBox(this);awake.setText("Keep CPU awake for up to 30 min per active relay (battery cost)");layout.addView(awake);
        prefer5=new CheckBox(this);prefer5.setText("Prefer 5 GHz at close range (auto band fallback if group creation fails)");layout.addView(prefer5);
        start=button(layout,"Start phone bridge",()->permissions(1));
        button(layout,"Stop phone bridge",()->{btPairing.cancel();BridgeService.status="Stopped";stopService(new Intent(this,BridgeService.class));});
        forget=button(layout,"Reset phone pairing",()->new AlertDialog.Builder(this).setMessage("Invalidate stored pairing? Disconnect and re-pair PUCK afterwards.")
            .setNegativeButton("Cancel",null).setPositiveButton("Reset",(d,w)->{btPairing.cancel();PairingProfile.forget(this,"phone");BridgeService.status="Pairing reset";}).show());
        status=label(layout,"Stopped");config=label(layout,"");config.setTextIsSelectable(true);
        button(layout,"Copy private pairing code",()->{
            String code=BridgeService.pairingCode;
            if(code.isEmpty()){toast("Start bridge first");return;}
            ClipboardManager clip=getSystemService(ClipboardManager.class);
            ClipData data=ClipData.newPlainText("Private pairing code",code);
            if(Build.VERSION.SDK_INT>=33){PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);data.getDescription().setExtras(extras);}
            clip.setPrimaryClip(data);toast("Private code copied; clear clipboard after transfer");
        });
        button(layout,"Offer pairing to bonded PUCK (60 sec)",()->bluetoothPair(true));
        title(layout,"2 / PUCK client");
        label(layout,"Enter private pairing code from the phone once. Wi-Fi connection is requested automatically; Android may require approval. Save is encrypted on this device.");
        pair=new EditText(this);pair.setSingleLine(false);pair.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pair.setHint("PB1:DIRECT-...");layout.addView(pair);
        try{PairingProfile saved=PairingProfile.load(this,"puck");if(saved!=null)pair.setText(saved.code());}catch(Exception e){toast("Saved pairing unreadable; enter it again");}
        button(layout,"Receive pairing from bonded phone",()->bluetoothPair(false));
        btStatus=label(layout,"Bluetooth pairing idle");
        manual=new CheckBox(this);manual.setText("Use manually joined Wi-Fi (exact SSID must be visible)");layout.addView(manual);
        button(layout,"Wi-Fi settings",()->open(Settings.ACTION_WIFI_SETTINGS));
        button(layout,"Connect VPN / reconnect",()->permissions(2));
        button(layout,"Disconnect VPN",()->{stopService(new Intent(this,PuckVpnService.class));vpnStatus.setText("Disconnect requested");});
        button(layout,"Forget PUCK pairing",()->{PairingProfile.forget(this,"puck");pair.setText("");});
        vpnStatus=label(layout,"VPN not verified");
        title(layout,"3 / Bluetooth PAN fallback");
        label(layout,"If Wi-Fi Direct fails: enable Bluetooth tethering in phone Settings, pair PUCK, then enable Internet access in PUCK Bluetooth device settings if exposed. Stop bridge/VPN first. PAN availability depends on both firmware builds; the app cannot enable privileged tethering.");
        button(layout,"Phone tethering settings",()->open(Settings.ACTION_WIRELESS_SETTINGS));
        button(layout,"Bluetooth settings",()->open(Settings.ACTION_BLUETOOTH_SETTINGS));
        button(layout,"Refresh network diagnostics",()->showNetworks());
        button(layout,"Test connected Bluetooth PAN internet",()->testPan());
        diagnostics=label(layout,"No network scan yet");
        setContentView(scroll);
    }
    private void bluetoothPair(boolean offer){
        btOffer=offer;
        if(Build.VERSION.SDK_INT>=31&&checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},13);return;
        }
        if(offer&&BridgeService.pairingCode.isEmpty()){toast("Start phone bridge first");return;}
        try{
            BluetoothManager bm=getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter=bm==null?null:bm.getAdapter();
            if(adapter==null||!adapter.isEnabled()){toast("Enable Bluetooth in Settings");return;}
            ArrayList<BluetoothDevice> devices=new ArrayList<>(adapter.getBondedDevices());
            if(devices.isEmpty()){toast("Pair the phone and PUCK in Bluetooth Settings first");return;}
            String[] labels=new String[devices.size()];
            for(int i=0;i<devices.size();i++){BluetoothDevice d=devices.get(i);labels[i]=String.valueOf(d.getName())+" ("+d.getAddress()+")";}
            new AlertDialog.Builder(this).setTitle(offer?"Select your bonded PUCK":"Select your bonded phone")
                .setItems(labels,(dialog,index)->{
                    BluetoothDevice selected=devices.get(index);
                    if(offer){
                        String code=BridgeService.pairingCode;
                        if(code.isEmpty()){toast("Phone bridge no longer ready");return;}
                        btStatus.setText("Waiting for selected bonded device (60 sec)");
                        btPairing.offer(adapter,selected,code,this::btResult);
                    }else{
                        btStatus.setText("Receiving from selected bonded device");
                        btPairing.receive(selected,this::btResult);
                    }
                }).setNegativeButton("Cancel",null).show();
        }catch(RuntimeException e){toast("Bluetooth pairing unavailable");}
    }
    private void btResult(String code,String message){
        btStatus.setText(message);
        if(code!=null)try{
            PairingProfile profile=PairingProfile.parse(code);PairingProfile.save(this,"puck",profile);
            pair.setText(profile.code());
        }catch(Exception e){btStatus.setText("Received pairing could not be saved");}
    }
    private void testPan(){
        ConnectivityManager cm=getSystemService(ConnectivityManager.class);
        Network pan=null;
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities c=cm.getNetworkCapabilities(n);
            if(c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)){pan=n;break;}
        }
        if(pan==null){diagnostics.setText("No Bluetooth PAN network exposed by firmware");return;}
        Network chosen=pan;diagnostics.setText("Testing HTTPS through Bluetooth PAN...");
        new Thread(()->{
            String result;
            java.net.HttpURLConnection conn=null;
            try{
                conn=(java.net.HttpURLConnection)chosen.openConnection(new java.net.URL("https://connectivitycheck.gstatic.com/generate_204"));
                conn.setConnectTimeout(5000);conn.setReadTimeout(5000);conn.setInstanceFollowRedirects(false);
                int code=conn.getResponseCode();result=code==204?"Bluetooth PAN HTTPS PASS (204)":"Bluetooth PAN returned HTTP "+code;
            }catch(Exception e){result="Bluetooth PAN HTTPS failed: "+e.getClass().getSimpleName();}
            finally{if(conn!=null)conn.disconnect();}
            String text=result;runOnUiThread(()->diagnostics.setText(text));
        },"PanProbe").start();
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
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},12);return;
        }
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},11);return;
        }
        proceed();
    }
    private void proceed(){
        if(permissionAction==1){
            if(isVpnRunning()){toast("Stop PUCK VPN first");return;}
            try{startForegroundService(new Intent(this,BridgeService.class).putExtra("awake",awake.isChecked()).putExtra("prefer5",prefer5.isChecked()));}catch(RuntimeException e){toast("Host start failed");}
        }else{
            if(BridgeService.running){toast("Stop phone bridge first");return;}
            if(isVpnRunning()){toast("VPN already running; disconnect before changing pairing");return;}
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
        if(r==13){if(g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)bluetoothPair(btOffer);else toast("Bluetooth permission required");}
        else if(r==11)proceed();
        else if((r==10||r==12)&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)permissions(permissionAction);
        else toast("Wi-Fi/location permission required");
    }
    @Override protected void onStart(){
        super.onStart();
        IntentFilter f=new IntentFilter(PuckVpnService.ACTION_STATUS);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,PuckVpnService.STATUS_PERMISSION,null,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(receiver,f,PuckVpnService.STATUS_PERMISSION,null);
        if(!isVpnRunning())vpnStatus.setText("VPN stopped");
        handler.post(refresh);
    }
    @Override protected void onStop(){handler.removeCallbacks(refresh);btPairing.cancel();unregisterReceiver(receiver);super.onStop();}
    @Override protected void onDestroy(){btPairing.destroy();super.onDestroy();}
}
