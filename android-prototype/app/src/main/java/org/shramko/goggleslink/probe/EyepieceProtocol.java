package org.shramko.goggleslink.probe;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Eyepiece v1 wire format from natartos PR #5 / eyepiece-pc (AGPL-3.0). */
final class EyepieceProtocol {
    static final int PORT = 42420;
    static final int VIDEO = 0x01;
    static final int PING = 0x02;
    static final int STREAM = 0x04;
    static final int FRAME = 0x84;
    static final int INFO = 0x85;
    static final int PONG = 0x82;
    static final int MAX_PAYLOAD = 4 << 20;

    private EyepieceProtocol() {}

    static byte[] stream(int width, int height, int fps) {
        ByteBuffer packet = packet(STREAM, 0, 8);
        packet.putShort((short) width).putShort((short) height);
        packet.put((byte) 0).put((byte) fps).putShort((short) 0); // H.264, reserved
        return packet.array();
    }

    static byte[] ping(long timestampUs) {
        ByteBuffer packet = packet(PING, 0, 8);
        packet.putLong(timestampUs);
        return packet.array();
    }

    static byte[] video(byte[] accessUnit, byte[] codecConfig, long ptsUs, boolean key) {
        if (accessUnit.length < 4 || accessUnit[0] != 0 || accessUnit[1] != 0
                || !(accessUnit[2] == 1 || (accessUnit[2] == 0 && accessUnit[3] == 1)))
            throw new IllegalArgumentException("Eyepiece requires Annex-B H.264 access units");
        int configLength = key && codecConfig != null ? codecConfig.length : 0;
        // The goggles decoder expects one access-unit delimiter and SPS/PPS before an IDR.
        byte[] aud = {0, 0, 0, 1, 9, (byte) 0xf0};
        ByteBuffer packet = packet(VIDEO, key ? 1 : 0, 12 + aud.length + configLength + accessUnit.length);
        packet.putLong(ptsUs).putInt(0); // H.264 codec byte and three reserved bytes
        packet.put(aud);
        if (configLength > 0) packet.put(codecConfig);
        packet.put(accessUnit);
        return packet.array();
    }

    static Message read(InputStream input) throws IOException {
        byte[] header = readExactly(input, 8);
        if (header[0] != 'E' || header[1] != 'P') throw new IOException("Ongeldig Eyepiece-antwoord");
        ByteBuffer fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int type = header[2] & 255;
        int flags = header[3] & 255;
        long length = Integer.toUnsignedLong(fields.getInt(4));
        if (length > MAX_PAYLOAD) throw new IOException("Eyepiece-antwoord te groot");
        return new Message(type, flags, readExactly(input, (int) length));
    }

    static final class Message {
        final int type;
        final int flags;
        final byte[] body;
        Message(int type, int flags, byte[] body) {
            this.type = type; this.flags = flags; this.body = body;
        }
    }

    private static ByteBuffer packet(int type, int flags, int length) {
        if (length > MAX_PAYLOAD) throw new IllegalArgumentException("Eyepiece-pakket te groot");
        ByteBuffer result = ByteBuffer.allocate(8 + length).order(ByteOrder.LITTLE_ENDIAN);
        result.put((byte) 'E').put((byte) 'P').put((byte) type).put((byte) flags).putInt(length);
        return result;
    }

    private static byte[] readExactly(InputStream input, int length) throws IOException {
        byte[] data = new byte[length];
        int offset = 0;
        while (offset < length) {
            int amount = input.read(data, offset, length - offset);
            if (amount < 0) throw new EOFException("Eyepiece-verbinding gesloten");
            offset += amount;
        }
        return data;
    }
}
