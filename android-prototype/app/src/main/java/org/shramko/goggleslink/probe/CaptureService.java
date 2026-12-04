package org.shramko.goggleslink.probe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.usb.UsbManager;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.IBinder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

public final class CaptureService extends Service {
    public static final String RESULT_CODE = "result_code";
    public static final String RESULT_DATA = "result_data";
    public static final String WIFI_MODE = "wifi_mode";
    public static final String WIFI_TARGET_IP = "wifi_target_ip";
    public static final String EYEPIECE_MODE = "eyepiece_mode";
    public static final String EYEPIECE_TARGET_IP = "eyepiece_target_ip";
    public static final String EYEPIECE_USB = "eyepiece_usb";
    private static final String TAG = "GogglesProbe";
    private static final RendererCommandCoordinator WIRELESS_COMMANDS = new RendererCommandCoordinator();
    // Accessed only on the main thread, including all posted status publications.
    private static Object activeStatusOwner;
    public static volatile String wifiStatus = "niet gestart";
    public static volatile String wifiDiagnostics = "Start draadloos scherm om in de telefoon te meten.";
    private volatile boolean running;
    private final Object wirelessOwner = new Object();
    private final Object statusOwner = new Object();
    private boolean destroyed;
    private boolean wifiMode;
    private boolean eyepieceMode;
    private boolean eyepieceUsb;
    private String wifiTargetIp;
    private String eyepieceTargetIp;
    private MediaProjection projection;
    private MediaCodec encoder;
    private VirtualDisplay display;
    private Surface input;
    private Thread drain;
    private Thread discovery;
    private volatile LiveTsServer liveServer;
    private volatile EyepieceClient eyepieceClient;
    private volatile DlnaCast goggles;
    private final MpegTsMuxer muxer = new MpegTsMuxer();
    private byte[] eyepieceCodecConfig = new byte[0];
    private final AtomicLong encodedFrames = new AtomicLong();
    private final AtomicLong encodedBytes = new AtomicLong();
    private final Handler diagnosticsHandler = new Handler(Looper.getMainLooper());
    private long previousDiagnosticAt;
    private long previousDiagnosticFrames;
    private long previousDiagnosticBytes;
    private final Runnable diagnosticsTicker = new Runnable() {
        @Override public void run() {
            if (destroyed || activeStatusOwner != statusOwner || !running || !wifiMode) return;
            long now = SystemClock.elapsedRealtime();
            long frames = encodedFrames.get();
            long bytes = encodedBytes.get();
            long duration = Math.max(1, now - previousDiagnosticAt);
            double fps = (frames - previousDiagnosticFrames) * 1000.0 / duration;
            double mbps = (bytes - previousDiagnosticBytes) * 8.0 / (duration * 1000.0);
            LiveTsServer server = liveServer;
            wifiDiagnostics = String.format(Locale.forLanguageTag("nl-NL"),
                    "Encoder: %.1f beelden/s · %.2f Mbit/s\n", fps, mbps)
                    + (server == null ? "Wacht op de videostreamverbinding." : server.diagnostics());
            previousDiagnosticAt = now;
            previousDiagnosticFrames = frames;
            previousDiagnosticBytes = bytes;
            diagnosticsHandler.postDelayed(this, 1000);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) {
            updateWifiStatus("Stop eerst de lopende schermtest");
            return START_NOT_STICKY;
        }
        activeStatusOwner = statusOwner;
        wifiMode = intent.getBooleanExtra(WIFI_MODE, false);
        eyepieceMode = intent.getBooleanExtra(EYEPIECE_MODE, false);
        eyepieceUsb = intent.getBooleanExtra(EYEPIECE_USB, false);
        wifiTargetIp = intent.getStringExtra(WIFI_TARGET_IP);
        eyepieceTargetIp = intent.getStringExtra(EYEPIECE_TARGET_IP);
        if (wifiMode) wifiDiagnostics = "Draadloze schermdeling wordt gestart…";
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("capture", "Schermcodering", NotificationManager.IMPORTANCE_LOW));
        Notification notice = new Notification.Builder(this, "capture")
                .setContentTitle("Goggles Link proef")
                .setContentText(wifiMode ? "Zoekt Goggles 3 via wifi"
                        : eyepieceMode ? "Verbindt met Eyepiece-ontvanger" : "Scherm wordt als H.264 gecodeerd")
                .setSmallIcon(android.R.drawable.ic_menu_camera).build();
        startForeground(1, notice);
        try {
            Intent data = intent.getParcelableExtra(RESULT_DATA, Intent.class);
            MediaProjectionManager manager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = manager.getMediaProjection(intent.getIntExtra(RESULT_CODE, 0), data);
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { stopSelf(); }
            }, null);
            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1920, 1080);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, wifiMode ? 30 : 60);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, wifiMode || eyepieceMode ? 1 : 3);
            format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            if (eyepieceMode) {
                format.setInteger(MediaFormat.KEY_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            }
            if (wifiMode || eyepieceMode) {
                // Screen capture may submit nothing while the display is unchanged.
                // Keep the receiver fed with a fresh timestamp after an idle spell.
                format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L);
                format.setInteger(MediaFormat.KEY_LATENCY, 0);
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = encoder.createInputSurface();
            encoder.start();
            display = projection.createVirtualDisplay("GogglesProbe", 1920, 1080, getResources().getDisplayMetrics().densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null);
            running = true;
            drain = new Thread(this::drainEncoder, "H264-drain");
            drain.start();
            if (wifiMode) {
                previousDiagnosticAt = SystemClock.elapsedRealtime();
                previousDiagnosticFrames = encodedFrames.get();
                previousDiagnosticBytes = encodedBytes.get();
                diagnosticsHandler.postDelayed(diagnosticsTicker, 1000);
                updateWifiStatus("Zoekt Goggles 3 op wifi");
                discovery = new Thread(this::startWireless, "GogglesWifiDiscovery");
                discovery.start();
            } else if (eyepieceMode) {
                updateWifiStatus("Verbindt met Eyepiece-ontvanger");
                discovery = new Thread(this::startEyepiece, "GogglesEyepieceConnect");
                discovery.start();
            }
            Log.i(TAG, "Schermcodering gestart: 1920x1080, doel " + (wifiMode ? 30 : 60) + " fps");
        } catch (Exception e) {
            Log.e(TAG, "Schermcodering mislukt", e);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void updateWifiStatus(String value) {
        diagnosticsHandler.post(() -> {
            // Check at publication, not just before a worker enqueues the update.
            if (destroyed || activeStatusOwner != statusOwner || !running) return;
            wifiStatus = value;
            Log.i(TAG, "WiFi: " + value);
            Notification notice = new Notification.Builder(this, "capture")
                    .setContentTitle("Goggles Link proef")
                    .setContentText(value)
                    .setSmallIcon(android.R.drawable.ic_menu_camera).build();
            getSystemService(NotificationManager.class).notify(1, notice);
        });
    }

    private void startWireless() {
        try {
            DlnaCast target = DlnaCast.discover(this, wifiTargetIp);
            if (!running) return;
            LiveTsServer server = new LiveTsServer(target.address, this::requestKeyframe);
            boolean cancelled;
            synchronized (this) {
                cancelled = !running;
                if (!cancelled) {
                    goggles = target;
                    liveServer = server;
                }
            }
            if (cancelled) { server.close(); return; }
            updateWifiStatus(target.name + " gevonden; start videostream");
            // Coordinate different DlnaCast/service instances by renderer address.
            // Network commands hold only the coordinator's private renderer lock.
            boolean started = WIRELESS_COMMANDS.start(target.address.getHostAddress(), wirelessOwner,
                    () -> running, () -> target.start(server.mediaUrl));
            if (!started) { server.close(); return; }
            if (running) updateWifiStatus(server.isReading()
                    ? "Goggles halen video op; controleer beeld in bril"
                    : "Wacht op videovraag van Goggles");
        } catch (Exception e) {
            if (!running) return;
            updateWifiStatus("WiFi-test mislukt: " + e.getMessage());
            Log.e(TAG, "Draadloos streamen mislukt", e);
            stopSelf();
        }
    }

    private void startEyepiece() {
        try {
            EyepieceClient.Link link = eyepieceUsb
                    ? EyepieceUsbAccessory.open(getSystemService(UsbManager.class))
                    : EyepieceClient.openTcp(eyepieceTargetIp);
            EyepieceClient client = new EyepieceClient(link, 60,
                    this::requestKeyframe, this::updateWifiStatus, this::stopSelf);
            synchronized (this) {
                if (!running) { client.close(); return; }
                eyepieceClient = client;
                client.start();
            }
        } catch (Exception e) {
            if (!running) return;
            updateWifiStatus("Eyepiece-test mislukt: " + e.getMessage());
            Log.e(TAG, "Eyepiece-verbinding mislukt", e);
            stopSelf();
        }
    }

    private void requestKeyframe() {
        if (!running) return;
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(params);
        } catch (Exception e) { Log.w(TAG, "Sleutelbeeld aanvragen mislukt: " + e.getMessage()); }
    }

    private void drainEncoder() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long frames = 0, bytes = 0, started = SystemClock.elapsedRealtime();
        while (running) {
            try {
                int index = encoder.dequeueOutputBuffer(info, 200_000);
                if (index >= 0) {
                    ByteBuffer buffer = encoder.getOutputBuffer(index);
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        byte[] data = new byte[info.size];
                        buffer.get(data);
                        bytes += data.length;
                        byte[] annexB = annexB(data);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            muxer.setCodecConfig(annexB);
                            eyepieceCodecConfig = annexB;
                        } else {
                            frames++;
                            if (wifiMode && annexB.length > 0) {
                                encodedFrames.incrementAndGet();
                                encodedBytes.addAndGet(data.length);
                            }
                            LiveTsServer server = liveServer;
                            if (server != null && annexB.length > 0) {
                                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                                server.publish(muxer.frame(annexB, info.presentationTimeUs, key), key);
                            }
                            EyepieceClient client = eyepieceClient;
                            if (client != null && annexB.length > 0) {
                                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                                client.publish(annexB, eyepieceCodecConfig, info.presentationTimeUs, key);
                            }
                        }
                    }
                    encoder.releaseOutputBuffer(index, false);
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED && (wifiMode || eyepieceMode)) {
                    MediaFormat output = encoder.getOutputFormat();
                    Log.i(TAG, "Encoderuitvoer: " + output);
                    ByteArrayOutputStream config = new ByteArrayOutputStream();
                    for (String name : new String[] {"csd-0", "csd-1"}) {
                        if (!output.containsKey(name)) continue;
                        ByteBuffer csd = output.getByteBuffer(name);
                        if (csd == null) continue;
                        byte[] value = new byte[csd.remaining()];
                        csd.get(value);
                        config.writeBytes(annexB(value));
                    }
                    byte[] codecConfig = config.toByteArray();
                    muxer.setCodecConfig(codecConfig);
                    eyepieceCodecConfig = codecConfig;
                }
                long now = SystemClock.elapsedRealtime();
                if (now - started >= 5000) {
                    Log.i(TAG, "H.264 buffers=" + frames + " bytes=" + bytes + " in " + (now - started) + " ms");
                    frames = bytes = 0; started = now;
                }
            } catch (Exception e) {
                if (running) Log.e(TAG, "Encoderfout", e);
                stopSelf();
                break;
            }
        }
    }

    private static byte[] annexB(byte[] data) {
        if (data.length >= 4 && data[0] == 0 && data[1] == 0
                && (data[2] == 1 || (data[2] == 0 && data[3] == 1))) return data;
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length + 16);
        int pos = 0;
        while (pos + 4 <= data.length) {
            int length = ((data[pos] & 255) << 24) | ((data[pos + 1] & 255) << 16)
                    | ((data[pos + 2] & 255) << 8) | (data[pos + 3] & 255);
            pos += 4;
            if (length <= 0 || length > data.length - pos) return new byte[0];
            out.writeBytes(new byte[] {0, 0, 0, 1});
            out.write(data, pos, length);
            pos += length;
        }
        return pos == data.length ? out.toByteArray() : new byte[0];
    }

    @Override public void onDestroy() {
        destroyed = true;
        diagnosticsHandler.removeCallbacksAndMessages(null);
        EyepieceClient client;
        LiveTsServer server;
        DlnaCast target;
        synchronized (this) {
            running = false;
            client = eyepieceClient;
            eyepieceClient = null;
            server = liveServer;
            liveServer = null;
            target = goggles;
            goggles = null;
        }
        if (server != null) server.close();
        if (client != null) client.close();
        if (target != null) new Thread(() -> {
            try {
                WIRELESS_COMMANDS.stop(target.address.getHostAddress(), wirelessOwner, target::stop);
            } catch (Exception e) {
                Log.w(TAG, "Draadloos stoppen mislukt: " + e.getMessage());
            }
        }, "GogglesWifiStop").start();
        if (activeStatusOwner == statusOwner) {
            if (wifiMode) wifiDiagnostics = "Schermdeling gestopt. Laatste meting:\n" + wifiDiagnostics;
            activeStatusOwner = null;
        }
        if (discovery != null) discovery.interrupt();
        if (drain != null) { drain.interrupt(); try { drain.join(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } }
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (encoder != null) { try { encoder.stop(); } catch (Exception ignored) {} encoder.release(); }
        if (input != null) input.release();
        super.onDestroy();
    }
}
