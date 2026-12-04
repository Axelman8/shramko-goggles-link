package org.shramko.goggleslink.probe;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.input.InputManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.util.Comparator;
import java.util.Locale;
import org.shramko.goggleslink.probe.ProbeDashboard.Page;

public final class MainActivity extends Activity {
    private static final int WIFI_CAPTURE_REQUEST = 8;
    private static final int EYEPIECE_CAPTURE_REQUEST = 9;
    private static final int EYEPIECE_USB_CAPTURE_REQUEST = 10;
    private static final long USB_CAPTURE_WAIT_MS = 10_000;
    private static final String USB_PERMISSION = "org.shramko.goggleslink.probe.USB_PERMISSION";
    private static final String USB_HOST_PERMISSION = "org.shramko.goggleslink.probe.USB_HOST_PERMISSION";
    private static final String USB_ADB_CHECK_PERMISSION = "org.shramko.goggleslink.probe.USB_ADB_CHECK_PERMISSION";
    private final BroadcastReceiver usbPermission = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            UsbManager usb = getSystemService(UsbManager.class);
            if (USB_ADB_CHECK_PERMISSION.equals(intent.getAction())) {
                UsbDevice requested = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
                UsbDevice selected = pendingAdbCheckDevice;
                pendingAdbCheckDevice = null;
                if (requested != null && requested.equals(selected)
                        && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        && usb.hasPermission(requested)) {
                    verifyAdbAuthorization(usb, selected);
                } else if (selected != null) {
                    showHostResult("Geen USB-toestemming voor de ADB-verbindingscontrole.");
                }
                return;
            }
            if (USB_HOST_PERMISSION.equals(intent.getAction())) {
                UsbDevice requested = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
                UsbDevice selected = pendingHostDevice;
                pendingHostDevice = null;
                if (requested != null && requested.equals(selected)
                        && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        && usb.hasPermission(requested)) {
                    if (pendingUsbCapture) {
                        pendingUsbCapture = false;
                        requestUsbCapture(requested.getDeviceName());
                    } else {
                        readHostDevice(usb, selected);
                    }
                } else {
                    if (pendingUsbCapture) {
                        CaptureService.wifiStatus = "Geen USB-toestemming voor de DJI ADB-interface";
                    }
                    pendingUsbCapture = false;
                    showHostResult("Geen toestemming om het USB-apparaat te openen.");
                }
                return;
            }
            UsbAccessory requested = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory.class);
            if (requested != null && requested.equals(EyepieceUsbAccessory.find(usb))
                    && intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    && usb.hasPermission(requested)) {
                requestUsbCapture(null);
            } else {
                CaptureService.wifiStatus = "Geen toegang tot de Eyepiece USB-bridge";
            }
        }
    };
    private TextView status;
    private TextView usbStatusView;
    private TextView hostResultView;
    private UsbDevice pendingHostDevice;
    private UsbDevice pendingAdbCheckDevice;
    private boolean checkingAdbAuthorization;
    private final ConnectionTask adbCheck = new ConnectionTask();
    private boolean pendingUsbCapture;
    private String usbCaptureDeviceName;
    private long usbCaptureDeadline;
    private ProbeDashboard dashboard;
    private Page selectedPage = Page.HOME;
    private final OnBackInvokedCallback backToOverview = () -> openPage(Page.HOME);
    private EditText wifiIp;
    private EditText eyepieceIp;
    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            if (usbCaptureDeadline != 0) checkUsbCapture();
            showUsbStatus();
            showSessionStatus();
            dashboard.root.postDelayed(this, 1000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        IntentFilter permissions = new IntentFilter(USB_PERMISSION);
        permissions.addAction(USB_HOST_PERMISSION);
        permissions.addAction(USB_ADB_CHECK_PERMISSION);
        registerReceiver(usbPermission, permissions, Context.RECEIVER_NOT_EXPORTED);
        dashboard = new ProbeDashboard(this, this::openPage, this::stopCapture);
        usbStatusView = dashboard.addText(Page.USB, "");
        usbStatusView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        dashboard.addAction(Page.USB, "Start Eyepiece via USB (proef)", true, this::prepareUsbCapture);
        dashboard.addAction(Page.USB, "Test USB-host", false, this::chooseHostDevice);
        hostResultView = dashboard.addText(Page.USB, "");
        hostResultView.setVisibility(View.GONE);
        hostResultView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        dashboard.addText(Page.WIRELESS, "Open Meer › Wireless Streaming in de Goggles. Verbind de bril met dezelfde wifi of de hotspot van de Fold. Houd rekening met enkele seconden vertraging.");
        dashboard.addAction(Page.WIRELESS, "Zoek Goggles op wifi", false, this::discoverGoggles);
        wifiIp = dashboard.addAddress(Page.WIRELESS, "Goggles-adres (optioneel)", "IP-adres of ontvang-URL");
        wifiIp.setText(getPreferences(MODE_PRIVATE).getString("goggles_ip", ""));
        if (getIntent().hasExtra("wifi_ip")) wifiIp.setText(getIntent().getStringExtra("wifi_ip"));
        dashboard.addAction(Page.WIRELESS, "Start draadloos scherm", true,
                () -> requestNetworkCapture(wifiIp, "goggles_ip", WIFI_CAPTURE_REQUEST));

        dashboard.addText(Page.NETWORK, "Start eerst de Eyepiece-ontvanger op de Goggles en gebruik daarna het lokale IP-adres.");
        eyepieceIp = dashboard.addAddress(Page.NETWORK, "Eyepiece-adres", "Lokaal IP-adres");
        eyepieceIp.setText(getPreferences(MODE_PRIVATE).getString("eyepiece_ip", ""));
        dashboard.addAction(Page.NETWORK, "Start Eyepiece via netwerk", true,
                () -> requestNetworkCapture(eyepieceIp, "eyepiece_ip", EYEPIECE_CAPTURE_REQUEST));

        dashboard.addAction(Page.DIAGNOSIS, "Controleer verbinding en status", false, this::inspect);
        status = dashboard.addText(Page.DIAGNOSIS, "");
        status.setTextIsSelectable(true);
        setContentView(dashboard.root);
        showUsbStatus();
        showSessionStatus();
        inspect();
        Page initialPage = getIntent().hasExtra("wifi_ip") ? Page.WIRELESS : Page.HOME;
        if (state != null) {
            initialPage = Page.valueOf(state.getString("page", Page.HOME.name()));
            wifiIp.setText(state.getString("wifiAddress", wifiIp.getText().toString()));
            eyepieceIp.setText(state.getString("eyepieceAddress", eyepieceIp.getText().toString()));
            pendingHostDevice = state.getParcelable("pendingHostDevice", UsbDevice.class);
            pendingAdbCheckDevice = state.getParcelable("pendingAdbCheckDevice", UsbDevice.class);
            pendingUsbCapture = state.getBoolean("pendingUsbCapture");
            usbCaptureDeviceName = state.getString("usbCaptureDeviceName");
            usbCaptureDeadline = state.getLong("usbCaptureDeadline");
            String hostResult = state.getString("hostResult");
            if (hostResult != null) showHostResult(hostResult);
        }
        openPage(initialPage);
        if (state == null) {
            onUsbIntent(getIntent());
            prepareStartupAdbCheck();
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("page", selectedPage.name());
        state.putString("wifiAddress", wifiIp.getText().toString());
        state.putString("eyepieceAddress", eyepieceIp.getText().toString());
        state.putParcelable("pendingHostDevice", pendingHostDevice);
        state.putParcelable("pendingAdbCheckDevice", pendingAdbCheckDevice);
        state.putBoolean("pendingUsbCapture", pendingUsbCapture);
        state.putString("usbCaptureDeviceName", usbCaptureDeviceName);
        state.putLong("usbCaptureDeadline", usbCaptureDeadline);
        if (hostResultView.getVisibility() == View.VISIBLE) {
            state.putString("hostResult", hostResultView.getText().toString());
        }
    }

    private void openPage(Page page) {
        View focused = getCurrentFocus();
        if (focused instanceof EditText) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focused.getWindowToken(), 0);
        }
        if (page == Page.HOME && selectedPage != Page.HOME) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backToOverview);
        } else if (page != Page.HOME && selectedPage == Page.HOME) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backToOverview);
        }
        selectedPage = page;
        if (page == Page.DIAGNOSIS) inspect();
        dashboard.show(page);
    }

    @Override protected void onResume() {
        super.onResume();
        dashboard.root.removeCallbacks(statusTicker);
        dashboard.root.post(statusTicker);
    }

    @Override protected void onPause() {
        dashboard.root.removeCallbacks(statusTicker);
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (selectedPage != Page.HOME) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backToOverview);
        }
        unregisterReceiver(usbPermission);
        adbCheck.close();
        super.onDestroy();
    }

    private void stopCapture() {
        if (usbCaptureDeadline != 0) {
            usbCaptureDeadline = 0;
            CaptureService.wifiStatus = "Wachten op USB gestopt";
            showSessionStatus();
        }
        if (stopService(new Intent(this, CaptureService.class))) {
            CaptureService.wifiStatus = "Schermdeling gestopt";
            showSessionStatus();
        }
    }

    private void showSessionStatus() {
        String label = "Sessie · " + CaptureService.wifiStatus;
        if (!label.contentEquals(dashboard.sessionStatus.getText())) dashboard.sessionStatus.setText(label);
    }

    private void discoverGoggles() {
        CaptureService.wifiStatus = "Zoekt Goggles 3…";
        new Thread(() -> {
            try {
                DlnaCast target = DlnaCast.discover(this, "");
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    wifiIp.setText(target.descriptionUrl.toString());
                    CaptureService.wifiStatus = target.name + " gevonden. Start het draadloze scherm.";
                });
            } catch (Exception e) {
                CaptureService.wifiStatus = "Zoeken mislukt: " + e.getMessage();
                Log.w("GogglesProbe", "WiFi-zoekactie mislukt", e);
            }
        }, "GogglesWifiProbe").start();
    }

    private void requestNetworkCapture(EditText address, String preference, int request) {
        usbCaptureDeadline = 0;
        stopService(new Intent(this, CaptureService.class));
        getPreferences(MODE_PRIVATE).edit().putString(preference, address.getText().toString().trim()).apply();
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        startActivityForResult(manager.createScreenCaptureIntent(), request);
    }

    private void prepareUsbCapture() {
        if (pendingHostDevice != null) return;
        if (pendingAdbCheckDevice != null || checkingAdbAuthorization) {
            showHostResult("Wacht tot de ADB-verbindingscontrole klaar is.");
            return;
        }
        usbCaptureDeadline = SystemClock.elapsedRealtime() + USB_CAPTURE_WAIT_MS;
        CaptureService.wifiStatus = "Wacht op de DJI ADB-interface of het Eyepiece USB-accessoire…";
        checkUsbCapture();
        showSessionStatus();
    }

    private void checkUsbCapture() {
        if (usbCaptureDeadline == 0) return;
        if (SystemClock.elapsedRealtime() >= usbCaptureDeadline) {
            usbCaptureDeadline = 0;
            CaptureService.wifiStatus = "Geen DJI ADB-interface of Eyepiece USB-accessoire gevonden binnen 10 seconden.";
            return;
        }
        UsbManager usb = getSystemService(UsbManager.class);
        UsbDevice[] adbDevices = usb.getDeviceList().values().stream()
                .filter(UsbAdbBridge::hasAdbInterface)
                .sorted(Comparator.comparing(UsbDevice::getDeviceName))
                .toArray(UsbDevice[]::new);
        if (adbDevices.length > 0) {
            usbCaptureDeadline = 0;
            if (adbDevices.length == 1) {
                prepareAdbCapture(usb, adbDevices[0]);
            } else {
                String[] labels = new String[adbDevices.length];
                for (int i = 0; i < adbDevices.length; i++) {
                    labels[i] = hostDeviceLabel(adbDevices[i]) + " (" + adbDevices[i].getDeviceName() + ")";
                }
                CaptureService.wifiStatus = "Kies de DJI USB-verbinding.";
                new AlertDialog.Builder(this).setTitle("Kies de DJI USB-verbinding")
                        .setItems(labels, (dialog, index) -> prepareAdbCapture(usb, adbDevices[index]))
                        .setOnCancelListener(dialog -> CaptureService.wifiStatus = "USB-proef geannuleerd")
                        .show();
            }
            return;
        }
        UsbAccessory accessory = EyepieceUsbAccessory.find(usb);
        if (accessory == null) return;
        usbCaptureDeadline = 0;
        if (usb.hasPermission(accessory)) {
            requestUsbCapture(null);
        } else {
            CaptureService.wifiStatus = "Wacht op USB-toestemming voor het Eyepiece-accessoire";
            PendingIntent permission = PendingIntent.getBroadcast(this, 0,
                    new Intent(USB_PERMISSION).setPackage(getPackageName()),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
            usb.requestPermission(accessory, permission);
        }
    }

    private void prepareAdbCapture(UsbManager usb, UsbDevice selected) {
        UsbDevice adb = usb.getDeviceList().get(selected.getDeviceName());
        if (!selected.equals(adb) || !UsbAdbBridge.hasAdbInterface(adb)) {
            CaptureService.wifiStatus = "De gekozen DJI ADB-interface is verdwenen. Start de USB-proef opnieuw.";
            return;
        }
        try {
            if (usb.hasPermission(adb)) {
                requestUsbCapture(adb.getDeviceName());
            } else {
                CaptureService.wifiStatus = "Wacht op USB-toestemming voor de DJI ADB-interface";
                pendingHostDevice = adb;
                pendingUsbCapture = true;
                PendingIntent permission = PendingIntent.getBroadcast(this, 1,
                        new Intent(USB_HOST_PERMISSION).setPackage(getPackageName()),
                        PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
                usb.requestPermission(adb, permission);
            }
        } catch (SecurityException e) {
            pendingHostDevice = null;
            pendingUsbCapture = false;
            CaptureService.wifiStatus = "Android geeft de app geen toegang tot de gekozen DJI ADB-interface.";
        }
    }

    private void prepareStartupAdbCheck() {
        if (usbCaptureDeadline != 0 || pendingHostDevice != null || pendingAdbCheckDevice != null
                || checkingAdbAuthorization) return;
        UsbManager usb = getSystemService(UsbManager.class);
        UsbDevice[] devices = usb.getDeviceList().values().stream()
                .filter(UsbAdbBridge::hasAdbInterface)
                .limit(2)
                .toArray(UsbDevice[]::new);
        if (devices.length != 1) return;
        UsbDevice selected = devices[0];
        if (usb.hasPermission(selected)) {
            verifyAdbAuthorization(usb, selected);
            return;
        }
        pendingAdbCheckDevice = selected;
        PendingIntent permission = PendingIntent.getBroadcast(this, 2,
                new Intent(USB_ADB_CHECK_PERMISSION).setPackage(getPackageName()),
                PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
        try {
            usb.requestPermission(selected, permission);
        } catch (SecurityException error) {
            pendingAdbCheckDevice = null;
            showHostResult("Android geeft de app geen toegang tot de gekozen DJI ADB-interface.");
        }
    }

    private void verifyAdbAuthorization(UsbManager usb, UsbDevice selected) {
        checkingAdbAuthorization = true;
        showHostResult("Controleert DJI USB-ADB. Bevestig zo nodig de RSA-sleutel op de bril.");
        adbCheck.check(() -> {
            String result;
            try {
                UsbAdbBridge.verifyAuthorization(getApplicationContext(), usb, selected.getDeviceName());
                result = "DJI USB-ADB geautoriseerd.";
            } catch (Exception error) {
                result = "ADB-verbindingscontrole mislukt: " + error.getMessage();
            }
            String message = result;
            runOnUiThread(() -> {
                checkingAdbAuthorization = false;
                if (!isDestroyed()) showHostResult(message);
            });
        });
    }

    private void chooseHostDevice() {
        UsbManager usb = getSystemService(UsbManager.class);
        UsbDevice[] devices = usb.getDeviceList().values().stream()
                .sorted(Comparator.comparing(UsbDevice::getDeviceName))
                .toArray(UsbDevice[]::new);
        if (devices.length == 0) {
            showHostResult(emptyHostResult(usb));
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

    private String emptyHostResult(UsbManager usb) {
        String advice = " Test de USB-toegang van de app met een USB-stick via OTG.";
        if (usb.getAccessoryList() != null) {
            return "Android ziet de Fold als USB-accessoire." + advice;
        }
        InputManager input = getSystemService(InputManager.class);
        for (int id : input.getInputDeviceIds()) {
            InputDevice device = input.getInputDevice(id);
            if (device != null && device.isExternal() && !device.isVirtual()
                    && (device.supportsSource(InputDevice.SOURCE_MOUSE)
                            || device.supportsSource(InputDevice.SOURCE_MOUSE_RELATIVE))) {
                return "Android ziet een externe muis. Voor de app verschijnt er geen USB-apparaat."
                        + advice;
            }
        }
        return "Er is geen USB-apparaat beschikbaar voor de app." + advice;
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

    private void requestUsbCapture(String deviceName) {
        usbCaptureDeviceName = deviceName;
        CaptureService.wifiStatus = "Wacht op toestemming voor schermdeling";
        stopService(new Intent(this, CaptureService.class));
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        startActivityForResult(manager.createScreenCaptureIntent(), EYEPIECE_USB_CAPTURE_REQUEST);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.hasExtra("wifi_ip")) {
            wifiIp.setText(intent.getStringExtra("wifi_ip"));
            openPage(Page.WIRELESS);
        }
        inspect();
        onUsbIntent(intent);
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())
                || UsbManager.ACTION_USB_ACCESSORY_ATTACHED.equals(intent.getAction())) {
            if (usbCaptureDeadline != 0) {
                checkUsbCapture();
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) {
                prepareStartupAdbCheck();
            }
        }
    }

    private void onUsbIntent(Intent intent) {
        if (intent == null) return;
        UsbManager usb = getSystemService(UsbManager.class);
        if (UsbManager.ACTION_USB_ACCESSORY_ATTACHED.equals(intent.getAction())) {
            if (hasDjiAccessory(usb) || EyepieceUsbAccessory.find(usb) != null) openPage(Page.USB);
            if (hasDjiAccessory(usb)) {
                Log.i("GogglesProbe", "Android heeft de DJI USB-aansluiting in Goggles WiFi proef geopend");
            }
            return;
        }
        if (!UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) return;
        UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
        if (device == null || device.getVendorId() != 0x2ca3 || device.getProductId() != 0x0020) return;
        openPage(Page.USB);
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
            boolean adbDevice = UsbAdbBridge.find(usb) != null;
            boolean djiDevice = usb.getDeviceList().values().stream()
                    .anyMatch(d -> d.getVendorId() == 0x2ca3 && d.getProductId() == 0x0020);
            message = adbDevice ? "DJI ADB-interface gevonden. Start Eyepiece via USB om te verbinden."
                    : djiDevice ? "DJI USB-apparaat gevonden. De Eyepiece USB-ontvanger is nog niet beschikbaar."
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
        if (UsbAdbBridge.find(usb) != null) report.append("DJI ADB-interface gevonden voor USB-Eyepiece.\n");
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
        String deviceName = null;
        if (requestCode == EYEPIECE_USB_CAPTURE_REQUEST) {
            deviceName = usbCaptureDeviceName;
            usbCaptureDeviceName = null;
            if (resultCode != RESULT_OK || data == null) {
                CaptureService.wifiStatus = "USB-proef geannuleerd";
            }
        }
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
                service.putExtra(CaptureService.EYEPIECE_USB_DEVICE_NAME, deviceName);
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
