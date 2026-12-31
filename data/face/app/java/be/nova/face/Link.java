package be.nova.face;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A small WebSocket server for the laptop. README.md describes the messages. No Android in here.
 * Only through Tailscale, which encrypts, or through the USB cable (adb forward), and only with the token that pairing gave.
 */
final class Link {
    interface Owner {
        String token();                 // "" = nothing paired
        void paired(String token);
        void message(String json);      // from any thread
        void sound(byte[] pcm);         // the voice, from the same thread and in the same order as the messages
        void stays(boolean here);       // a laptop that stays connected came or went
        void films(boolean on);         // the laptop uses this phone as webcam, or stopped
    }
    static final int PORT = 18771, MAX = 65536, CLIENTS = 6;
    private final Owner owner;
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService out = Executors.newSingleThreadScheduledExecutor(), film = Executors.newSingleThreadScheduledExecutor();   // apart: a slow webcam connection must not hold up Nova
    private ServerSocket server;
    private String code = ""; private long codeUntil; private int tries;

    Link(Owner owner) { this.owner = owner; }

    int start(int port) throws IOException {
        server = new ServerSocket(port); new Thread(this::accept, "link").start();
        out.scheduleWithFixedDelay(() -> { for (Client c : clients) if (!c.films) c.write(9, new byte[0]); }, 10, 10, TimeUnit.SECONDS);
        film.scheduleWithFixedDelay(() -> { for (Client c : clients) if (c.films) c.write(9, new byte[0]); }, 10, 10, TimeUnit.SECONDS);
        return server.getLocalPort();
    }
    void stop() { try { if (server != null) server.close(); } catch (IOException e) { /* already closed */ } for (Client c : clients) c.close(); out.shutdownNow(); film.shutdownNow(); }

    /** False when no laptop is there to hear it. */
    boolean send(String json) {
        boolean any = false; for (Client c : clients) any |= !c.films; if (!any) return false;
        out.execute(() -> { for (Client c : clients) if (!c.films) c.write(1, json.getBytes(StandardCharsets.UTF_8)); }); return true;
    }

    private final AtomicInteger waiting = new AtomicInteger(), behind = new AtomicInteger();
    /** A picture or sound for the laptop that stays connected, or film (it starts with 3) for the webcam. most: when more than this still wait it is dropped, so that nothing runs behind. False: dropped. */
    boolean send(byte[] data, int most) {
        boolean f = data[0] == 3; AtomicInteger w = f ? behind : waiting; if (w.get() > most) return false;
        w.incrementAndGet();
        try { (f ? film : out).execute(() -> { w.decrementAndGet(); for (Client c : clients) if (f ? c.films : c.stays) c.write(2, data); }); return true; } catch (RejectedExecutionException e) { w.decrementAndGet(); return false; }
    }

