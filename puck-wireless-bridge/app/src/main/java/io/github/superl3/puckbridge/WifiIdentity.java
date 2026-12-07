package io.github.superl3.puckbridge;

import android.content.Context;
import android.net.*;
import android.net.wifi.*;
import java.net.InetAddress;

/** Exact SSID match, never authenticate to an unrelated network with a coincidentally similar IP. */
final class WifiIdentity {
    static boolean sameSsid(String expected,String actual){
        return actual!=null && (expected.equals(actual)||("\""+expected+"\"").equals(actual));
    }
    static boolean redacted(String ssid){return ssid==null||ssid.isEmpty()||"<unknown ssid>".equalsIgnoreCase(ssid);}
    static boolean eligibleTransport(boolean wifi,boolean vpn){return wifi&&!vpn;}
    @SuppressWarnings("deprecation")
    static boolean matches(Context ctx,Network network,NetworkCapabilities caps,String ssid){
        if(caps==null||!eligibleTransport(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)))return false;
        if(caps.getTransportInfo() instanceof WifiInfo){
            String reported=((WifiInfo)caps.getTransportInfo()).getSSID();
            if(!redacted(reported))return sameSsid(ssid,reported);
        }
        // Old or OEM-redacted callback: only use the primary WifiInfo if its IPv4 address
        // also belongs to the candidate Network. Do not guess based solely on subnet/gateway.
        try{
            WifiManager manager=ctx.getApplicationContext().getSystemService(WifiManager.class);
            WifiInfo info=manager==null?null:manager.getConnectionInfo();
            if(info==null||!sameSsid(ssid,info.getSSID())||info.getIpAddress()==0)return false;
            int ip=info.getIpAddress();
            ConnectivityManager cm=ctx.getSystemService(ConnectivityManager.class);
            LinkProperties lp=cm.getLinkProperties(network);
            if(lp==null)return false;
            for(LinkAddress a:lp.getLinkAddresses()){
                byte[] raw=a.getAddress().getAddress();
                if(raw.length==4 && (raw[0]&255)==(ip&255) && (raw[1]&255)==((ip>>>8)&255)
                    && (raw[2]&255)==((ip>>>16)&255) && (raw[3]&255)==((ip>>>24)&255))return true;
            }
        }catch(RuntimeException ignored){}
        return false;
    }
    static boolean joined(Context ctx,String ssid){
        ConnectivityManager cm=ctx.getSystemService(ConnectivityManager.class);
        for(Network n:cm.getAllNetworks())if(matches(ctx,n,cm.getNetworkCapabilities(n),ssid))return true;
        return false;
    }
}
