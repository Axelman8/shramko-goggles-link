package org.shramko.goggleslink.probe;

import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Local HTTP source pulled by the goggles after UPnP Play. */
final class LiveTsServer implements AutoCloseable {
    private static final String TAG = "GogglesProbe";
    private final ServerSocket listener;
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(60);
    private final Runnable requestKeyframe;
    private final Thread worker;
    private volatile boolean running = true;
    private volatile boolean reading;
    private volatile Socket client;
    final URL mediaUrl;

    LiveTsServer(InetAddress goggles, Runnable requestKeyframe) throws Exception {
        this.requestKeyframe = requestKeyframe;
        InetAddress local;
        try (DatagramSocket route = new DatagramSocket()) {
            route.connect(goggles, 9);
            local = route.getLocalAddress();
        }
        listener = new ServerSocket(0, 5, local);
        mediaUrl = new URL("http", local.getHostAddress(), listener.getLocalPort(), "/live.ts");
        worker = new Thread(this::serve, "GogglesLiveHttp");
        worker.start();
        Log.i(TAG, "Live HTTP gestart op " + mediaUrl);
    }

    void publish(byte[] packets) {
        if (!reading) return;
        if (!queue.offer(packets)) {
            queue.clear();
            requestKeyframe.run();
            Log.w(TAG, "WiFi-uitvoer liep achter; nieuw sleutelbeeld gevraagd");
        }
    }

    boolean isReading() { return reading; }

    private void serve() {
        while (running) {
            try {
                Socket socket = listener.accept();
                client = socket;
                socket.setSoTimeout(10000);
                serveOne(socket);
            } catch (Exception e) {
                if (running) Log.w(TAG, "HTTP-verbinding: " + e.getMessage());
            } finally {
                reading = false;
                queue.clear();
                try { if (client != null) client.close(); } catch (Exception ignored) {}
                client = null;
            }
        }
    }

    private void serveOne(Socket socket) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        String first = reader.readLine();
        if (first == null || first.length() > 4096) return;
        int lines = 0;
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty() && lines++ < 100) { /* headers */ }
        OutputStream out = socket.getOutputStream();
        if (!(first.startsWith("GET /live.ts ") || first.startsWith("HEAD /live.ts "))) {
            out.write("HTTP/1.0 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            return;
        }
        String headers = "HTTP/1.0 200 OK\r\nServer: GogglesLink/0.1 UPnP/1.0\r\n"
                + "Content-Type: video/mp2t\r\ntransferMode.dlna.org: Streaming\r\n"
                + "contentFeatures.dlna.org: DLNA.ORG_OP=00;DLNA.ORG_CI=1;"
                + "DLNA.ORG_FLAGS=01100000000000000000000000000000\r\n"
                + "Accept-Ranges: none\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (first.startsWith("HEAD")) return;
        Log.i(TAG, "Goggles halen live video op via WiFi");
        socket.setSoTimeout(0);
        queue.clear();
        reading = true;
        requestKeyframe.run();
        long sent = 0;
        long logged = System.currentTimeMillis();
        while (running) {
            byte[] data = queue.poll(1, TimeUnit.SECONDS);
            if (data == null) continue;
            out.write(data);
            out.flush();
            if (sent == 0) Log.i(TAG, "Eerste " + data.length + " bytes video naar Goggles verzonden");
            sent += data.length;
            long now = System.currentTimeMillis();
            if (now - logged >= 5000) {
                Log.i(TAG, "Naar Goggles verzonden: " + sent + " bytes MPEG-TS");
                logged = now;
            }
        }
    }

    @Override public void close() {
        running = false;
        try { listener.close(); } catch (Exception ignored) {}
        try { if (client != null) client.close(); } catch (Exception ignored) {}
        worker.interrupt();
    }
}
