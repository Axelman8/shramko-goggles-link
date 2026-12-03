package org.shramko.goggleslink.probe;

import java.io.ByteArrayOutputStream;

/** Video-only H.264 MPEG-TS for the Goggles 3 UPnP renderer. */
final class MpegTsMuxer {
    private static final int PMT_PID = 0x1000;
    private static final int VIDEO_PID = 0x0100;
    private final int[] continuity = new int[8192];
    private byte[] codecConfig = new byte[0];
    private long lastTablesUs = -1;

    void setCodecConfig(byte[] value) { codecConfig = value == null ? new byte[0] : value.clone(); }

    byte[] frame(byte[] h264, long ptsUs, boolean key) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(h264.length + 752);
        if (key || lastTablesUs < 0 || ptsUs - lastTablesUs > 1_000_000) {
            section(out, 0, pat());
            section(out, PMT_PID, pmt());
            lastTablesUs = ptsUs;
        }
        ByteArrayOutputStream accessUnit = new ByteArrayOutputStream(h264.length + codecConfig.length + 8);
        accessUnit.writeBytes(new byte[] {0, 0, 0, 1, 9, (byte) 0xf0}); // AUD
        if (key && codecConfig.length > 0) accessUnit.writeBytes(codecConfig);
        accessUnit.writeBytes(h264);
        byte[] video = accessUnit.toByteArray();
        long clock = ptsUs * 90 / 1000;
        ByteArrayOutputStream pes = new ByteArrayOutputStream(video.length + 32);
        pes.writeBytes(new byte[] {0, 0, 1, (byte) 0xe0, 0, 0, (byte) 0x80, (byte) 0x80, 5});
        writePts(pes, clock);
        pes.writeBytes(video);
        packets(out, VIDEO_PID, pes.toByteArray(), true, clock);
        return out.toByteArray();
    }

    private void section(ByteArrayOutputStream out, int pid, byte[] table) {
        byte[] payload = new byte[table.length + 1];
        System.arraycopy(table, 0, payload, 1, table.length); // pointer_field = 0
        packets(out, pid, payload, true, -1);
    }

    private void packets(ByteArrayOutputStream out, int pid, byte[] payload, boolean start, long pcr) {
        int offset = 0;
        while (offset < payload.length) {
            boolean first = offset == 0;
            boolean withPcr = first && pcr >= 0;
            int amount = Math.min(payload.length - offset, withPcr ? 176 : 184);
            int adaptation = withPcr || amount < 184 ? 183 - amount : -1;
            byte[] packet = new byte[188];
            java.util.Arrays.fill(packet, (byte) 0xff);
            packet[0] = 0x47;
            packet[1] = (byte) (((first && start) ? 0x40 : 0) | (pid >>> 8 & 0x1f));
            packet[2] = (byte) pid;
            packet[3] = (byte) ((adaptation >= 0 ? 0x30 : 0x10) | (continuity[pid]++ & 0x0f));
            int cursor = 4;
            if (adaptation >= 0) {
                packet[cursor++] = (byte) adaptation;
                if (adaptation > 0) {
                    packet[cursor++] = (byte) (withPcr ? 0x10 : 0);
                    if (withPcr) {
                        long base = pcr & ((1L << 33) - 1);
                        packet[cursor++] = (byte) (base >>> 25);
                        packet[cursor++] = (byte) (base >>> 17);
                        packet[cursor++] = (byte) (base >>> 9);
                        packet[cursor++] = (byte) (base >>> 1);
                        packet[cursor++] = (byte) ((base & 1) << 7 | 0x7e);
                        packet[cursor++] = 0;
                    }
                }
                cursor = 5 + adaptation;
            }
            System.arraycopy(payload, offset, packet, cursor, amount);
            out.writeBytes(packet);
            offset += amount;
        }
    }

    private static void writePts(ByteArrayOutputStream out, long value) {
        long pts = value & ((1L << 33) - 1);
        out.write((int) (0x20 | ((pts >>> 29) & 0x0e) | 1));
        out.write((int) (pts >>> 22));
        out.write((int) (((pts >>> 14) & 0xfe) | 1));
        out.write((int) (pts >>> 7));
        out.write((int) (((pts << 1) & 0xfe) | 1));
    }

    private static byte[] pat() {
        byte[] b = new byte[] {0, (byte) 0xb0, 13, 0, 1, (byte) 0xc1, 0, 0,
                0, 1, (byte) (0xe0 | (PMT_PID >>> 8)), (byte) PMT_PID};
        return withCrc(b);
    }

    private static byte[] pmt() {
        byte[] b = new byte[] {2, (byte) 0xb0, 18, 0, 1, (byte) 0xc1, 0, 0,
                (byte) (0xe0 | (VIDEO_PID >>> 8)), (byte) VIDEO_PID, (byte) 0xf0, 0,
                0x1b, (byte) (0xe0 | (VIDEO_PID >>> 8)), (byte) VIDEO_PID, (byte) 0xf0, 0};
        return withCrc(b);
    }

    private static byte[] withCrc(byte[] table) {
        int crc = 0xffffffff;
        for (byte value : table) {
            crc ^= (value & 0xff) << 24;
            for (int bit = 0; bit < 8; bit++) crc = (crc << 1) ^ ((crc < 0) ? 0x04c11db7 : 0);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(table.length + 4);
        out.writeBytes(table);
        out.write(crc >>> 24); out.write(crc >>> 16); out.write(crc >>> 8); out.write(crc);
        return out.toByteArray();
    }
}
