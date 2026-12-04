package org.shramko.goggleslink.probe;

import java.util.ArrayDeque;
import java.util.function.LongSupplier;

/** A bounded live-video queue. Losing any frame invalidates dependent frames. */
final class LiveFrameQueue {
    static final long DEFAULT_MAX_AGE_MS = 150;
    private static final long KEYFRAME_REQUEST_INTERVAL_NS = 500_000_000L;
    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private final LongSupplier clock;
    private final long maxAgeNs;
    private final int maxFrames;
    private final long maxBytes;
    private long bytes;
    private long dropped;
    private long recoveries;
    private boolean active;
    private boolean waitingForKeyframe = true;
    private boolean requestSent;
    private long lastRequestNs;

    static final class Frame {
        final byte[] data;
        final long queuedAtNs;
        Frame(byte[] data, long queuedAtNs) {
            this.data = data;
            this.queuedAtNs = queuedAtNs;
        }
    }

    static final class Snapshot {
        final int queuedFrames;
        final long queuedBytes;
        final long oldestAgeMs;
        final long droppedFrames;
        final long recoveries;
        final boolean waitingForKeyframe;
        Snapshot(int queuedFrames, long queuedBytes, long oldestAgeMs,
                long droppedFrames, long recoveries, boolean waitingForKeyframe) {
            this.queuedFrames = queuedFrames;
            this.queuedBytes = queuedBytes;
            this.oldestAgeMs = oldestAgeMs;
            this.droppedFrames = droppedFrames;
            this.recoveries = recoveries;
            this.waitingForKeyframe = waitingForKeyframe;
        }
    }

    LiveFrameQueue() {
        this(System::nanoTime, DEFAULT_MAX_AGE_MS, 8, 2 * 1024 * 1024);
    }

    LiveFrameQueue(LongSupplier clock, long maxAgeMs, int maxFrames, long maxBytes) {
        if (clock == null || maxAgeMs <= 0 || maxFrames <= 0 || maxBytes <= 0) {
            throw new IllegalArgumentException("Invalid live-video queue limits");
        }
        this.clock = clock;
        this.maxAgeNs = Math.multiplyExact(maxAgeMs, 1_000_000L);
        this.maxFrames = maxFrames;
        this.maxBytes = maxBytes;
    }

    synchronized void beginSession() {
        clearFrames();
        active = true;
        waitingForKeyframe = true;
        requestSent = false;
        notifyAll();
    }

    synchronized void endSession() {
        active = false;
        clearFrames();
        waitingForKeyframe = true;
        requestSent = false;
        notifyAll();
    }

    synchronized void offer(byte[] data, boolean keyframe) {
        if (!active || data == null || data.length == 0) return;
        long now = clock.getAsLong();
        discardExpired(now);
        if (data.length > maxBytes) {
            loseSync();
            dropped++;
            return;
        }
        if (frames.size() >= maxFrames || bytes + data.length > maxBytes) loseSync();
        if (waitingForKeyframe && !keyframe) {
            dropped++;
            return;
        }
        if (keyframe) waitingForKeyframe = false;
        frames.addLast(new Frame(data, now));
        bytes += data.length;
        notifyAll();
    }

    synchronized Frame poll(long waitMs) throws InterruptedException {
        long deadline = System.nanoTime() + Math.max(0, waitMs) * 1_000_000L;
        while (active) {
            discardExpired(clock.getAsLong());
            Frame frame = frames.pollFirst();
            if (frame != null) {
                bytes -= frame.data.length;
                return frame;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return null;
            wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
        }
        return null;
    }

    /** Reserves a request; invoke the encoder callback only after this lock is released. */
    synchronized boolean keyframeRequestDue() {
        if (!active || !waitingForKeyframe) return false;
        long now = clock.getAsLong();
        if (requestSent && now - lastRequestNs < KEYFRAME_REQUEST_INTERVAL_NS) return false;
        requestSent = true;
        lastRequestNs = now;
        return true;
    }

    synchronized Snapshot snapshot() {
        Frame oldest = frames.peekFirst();
        long ageMs = oldest == null ? 0 : Math.max(0, clock.getAsLong() - oldest.queuedAtNs) / 1_000_000L;
        return new Snapshot(frames.size(), bytes, ageMs, dropped, recoveries, waitingForKeyframe);
    }

    private void discardExpired(long now) {
        Frame oldest = frames.peekFirst();
        if (oldest != null && now - oldest.queuedAtNs > maxAgeNs) loseSync();
    }

    private void loseSync() {
        if (!waitingForKeyframe) recoveries++;
        dropped += frames.size();
        clearFrames();
        waitingForKeyframe = true;
    }

    private void clearFrames() {
        frames.clear();
        bytes = 0;
    }
}
