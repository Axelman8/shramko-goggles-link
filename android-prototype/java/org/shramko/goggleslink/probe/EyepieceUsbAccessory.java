package org.shramko.goggleslink.probe;

import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class EyepieceUsbAccessory {
    private static final int TRANSFER_SIZE = 16384;

    static UsbAccessory find(UsbManager usb) {
        UsbAccessory[] accessories = usb.getAccessoryList();
        if (accessories == null) return null;
        for (UsbAccessory accessory : accessories) {
            if ("Shramko Goggles Link".equals(accessory.getManufacturer())
                    && "Eyepiece USB".equals(accessory.getModel())
                    && "1".equals(accessory.getVersion())) return accessory;
        }
        return null;
    }

    static EyepieceClient.Link open(UsbManager usb) throws IOException {
        UsbAccessory accessory = find(usb);
        if (accessory == null) throw new IOException("De Eyepiece USB-bridge is niet aangesloten");
        if (!usb.hasPermission(accessory)) throw new IOException("USB-toestemming ontbreekt");

        // Android accessory reads must be large enough for a whole USB transfer.
        // Buffer before Eyepiece reads individual headers and payloads.
        InputStream input = new BufferedInputStream(usb.openAccessoryInputStream(accessory), TRANSFER_SIZE);
        try {
            OutputStream raw = usb.openAccessoryOutputStream(accessory);
            OutputStream output = new OutputStream() {
                @Override public void write(int value) throws IOException { raw.write(value); }

                @Override public void write(byte[] packet, int offset, int length) throws IOException {
                    while (length > 0) {
                        int size = Math.min(length, TRANSFER_SIZE);
                        // End each chunk with a short USB packet even when the frame lands
                        // exactly on a full speed, high speed or SuperSpeed boundary.
                        if (size % 64 == 0) size--;
                        raw.write(packet, offset, size);
                        offset += size;
                        length -= size;
                    }
                }
            };
            return new EyepieceClient.Link(input, output, () -> {
                try { input.close(); } finally { raw.close(); }
            }, "USB");
        } catch (RuntimeException e) {
            try { input.close(); } catch (IOException closeError) { e.addSuppressed(closeError); }
            throw e;
        }
    }

    private EyepieceUsbAccessory() {}
}
