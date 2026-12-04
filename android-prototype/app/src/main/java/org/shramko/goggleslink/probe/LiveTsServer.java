package org.shramko.goggleslink.probe;

import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Local HTTP source pulled by the goggles after UPnP Play. */
final class LiveTsServer implements AutoCloseable {
    private static final String TAG = "GogglesProbe";
    private static final long WRITE_TIMEOUT_MS = 1500;
    private final ServerSocket listener;
    private final LiveFrameQueue queue = new LiveFrameQueue();
    private final Runnable requestKeyframe;
    private final long writeTimeoutNs;
    private final Thread worker;
    private final Thread watchdog;
    private final Object metrics = new Object();
    private final AtomicBoolean requestingKeyframe = new AtomicBoolean();
    private volatile boolean running = true;
    private volatile boolean reading;
    private volatile ClientSession client;
    private long rateStartedNs = System.nanoTime();
    private long rateFrames;
    private long lastSentNs;
    private double sentFps;
    private long writeTimeouts;
    final URL mediaUrl;

    private static final class ClientSession {
        final Socket socket;
        volatile boolean writing;
        volatile long writeStartedNs;
        volatile boolean timedOut;
        ClientSession(Socket socket) { this.socket = socket; }
    }

    LiveTsServer(InetAddress goggles, Runnable requestKeyframe) throws Exception {
        this(goggles, requestKeyframe, WRITE_TIMEOUT_MS);
    }

    LiveTsServer(InetAddress goggles, Runnable requestKeyframe, long writeTimeoutMs) throws Exception {
        if (requestKeyframe == null || writeTimeoutMs <= 0) throw new IllegalArgumentException();
        this.requestKeyframe = requestKeyframe;
        this.writeTimeoutNs = Math.multiplyExact(writeTimeoutMs, 1_000_000L);
        InetAddress local;
        try (DatagramSocket route = new DatagramSocket()) {
            route.connect(goggles, 9);
            local = route.getLocalAddress();
        }
        listener = new ServerSocket(0, 5, local);
        mediaUrl = new URL("http", local.getHostAddress(), listener.getLocalPort(), "/live.ts");
        worker = new Thread(this::serve, "GogglesLiveHttp-" + listener.getLocalPort());
        watchdog = new Thread(this::watch, "GogglesLiveWatch-" + listener.getLocalPort());
        worker.start();
        watchdog.start();
        Log.i(TAG, "Live HTTP gestart op " + mediaUrl);
    }

    void publish(byte[] packets, boolean keyframe) {
        if (!running || !reading) return;
        queue.offer(packets, keyframe);
        requestKeyframeIfNeeded();
    }

    boolean isReading() { return reading; }

    String diagnostics() {
        LiveFrameQueue.Snapshot snapshot = queue.snapshot();
        double fps;
        long stalled;
        boolean previouslySent;
        synchronized (metrics) {
            fps = System.nanoTime() - lastSentNs > 2_000_000_000L ? 0 : sentFps;
            stalled = writeTimeouts;
            previouslySent = lastSentNs != 0;
        }
        String connection = reading
                ? (snapshot.waitingForKeyframe ? " · wacht op sleutelbeeld" : "")
                : (previouslySent || stalled > 0
                        ? "\nGeen videoverbinding. Start schermdeling opnieuw als het beeld niet terugkomt."
                        : "\nWacht op videovraag van de Goggles.");
        return String.format(Locale.forLanguageTag("nl"),
                "Telefoonwachtrij: %d blokken, oudste %d ms · uitvoer %.1f fps"
                + " · overgeslagen %d · herstelpogingen %d · schrijfblokkades %d%s"
                + "\nTotale beeldvertraging in de bril: niet gemeten.",
                snapshot.queuedFrames, snapshot.oldestAgeMs, fps,
                snapshot.droppedFrames, snapshot.recoveries, stalled,
                connection);
    }

    private void requestKeyframeIfNeeded() {
        if (!running || !requestingKeyframe.compareAndSet(false, true)) return;
        try {
            if (queue.keyframeRequestDue()) requestKeyframe.run();
        } catch (RuntimeException e) {
            Log.w(TAG, "Sleutelbeeld aanvragen: " + e.getMessage());
        } finally {
            requestingKeyframe.set(false);
        }
    }