    /** A new code, for five minutes and five attempts. Pairing again shuts the old laptop out. */
    synchronized String pair() { code = String.format(Locale.ROOT, "%06d", new SecureRandom().nextInt(1000000)); codeUntil = System.nanoTime() + 300_000_000_000L; tries = 0; return code; }
    synchronized void unpair() { code = ""; }
    private synchronized String redeem(String given) {
        if (code.isEmpty() || System.nanoTime() > codeUntil || ++tries > 5 || !same(code, given)) return null;
        code = ""; byte[] b = new byte[32]; new SecureRandom().nextBytes(b); String t = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        owner.paired(t); for (Client c : clients) if (c.open) c.close(); return t;   // not the one that is pairing now
    }
    private static boolean same(String a, String b) { return b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8)); }

    static boolean allowed(InetAddress a) {
        byte[] b = a.getAddress(); return a.isLoopbackAddress() || b.length == 4 && (b[0] & 255) == 100 && (b[1] & 0xC0) == 64;   // 100.64.0.0/10
    }

    private void accept() {
        while (!server.isClosed()) try {
            Socket s = server.accept();
            if (!allowed(s.getInetAddress()) || !allowed(s.getLocalAddress()) || clients.size() >= CLIENTS) { s.close(); continue; }
            Client c = new Client(s); clients.add(c); new Thread(c, "laptop").start();
        } catch (IOException e) { if (!server.isClosed()) try { Thread.sleep(200); } catch (InterruptedException x) { return; } }
    }

    private final class Client implements Runnable {
        final Socket socket; volatile boolean stays, films; volatile boolean open;
        Client(Socket s) { socket = s; }
        void close() { try { socket.close(); } catch (IOException e) { /* already closed */ } }

        synchronized void write(int kind, byte[] data) {
            if (!open) return;
            try {
                int n = data.length; byte[] head = n < 126 ? new byte[]{(byte) (0x80 | kind), (byte) n} : n < 65536 ? new byte[]{(byte) (0x80 | kind), 126, (byte) (n >> 8), (byte) n} : new byte[]{(byte) (0x80 | kind), 127, 0, 0, 0, 0, (byte) (n >> 24), (byte) (n >> 16), (byte) (n >> 8), (byte) n};
                OutputStream o = socket.getOutputStream(); byte[] all = new byte[head.length + data.length];
                System.arraycopy(head, 0, all, 0, head.length); System.arraycopy(data, 0, all, head.length, data.length); o.write(all);
            } catch (IOException e) { close(); }
        }

        @Override public void run() {
            try {
                socket.setTcpNoDelay(true); socket.setSoTimeout(5000);
                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                if (!hello(in)) return;
                socket.setSoTimeout(30000);   // the laptop answers a ping every 10 s
                read(in);
            } catch (Exception e) { /* gone, or not a laptop: the connection ends */ }
            finally {
                close(); clients.remove(this);
                if (stays) { boolean other = false; for (Client c : clients) other |= c.stays; if (!other) owner.stays(false); }
                if (films) { boolean other = false; for (Client c : clients) other |= c.films; if (!other) owner.films(false); }
            }
        }

        private boolean hello(DataInputStream in) throws Exception {
            StringBuilder b = new StringBuilder(); long end = System.nanoTime() + 5_000_000_000L;
            while (b.length() < 4 || !b.substring(b.length() - 4).equals("\r\n\r\n")) { if (b.length() > 4096 || System.nanoTime() > end) return false; int k = in.read(); if (k < 0) return false; b.append((char) k); }
            String[] lines = b.toString().split("\r\n"); Map<String, String> h = new HashMap<>();
            for (int i = 1; i < lines.length; i++) { int k = lines[i].indexOf(':'); if (k > 0) h.put(lines[i].substring(0, k).trim().toLowerCase(Locale.ROOT), lines[i].substring(k + 1).trim()); }
            OutputStream o = socket.getOutputStream();
            if (lines[0].startsWith("GET /pair ")) {
                String t = redeem(h.get("x-code"));
                o.write((t == null ? "HTTP/1.1 403 No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n" : "HTTP/1.1 200 OK\r\nContent-Length: " + t.length() + "\r\nConnection: close\r\n\r\n" + t).getBytes(StandardCharsets.US_ASCII)); return false;
            }
            String t = owner.token(), key = h.get("sec-websocket-key");
            if (t.isEmpty() || key == null || !same(t, h.get("x-token"))) { o.write("HTTP/1.1 403 No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII)); return false; }
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            synchronized (this) { o.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII)); open = true; }
            stays = "1".equals(h.get("x-stay")); if (stays) owner.stays(true);
            films = "1".equals(h.get("x-film")); if (films) { socket.setSendBufferSize(131072); owner.films(true); } return true;   // a small buffer: what waits in it is delay
        }

        /** ponytail: a message must fit in one frame. */
        private void read(DataInputStream in) throws IOException {
            while (true) {
                int a = in.readUnsignedByte(), b = in.readUnsignedByte(), kind = a & 15; long n = b & 127;
                if (n == 126) n = in.readUnsignedShort(); else if (n == 127) n = in.readLong();
                if ((a & 0xF0) != 0x80 || (b & 128) == 0 || n < 0 || n > MAX) throw new EOFException("not a frame this server knows");
                byte[] mask = new byte[4], data = new byte[(int) n]; in.readFully(mask); in.readFully(data);
                for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
                if (kind == 8) return;
                if (kind == 9) write(10, data);
                if (kind == 2 && stays) owner.sound(data);
                if (kind == 1) owner.message(new String(data, StandardCharsets.UTF_8));
            }
        }
    }
}
