package io.github.superl3.puckbridge;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.LocationManager;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import java.util.*;

/** Single persisted role, minimal daily UI, guided saved Wi-Fi before VPN. */
public final class MainActivity extends Activity {
    private static final int WIFI_SAVE=31, WIFI_SETTINGS=32, VPN_CONSENT=33, LOCATION_SETTINGS=34;
    private static final int PERM_WIFI=10,PERM_LOCATION=11,PERM_BT=12,PERM_NOTIFICATION=13;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final BluetoothPairing bt=new BluetoothPairing();
    private String role="", vpnState="idle", vpnDetail="", pairingMessage="", flowMessage="";
    private boolean connecting, resumed, external, autoOpenWifi, btOffer, advancedDirect, observerRegistered;
    private boolean pendingSetup, pendingConsent;
    private int pendingAction;
    private long oldBytes,oldTime;
    private SocksRelay oldRelay;
    private LinearLayout root;
    private TextView state, detail, wifiInfo, note;
    private Button main, pairing, wifiButton;
    private PairingProfile profile;
    private ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback observer;
    private SharedPreferences settings;
    private boolean lastVpnRunning;
    private long startingVpnUntil;
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            if(!"puck".equals(role))return;
            String s=i.getStringExtra("state");if(s!=null)vpnState=s;
            vpnDetail=String.valueOf(i.getStringExtra("status"));
            if("wifi_setup".equals(vpnState)){
                connecting=true;advancedDirect=false;flowMessage="자동 연결 실패 · 저장된 Wi-Fi로 전환합니다";
                if(resumed&&!external)ui.post(()->{if(resumed&&connecting&&!external)saveOrOpenWifi(false);});
            }
            if("connected".equals(vpnState)){connecting=false;startingVpnUntil=0;flowMessage="";}
            if("stopped".equals(vpnState)){connecting=false;startingVpnUntil=0;flowMessage="연결 중단 · 설정의 진단 정보를 확인할 수 있습니다."; }
            refresh();
        }
    };
    private final Runnable refreshTask=new Runnable(){
        @Override public void run(){if(resumed){refresh();if(connecting&&!external)checkConnection();ui.postDelayed(this,3000);}}
    };
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        settings=getSharedPreferences("ui",0);cm=getSystemService(ConnectivityManager.class);
        role=settings.getString("role","");
        if(saved!=null){connecting=saved.getBoolean("connecting");external=saved.getBoolean("external");advancedDirect=saved.getBoolean("direct");flowMessage=saved.getString("flow","");autoOpenWifi=saved.getBoolean("autoOpen");pendingAction=saved.getInt("permissionAction");btOffer=saved.getBoolean("btOffer");pendingSetup=saved.getBoolean("pendingSetup");pendingConsent=saved.getBoolean("pendingConsent");}
        loadProfile();render();
    }
    @Override protected void onSaveInstanceState(Bundle b){
        b.putBoolean("connecting",connecting);b.putBoolean("external",external);b.putBoolean("direct",advancedDirect);
        b.putBoolean("autoOpen",autoOpenWifi);b.putBoolean("pendingSetup",pendingSetup);b.putBoolean("pendingConsent",pendingConsent);b.putString("flow",flowMessage);b.putInt("permissionAction",pendingAction);b.putBoolean("btOffer",btOffer);
        super.onSaveInstanceState(b);
    }
    private void loadProfile(){
        profile=null;
        if(!"puck".equals(role))return;
        try{PairingProfile p=PairingProfile.load(this,"puck");
            if(p!=null&&!p.legacy())profile=p;
            else if(p!=null)flowMessage="새 버전에서는 휴대폰과 한 번 다시 페어링하세요.";
        }catch(Exception ignored){flowMessage="저장된 연결 정보를 읽지 못했습니다. 다시 페어링하세요.";}
    }
    private void render(){
        ScrollView scroll=new ScrollView(this);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(18);root.setPadding(pad,pad,pad,pad);scroll.addView(root);setContentView(scroll);
        state=null;detail=null;wifiInfo=null;note=null;main=null;pairing=null;wifiButton=null;
        TextView title=text("PUCK Bridge",24);title.setTextColor(Color.rgb(24,24,24));
        if(role.isEmpty()){
            text("이 기기는 무엇인가요?",18);
            button("휴대폰 · 인터넷 공유",()->chooseRole("phone"));
            button("XREAL PUCK · 인터넷 연결",()->chooseRole("puck"));
            text("처음 한 번 선택하면 다음 실행부터 자동으로 기억합니다.",13);
            return;
        }
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);root.addView(header);
        TextView tag=new TextView(this);tag.setText("phone".equals(role)?"휴대폰 · 공유 모드":"PUCK · 연결 모드");tag.setTextSize(17);
        header.addView(tag,new LinearLayout.LayoutParams(0,-2,1));
        Button options=new Button(this);options.setText("설정");options.setOnClickListener(v->options());header.addView(options);
        state=text("",23);detail=text("",14);main=button("",this::primary);
        if("phone".equals(role)){
            wifiInfo=text("",18);wifiInfo.setTextIsSelectable(true);
            pairing=button("PUCK 페어링",()->bluetoothPermission(true));
        }else{
            pairing=button("휴대폰 페어링",()->bluetoothPermission(false));
            wifiInfo=text("",16);wifiInfo.setTextIsSelectable(true);
            wifiButton=button("Wi-Fi 연결 설정",()->{
                if(profile==null)return;
                if(!connecting){connecting=true;flowMessage="저장된 Wi-Fi에 연결하세요.";}
                if(!ensureLocation())return;
                saveOrOpenWifi(true);
            });
        }
        note=text("",13);
        refresh();
    }
    private void chooseRole(String selected){
        settings.edit().putString("role",selected).apply();role=selected;
        connecting=false;external=false;flowMessage="";pairingMessage="";vpnState="idle";vpnDetail="";
        loadProfile();render();if(resumed)observeWifi();
    }
    private void refresh(){
        if(state==null)return;
        if("phone".equals(role)){
            boolean ready=BridgeService.relay!=null&&!BridgeService.pairingCode.isEmpty();
            state.setText(ready?"인터넷 공유 중":BridgeService.running?"공유 준비 중":"공유 꺼짐");
            SocksRelay r=BridgeService.relay;long now=SystemClock.elapsedRealtime(), bytes=r==null?0:r.bytes.get();
            long rate=r!=null&&r==oldRelay&&now>oldTime?Math.max(0,(bytes-oldBytes)*8/(now-oldTime)):0;
            oldRelay=r;oldBytes=bytes;oldTime=now;
            detail.setText(ready?String.format(Locale.ROOT,"전송 %.1f Mbps · %.1f MB",rate/1000.0,bytes/1000000.0):
                BridgeService.running?shortHostStatus(BridgeService.status):"모바일 데이터와 Wi-Fi를 켜세요.");
            main.setText(BridgeService.running?"공유 끄기":"공유 시작");
            pairing.setVisibility(ready?View.VISIBLE:View.GONE);
            wifiInfo.setText(ready?BridgeService.config:"");wifiInfo.setVisibility(ready?View.VISIBLE:View.GONE);
            note.setText(pairingMessage);
        }else{
            boolean active=isVpnRunning()||SystemClock.elapsedRealtime()<startingVpnUntil;
            if(lastVpnRunning&&!active&&!connecting&&!"stopped".equals(vpnState)){vpnState="stopped";}
            lastVpnRunning=active;
            if(profile==null){state.setText("휴대폰 연결 필요");detail.setText("휴대폰에서 공유 시작 → PUCK 페어링");main.setText("휴대폰 페어링");}
            else if(active&&"connected".equals(vpnState)){state.setText("VPN 연결됨");detail.setText("일반 앱 인터넷은 실제 사용으로 확인하세요.");main.setText("연결 끊기");}
            else if(active||connecting){
                state.setText("auth".equals(vpnState)?"휴대폰 확인 중":"relay_wait".equals(vpnState)?"휴대폰 공유 대기":"Wi-Fi 연결 중");
                detail.setText(flowMessage.isEmpty()?"저장된 Wi-Fi에 연결되면 VPN이 이어서 시작됩니다.":flowMessage);main.setText("연결 취소");
            }else{
                state.setText("연결 준비");detail.setText(flowMessage.isEmpty()?"휴대폰에서 공유를 시작한 후 연결하세요.":flowMessage);main.setText("연결");
            }
            boolean needsWifi=profile!=null&&(connecting||active)&&!"connected".equals(vpnState)&&!"auth".equals(vpnState);
            pairing.setVisibility(View.GONE);
            wifiButton.setVisibility(needsWifi?View.VISIBLE:View.GONE);
            wifiInfo.setVisibility(needsWifi?View.VISIBLE:View.GONE);
            wifiInfo.setText(needsWifi?"Wi-Fi: "+profile.ssid+"\n비밀번호: "+profile.pass:"");
            note.setText(pairingMessage);
        }
    }
    private String shortHostStatus(String s){
        if(s.contains("Cellular")||s.contains("cellular"))return "모바일 데이터 연결을 기다리는 중";
        if(s.contains("Other P2P"))return "기존 Wi-Fi Direct 연결을 해제하세요.";
        if(s.contains("failed")||s.contains("Failure"))return "무선 그룹 연결 재시도 중";
        return "무선 공유 네트워크 준비 중";
    }
    private void primary(){
        if("phone".equals(role)){
            if(BridgeService.running){bt.cancel();BridgeService.status="Stopped";stopService(new Intent(this,BridgeService.class));pairingMessage="";refresh();}
            else permissions(1);
        }else if(connecting||isVpnRunning()||SystemClock.elapsedRealtime()<startingVpnUntil){
            connecting=false;external=false;autoOpenWifi=false;pendingSetup=false;pendingConsent=false;advancedDirect=false;flowMessage="";stopService(new Intent(this,PuckVpnService.class));startingVpnUntil=0;
            vpnState="stopped";refresh();
        }else if(profile==null)bluetoothPermission(false);
        else {advancedDirect=false;permissions(2);}
    }
    private void permissions(int action){
        pendingAction=action;
        if(action==3||action==4){bluetoothPermission(action==3);return;}
        String wifi=Build.VERSION.SDK_INT>=33?Manifest.permission.NEARBY_WIFI_DEVICES:Manifest.permission.ACCESS_FINE_LOCATION;
        if(checkSelfPermission(wifi)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(Build.VERSION.SDK_INT>=33?new String[]{wifi}:new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},PERM_WIFI);return;
        }
        if(action==2&&!advancedDirect&&checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},PERM_LOCATION);return;
        }
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
            &&!settings.getBoolean("notificationAsked",false)){
            settings.edit().putBoolean("notificationAsked",true).apply();requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},PERM_NOTIFICATION);return;
        }
        proceed(action);
    }
    private void proceed(int action){
        if(action==1){
            if(isVpnRunning()){toast("PUCK 연결을 먼저 끊으세요.");return;}
            try{startForegroundService(new Intent(this,BridgeService.class).putExtra("awake",settings.getBoolean("awake",false)).putExtra("prefer5",settings.getBoolean("prefer5",false)));pairingMessage="";}
            catch(RuntimeException e){toast("공유 시작 실패");}
        }else{
            if(profile==null||BridgeService.running)return;
            connecting=true;flowMessage="Wi-Fi 연결 확인 중";vpnState="idle";refresh();
            if(!resumed){pendingSetup=true;return;}
            beginSetup();
        }
    }
    private void beginSetup(){
        pendingSetup=false;
        if(!connecting||profile==null)return;
        if(advancedDirect){requestVpn(false);return;}
        if(!ensureLocation())return;
        if(WifiIdentity.joined(this,profile.ssid))checkConnection();
        else saveOrOpenWifi(false);
    }
    private boolean ensureLocation(){
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){
            pendingAction=2;requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION},PERM_LOCATION);return false;
        }
        LocationManager lm=getSystemService(LocationManager.class);
        if(lm!=null&&!lm.isLocationEnabled()){
            flowMessage="Android가 Wi-Fi 이름 확인에 위치 활성화를 요구합니다.";refresh();
            if(!resumed){pendingSetup=true;return false;}
            try{external=true;startActivityForResult(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS),LOCATION_SETTINGS);}
            catch(RuntimeException e){external=false;toast("위치 설정을 열 수 없습니다.");}
            return false;
        }
        return true;
    }
    private void saveOrOpenWifi(boolean forceSettings){
        if(profile==null||external)return;
        if(!resumed){pendingSetup=true;return;}
        if(WifiIdentity.joined(this,profile.ssid)){checkConnection();return;}
        if(!forceSettings&&Build.VERSION.SDK_INT>=30&&!profile.ssid.equals(settings.getString("savedWifi",""))){
            try{
                ArrayList<WifiNetworkSuggestion> networks=new ArrayList<>();
                networks.add(new WifiNetworkSuggestion.Builder().setSsid(profile.ssid).setWpa2Passphrase(profile.pass).build());
                Intent intent=new Intent(Settings.ACTION_WIFI_ADD_NETWORKS);intent.putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST,networks);
                external=true;flowMessage="Wi-Fi 저장 화면에서 승인하세요. 비밀번호는 자동 입력됩니다.";refresh();
                startActivityForResult(intent,WIFI_SAVE);return;
            }catch(RuntimeException e){external=false;flowMessage="이 기기는 Wi-Fi 자동 저장을 지원하지 않습니다.";}
        }
        openWifiSettings();
    }
    private void openWifiSettings(){
        if(external||profile==null||!resumed)return;
        flowMessage="Wi-Fi 목록에서 "+profile.ssid+" 선택 · 인터넷 없음 경고 시 연결 유지";refresh();
        try{external=true;startActivityForResult(new Intent(Settings.ACTION_WIFI_SETTINGS),WIFI_SETTINGS);}
        catch(RuntimeException e){external=false;toast("Wi-Fi 설정을 열 수 없습니다.");}
    }
    private void checkConnection(){
        if(!resumed||external||!connecting||profile==null||advancedDirect)return;
        if(WifiIdentity.joined(this,profile.ssid))onJoined();
    }
    private void onJoined(){
        if(!resumed||external||!connecting||profile==null||advancedDirect)return;
        autoOpenWifi=false;flowMessage="Wi-Fi 연결 확인 · VPN 시작";refresh();
        if(isVpnRunning()){connecting=false;return;}
        requestVpn(true);
    }
    private void requestVpn(boolean manual){
        if(external||profile==null||!resumed)return;
        try{
            Intent consent=VpnService.prepare(this);
            if(consent!=null){external=true;startActivityForResult(consent,VPN_CONSENT);}
            else startVpn(manual);
        }catch(RuntimeException e){connecting=false;flowMessage="이 기기에서 VPN 승인을 열 수 없습니다.";refresh();}
    }
    private void startVpn(boolean manual){
        if(profile==null)return;
        pendingConsent=false;connecting=false;vpnState=manual?"wifi_wait":"wifi_request";flowMessage="";startingVpnUntil=SystemClock.elapsedRealtime()+5000;
        try{startForegroundService(new Intent(this,PuckVpnService.class).putExtra("pair",profile.code()).putExtra("manual",manual));lastVpnRunning=true;}
        catch(RuntimeException e){startingVpnUntil=0;vpnState="stopped";flowMessage="VPN 시작 실패";}
        refresh();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);external=false;
        if(request==WIFI_SAVE){
            boolean saved=false;
            if(result==RESULT_OK&&data!=null){
                ArrayList<Integer> codes=data.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST);
                if(codes!=null&&!codes.isEmpty())saved=codes.get(0)==Settings.ADD_WIFI_RESULT_SUCCESS||codes.get(0)==Settings.ADD_WIFI_RESULT_ALREADY_EXISTS;
            }
            if(saved&&profile!=null){
                settings.edit().putString("savedWifi",profile.ssid).apply();flowMessage="Wi-Fi 저장 완료. 연결을 확인합니다.";
                autoOpenWifi=true;
            }else{flowMessage=result==RESULT_CANCELED?"Wi-Fi 저장이 취소되었습니다. Wi-Fi 연결 설정에서 다시 시도하세요.":"자동 저장 실패. Wi-Fi 연결 설정에서 표시된 비밀번호로 연결하세요.";}
        }else if(request==WIFI_SETTINGS){flowMessage="Wi-Fi 연결을 확인합니다. 연결되지 않았다면 Wi-Fi 연결 설정을 다시 누르세요.";}
        else if(request==LOCATION_SETTINGS){
            LocationManager lm=getSystemService(LocationManager.class);
            if(connecting&&lm!=null&&lm.isLocationEnabled())pendingSetup=true;
            else{connecting=false;flowMessage="Wi-Fi 확인에 위치 활성화가 필요합니다. 연결 버튼으로 다시 시도하세요.";}
        }
        else if(request==VPN_CONSENT){
            if(result==RESULT_OK&&connecting){if(resumed)startVpn(!advancedDirect);else pendingConsent=true;}
            else{connecting=false;flowMessage="VPN 승인이 취소되었습니다.";}
        }
        refresh();
    }
    private void bluetoothPermission(boolean offer){
        btOffer=offer;
        if(Build.VERSION.SDK_INT>=31&&checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},PERM_BT);return;
        }
        chooseBonded(offer);
    }
    private void chooseBonded(boolean offer){
        if(offer&&BridgeService.pairingCode.isEmpty()){toast("공유를 먼저 시작하세요.");return;}
        if(!offer&&isVpnRunning()){toast("VPN 연결을 먼저 끊으세요.");return;}
        try{
            BluetoothManager bm=getSystemService(BluetoothManager.class);BluetoothAdapter adapter=bm==null?null:bm.getAdapter();
            if(adapter==null||!adapter.isEnabled()){toast("Bluetooth를 켜고 기기를 페어링하세요.");open(Settings.ACTION_BLUETOOTH_SETTINGS);return;}
            ArrayList<BluetoothDevice> devices=new ArrayList<>(adapter.getBondedDevices());
            if(devices.isEmpty()){toast("Bluetooth 설정에서 휴대폰과 PUCK를 먼저 페어링하세요.");open(Settings.ACTION_BLUETOOTH_SETTINGS);return;}
            String[] names=new String[devices.size()];for(int i=0;i<devices.size();i++){BluetoothDevice d=devices.get(i);names[i]=d.getName()==null?d.getAddress():d.getName();}
            new AlertDialog.Builder(this).setTitle(offer?"내 PUCK 선택":"내 휴대폰 선택").setItems(names,(d,index)->{
                BluetoothDevice selected=devices.get(index);
                pairingMessage=offer?"선택한 PUCK의 페어링을 기다리는 중 (60초)":"휴대폰 페어링 정보를 받는 중";refresh();
                if(offer){String code=BridgeService.pairingCode;if(code.isEmpty()){toast("공유를 다시 시작하세요.");return;}bt.offer(adapter,selected,code,this::pairResult);}
                else bt.receive(selected,this::pairResult);
            }).setNegativeButton("취소",null).show();
        }catch(RuntimeException e){toast("Bluetooth 페어링을 사용할 수 없습니다.");}
    }
    private void pairResult(String code,String message){
        pairingMessage=message;
        if(code!=null)try{
            PairingProfile next=PairingProfile.parse(code);
            if(next.legacy())throw new IllegalArgumentException("old");
            PairingProfile.save(this,"puck",next);profile=next;settings.edit().remove("savedWifi").apply();
            pairingMessage="페어링 완료";flowMessage="";refresh();
            if(resumed){advancedDirect=false;permissions(2);}
        }catch(Exception e){pairingMessage="새 버전의 휴대폰과 다시 페어링하세요.";}
        refresh();
    }
    private void options(){
        boolean host="phone".equals(role);
        String[] items=host?new String[]{"5GHz / 절전 설정","전체 페어링 코드 복사","페어링 초기화","Bluetooth 설정","진단 정보","기기 역할 변경"}:
            new String[]{"휴대폰 다시 페어링","전체 페어링 코드 직접 입력","Wi-Fi 저장 다시 시도","이전 자동 연결 방식 (실험)","Bluetooth 설정 / PAN","진단 정보","기기 역할 변경"};
        new AlertDialog.Builder(this).setTitle("고급 설정").setItems(items,(d,n)->{
            if(host){
                if(n==0){CheckBox band=new CheckBox(this);band.setText("5GHz 우선");band.setChecked(settings.getBoolean("prefer5",false));
                    CheckBox wake=new CheckBox(this);wake.setText("CPU 깨우기 (최대 30분, 배터리 사용 증가)");wake.setChecked(settings.getBoolean("awake",false));
                    LinearLayout layout=new LinearLayout(this);layout.setOrientation(1);layout.setPadding(dp(16),dp(8),dp(16),0);layout.addView(band);layout.addView(wake);
                    new AlertDialog.Builder(this).setTitle("다음 공유 시작 시 적용").setView(layout).setPositiveButton("저장",(x,y)->settings.edit().putBoolean("prefer5",band.isChecked()).putBoolean("awake",wake.isChecked()).apply()).setNegativeButton("취소",null).show();}
                else if(n==1)copyCode();
                else if(n==2){if(BridgeService.running){toast("공유를 끈 후 초기화하세요.");return;}new AlertDialog.Builder(this).setMessage("새 Wi-Fi 비밀번호를 만들고 PUCK를 다시 페어링합니다.").setPositiveButton("초기화",(x,y)->{PairingProfile.forget(this,"phone");toast("초기화 완료");}).setNegativeButton("취소",null).show();}
                else if(n==3)open(Settings.ACTION_BLUETOOTH_SETTINGS);
                else if(n==4)diagnostics();
                else switchRole();
            }else{
                if(n==0)bluetoothPermission(false);
                else if(n==1)manualProfile();
                else if(n==2){if(profile==null){toast("먼저 페어링하세요.");return;}if(isVpnRunning()){toast("VPN 연결을 먼저 끊으세요.");return;}settings.edit().remove("savedWifi").apply();advancedDirect=false;permissions(2);}
                else if(n==3){if(profile==null||isVpnRunning()){toast("페어링하고 기존 VPN을 끊으세요.");return;}advancedDirect=true;permissions(2);}
                else if(n==4)new AlertDialog.Builder(this).setTitle("Bluetooth PAN").setItems(new String[]{"Bluetooth 설정","테더링 설정","PAN 인터넷 검사"},(x,y)->{if(y==0)open(Settings.ACTION_BLUETOOTH_SETTINGS);else if(y==1)open(Settings.ACTION_WIRELESS_SETTINGS);else testPan();}).show();
                else if(n==5)diagnostics();else switchRole();
            }
        }).show();
    }
    private void copyCode(){
        String code=BridgeService.pairingCode;if(code.isEmpty()){toast("공유를 먼저 시작하세요.");return;}
        ClipData clip=ClipData.newPlainText("Private pairing code",code);
        if(Build.VERSION.SDK_INT>=33){PersistableBundle b=new PersistableBundle();b.putBoolean("android.content.extra.IS_SENSITIVE",true);clip.getDescription().setExtras(b);}
        getSystemService(ClipboardManager.class).setPrimaryClip(clip);toast("비공개 페어링 코드 복사 완료");
    }
    private void manualProfile(){
        if(isVpnRunning()){toast("VPN을 먼저 끊으세요.");return;}
        EditText field=new EditText(this);field.setHint("PB2:...");field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new AlertDialog.Builder(this).setTitle("Bluetooth가 불가능할 때만 사용").setView(field)
            .setPositiveButton("저장",(d,w)->pairResult(field.getText().toString(),"")).setNegativeButton("취소",null).show();
    }
    private void switchRole(){
        if(BridgeService.running||isVpnRunning()||connecting){toast("공유 또는 연결을 먼저 끄세요.");return;}
        bt.cancel();settings.edit().remove("role").apply();role="";render();
    }
    private void diagnostics(){
        StringBuilder s=new StringBuilder("phone".equals(role)?BridgeService.status:vpnDetail);
        for(Network n:cm.getAllNetworks()){NetworkCapabilities c=cm.getNetworkCapabilities(n);if(c==null)continue;
            s.append("\n").append(c.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)?"Bluetooth":c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)?"Wi-Fi":c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)?"Cellular":c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)?"VPN":"Other")
            .append(c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)?" validated":" not validated");}
        new AlertDialog.Builder(this).setTitle("진단 (비밀번호 제외)").setMessage(s.toString()).setPositiveButton("닫기",null).show();
    }
    private void testPan(){
        Network found=null;for(Network n:cm.getAllNetworks()){NetworkCapabilities c=cm.getNetworkCapabilities(n);if(c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)){found=n;break;}}
        if(found==null){toast("Bluetooth PAN 네트워크 없음");return;}Network network=found;
        new Thread(()->{String result;java.net.HttpURLConnection conn=null;try{
            conn=(java.net.HttpURLConnection)network.openConnection(new java.net.URL("https://connectivitycheck.gstatic.com/generate_204"));conn.setConnectTimeout(5000);conn.setReadTimeout(5000);conn.setInstanceFollowRedirects(false);
            result=conn.getResponseCode()==204?"Bluetooth PAN HTTPS 성공":"Bluetooth PAN 응답 오류";
        }catch(Exception e){result="Bluetooth PAN 검사 실패";}finally{if(conn!=null)conn.disconnect();}
        String msg=result;runOnUiThread(()->toast(msg));},"PanProbe").start();
    }
    private void open(String action){try{startActivity(new Intent(action));}catch(RuntimeException e){toast("설정을 열 수 없습니다.");}}
    @SuppressWarnings("deprecation") private boolean isVpnRunning(){for(ActivityManager.RunningServiceInfo i:getSystemService(ActivityManager.class).getRunningServices(Integer.MAX_VALUE))if(PuckVpnService.class.getName().equals(i.service.getClassName()))return true;return false;}
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g){
        super.onRequestPermissionsResult(r,p,g);
        if(r==PERM_BT){if(g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)chooseBonded(btOffer);else toast("Bluetooth 권한이 필요합니다.");}
        else if(r==PERM_NOTIFICATION)proceed(pendingAction);
        else if((r==PERM_WIFI||r==PERM_LOCATION)&&g.length>0&&g[0]==PackageManager.PERMISSION_GRANTED)permissions(pendingAction);
        else{connecting=false;flowMessage="연결에 필요한 권한을 허용하세요.";refresh();}
    }
    private void observeWifi(){
        if(observerRegistered||!"puck".equals(role))return;
        class Observer extends ConnectivityManager.NetworkCallback {
            Observer(){super();}@android.annotation.TargetApi(31) Observer(int f){super(f);}
            @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities c){ui.post(()->{
                if(resumed&&connecting&&!external&&profile!=null&&WifiIdentity.matches(MainActivity.this,n,c,profile.ssid))onJoined();
            });}
            @Override public void onLinkPropertiesChanged(Network n,LinkProperties lp){ui.post(()->checkConnection());}
        }
        try{observer=Build.VERSION.SDK_INT>=31?new Observer(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO):new Observer();
            cm.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),observer);
            observerRegistered=true;
        }catch(RuntimeException ignored){}
    }
    @Override protected void onStart(){super.onStart();IntentFilter f=new IntentFilter(PuckVpnService.ACTION_STATUS);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,f,PuckVpnService.STATUS_PERMISSION,null,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver,f,PuckVpnService.STATUS_PERMISSION,null);}
    @Override protected void onResume(){
        super.onResume();resumed=true;observeWifi();
        if(pendingConsent&&connecting){startVpn(!advancedDirect);}
        else if(pendingSetup&&connecting&&!external){beginSetup();}
        if("puck".equals(role)&&isVpnRunning())try{startService(new Intent(this,PuckVpnService.class).setAction(PuckVpnService.ACTION_QUERY));}catch(RuntimeException ignored){}
        ui.removeCallbacks(refreshTask);ui.post(refreshTask);
        if(autoOpenWifi){autoOpenWifi=false;ui.postDelayed(()->{if(resumed&&connecting&&!external&&profile!=null){if(WifiIdentity.joined(this,profile.ssid))onJoined();else openWifiSettings();}},1800);}
    }
    @Override protected void onPause(){resumed=false;ui.removeCallbacks(refreshTask);if(observerRegistered){try{cm.unregisterNetworkCallback(observer);}catch(RuntimeException ignored){}observerRegistered=false;}super.onPause();}
    @Override protected void onStop(){bt.cancel();unregisterReceiver(receiver);super.onStop();}
    @Override protected void onDestroy(){bt.destroy();ui.removeCallbacksAndMessages(null);super.onDestroy();}
    private int dp(int n){return (int)(n*getResources().getDisplayMetrics().density);}
    private TextView text(String s,int size){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setPadding(0,dp(6),0,dp(6));root.addView(t);return t;}
    private Button button(String s,Runnable r){Button b=new Button(this);b.setText(s);b.setMinHeight(dp(48));b.setOnClickListener(v->r.run());root.addView(b,new LinearLayout.LayoutParams(-1,-2));return b;}
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
}