    private void serve() {
        while (running) {
            ClientSession session = null;
            try {
                session = new ClientSession(listener.accept());
                client = session;
                if (!running) break;
                session.socket.setSoTimeout(5000);
                session.socket.setSendBufferSize(64 * 1024);
                session.socket.setTcpNoDelay(true);
                serveOne(session);
            } catch (Exception e) {
                if (running) Log.w(TAG, "HTTP-verbinding: " + e.getMessage());
            } finally {
                reading = false;
                queue.endSession();
                if (session != null) closeSocket(session.socket);
                if (client == session) client = null;
            }
        }
    }

    private void serveOne(ClientSession session) throws Exception {
        InputStream input = session.socket.getInputStream();
        String first = readLine(input, 4096);
        if (first == null) return;
        int total = first.length();
        boolean end = false;
        for (int lines = 0; lines < 100; lines++) {
            String line = readLine(input, 4096);
            if (line == null) return;
            total += line.length();
            if (total > 16384) return;
            if (line.isEmpty()) { end = true; break; }
        }
        if (!end) return;
        if (!(first.startsWith("GET /live.ts ") || first.startsWith("HEAD /live.ts "))) {
            write(session, "HTTP/1.0 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            return;
        }
        String headers = "HTTP/1.0 200 OK\r\nServer: GogglesLink/0.1 UPnP/1.0\r\n"
                + "Content-Type: video/mp2t\r\ntransferMode.dlna.org: Streaming\r\n"
                + "contentFeatures.dlna.org: DLNA.ORG_OP=00;DLNA.ORG_CI=1;"
                + "DLNA.ORG_FLAGS=01100000000000000000000000000000\r\n"
                + "Accept-Ranges: none\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        write(session, headers.getBytes(StandardCharsets.US_ASCII));
        if (first.startsWith("HEAD")) return;
        Log.i(TAG, "Goggles halen live video op via WiFi");
        queue.beginSession();
        synchronized (metrics) {
            rateStartedNs = System.nanoTime();
            rateFrames = 0;
            sentFps = 0;
            lastSentNs = 0;
        }
        reading = true;
        requestKeyframeIfNeeded();
        while (running && !session.timedOut) {
            LiveFrameQueue.Frame frame = queue.poll(100);
            requestKeyframeIfNeeded();
            if (frame == null) continue;
            write(session, frame.data);
            long now = System.nanoTime();
            synchronized (metrics) {
                rateFrames++;
                lastSentNs = now;
                long elapsed = now - rateStartedNs;
                if (elapsed >= 1_000_000_000L) {
                    sentFps = rateFrames * 1_000_000_000.0 / elapsed;
                    rateFrames = 0;
                    rateStartedNs = now;
                }
            }
        }
    }

    private static String readLine(InputStream input, int limit) throws IOException {
        StringBuilder text = new StringBuilder();
        int value;
        while ((value = input.read()) != -1) {
            if (value == '\n') {
                int length = text.length();
                if (length > 0 && text.charAt(length - 1) == '\r') text.setLength(length - 1);
                return text.toString();
            }
            if (text.length() >= limit) throw new IOException("HTTP-kop te lang");
            text.append((char) value);
        }
        return null;
    }

    private void write(ClientSession session, byte[] data) throws IOException {
        session.writeStartedNs = System.nanoTime();
        session.writing = true;
        try {
            OutputStream out = session.socket.getOutputStream();
            out.write(data);
            out.flush();
            if (session.timedOut) throw new IOException("Videoverbinding bleef te lang geblokkeerd");
        } finally {
            session.writing = false;
        }
    }

    private void watch() {
        while (running) {
            ClientSession session = client;
            if (session != null && session.writing && !session.timedOut
                    && System.nanoTime() - session.writeStartedNs >= writeTimeoutNs) {
                session.timedOut = true;
                synchronized (metrics) { writeTimeouts++; }
                Log.w(TAG, "Videoclient leest te langzaam; verbinding gesloten, wacht op opnieuw verbinden");
                closeSocket(session.socket);
            }
            try { Thread.sleep(50); }
            catch (InterruptedException e) { if (!running) return; }
        }
    }

    private static void closeSocket(Socket socket) {
        try { socket.close(); } catch (IOException ignored) { }
    }

    @Override public void close() {
        running = false;
        reading = false;
        queue.endSession();
        try { listener.close(); } catch (IOException ignored) { }
        ClientSession session = client;
        if (session != null) closeSocket(session.socket);
        worker.interrupt();
        watchdog.interrupt();
        join(worker);
        join(watchdog);
    }

    private static void join(Thread thread) {
        if (thread == Thread.currentThread()) return;
        try { thread.join(500); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
