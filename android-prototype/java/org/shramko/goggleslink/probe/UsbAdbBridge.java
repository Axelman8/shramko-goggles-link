package org.shramko.goggleslink.probe;

import android.content.Context;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.util.Base64;
import com.tananaev.adblib.AdbBase64;
import com.tananaev.adblib.AdbConnection;
import com.tananaev.adblib.AdbCrypto;
import com.tananaev.adblib.AdbStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.concurrent.TimeUnit;

/**
 * A standard, permission-gated ADB client over an already authorized USB link.
 * It does not enable service mode or run commands on the remote device.
 */

final class UsbAdbBridge {
    static final int DJI_VENDOR_ID = 0x2ca3;
    static final int DJI_PRODUCT_ID = 0x0020;
    private static final int ADB_CLASS = 0xff;
    private static final int ADB_SUBCLASS = 0x42;
    private static final int ADB_PROTOCOL = 0x01;
    private static final int TRANSFER_SIZE = 16 * 1024;
    private static final int TRANSFER_TIMEOUT_MS = 1000;
    private static final int AUTHORIZATION_TIMEOUT_MS = 15_000;
    private static final int RECONNECT_ATTEMPTS = 5;

    private static final AdbBase64 BASE64 = value ->
            Base64.encodeToString(value, Base64.NO_WRAP);

