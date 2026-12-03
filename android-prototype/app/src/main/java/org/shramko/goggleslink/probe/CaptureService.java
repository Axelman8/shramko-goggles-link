package org.shramko.goggleslink.probe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.IBinder;
import android.util.Log;
import android.view.Surface;
import java.nio.ByteBuffer;

public final class CaptureService extends Service {
    public static final String RESULT_CODE = "result_code";
    public static final String RESULT_DATA = "result_data";
    private static final String TAG = "GogglesProbe";
    private volatile boolean running;
    private MediaProjection projection;
    private MediaCodec encoder;
    private VirtualDisplay display;
    private Surface input;
    private Thread drain;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("capture", "Schermcodering", NotificationManager.IMPORTANCE_LOW));
        Notification notice = new Notification.Builder(this, "capture")
                .setContentTitle("Goggles Link proef")
                .setContentText("Scherm wordt als H.264 gecodeerd")
                .setSmallIcon(android.R.drawable.ic_menu_camera).build();
        startForeground(1, notice);
        if (running) return START_NOT_STICKY;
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
            format.setInteger(MediaFormat.KEY_FRAME_RATE, 60);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 3);
            format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            input = encoder.createInputSurface();
            encoder.start();
            display = projection.createVirtualDisplay("GogglesProbe", 1920, 1080, getResources().getDisplayMetrics().densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, null);
            running = true;
            drain = new Thread(this::drainEncoder, "H264-drain");
            drain.start();
            Log.i(TAG, "Schermcodering gestart: 1920x1080, doel 60 fps");
        } catch (Exception e) {
            Log.e(TAG, "Schermcodering mislukt", e);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void drainEncoder() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long frames = 0, bytes = 0, started = System.currentTimeMillis();
        while (running) {
            try {
                int index = encoder.dequeueOutputBuffer(info, 200_000);
                if (index >= 0) {
                    ByteBuffer buffer = encoder.getOutputBuffer(index);
                    if (buffer != null) bytes += info.size;
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) frames++;
                    encoder.releaseOutputBuffer(index, false);
                }
                long now = System.currentTimeMillis();
                if (now - started >= 5000) {
                    Log.i(TAG, "H.264 buffers=" + frames + " bytes=" + bytes + " in " + (now - started) + " ms");
                    frames = bytes = 0; started = now;
                }
            } catch (Exception e) {
                if (running) Log.e(TAG, "Encoderfout", e);
                break;
            }
        }
    }

    @Override public void onDestroy() {
        running = false;
        if (drain != null) { drain.interrupt(); try { drain.join(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } }
        if (display != null) display.release();
        if (projection != null) projection.stop();
        if (encoder != null) { try { encoder.stop(); } catch (Exception ignored) {} encoder.release(); }
        if (input != null) input.release();
        super.onDestroy();
    }
}
