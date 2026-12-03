package org.shramko.goggleslink.probe;

import android.util.Log;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Sender for a bridge already running on the Goggles; it does not enable service mode. */
final class EyepieceTcpClient implements AutoCloseable {
    private static final String TAG = "GogglesProbe";
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(8);
    private final Socket socket;
    private final Runnable requestKeyframe;
    private final Runnable onDisconnect;
    private final Consumer<String> status;
    private final Thread writer;
    private final Thread reader;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private volatile boolean verified;
    private volatile long lastPingUs;
    private volatile long lastPongNanos = System.nanoTime();
    private boolean needKeyframe = true;

    EyepieceTcpClient(String target, int fps, Runnable requestKeyframe,
                      Consumer<String> status, Runnable onDisconnect) throws Exception {
        if (target == null || !target.matches("(?:\\d{1,3}\\.){3}\\d{1,3}"))
            throw new IllegalArgumentException("Vul het lokale IPv4-adres van de Goggles in");
        InetAddress address = InetAddress.getByName(target);
        if (!(address instanceof Inet4Address)
                || !(address.isSiteLocalAddress() || address.isLoopbackAddress()))
            throw new IllegalArgumentException("Het Goggles-adres moet op het lokale netwerk liggen");
        this.requestKeyframe = requestKeyframe;
        this.status = status;
        this.onDisconnect = onDisconnect;
        socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(address, EyepieceProtocol.PORT), 3000);
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            socket.getOutputStream().write(EyepieceProtocol.stream(1920, 1080, fps));
        } catch (Exception e) {
            try { socket.close(); } catch (Exception ignored) {}
            throw e;
        }
        writer = new Thread(this::writeLoop, "EyepieceWriter");
        reader = new Thread(this::readLoop, "EyepieceReader");
        status.accept("Eyepiece verbonden met " + target + "; controleert ontvanger");
        writer.start();
        reader.start();
    }

    synchronized void publish(byte[] accessUnit, byte[] codecConfig, long ptsUs, boolean key) {
        if (!running.get() || !verified || (needKeyframe && !key)) return;
        byte[] packet = EyepieceProtocol.video(accessUnit, codecConfig, ptsUs, key);
        if (!queue.offer(packet)) {
            queue.clear();
            needKeyframe = true;
            requestKeyframe.run();
            Log.w(TAG, "Eyepiece-uitvoer liep achter; sleutelbeeld gevraagd");
            if (!key) return;
            queue.offer(packet);
        }
        if (key) needKeyframe = false;
    }

    private void writeLoop() {
        try {
            OutputStream output = socket.getOutputStream();
            long nextPingNanos = 0;
            while (running.get()) {
                byte[] packet = queue.poll(1, TimeUnit.SECONDS);
                if (packet != null) output.write(packet);
                long now = System.nanoTime();
                if (now >= nextPingNanos) {
                    lastPingUs = now / 1000;
                    output.write(EyepieceProtocol.ping(lastPingUs));
                    nextPingNanos = now + TimeUnit.SECONDS.toNanos(3);
                }
                if (now - lastPongNanos > TimeUnit.SECONDS.toNanos(15))
                    throw new IllegalStateException("Geen antwoord op Eyepiece PING gedurende 15 seconden");
            }
        } catch (Exception e) {
            if (running.get()) status.accept("Eyepiece verzenden gestopt: " + e.getMessage());
        } finally { shutdown(true); }
    }

    private void readLoop() {
        long shown = 0;
        long lastReport = System.currentTimeMillis();
        try {
            while (running.get()) {
                EyepieceProtocol.Message message = EyepieceProtocol.read(socket.getInputStream());
                if (message.type == EyepieceProtocol.INFO && message.body.length >= 12) {
                    ByteBuffer info = ByteBuffer.wrap(message.body).order(ByteOrder.LITTLE_ENDIAN);
                    long version = Integer.toUnsignedLong(info.getInt());
                    if (version != 1) throw new IllegalStateException("Onbekende Eyepiece-versie " + version);
                    int width = Short.toUnsignedInt(info.getShort());
                    int height = Short.toUnsignedInt(info.getShort());
                    int decoder = info.get() & 255;
                    verified = true;
                    status.accept("Eyepiece-ontvanger: " + width + "x" + height + ", decoder " + decoder);
                    requestKeyframe.run();
                } else if (message.type == EyepieceProtocol.FRAME && message.body.length >= 40) {
                    shown++;
                    long now = System.currentTimeMillis();
                    if (now - lastReport >= 5000) {
                        ByteBuffer frame = ByteBuffer.wrap(message.body).order(ByteOrder.LITTLE_ENDIAN);
                        frame.position(32);
                        long queueDepth = Integer.toUnsignedLong(frame.getInt());
                        long dropped = Integer.toUnsignedLong(frame.getInt());
                        status.accept("Eyepiece toont " + shown + " frames; wachtrij " + queueDepth
                                + ", gemist " + dropped);
                        lastReport = now;
                    }
                } else if (message.type == EyepieceProtocol.PONG && message.body.length == 16) {
                    long echoed = ByteBuffer.wrap(message.body).order(ByteOrder.LITTLE_ENDIAN).getLong();
                    if (echoed == lastPingUs) lastPongNanos = System.nanoTime();
                }
            }
        } catch (Exception e) {
            if (running.get()) status.accept("Eyepiece-ontvanger gestopt: " + e.getMessage());
        } finally { shutdown(true); }
    }

    @Override public void close() { shutdown(false); }

    private void shutdown(boolean unexpected) {
        if (!running.getAndSet(false)) return;
        queue.clear();
        try { socket.close(); } catch (Exception ignored) {}
        writer.interrupt();
        reader.interrupt();
        if (unexpected) onDisconnect.run();
    }
}
