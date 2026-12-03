package org.shramko.goggleslink.probe;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private static final int CAPTURE_REQUEST = 7;
    private TextView status;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(24, 24, 24, 24);
        TextView explanation = new TextView(this);
        explanation.setText("Dit is een meet-app. Er verschijnt nog geen beeld in de goggles. Sluit de OTG-adapter aan op de Goggles 3; de app controleert dan de Android-accessoireverbinding.");
        layout.addView(explanation);
        Button inspect = new Button(this);
        inspect.setText("Controleer Goggles en encoder");
        inspect.setOnClickListener(v -> inspect());
        Button start = new Button(this);
        start.setText("Test schermcodering (geen beeld in goggles)");
        start.setOnClickListener(v -> {
            MediaProjectionManager manager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            startActivityForResult(manager.createScreenCaptureIntent(), CAPTURE_REQUEST);
        });
        Button stop = new Button(this);
        stop.setText("Stop coderingstest");
        stop.setOnClickListener(v -> stopService(new Intent(this, CaptureService.class)));
        status = new TextView(this);
        status.setTextIsSelectable(true);
        layout.addView(inspect);
        layout.addView(start);
        layout.addView(stop);
        layout.addView(status);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
        inspect();
        onUsbIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        inspect();
        onUsbIntent(intent);
    }

    private void onUsbIntent(Intent intent) {
        if (intent == null || !UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) return;
        UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        if (device == null || device.getVendorId() != 0x2ca3 || device.getProductId() != 0x0020) return;
        UsbManager usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        String message = "DJI USB aangesloten: " + device.getDeviceName()
                + ", product=" + device.getProductName()
                + ", toestemming=" + usb.hasPermission(device);
        Log.i("GogglesProbe", message);
        status.append("\n" + message + "\nNog geen beeldtransport in deze proef-app.");
    }

    private void inspect() {
        StringBuilder report = new StringBuilder("Android ").append(android.os.Build.VERSION.RELEASE)
                .append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n\n");
        UsbManager usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        UsbAccessory[] accessories = usb.getAccessoryList();
        boolean foundAccessory = false;
        if (accessories != null) {
            for (UsbAccessory accessory : accessories) {
                if (!"DJI".equalsIgnoreCase(accessory.getManufacturer())) continue;
                foundAccessory = true;
                report.append("DJI Android-accessoire gevonden\n")
                        .append("Model: ").append(accessory.getModel()).append('\n')
                        .append("Omschrijving: ").append(accessory.getDescription()).append('\n')
                        .append("App-toestemming: ").append(usb.hasPermission(accessory) ? "ja" : "nee").append('\n')
                        .append("De accessoiregegevens bewijzen op zichzelf niet dat dit Goggles 3 zijn.\n\n");
            }
        }
        if (!foundAccessory) report.append("Geen DJI Android-accessoire zichtbaar. Controleer de OTG-adapter aan de goggles.\n\n");
        boolean found = false;
        for (UsbDevice device : usb.getDeviceList().values()) {
            if (device.getVendorId() != 0x2ca3 || device.getProductId() != 0x0020) continue;
            found = true;
            report.append("DJI USB 2ca3:0020 gevonden: ").append(device.getDeviceName()).append('\n');
            report.append("Controleer de productnaam voordat er commando's worden verzonden.\n");
            try { report.append("Product: ").append(device.getProductName()).append('\n'); }
            catch (SecurityException e) { report.append("Productnaam vereist USB-toestemming.\n"); }
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                android.hardware.usb.UsbInterface iface = device.getInterface(i);
                report.append("Interface ").append(iface.getId()).append(": klasse ")
                        .append(iface.getInterfaceClass()).append(", endpoints ")
                        .append(iface.getEndpointCount()).append('\n');
            }
        }
        if (!found) report.append("Geen DJI USB-hostapparaat zichtbaar (normaal wanneer de OTG-adapter aan de goggles zit).\n");
        report.append("\nH.264-encoders:\n");
        for (MediaCodecInfo codec : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!codec.isEncoder()) continue;
            for (String type : codec.getSupportedTypes()) {
                if (!MediaFormat.MIMETYPE_VIDEO_AVC.equalsIgnoreCase(type)) continue;
                MediaCodecInfo.VideoCapabilities video = codec.getCapabilitiesForType(type).getVideoCapabilities();
                report.append(codec.getName()).append(": 1920x1080@60 ")
                        .append(video.areSizeAndRateSupported(1920, 1080, 60)).append('\n');
            }
        }
        report.append("\nDit is een meet-app; er wordt nog geen beeld naar de goggles gestuurd.");
        status.setText(report.toString());
        Log.i("GogglesProbe", report.toString());
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != CAPTURE_REQUEST || resultCode != RESULT_OK || data == null) return;
        Intent service = new Intent(this, CaptureService.class);
        service.putExtra(CaptureService.RESULT_CODE, resultCode);
        service.putExtra(CaptureService.RESULT_DATA, data);
        startForegroundService(service);
        status.append("\nSchermcodering gestart; zie de melding en logcat (GogglesProbe).");
    }
}
