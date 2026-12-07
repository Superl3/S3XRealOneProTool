package io.github.superl3.puckbridge;
final class NativeTunnel {
    static { System.loadLibrary("hev-socks5-tunnel"); }
    static native int run(String config,int fd);
    static native long[] stats();
}
