package io.github.superl3.puckbridge;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** RFC 1928/1929 relay. Caller supplies explicitly network-bound outbound sockets. */
final class SocksRelay implements Closeable {
    interface Dialer {
        InetAddress resolve(String host) throws IOException;
        Socket connect(InetAddress address, int port) throws IOException;
        DatagramSocket udp() throws IOException;
        default Socket connectHost(String host,int port) throws IOException { return connect(resolve(host),port); }
    }
    private final ServerSocket server;
    private final InetAddress local;
    private final Dialer dialer;
    private final byte[] user, password;
    private final Set<Closeable> sockets = new HashSet<>();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor();
    private final Set<UdpSession> udpSessions = ConcurrentHashMap.newKeySet();
    private final Object reaperLock = new Object();
    private ScheduledFuture<?> reapTask;
    private static final long UDP_IDLE = TimeUnit.MINUTES.toNanos(2);
    private final Semaphore permits = new Semaphore(64);
    private volatile boolean closed;
    final AtomicLong tcp = new AtomicLong(), udp = new AtomicLong(), bytes = new AtomicLong(),
            rejected = new AtomicLong(), errors = new AtomicLong();

    SocksRelay(InetAddress local, int port, String user, String password, Dialer dialer) throws IOException {
        this.local = local;
        this.user = user.getBytes(StandardCharsets.UTF_8);
        this.password = password.getBytes(StandardCharsets.UTF_8);
        this.dialer = dialer;
        if (local.isAnyLocalAddress() || this.user.length == 0 || this.password.length == 0)
            throw new IllegalArgumentException("specific address and credentials required");
        server = new ServerSocket();
        try { server.bind(new InetSocketAddress(local, port), 32); }
        catch (IOException e) { server.close(); throw e; }
        pool.execute(this::accept);
    }

    int port() { return server.getLocalPort(); }

