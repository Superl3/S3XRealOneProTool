/* Android JNI adapter for pinned MIT-licensed hev-socks5-tunnel.
 * Compiled instead of upstream asynchronous JNI; the VPN runs in its own process.
 * No config/credentials written to disk. */
#include <jni.h>
#include <string.h>
#include "hev-main.h"
JNIEXPORT jint JNICALL Java_io_github_superl3_puckbridge_NativeTunnel_run(JNIEnv *env,jclass cls,jstring config,jint fd) {
    const char *s=(*env)->GetStringUTFChars(env,config,0);
    if(!s) return -1;
    int result=hev_socks5_tunnel_main_from_str((const unsigned char*)s,(unsigned int)strlen(s),fd);
    (*env)->ReleaseStringUTFChars(env,config,s);
    return result;
}
JNIEXPORT jlongArray JNICALL Java_io_github_superl3_puckbridge_NativeTunnel_stats(JNIEnv *env,jclass cls) {
    size_t txp=0,txb=0,rxp=0,rxb=0;
    hev_socks5_tunnel_stats(&txp,&txb,&rxp,&rxb);
    jlong values[4]={txp,txb,rxp,rxb};
    jlongArray result=(*env)->NewLongArray(env,4);
    if(result) (*env)->SetLongArrayRegion(env,result,0,4,values);
    return result;
}
