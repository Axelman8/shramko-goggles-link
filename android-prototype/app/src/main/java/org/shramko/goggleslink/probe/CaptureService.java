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
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.io.ByteArrayOutputStream;

public final class CaptureService extends Service {
    public static final String RESULT_CODE = "result_code";
    public static final String RESULT_DATA = "result_data";
    public static final String WIFI_MODE = "wifi_mode";
    public static final String WIFI_TARGET_IP = "wifi_target_ip";
    public static final String EYEPIECE_MODE = "eyepiece_mode";
    public static final String EYEPIECE_TARGET_IP = "eyepiece_target_ip";
    public static final String EYEPIECE_USB = "eyepiece_usb";
    public static final String EYEPIECE_USB_DEVICE_NAME = "eyepiece_usb_device_name";
    private static final String TAG = "GogglesProbe";
    public static volatile String wifiStatus = "niet gestart";
    private volatile boolean running;
    private boolean wifiMode;
    private boolean eyepieceMode;
    private boolean eyepieceUsb;
    private String eyepieceUsbDeviceName;
    private String wifiTargetIp;
    private String eyepieceTargetIp;
    private MediaProjection projection;
    private MediaCodec encoder;
    private VirtualDisplay display;
    private Surface input;
    private Thread drain;
    private Thread discovery;
    private final ConnectionTask eyepieceConnection = new ConnectionTask();
    private volatile LiveTsServer liveServer;
    private volatile EyepieceClient eyepieceClient;
    private volatile DlnaCast goggles;
    private final MpegTsMuxer muxer = new MpegTsMuxer();
    private byte[] eyepieceCodecConfig = new byte[0];

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) {
            updateWifiStatus("Stop eerst de lopende schermtest");
            return START_NOT_STICKY;
        }
        wifiMode = intent.getBooleanExtra(WIFI_MODE, false);
        eyepieceMode = intent.getBooleanExtra(EYEPIECE_MODE, false);
        eyepieceUsb = intent.getBooleanExtra(EYEPIECE_USB, false);
        eyepieceUsbDeviceName = intent.getStringExtra(EYEPIECE_USB_DEVICE_NAME);
        wifiTargetIp = intent.getStringExtra(WIFI_TARGET_IP);
        eyepieceTargetIp = intent.getStringExtra(EYEPIECE_TARGET_IP);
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
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, eyepieceMode ? 1 : 3);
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
                updateWifiStatus("Zoekt Goggles 3 op wifi");
                discovery = new Thread(this::startWireless, "GogglesWifiDiscovery");
                discovery.start();
            } else if (eyepieceMode) {
                updateWifiStatus("Verbindt met Eyepiece-ontvanger");
                eyepieceConnection.start(this::startEyepiece);
            }
            Log.i(TAG, "Schermcodering gestart: 1920x1080, doel " + (wifiMode ? 30 : 60) + " fps");
        } catch (Exception e) {
            Log.e(TAG, "Schermcodering mislukt", e);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void updateWifiStatus(String value) {
        wifiStatus = value;
        Log.i(TAG, "WiFi: " + value);
        Notification notice = new Notification.Builder(this, "capture")
                .setContentTitle("Goggles Link proef")
                .setContentText(value)
                .setSmallIcon(android.R.drawable.ic_menu_camera).build();
        getSystemService(NotificationManager.class).notify(1, notice);
    }

    private void startWireless() {
        try {
            DlnaCast target = DlnaCast.discover(this, wifiTargetIp);
            if (!running) return;
            goggles = target;
            updateWifiStatus(target.name + " gevonden; start videostream");
            LiveTsServer server = new LiveTsServer(target.address, this::requestKeyframe);
            if (!running) { server.close(); return; }
            liveServer = server;
            target.start(server.mediaUrl);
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

    private EyepieceClient startEyepiece() {
        EyepieceClient client = null;
        try {
            if (!running) return null;
            EyepieceClient.Link link;
            if (!eyepieceUsb) {
                link = EyepieceClient.openTcp(eyepieceTargetIp);
            } else if (eyepieceUsbDeviceName != null) {
                updateWifiStatus("Opent Eyepiece via USB-ADB");
                link = UsbAdbBridge.open(this, eyepieceUsbDeviceName);
            } else {
                updateWifiStatus("Opent Eyepiece via USB-accessoire");
                link = EyepieceUsbAccessory.open(getSystemService(UsbManager.class));
            }
            client = new EyepieceClient(link, 60,
                    this::requestKeyframe, this::updateWifiStatus, this::stopSelf);
            synchronized (this) {
                if (running) {
                    client.start();
                    eyepieceClient = client;
                    return client;
                }
            }
            client.close();
        } catch (Exception e) {
            if (client != null) client.close();
            if (running) {
                updateWifiStatus("Eyepiece-test mislukt: " + e.getMessage());
                Log.e(TAG, "Eyepiece-verbinding mislukt", e);
                stopSelf();
            }
        }
        return null;
    }

    private void requestKeyframe() {
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            encoder.setParameters(params);
        } catch (Exception e) { Log.w(TAG, "Sleutelbeeld aanvragen mislukt: " + e.getMessage()); }
    }

    private void drainEncoder() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long frames = 0, bytes = 0, started = System.currentTimeMillis();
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
                            LiveTsServer server = liveServer;
                            if (server != null && annexB.length > 0) {
                                boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                                server.publish(muxer.frame(annexB, info.presentationTimeUs, key));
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
                long now = System.currentTimeMillis();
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
        synchronized (this) {
            running = false;
            eyepieceClient = null;
        }
        eyepieceConnection.close();
        LiveTsServer server = liveServer;
        if (server != null) server.close();
        DlnaCast target = goggles;
        if (target != null) new Thread(target::stop, "GogglesWifiStop").start();
        if (discovery != null) discovery.interrupt();
        if (drain != null) { drain.interrupt(); try { drain.join(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } }
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (encoder != null) { try { encoder.stop(); } catch (Exception ignored) {} encoder.release(); }
        if (input != null) input.release();
        super.onDestroy();
    }
}
