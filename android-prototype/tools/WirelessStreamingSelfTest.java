package org.shramko.goggleslink.probe;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** No goggles or Android device required: deterministic queue tests and localhost HTTP. */
public final class WirelessStreamingSelfTest {
    private static int passed;

    private static final class Clock implements LongSupplier {
        long now;
        @Override public long getAsLong() { return now; }
        void milliseconds(long value) { now = value * 1_000_000L; }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void pass(String name) {
        passed++;
        System.out.println("PASS " + name);
    }

    private static byte[] frame(int marker, int size) {
        byte[] data = new byte[size];
        Arrays.fill(data, (byte) marker);
        return data;
    }

    private static LiveFrameQueue queue(Clock clock) {
        LiveFrameQueue queue = new LiveFrameQueue(clock, 150, 8, 1024);
        queue.beginSession();
        return queue;
    }

    private static void queueTests() throws Exception {
        Clock clock = new Clock();
        LiveFrameQueue queue = queue(clock);
        queue.offer(frame(1, 4), false);
        check(queue.poll(0) == null, "Initial dependent frame leaked");
        queue.offer(frame(2, 4), true);
        check(queue.poll(0).data[0] == 2, "Initial keyframe missing");
        queue.offer(frame(3, 4), false);
        check(queue.poll(0).data[0] == 3, "Dependent frame after keyframe lost");
        pass("new connection waits for a keyframe");

        queue = queue(clock);
        queue.offer(frame(1, 4), true);
        clock.milliseconds(151);
        queue.offer(frame(2, 4), false);
        check(queue.poll(0) == null, "Stale queue was forwarded after producer overrun");
        check(queue.snapshot().recoveries == 1, "Overrun recovery not counted");
        check(queue.snapshot().droppedFrames == 2, "Dropped frames not counted");
        queue.offer(frame(3, 4), true);
        check(queue.poll(0).data[0] == 3, "Recovery keyframe missing");
        pass("enqueue expiry drops dependent frames until recovery keyframe");

        clock.milliseconds(0);
        queue = queue(clock);
        queue.offer(frame(1, 4), true);
        clock.milliseconds(151);
        check(queue.poll(0) == null, "Consumer forwarded an expired frame");
        check(queue.snapshot().waitingForKeyframe, "Consumer expiry did not invalidate chain");
        pass("dequeue checks age even without a new producer frame");

        clock.milliseconds(0);
        queue = new LiveFrameQueue(clock, 150, 2, 1024);
        queue.beginSession();
        queue.offer(frame(1, 4), true);
        queue.offer(frame(2, 4), false);
        queue.offer(frame(3, 4), false);
        check(queue.snapshot().queuedFrames == 0, "Frame cap left broken chain queued");
        check(queue.snapshot().droppedFrames == 3, "Frame cap loss count incorrect");
        queue.offer(frame(4, 4), true);
        check(queue.poll(0).data[0] == 4, "Frame-cap recovery missing");
        pass("frame cap never forwards an incomplete dependency chain");

        queue = new LiveFrameQueue(clock, 150, 8, 7);
        queue.beginSession();
        queue.offer(frame(1, 4), true);
        queue.offer(frame(2, 4), false);
        check(queue.poll(0) == null, "Byte cap was ignored");
        queue.offer(frame(3, 8), true);
        check(queue.poll(0) == null, "Oversized keyframe was accepted");
        queue.offer(frame(4, 7), true);
        check(queue.poll(0).data[0] == 4, "Valid keyframe could not recover");
        pass("byte cap and oversized frame handling");

        queue = queue(clock);
        queue.offer(frame(1, 4), true);
        clock.milliseconds(151);
        queue.offer(frame(2, 4), true);
        check(queue.poll(0).data[0] == 2, "Fresh keyframe should replace expired queue immediately");
        pass("fresh keyframe recovers immediately after expiry");

        clock.milliseconds(0);
        queue = queue(clock);
        check(queue.keyframeRequestDue(), "First keyframe request missing");
        check(!queue.keyframeRequestDue(), "Duplicate immediate keyframe request");
        clock.milliseconds(499);
        check(!queue.keyframeRequestDue(), "Keyframe request rate limit ignored");
        clock.milliseconds(500);
        check(queue.keyframeRequestDue(), "Keyframe retry missing");
        queue.offer(frame(1, 4), true);
        queue.poll(0);
        clock.milliseconds(10000);
        check(!queue.keyframeRequestDue(), "Idle empty queue spuriously reset the decoder");
        check(queue.snapshot().recoveries == 0, "Idle queue incorrectly marked as overrun");
        pass("keyframe requests are bounded and idle streams do not reset");

        queue.offer(frame(1, 4), true);
        queue.endSession();
        queue.offer(frame(2, 4), true);
        queue.beginSession();
        check(queue.poll(0) == null, "Previous session bytes leaked");
        check(queue.keyframeRequestDue(), "Reconnect needs its own keyframe request");
        pass("disconnect and reconnect discard all previous session bytes");
    }

