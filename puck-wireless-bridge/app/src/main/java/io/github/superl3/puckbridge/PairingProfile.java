package io.github.superl3.puckbridge;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** A shared profile is a secret; never advertise it over discovery or log it. */
final class PairingProfile {
    final String ssid, pass, token, host;
    PairingProfile(String ssid, String pass, String token, String host) {
        if (!ssid.matches("DIRECT-PB-Puck-(?:[0-9a-f]{4}|[0-9a-f]{8})") || !pass.matches("(?:[0-9]{10}|[0-9a-f]{32})")
                || !token.matches("[0-9a-f]{48}") || !privateIpv4(host))
            throw new IllegalArgumentException("Invalid bridge profile");
        this.ssid=ssid; this.pass=pass; this.token=token; this.host=host;
    }
    static boolean privateIpv4(String ip) {
        if (ip == null || !ip.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        String[] p=ip.split("\\.");
        int a=Integer.parseInt(p[0]), b=Integer.parseInt(p[1]);
        for(String s:p) if(Integer.parseInt(s)>255) return false;
        return a==10 || (a==192 && b==168) || (a==172 && b>=16 && b<=31);
    }
    PairingProfile withHost(String ip) { return new PairingProfile(ssid,pass,token,ip); }
    boolean legacy() { return pass.length()==32; }
    String code() { return (legacy()?"PB1:":"PB2:")+ssid+":"+pass+":"+token+":"+host; }
    static PairingProfile parse(String code) {
        if (code==null || code.length()>160) throw new IllegalArgumentException("Invalid pairing code");
        String[] p=code.trim().split(":",-1);
        if(p.length!=5 || !(p[0].equals("PB1")||p[0].equals("PB2"))) throw new IllegalArgumentException("Invalid pairing code");
        PairingProfile profile=new PairingProfile(p[1],p[2],p[3],p[4]);
        if(profile.legacy()!=p[0].equals("PB1"))throw new IllegalArgumentException("Profile version mismatch");
        return profile;
    }
    private static String random(int n) {
        byte[] bytes=new byte[n]; new SecureRandom().nextBytes(bytes);
        StringBuilder s=new StringBuilder();
        for(byte b:bytes) s.append(String.format(Locale.ROOT,"%02x",b&255));
        return s.toString();
    }
    static PairingProfile fresh() {
        SecureRandom rng=new SecureRandom();StringBuilder digits=new StringBuilder();
        for(int i=0;i<10;i++)digits.append(rng.nextInt(10));
        return new PairingProfile("DIRECT-PB-Puck-"+random(2),digits.toString(),random(24),"192.168.49.1");
    }
    private static SecretKey key() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
        if(ks.containsAlias("puckbridge-pair-v1")) return (SecretKey)ks.getKey("puckbridge-pair-v1",null);
        KeyGenerator gen=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder("puckbridge-pair-v1",KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }
    static void save(Context ctx,String role,PairingProfile p) throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE,key());
        c.updateAAD(role.getBytes(StandardCharsets.UTF_8));
        byte[] encrypted=c.doFinal(p.code().getBytes(StandardCharsets.UTF_8));
        String data=Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(encrypted,Base64.NO_WRAP);
        if(!ctx.getSharedPreferences("pairings",0).edit().putString(role,data).commit()) throw new IllegalStateException("Save failed");
    }
    static PairingProfile load(Context ctx,String role) throws Exception {
        String data=ctx.getSharedPreferences("pairings",0).getString(role,null);
        if(data==null) return null;
        String[] p=data.split(":",-1);
        if(p.length!=2) throw new IllegalStateException("Invalid stored pairing");
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(p[0],Base64.NO_WRAP)));
        c.updateAAD(role.getBytes(StandardCharsets.UTF_8));
        return parse(new String(c.doFinal(Base64.decode(p[1],Base64.NO_WRAP)),StandardCharsets.UTF_8));
    }
    static void forget(Context ctx,String role) { ctx.getSharedPreferences("pairings",0).edit().remove(role).apply(); }
}
