package org.shramko.goggleslink.probe;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import java.io.ByteArrayOutputStream;

/** First, read-only stage of the Android USB route. Never selects a DJI device itself. */
final class UsbGogglesIdentity {
    private UsbGogglesIdentity() {}

    static String read(UsbManager manager, UsbDevice selected) throws Exception {
        if (selected == null || selected.getVendorId() != 0x2ca3 || selected.getProductId() != 0x0020)
            throw new IllegalArgumentException("Selecteer een afzonderlijk DJI USB-apparaat");
        if (!manager.hasPermission(selected)) throw new SecurityException("USB-toestemming ontbreekt");

        UsbInterface control = null;
        UsbEndpoint out = null, in = null;
        for (int candidateId : new int[] {4, 1}) {
            for (int i = 0; i < selected.getInterfaceCount(); i++) {
                UsbInterface candidate = selected.getInterface(i);
                if (candidate.getId() != candidateId || candidate.getInterfaceClass() != 0xff
                        || candidate.getInterfaceSubclass() != 0x43 || candidate.getInterfaceProtocol() != 1)
                    continue;
                for (int j = 0; j < candidate.getEndpointCount(); j++) {
                    UsbEndpoint endpoint = candidate.getEndpoint(j);
                    int address = endpoint.getAddress();
                    if (address == (candidateId == 4 ? 0x04 : 0x01)) out = endpoint;
                    if (address == (candidateId == 4 ? 0x85 : 0x81)) in = endpoint;
                }
                if (out != null && in != null) { control = candidate; break; }
                out = in = null;
            }
            if (control != null) break;
        }
        if (control == null) throw new IllegalStateException("DJI-besturingsinterface ontbreekt");

        UsbDeviceConnection connection = manager.openDevice(selected);
        if (connection == null) throw new IllegalStateException("Kan geselecteerd USB-apparaat niet openen");
        try {
            if (!connection.claimInterface(control, true))
                throw new IllegalStateException("Kan DJI-besturingsinterface niet claimen");
            byte[] identity = DumlIdentity.request();
            if (connection.bulkTransfer(out, identity, identity.length, 1000) != identity.length)
                throw new IllegalStateException("DJI-identiteitsvraag niet verzonden");
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            for (int attempt = 0; attempt < 4; attempt++) {
                byte[] buffer = new byte[4096];
                int amount = connection.bulkTransfer(in, buffer, buffer.length, 500);
                if (amount <= 0) break;
                reply.write(buffer, 0, amount);
                String model = DumlIdentity.model(reply.toByteArray());
                if (model != null) return model;
            }
            return null;
        } finally {
            connection.releaseInterface(control);
            connection.close();
        }
    }
}
