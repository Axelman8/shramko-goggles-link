package org.shramko.goggleslink.probe;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Read-only DJI model identity. Ported from orchestrator/duml.py (AGPL-3.0). */
final class DumlIdentity {
    private static final Pattern MODEL = Pattern.compile("(?i)E3T\\s+(ZV90[012])");

    private DumlIdentity() {}

    static byte[] request() {
        // HOST -> receiver type 28, index 1. General/identity request 00/ff.
        byte[] body = {0x2a, 0x3c, 0x00, 0x27, 0x40, 0x00, (byte) 0xff, 0x00};
        int length = body.length + 6;
        byte[] frame = new byte[length];
        frame[0] = 0x55;
        frame[1] = (byte) length;
        frame[2] = (byte) (((length >>> 8) & 3) | 4);
        frame[3] = (byte) crc8(frame, 3);
        System.arraycopy(body, 0, frame, 4, body.length);
        int checksum = crc16(frame, length - 2);
        frame[length - 2] = (byte) checksum;
        frame[length - 1] = (byte) (checksum >>> 8);
        return frame;
    }

    static String model(byte[] reply) {
        // Accept a complete, CRC-checked DUML response. Do not trust a model
        // string that merely appears somewhere in a partial USB read.
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (int i = 0; i + 6 <= reply.length;) {
            if (reply[i] != 0x55) { i++; continue; }
            int length = (reply[i + 1] & 255) | ((reply[i + 2] & 3) << 8);
            if (length < 6 || i + length > reply.length) { i++; continue; }
            byte[] frame = new byte[length];
            System.arraycopy(reply, i, frame, 0, length);
            int stored = (frame[length - 2] & 255) | ((frame[length - 1] & 255) << 8);
            if ((frame[3] & 255) == crc8(frame, 3) && stored == crc16(frame, length - 2))
                body.write(frame, 4, length - 6);
            i += length;
        }
        Matcher match = MODEL.matcher(new String(body.toByteArray(), StandardCharsets.ISO_8859_1));
        return match.find() ? match.group(1).toLowerCase(java.util.Locale.ROOT) : null;
    }

    private static int crc8(byte[] data, int length) {
        int crc = 0x77;
        for (int i = 0; i < length; i++) {
            crc ^= data[i] & 255;
            for (int bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ ((crc & 1) != 0 ? 0x8c : 0);
        }
        return crc & 255;
    }

    private static int crc16(byte[] data, int length) {
        int crc = 0x3692;
        for (int i = 0; i < length; i++) {
            crc ^= data[i] & 255;
            for (int bit = 0; bit < 8; bit++) crc = (crc >>> 1) ^ ((crc & 1) != 0 ? 0x8408 : 0);
        }
        return crc & 0xffff;
    }
}