    private synchronized <T extends Closeable> T track(T socket) throws IOException {
        if (closed) { socket.close(); throw new IOException("relay stopped"); }
        sockets.add(socket);
        return socket;
    }
    private void release(Closeable socket) {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) {}
        synchronized (this) { sockets.remove(socket); }
    }
    private void accept() {
        while (!closed) {
            Socket client = null;
            try {
                client = track(server.accept());
                if (!permits.tryAcquire()) { rejected.incrementAndGet(); release(client); continue; }
                Socket c = client;
                try { pool.execute(() -> { try { serve(c); }
                    finally { release(c); permits.release(); } }); }
                catch (RejectedExecutionException e) { permits.release(); release(c); }
            } catch (IOException e) { release(client); if (!closed) errors.incrementAndGet(); break; }
        }
    }

    private static byte[] read(DataInputStream in, int n) throws IOException {
        byte[] b = new byte[n]; in.readFully(b); return b;
    }
    private static final class Target {
        final String host; final int port;
        Target(String host, int port) { this.host = host; this.port = port; }
    }
    private static Target target(DataInputStream in) throws IOException {
        int type = in.readUnsignedByte();
        String host;
        if (type == 1 || type == 4)
            host = InetAddress.getByAddress(read(in, type == 1 ? 4 : 16)).getHostAddress();
        else if (type == 3) {
            int n = in.readUnsignedByte();
            if (n == 0) throw new IOException("empty domain");
            host = new String(read(in, n), StandardCharsets.US_ASCII);
        } else throw new IOException("unsupported address");
        return new Target(host, in.readUnsignedShort());
    }

    private boolean authenticate(DataInputStream in, DataOutputStream out) throws IOException {
        if (in.readUnsignedByte() != 5) return false;
        byte[] methods = read(in, in.readUnsignedByte());
        boolean offered = false;
        for (byte b : methods) if (b == 2) offered = true;
        out.write(new byte[]{5, (byte)(offered ? 2 : 255)}); out.flush();
        if (!offered || in.readUnsignedByte() != 1) return false;
        byte[] u = read(in, in.readUnsignedByte());
        byte[] p = read(in, in.readUnsignedByte());
        boolean ok = MessageDigest.isEqual(user, u) & MessageDigest.isEqual(password, p);
        out.write(new byte[]{1, (byte)(ok ? 0 : 1)}); out.flush();
        return ok;
    }

    private static void address(DataOutputStream out, InetAddress ip, int port) throws IOException {
        byte[] raw = ip.getAddress();
        out.writeByte(raw.length == 4 ? 1 : 4); out.write(raw); out.writeShort(port);
    }
    private static void reply(DataOutputStream out, int code, InetAddress ip, int port) throws IOException {
        out.write(new byte[]{5, (byte)code, 0}); address(out, ip, port); out.flush();
    }

    private void serve(Socket client) {
        try {
            client.setSoTimeout(10000);
            client.setTcpNoDelay(true);
            client.setKeepAlive(true);
            DataInputStream in = new DataInputStream(client.getInputStream());
            DataOutputStream out = new DataOutputStream(client.getOutputStream());
            if (!authenticate(in, out)) { rejected.incrementAndGet(); return; }
            if (in.readUnsignedByte() != 5) return;
            int cmd = in.readUnsignedByte();
            if (in.readUnsignedByte() != 0) return;
            Target t;
            try { t = target(in); }
            catch (IOException e) { reply(out, 8, local, 0); return; }
            if (cmd == 1) connect(client, out, t);
            else if (cmd == 3) associate(client, in, out);
            else if (cmd == 0xf0) reply(out, 0, local, 0); // Authenticated local health check, no cellular I/O.
            else reply(out, 7, local, 0);
        } catch (IOException | RejectedExecutionException e) { if (!closed) errors.incrementAndGet(); }
    }
    private void connect(Socket client, DataOutputStream out, Target t) throws IOException {
        Socket upstream;
        try {
            if (t.port == 0) throw new IOException("invalid port");
            upstream = track(dialer.connectHost(t.host,t.port));
        } catch (IOException e) { reply(out, 4, local, 0); errors.incrementAndGet(); return; }
        try {
            // A quiet direction is not an idle TCP connection. Let the client engine manage idle timeouts.
            client.setSoTimeout(0);
            upstream.setSoTimeout(0);
            upstream.setTcpNoDelay(true);
            upstream.setKeepAlive(true);
            reply(out, 0, upstream.getLocalAddress(), upstream.getLocalPort());
            tcp.incrementAndGet();
            Future<?> downstream = pool.submit(() -> pipe(upstream, client));
            try {
                pipe(client, upstream);
                downstream.get(300, TimeUnit.SECONDS);
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
              catch (ExecutionException | TimeoutException ignored) {}
        } finally { release(upstream); }
    }
    private void pipe(Socket from, Socket to) {
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            byte[] b = new byte[32768];
            int n;
            while ((n = in.read(b)) != -1) {
                out.write(b, 0, n); bytes.addAndGet(n);
            }
            to.shutdownOutput();
        } catch (IOException e) {
            // A failed direction must also unblock the other worker.
            release(from); release(to);
        }
    }

    private void associate(Socket client, DataInputStream control, DataOutputStream out) throws IOException {
        DatagramSocket lan = null, upstream = null;
        try {
            lan = track(new DatagramSocket(new InetSocketAddress(local, 0)));
            upstream = track(dialer.udp());
            lan.setReceiveBufferSize(256 * 1024);
            upstream.setReceiveBufferSize(256 * 1024);
            lan.setSoTimeout(0);
            upstream.setSoTimeout(0);
            client.setSoTimeout(0);
            reply(out, 0, local, lan.getLocalPort());
            udp.incrementAndGet();
            DatagramSocket l = lan, u = upstream;
            UdpSession session = new UdpSession(client, l, u);
            registerUdp(session);
            try {
                pool.execute(session::receiveRemote);
                pool.execute(session::receiveLocal);
                // RFC 1928: the association is valid only while the TCP control connection lives.
                control.read();
            } finally { session.stop(); }
        } finally { release(lan); release(upstream); }
    }

    private void registerUdp(UdpSession s) throws IOException {
        synchronized (reaperLock) {
            if (closed) throw new IOException("relay stopped");
            udpSessions.add(s);
            if (reapTask == null) reapTask = reaper.scheduleWithFixedDelay(() -> {
                long now = System.nanoTime();
                for (UdpSession session : udpSessions) {
                    if (now - session.last > UDP_IDLE) session.stop();
                }
            }, 30, 30, TimeUnit.SECONDS);
        }
    }
    private void unregisterUdp(UdpSession s) {
        synchronized (reaperLock) {
            udpSessions.remove(s);
            if (udpSessions.isEmpty() && reapTask != null) {
                reapTask.cancel(false); reapTask = null;
            }
        }
    }

    private final class UdpSession {
        final Socket control;
        final DatagramSocket lan, remote;
        final Map<InetSocketAddress, Long> allowed = new ConcurrentHashMap<>();
        volatile InetSocketAddress peer;
        volatile long last = System.nanoTime();
        UdpSession(Socket control, DatagramSocket lan, DatagramSocket remote) {
            this.control = control; this.lan = lan; this.remote = remote;
        }
        boolean live() { return !closed && !control.isClosed() && !lan.isClosed() && !remote.isClosed(); }
        void stop() { release(control); release(lan); release(remote); unregisterUdp(this); }
        void receiveLocal() {
            byte[] buffer = new byte[65507];
            DatagramPacket incoming = new DatagramPacket(buffer, buffer.length);
            DatagramPacket outgoing = new DatagramPacket(buffer, 0);
            byte[] cachedHeader = null;
            InetSocketAddress cachedDst = null;
            long cacheUntil = 0, nextPrune = 0;
            try {
                while (live()) {
                    incoming.setLength(buffer.length);
                    lan.receive(incoming);
                    if (!incoming.getAddress().equals(control.getInetAddress())) continue;
                    InetSocketAddress src = (InetSocketAddress) incoming.getSocketAddress();
                    if (peer != null && !peer.equals(src)) continue;
                    int length = incoming.getLength(), header = udpHeaderLength(buffer, length);
                    if (header < 0) continue;
                    try {
                        long now = System.nanoTime();
                        InetSocketAddress dst;
                        if (cachedHeader != null && cachedHeader.length == header && now < cacheUntil
                                && sameHeader(cachedHeader, buffer, header)) {
                            dst = cachedDst;
                        } else {
                            DataInputStream in = new DataInputStream(new ByteArrayInputStream(buffer, 3, header - 3));
                            Target t = target(in);
                            if (t.port == 0) continue;
                            dst = new InetSocketAddress(dialer.resolve(t.host), t.port);
                            cachedHeader = Arrays.copyOf(buffer, header);
                            cachedDst = dst;
                            cacheUntil = now + TimeUnit.SECONDS.toNanos(60);
                        }
                        if (now >= nextPrune) {
                            allowed.entrySet().removeIf(e -> now - e.getValue() > UDP_IDLE);
                            nextPrune = now + TimeUnit.SECONDS.toNanos(15);
                        }
                        if (allowed.size() >= 256 && !allowed.containsKey(dst)) continue;
                        peer = src; last = now;
                        allowed.put(dst, now);
                        outgoing.setData(buffer, header, length - header);
                        outgoing.setSocketAddress(dst);
                        remote.send(outgoing);
                        bytes.addAndGet(length - header);
                    } catch (IOException | IllegalArgumentException ignored) { if (!closed) errors.incrementAndGet(); }
                }
            } catch (IOException ignored) {} finally { stop(); }
        }
        void receiveRemote() {
            // Reserve the largest SOCKS5 header in front of the receive buffer.
            byte[] buffer = new byte[65507 + 22];
            DatagramPacket incoming = new DatagramPacket(buffer, 22, 65507);
            DatagramPacket outgoing = new DatagramPacket(buffer, 0);
            try {
                while (live()) {
                    incoming.setData(buffer, 22, 65507);
                    remote.receive(incoming);
                    Long sent = allowed.get(incoming.getSocketAddress());
                    InetSocketAddress dst = peer;
                    if (dst == null || sent == null || System.nanoTime() - sent > UDP_IDLE) continue;
                    byte[] ip = incoming.getAddress().getAddress();
                    int header = 6 + ip.length, offset = 22 - header;
                    int length = incoming.getLength();
                    if (header + length > 65507) continue;
                    buffer[offset] = buffer[offset+1] = buffer[offset+2] = 0;
                    buffer[offset+3] = (byte)(ip.length == 4 ? 1 : 4);
                    System.arraycopy(ip, 0, buffer, offset+4, ip.length);
                    int port = incoming.getPort();
                    buffer[20] = (byte)(port >>> 8); buffer[21] = (byte)port;
                    outgoing.setData(buffer, offset, header+length);
                    outgoing.setSocketAddress(dst);
                    lan.send(outgoing);
                    last = System.nanoTime(); bytes.addAndGet(length);
                }
            } catch (IOException ignored) {} finally { stop(); }
        }
    }
    static boolean sameHeader(byte[] cached,byte[] packet,int length) {
        if(cached.length!=length||packet.length<length)return false;
        for(int i=0;i<length;i++)if(cached[i]!=packet[i])return false;
        return true;
    }
    static int udpHeaderLength(byte[] b, int length) {
        if (length < 4 || length > b.length || b[0] != 0 || b[1] != 0 || b[2] != 0) return -1;
        int type = b[3] & 255, n;
        if (type == 1) n = 10;
        else if (type == 4) n = 22;
        else if (type == 3 && length >= 5 && b[4] != 0) n = 7 + (b[4] & 255);
        else return -1;
        return length >= n ? n : -1;
    }

    static boolean publicDestination(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) return false;
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int x = b[0]&255, y = b[1]&255;
            return x != 0 && x != 127 && x < 224 && !(x == 100 && y >= 64 && y <= 127)
                && !(x == 169 && y == 254) && !(x == 198 && (y == 18 || y == 19))
                && !(x == 192 && y == 0) && !(x == 198 && y == 51 && (b[2]&255) == 100)
                && !(x == 203 && y == 0 && (b[2]&255) == 113);
        }
        // Global unicast and the well-known NAT64 prefix, only for permitted IPv4.
        if ((b[0] & 0xe0) == 0x20) {
            return !(b[0] == 0x20 && b[1] == 0x01 && b[2] == 0x0d && b[3] == (byte)0xb8)
                && !(b[0] == 0x20 && b[1] == 0x02); // reject 6to4
        }
        if (b[0] == 0 && b[1] == 0x64 && b[2] == (byte)0xff && b[3] == (byte)0x9b) {
            for (int i = 4; i < 12; i++) if (b[i] != 0) return false;
            try { return publicDestination(InetAddress.getByAddress(Arrays.copyOfRange(b, 12, 16))); }
            catch (UnknownHostException e) { return false; }
        }
        return false;
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        try { server.close(); } catch (IOException ignored) {}
        for (Closeable c : sockets) try { c.close(); } catch (IOException ignored) {}
        sockets.clear(); pool.shutdownNow(); reaper.shutdownNow();
    }
}