    private static void await(BooleanSupplier condition, long timeoutMs, String message) throws Exception {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError(message);
            Thread.sleep(5);
        }
    }

    private static Socket connect(LiveTsServer server, String method, int receiveBuffer) throws Exception {
        Socket socket = new Socket();
        if (receiveBuffer > 0) socket.setReceiveBufferSize(receiveBuffer);
        socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.mediaUrl.getPort()), 2000);
        socket.setSoTimeout(2000);
        socket.getOutputStream().write((method + " /live.ts HTTP/1.0\r\nHost: localhost\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        return socket;
    }

    private static String headers(InputStream input) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int matched = 0;
        byte[] end = {'\r', '\n', '\r', '\n'};
        while (out.size() < 16384) {
            int value = input.read();
            check(value != -1, "HTTP client closed before headers");
            out.write(value);
            matched = value == end[matched] ? matched + 1 : 0;
            if (matched == 4) return out.toString(StandardCharsets.US_ASCII);
        }
        throw new AssertionError("HTTP headers too long");
    }

    private static void assertServerThreadsStopped(int port) throws Exception {
        await(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.isAlive() && (thread.getName().equals("GogglesLiveHttp-" + port)
                        || thread.getName().equals("GogglesLiveWatch-" + port))),
                1500, "Server threads survived close()");
    }

    private static void httpTests() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        LiveTsServer server = new LiveTsServer(InetAddress.getLoopbackAddress(), requests::incrementAndGet);
        int port = server.mediaUrl.getPort();
        try {
            try (Socket head = connect(server, "HEAD", 0)) {
                String response = headers(head.getInputStream());
                check(response.startsWith("HTTP/1.0 200"), "HEAD did not succeed");
                check(response.contains("Content-Type: video/mp2t"), "MPEG-TS type changed");
                check(response.contains("transferMode.dlna.org: Streaming"), "DLNA header missing");
                check(head.getInputStream().read() == -1, "HEAD returned stream bytes");
                check(!server.isReading(), "HEAD became a video session");
            }
            pass("HTTP HEAD keeps DLNA metadata without starting capture transport");

            Socket first = connect(server, "GET", 0);
            headers(first.getInputStream());
            await(server::isReading, 2000, "GET did not start a session");
            server.publish(frame(7, 188), false);
            server.publish(frame(8, 188), true);
            check(Arrays.equals(first.getInputStream().readNBytes(188), frame(8, 188)),
                    "HTTP stream did not begin at a keyframe");
            first.setSoLinger(true, 0);
            first.close();
            server.publish(frame(9, 188), false);
            await(() -> !server.isReading(), 2000, "Disconnected HTTP session was not retired");
            pass("HTTP GET starts at a keyframe and detects a disconnected client");

            try (Socket second = connect(server, "GET", 0)) {
                headers(second.getInputStream());
                await(server::isReading, 2000, "Reconnect failed");
                server.publish(frame(10, 188), false);
                server.publish(frame(11, 188), true);
                check(Arrays.equals(second.getInputStream().readNBytes(188), frame(11, 188)),
                        "Reconnect leaked previous or dependent video");
                check(requests.get() >= 2, "Reconnect did not ask for a new keyframe");
                check(server.diagnostics().contains("niet gemeten"), "Diagnostics overclaim end-to-end delay");
            }
            pass("HTTP reconnect starts a fresh stream and diagnostics qualify latency");
        } finally {
            server.close();
        }
        assertServerThreadsStopped(port);
        pass("close terminates listener, worker and watchdog");

        LiveTsServer blocked = new LiveTsServer(InetAddress.getLoopbackAddress(), () -> {}, 250);
        port = blocked.mediaUrl.getPort();
        try (Socket slow = connect(blocked, "GET", 1024)) {
            headers(slow.getInputStream());
            await(blocked::isReading, 2000, "Slow-client session did not start");
            blocked.publish(frame(1, 1024 * 1024), true);
            await(() -> blocked.diagnostics().contains("schrijfblokkades 1"),
                    3000, "Write watchdog did not close a non-reading client");
            await(() -> !blocked.isReading(), 2000, "Blocked writer survived watchdog close");
            try (Socket recovered = connect(blocked, "GET", 0)) {
                headers(recovered.getInputStream());
                await(blocked::isReading, 2000, "Server did not accept a replacement for stalled client");
                blocked.publish(frame(6, 188), true);
                check(Arrays.equals(recovered.getInputStream().readNBytes(188), frame(6, 188)),
                        "Replacement client received old blocked-write bytes");
            }
            pass("write watchdog retires stalled socket and permits a fresh client");
        } finally {
            blocked.close();
        }
        assertServerThreadsStopped(port);
    }

    public static void main(String[] args) throws Exception {
        queueTests();
        httpTests();
        System.out.println("All " + passed + " wireless streaming checks passed.");
    }
}
