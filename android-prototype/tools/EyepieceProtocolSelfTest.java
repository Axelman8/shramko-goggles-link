package org.shramko.goggleslink.probe;

import java.io.ByteArrayInputStream;
import java.util.HexFormat;

/** Cross-check these byte vectors against eyepiece-pc/ep_protocol.py. */
public final class EyepieceProtocolSelfTest {
    private static void equal(String want, byte[] actual) {
        String got = HexFormat.of().formatHex(actual);
        if (!want.equals(got)) throw new AssertionError("wanted " + want + ", got " + got);
    }

    public static void main(String[] args) throws Exception {
        equal("455004000800000080073804003c0000", EyepieceProtocol.stream(1920, 1080, 60));
        equal("455002000800000040e2010000000000", EyepieceProtocol.ping(123456));
        equal("455001011900000040e2010000000000000000000000000109f000000001658899",
                EyepieceProtocol.video(HexFormat.of().parseHex("00000001658899"), null, 123456, true));
        EyepieceProtocol.Message response = EyepieceProtocol.read(new ByteArrayInputStream(
                HexFormat.of().parseHex("455085000c000000010000008007380402000000")));
        if (response.type != EyepieceProtocol.INFO || response.body.length != 12)
            throw new AssertionError("Eyepiece response was not parsed");
        System.out.println("Eyepiece Java/Python vectors: PASS");
    }
}