    static UsbDevice find(UsbManager manager) {
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (hasAdbInterface(device)) return device;
        }
        return null;
    }

    static boolean hasAdbInterface(UsbDevice device) {
        return device != null && device.getVendorId() == DJI_VENDOR_ID
                && device.getProductId() == DJI_PRODUCT_ID && findInterface(device) != null;
    }

    static EyepieceClient.Link open(Context context, String deviceName) throws Exception {
        UsbManager manager = context.getSystemService(UsbManager.class);
        if (manager == null) throw new IOException("Android USB-service ontbreekt");
        SessionHolder holder = new SessionHolder(context, manager, deviceName);
        holder.open();
        return new EyepieceClient.Link(
                new ReconnectingInputStream(holder),
                new ReconnectingOutputStream(holder),
                holder::close,
                "USB-ADB");
    }

    private static EndpointPair findInterface(UsbDevice device) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface usbInterface = device.getInterface(i);
            if (usbInterface.getInterfaceClass() != ADB_CLASS
                    || usbInterface.getInterfaceSubclass() != ADB_SUBCLASS
                    || usbInterface.getInterfaceProtocol() != ADB_PROTOCOL) continue;
            UsbEndpoint input = null;
            UsbEndpoint output = null;
            for (int j = 0; j < usbInterface.getEndpointCount(); j++) {
                UsbEndpoint endpoint = usbInterface.getEndpoint(j);
                if (endpoint.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (endpoint.getDirection() == UsbConstants.USB_DIR_IN) input = endpoint;
                if (endpoint.getDirection() == UsbConstants.USB_DIR_OUT) output = endpoint;
            }
            if (input != null && output != null) return new EndpointPair(usbInterface, input, output);
        }
        return null;
    }

    private static synchronized AdbCrypto loadOrCreateKeys(Context context) throws Exception {
        File directory = context.getFilesDir();
        File privateKey = new File(directory, "usb-adb-private.key");
        File publicKey = new File(directory, "usb-adb-public.key");
        if (privateKey.isFile() && publicKey.isFile() && privateKey.length() > 0 && publicKey.length() > 0) {
            return AdbCrypto.loadAdbKeyPair(BASE64, privateKey, publicKey);
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(AdbCrypto.KEY_LENGTH_BITS);
        KeyPair pair = generator.generateKeyPair();
        writeKey(privateKey, pair.getPrivate().getEncoded());
        writeKey(publicKey, pair.getPublic().getEncoded());
        return AdbCrypto.loadAdbKeyPair(BASE64, privateKey, publicKey);
    }

    private static void writeKey(File file, byte[] bytes) throws IOException {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(bytes);
        }
    }

    private static final class SessionHolder {
        private final Context context;
        private final UsbManager manager;
        private final String deviceName;
        private Session session;
        private boolean closed;

        SessionHolder(Context context, UsbManager manager, String deviceName) {
            this.context = context.getApplicationContext();
            this.manager = manager;
            this.deviceName = deviceName;
        }

        synchronized void open() throws Exception {
            if (closed) throw new IOException("USB-ADB-brug is gesloten");
            Exception last = null;
            for (int attempt = 0; attempt < RECONNECT_ATTEMPTS; attempt++) {
                try {
                    session = openSession(context, manager, deviceName);
                    return;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("USB-ADB-verbinding onderbroken", interrupted);
                } catch (Exception error) {
                    last = error;
                    if (attempt + 1 == RECONNECT_ATTEMPTS) break;
                    try { Thread.sleep(200L * (attempt + 1)); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("USB-ADB-verbinding onderbroken", interrupted);
                    }
                }
            }
            throw last == null ? new IOException("USB-ADB openen mislukt") : last;
        }

        synchronized Session current() throws IOException {
            if (closed || session == null) throw new IOException("USB-ADB-brug is niet verbonden");
            return session;
        }

        synchronized void reconnect() throws IOException {
            if (closed) throw new IOException("USB-ADB-brug is gesloten");
            closeSession();
            try {
                open();
            } catch (Exception error) {
                throw new IOException("USB-ADB opnieuw verbinden mislukt", error);
            }
        }

        synchronized void close() {
            closed = true;
            closeSession();
        }

        private void closeSession() {
            if (session == null) return;
            try { session.close(); } catch (Exception ignored) { }
            session = null;
        }
    }

    static void verifyAuthorization(Context context, UsbManager manager, String deviceName) throws Exception {
        try (UsbSocket socket = openSocket(manager, deviceName, false, AUTHORIZATION_TIMEOUT_MS);
             AdbConnection adb = AdbConnection.create(socket, loadOrCreateKeys(context))) {
            if (!adb.connect(AUTHORIZATION_TIMEOUT_MS, TimeUnit.MILLISECONDS, false)) {
                throw new IOException("Geen ADB-bevestiging binnen 15 seconden");
            }
        }
    }

    private static UsbSocket openSocket(UsbManager manager, String deviceName, boolean force,
                                        int readTimeoutMs) throws IOException {
        UsbDevice device = manager.getDeviceList().get(deviceName);
        if (!hasAdbInterface(device)) throw new IOException("De gekozen DJI ADB-interface is niet beschikbaar");
        if (!manager.hasPermission(device)) throw new IOException("USB-toestemming voor ADB ontbreekt");
        EndpointPair endpoints = findInterface(device);
        if (endpoints == null) throw new IOException("Geen ADB bulk-interface gevonden");
        UsbDeviceConnection connection = manager.openDevice(device);
        if (connection == null) throw new IOException("Android kon de ADB-interface niet openen");
        if (!connection.claimInterface(endpoints.usbInterface, force)) {
            connection.close();
            throw new IOException("ADB-interface kon niet worden geclaimd");
        }
        return new UsbSocket(connection, endpoints, readTimeoutMs);
    }

    private static Session openSession(Context context, UsbManager manager, String deviceName) throws Exception {
        UsbSocket socket = openSocket(manager, deviceName, true, TRANSFER_TIMEOUT_MS);
        try {
            AdbConnection adb = AdbConnection.create(socket, loadOrCreateKeys(context));
            adb.connect();
            AdbStream stream = adb.open("tcp:42420");
            return new Session(adb, stream, socket);
        } catch (Exception error) {
            socket.close();
            throw error;
        }
    }

    private static final class Session implements AutoCloseable {
        final AdbConnection connection;
        final AdbStream stream;
        final UsbSocket socket;

        Session(AdbConnection connection, AdbStream stream, UsbSocket socket) {
            this.connection = connection;
            this.stream = stream;
            this.socket = socket;
        }

        @Override public void close() throws IOException {
            try { stream.close(); } finally {
                try { connection.close(); } finally { socket.close(); }
            }
        }
    }

    private static final class UsbSocket extends Socket {
        private final UsbDeviceConnection connection;
        private final EndpointPair endpoints;
        private final int readTimeoutMs;
        private final InputStream input;
        private final OutputStream output;
        private volatile boolean closed;

        UsbSocket(UsbDeviceConnection connection, EndpointPair endpoints, int readTimeoutMs) {
            this.connection = connection;
            this.endpoints = endpoints;
            this.readTimeoutMs = readTimeoutMs;
            this.input = new UsbInputStream();
            this.output = new UsbOutputStream();
        }

        @Override public InputStream getInputStream() { return input; }
        @Override public OutputStream getOutputStream() { return output; }
        @Override public void setTcpNoDelay(boolean on) { }
        @Override public boolean isClosed() { return closed; }

        @Override public void close() {
            if (closed) return;
            closed = true;
            connection.releaseInterface(endpoints.usbInterface);
            connection.close();
        }

        private final class UsbInputStream extends InputStream {
            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                if (closed) return -1;
                if (length == 0) return 0;
                while (!closed) {
                    int count = connection.bulkTransfer(endpoints.input, buffer, offset,
                            Math.min(length, TRANSFER_SIZE), readTimeoutMs);
                    if (count > 0) return count;
                    if (count < 0) throw new IOException("USB-ADB lezen mislukt");
                }
                return -1;
            }
        }

        private final class UsbOutputStream extends OutputStream {
            @Override public void write(int value) throws IOException {
                write(new byte[] {(byte) value}, 0, 1);
            }

            @Override public void write(byte[] buffer, int offset, int length) throws IOException {
                if (closed) throw new IOException("USB-ADB-socket is gesloten");
                int position = offset;
                int remaining = length;
                while (remaining > 0) {
                    int count = connection.bulkTransfer(endpoints.output, buffer, position,
                            Math.min(remaining, TRANSFER_SIZE), TRANSFER_TIMEOUT_MS);
                    if (count <= 0) throw new IOException("USB-ADB schrijven mislukt");
                    position += count;
                    remaining -= count;
                }
            }
        }
    }

    private record EndpointPair(UsbInterface usbInterface, UsbEndpoint input, UsbEndpoint output) { }

    private static final class ReconnectingInputStream extends InputStream {
        private final SessionHolder holder;
        private SessionInputStream input;
        private Session session;
        ReconnectingInputStream(SessionHolder holder) { this.holder = holder; }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            IOException last = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    Session current = holder.current();
                    if (input == null || session != current) {
                        session = current;
                        input = new SessionInputStream(current.stream);
                    }
                    return input.read(buffer, offset, length);
                } catch (IOException error) {
                    last = error;
                    input = null;
                    session = null;
                    holder.reconnect();
                }
            }
            throw last == null ? new IOException("USB-ADB lezen mislukt") : last;
        }
    }

    private static final class ReconnectingOutputStream extends OutputStream {
        private final SessionHolder holder;
        ReconnectingOutputStream(SessionHolder holder) { this.holder = holder; }

        @Override public void write(int value) throws IOException {
            write(new byte[] {(byte) value}, 0, 1);
        }

        @Override public void write(byte[] buffer, int offset, int length) throws IOException {
            IOException last = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    holder.current().stream.write(copyOfRange(buffer, offset, offset + length));
                    return;
                } catch (IOException error) {
                    last = error;
                    holder.reconnect();
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException("USB-ADB schrijven onderbroken", error);
                }
            }
            throw last == null ? new IOException("USB-ADB schrijven mislukt") : last;
        }

        private static byte[] copyOfRange(byte[] source, int from, int to) {
            byte[] result = new byte[to - from];
            System.arraycopy(source, from, result, 0, result.length);
            return result;
        }
    }

    private static final class SessionInputStream extends InputStream {
        private final AdbStream stream;
        private byte[] packet = new byte[0];
        private int position;

        SessionInputStream(AdbStream stream) { this.stream = stream; }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            while (position >= packet.length) {
                try {
                    packet = stream.read();
                    position = 0;
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException("ADB lezen onderbroken", error);
                }
                if (packet == null) return -1;
            }
            int count = Math.min(length, packet.length - position);
            System.arraycopy(packet, position, buffer, offset, count);
            position += count;
            return count;
        }
    }

    private UsbAdbBridge() { }
}
