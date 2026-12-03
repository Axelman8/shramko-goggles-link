package org.shramko.goggleslink.probe;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Comparator;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int WIFI_CAPTURE_REQUEST = 8;
    private static final int EYEPIECE_CAPTURE_REQUEST = 9;
    private static final int EYEPIECE_USB_CAPTURE_REQUEST = 10;
    private static final String USB_PERMISSION = "org.shramko.goggleslink.probe.USB_PERMISSION";
    private static final String USB_HOST_PERMISSION = "org.shramko.goggleslink.probe.USB_HOST_PERMISSION";
    private final BroadcastReceiver usbPermission = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            UsbManager usb = getSystemService(UsbManager.class);
            if (USB_HOST_PERMISSION.equals(intent.getAction())) {
                UsbDevice requested = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
                UsbDevice selected = pendingHostDevice;
                pendingHostDevice = null;
                if (requested != null && requested.equals(selected)
                        && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        && usb.hasPermission(requested)) {
                    readHostDevice(usb, selected);
                } else {
                    showHostResult("Geen toestemming om het USB-apparaat te openen.");
                }
                return;
            }
            UsbAccessory requested = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory.class);
            if (requested != null && requested.equals(EyepieceUsbAccessory.find(usb))
                    && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    && usb.hasPermission(requested)) {
                requestUsbCapture();
            } else {
                CaptureService.wifiStatus = "Geen toegang tot de Eyepiece USB-bridge";
            }
        }
    };
    private TextView status;
    private TextView usbStatusView;
    private TextView hostResultView;
    private UsbDevice pendingHostDevice;
    private TextView wifiStatusView;
    private EditText wifiIp;
    private EditText eyepieceIp;
    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            if (wifiStatusView == null) return;
            showUsbStatus();
            wifiStatusView.setText("Laatste sessiemelding: " + CaptureService.wifiStatus);
            wifiStatusView.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        IntentFilter permissions = new IntentFilter(USB_PERMISSION);
        permissions.addAction(USB_HOST_PERMISSION);
        registerReceiver(usbPermission, permissions, Context.RECEIVER_NOT_EXPORTED);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(24, 24, 24, 24);
        usbStatusView = new TextView(this);
        usbStatusView.setTextSize(17);
        usbStatusView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(usbStatusView);
        Button hostProbe = new Button(this);
        hostProbe.setText("TEST USB-HOST");
        hostProbe.setOnClickListener(v -> chooseHostDevice());
        layout.addView(hostProbe);
        hostResultView = new TextView(this);
        hostResultView.setVisibility(View.GONE);
        hostResultView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(hostResultView);
        Button eyepieceUsb = new Button(this);
        eyepieceUsb.setText("START EYEPIECE VIA USB (PROEF)");
        eyepieceUsb.setOnClickListener(v -> prepareUsbCapture());
        layout.addView(eyepieceUsb);
        wifiStatusView = new TextView(this);
        layout.addView(wifiStatusView);
        Button stop = new Button(this);
        stop.setText("STOP SCHERMDELING");
        stop.setOnClickListener(v -> {
            if (stopService(new Intent(this, CaptureService.class))) {
                CaptureService.wifiStatus = "Schermdeling gestopt";
            }
        });
        layout.addView(stop);
        TextView explanation = new TextView(this);
        explanation.setText("Voor beeld zonder kabel: zet de Goggles op Meer > Wireless Streaming en verbind ze met dezelfde wifi of de hotspot van de Fold. Deze draadloze weergave heeft enkele seconden vertraging en is niet geschikt voor een vliegsimulator.");
        layout.addView(explanation);
        Button discover = new Button(this);
        discover.setText("ZOEK GOGGLES OP WIFI");
        discover.setOnClickListener(v -> {
            CaptureService.wifiStatus = "zoekt Goggles 3...";
            new Thread(() -> {
                try {
                    DlnaCast target = DlnaCast.discover(this, "");
                    runOnUiThread(() -> {
                        wifiIp.setText(target.descriptionUrl.toString());
                        CaptureService.wifiStatus = target.name + " gevonden; tik op START";
                    });
                } catch (Exception e) {
                    CaptureService.wifiStatus = "zoeken mislukt: " + e.getMessage();
                    Log.w("GogglesProbe", "WiFi-zoekactie mislukt", e);
                }
            }, "GogglesWifiProbe").start();
        });
        Button inspect = new Button(this);
        inspect.setText("Controleer verbinding en status");
        inspect.setOnClickListener(v -> inspect());
        Button wifi = new Button(this);
        wifi.setText("START DRAADLOOS SCHERM IN GOGGLES");
        wifi.setOnClickListener(v -> {
            stopService(new Intent(this, CaptureService.class));
            getPreferences(MODE_PRIVATE).edit().putString("goggles_ip", wifiIp.getText().toString().trim()).apply();
            MediaProjectionManager manager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            startActivityForResult(manager.createScreenCaptureIntent(), WIFI_CAPTURE_REQUEST);
        });
        wifiIp = new EditText(this);
        wifiIp.setSingleLine(true);
        wifiIp.setHint("Goggles-adres of ontvang-URL (optioneel)");
        wifiIp.setText(getPreferences(MODE_PRIVATE).getString("goggles_ip", ""));
        if (getIntent().hasExtra("wifi_ip")) wifiIp.setText(getIntent().getStringExtra("wifi_ip"));
        TextView eyepieceExplanation = new TextView(this);
        eyepieceExplanation.setText("Eyepiece-proef: de ontvanger moet al op de Goggles draaien en op het netwerk luisteren. "
                + "Deze knop start geen servicemodus op de bril. Gebruik alleen het lokale IP-adres van de Goggles.");
        eyepieceIp = new EditText(this);
        eyepieceIp.setSingleLine(true);
        eyepieceIp.setHint("Goggles-IP voor Eyepiece (experimenteel)");
        eyepieceIp.setText(getPreferences(MODE_PRIVATE).getString("eyepiece_ip", ""));
        Button eyepiece = new Button(this);
        eyepiece.setText("START EYEPIECE VIA NETWERK");
        eyepiece.setOnClickListener(v -> {
            stopService(new Intent(this, CaptureService.class));
            getPreferences(MODE_PRIVATE).edit().putString("eyepiece_ip", eyepieceIp.getText().toString().trim()).apply();
            MediaProjectionManager manager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            startActivityForResult(manager.createScreenCaptureIntent(), EYEPIECE_CAPTURE_REQUEST);
        });
        status = new TextView(this);
        status.setTextIsSelectable(true);
        layout.addView(discover);
        layout.addView(wifiIp);
        layout.addView(wifi);
        layout.addView(eyepieceExplanation);
        layout.addView(eyepieceIp);
        layout.addView(eyepiece);
        layout.addView(inspect);
        layout.addView(status);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        setContentView(scroll);
        showUsbStatus();
        inspect();
        onUsbIntent(getIntent());
    }

    @Override protected void onResume() {
        super.onResume();
        wifiStatusView.removeCallbacks(statusTicker);
        wifiStatusView.post(statusTicker);
    }

    @Override protected void onPause() {
        wifiStatusView.removeCallbacks(statusTicker);
        super.onPause();
    }

    @Override protected void onDestroy() {
        unregisterReceiver(usbPermission);
        super.onDestroy();
    }

    private void prepareUsbCapture() {
        UsbManager usb = getSystemService(UsbManager.class);
        UsbAccessory accessory = EyepieceUsbAccessory.find(usb);
        if (accessory == null) {
            CaptureService.wifiStatus = hasDjiAccessory(usb)
                    ? "DJI USB-aansluiting herkend. Voor beeld via USB moet Eyepiece op de bril draaien."
                    : "Eyepiece USB-bridge niet gevonden. Start de bridge aan de hostkant.";
        } else if (usb.hasPermission(accessory)) {
            requestUsbCapture();
        } else {
            PendingIntent permission = PendingIntent.getBroadcast(this, 0,
                    new Intent(USB_PERMISSION).setPackage(getPackageName()),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
            usb.requestPermission(accessory, permission);
        }
    }

    private void chooseHostDevice() {
        UsbManager usb = getSystemService(UsbManager.class);
        UsbDevice[] devices = usb.getDeviceList().values().stream()
                .sorted(Comparator.comparing(UsbDevice::getDeviceName))
                .toArray(UsbDevice[]::new);
        if (devices.length == 0) {
            showHostResult(usb.getAccessoryList() != null
                    ? "De Fold is nu USB-accessoire. Sluit voor de hostproef een USB-muis aan met OTG."
                    : "Geen USB-apparaat gevonden. Sluit een USB-muis aan met OTG.");
            return;
        }
        if (devices.length == 1) {
            requestHostDevice(usb, devices[0]);
            return;
        }
        String[] labels = new String[devices.length];
        for (int i = 0; i < devices.length; i++) {
            labels[i] = hostDeviceLabel(devices[i]) + " (" + devices[i].getDeviceName() + ")";
        }
        new AlertDialog.Builder(this).setTitle("Kies het testapparaat")
                .setItems(labels, (dialog, index) -> requestHostDevice(usb, devices[index]))
                .setNegativeButton("Annuleren", null).show();
    }

    private void requestHostDevice(UsbManager usb, UsbDevice device) {
        if (usb.hasPermission(device)) {
            readHostDevice(usb, device);
            return;
        }
        pendingHostDevice = device;
        PendingIntent permission = PendingIntent.getBroadcast(this, 1,
                new Intent(USB_HOST_PERMISSION).setPackage(getPackageName()),
                PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
        try {
            usb.requestPermission(device, permission);
        } catch (SecurityException e) {
            pendingHostDevice = null;
            showHostResult("Android geeft de app geen toegang tot " + hostDeviceLabel(device) + ".");
        }
    }

    private void readHostDevice(UsbManager usb, UsbDevice device) {
        new Thread(() -> {
            String result;
            try {
                UsbDevice attached = usb.getDeviceList().get(device.getDeviceName());
                if (!device.equals(attached) || !usb.hasPermission(device)) {
                    throw new IllegalStateException("Het apparaat is losgekoppeld of de toestemming is ingetrokken.");
                }
                UsbDeviceConnection connection = usb.openDevice(device);
                if (connection == null) throw new IllegalStateException("Android kon het USB-apparaat niet openen.");
                try {
                    byte[] info = connection.getRawDescriptors();
                    if (info == null || info.length < 18 || info[0] != 18 || info[1] != 1
                            || usbId(info, 8) != device.getVendorId() || usbId(info, 10) != device.getProductId()) {
                        throw new IllegalStateException("De apparaatbeschrijving kon niet worden bevestigd.");
                    }
                    result = "USB-host bevestigd. De Fold kon " + hostDeviceLabel(device)
                            + " openen en de apparaatbeschrijving lezen.";
                } finally {
                    connection.close();
                }
            } catch (RuntimeException e) {
                result = "USB-hostproef gestopt. " + e.getMessage();
            }
            String message = result;
            runOnUiThread(() -> {
                if (!isDestroyed()) showHostResult(message);
            });
        }, "UsbHostProbe").start();
    }

    private static int usbId(byte[] descriptor, int offset) {
        return (descriptor[offset] & 0xff) | ((descriptor[offset + 1] & 0xff) << 8);
    }

    private static String hostDeviceLabel(UsbDevice device) {
        String name = device.getProductName();
        return String.format(Locale.ROOT, "%s [%04x:%04x]",
                name == null || name.isBlank() ? "USB-apparaat" : name,
                device.getVendorId(), device.getProductId());
    }

    private void showHostResult(String message) {
        hostResultView.setText(message);
        hostResultView.setVisibility(View.VISIBLE);
        Log.i("GogglesProbe", message);
    }

    private void requestUsbCapture() {
        stopService(new Intent(this, CaptureService.class));
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        startActivityForResult(manager.createScreenCaptureIntent(), EYEPIECE_USB_CAPTURE_REQUEST);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (wifiIp != null && intent.hasExtra("wifi_ip")) wifiIp.setText(intent.getStringExtra("wifi_ip"));
        inspect();
        onUsbIntent(intent);
    }

    private void onUsbIntent(Intent intent) {
        if (intent == null) return;
        UsbManager usb = getSystemService(UsbManager.class);
        if (UsbManager.ACTION_USB_ACCESSORY_ATTACHED.equals(intent.getAction())) {
            if (hasDjiAccessory(usb)) {
                Log.i("GogglesProbe", "Android heeft de DJI USB-aansluiting in Goggles WiFi proef geopend");
            }
            return;
        }
        if (!UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) return;
        UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        if (device == null || device.getVendorId() != 0x2ca3 || device.getProductId() != 0x0020) return;
        String message = "DJI USB aangesloten: " + device.getDeviceName()
                + ", product=" + device.getProductName()
                + ", toestemming=" + usb.hasPermission(device);
        Log.i("GogglesProbe", message);
        status.append("\n" + message);
    }

    private static boolean isDjiAccessory(UsbAccessory accessory) {
        return "DJI".equals(accessory.getManufacturer())
                && "com.dji.logiclink".equals(accessory.getModel());
    }

    private static boolean hasDjiAccessory(UsbManager usb) {
        UsbAccessory[] accessories = usb.getAccessoryList();
        if (accessories != null) {
            for (UsbAccessory accessory : accessories) {
                if (isDjiAccessory(accessory)) return true;
            }
        }
        return false;
    }

    private void showUsbStatus() {
        UsbManager usb = getSystemService(UsbManager.class);
        String message;
        if (EyepieceUsbAccessory.find(usb) != null) {
            message = "Eyepiece USB-bridge gevonden. Start de USB-proef om beeld te testen.";
        } else if (hasDjiAccessory(usb)) {
            message = "DJI-verbinding herkend. De Eyepiece USB-ontvanger is nog niet beschikbaar.";
        } else {
            boolean djiDevice = usb.getDeviceList().values().stream()
                    .anyMatch(d -> d.getVendorId() == 0x2ca3 && d.getProductId() == 0x0020);
            message = djiDevice ? "DJI USB-apparaat gevonden. De Eyepiece USB-ontvanger is nog niet beschikbaar."
                    : "Geen DJI- of Eyepiece-verbinding gevonden.";
        }
        String label = "USB · " + message;
        if (!label.contentEquals(usbStatusView.getText())) usbStatusView.setText(label);
    }

    private void inspect() {
        StringBuilder report = new StringBuilder("Android ").append(android.os.Build.VERSION.RELEASE)
                .append(" (API ").append(android.os.Build.VERSION.SDK_INT).append(")\n\n");
        UsbManager usb = (UsbManager) getSystemService(Context.USB_SERVICE);
        UsbAccessory[] accessories = usb.getAccessoryList();
        if (EyepieceUsbAccessory.find(usb) != null) report.append("Eyepiece USB-bridge gevonden\n\n");
        boolean foundAccessory = false;
        if (accessories != null) {
            for (UsbAccessory accessory : accessories) {
                if (!"DJI".equalsIgnoreCase(accessory.getManufacturer())) continue;
                foundAccessory = true;
                report.append("DJI Android-accessoire gevonden\n")
                        .append("Model: ").append(accessory.getModel()).append('\n')
                        .append("Omschrijving: ").append(accessory.getDescription()).append('\n')
                        .append("App-toestemming: ").append(usb.hasPermission(accessory) ? "ja" : "nee").append('\n');
                if (isDjiAccessory(accessory)) {
                    report.append("Android kan deze aansluiting openen met Goggles WiFi proef.\n")
                            .append("Voor beeld via USB moet Eyepiece op de bril draaien.\n");
                }
                report.append('\n');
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
        report.append("\nWiFi-test: ").append(CaptureService.wifiStatus);
        status.setText(report.toString());
        Log.i("GogglesProbe", report.toString());
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if ((requestCode != WIFI_CAPTURE_REQUEST && requestCode != EYEPIECE_CAPTURE_REQUEST
                && requestCode != EYEPIECE_USB_CAPTURE_REQUEST)
                || resultCode != RESULT_OK || data == null) return;
        Intent service = new Intent(this, CaptureService.class);
        service.putExtra(CaptureService.RESULT_CODE, resultCode);
        service.putExtra(CaptureService.RESULT_DATA, data);
        if (requestCode == WIFI_CAPTURE_REQUEST) {
            service.putExtra(CaptureService.WIFI_MODE, true);
            service.putExtra(CaptureService.WIFI_TARGET_IP, wifiIp.getText().toString().trim());
        } else {
            service.putExtra(CaptureService.EYEPIECE_MODE, true);
            if (requestCode == EYEPIECE_USB_CAPTURE_REQUEST) {
                service.putExtra(CaptureService.EYEPIECE_USB, true);
            } else {
                service.putExtra(CaptureService.EYEPIECE_TARGET_IP, eyepieceIp.getText().toString().trim());
            }
        }
        startForegroundService(service);
        status.append(requestCode == WIFI_CAPTURE_REQUEST
                ? "\nWiFi-schermtest gestart; controleer het beeld in de bril."
                : "\nEyepiece-proef gestart; controleer de status hierboven.");
    }
}
