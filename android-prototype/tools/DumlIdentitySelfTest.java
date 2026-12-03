package org.shramko.goggleslink.probe;

import java.util.HexFormat;

/** Cross-check against orchestrator/duml.py, without opening any USB device. */
public final class DumlIdentitySelfTest {
    public static void main(String[] args) {
        String packet = HexFormat.of().formatHex(DumlIdentity.request());
        if (!"550e04662a3c00274000ff004d1f".equals(packet))
            throw new AssertionError("DUML identity packet differs: " + packet);
        byte[] goggles3 = HexFormat.of().parseHex(
                "5520047b3c646a692069643d22453354205a56393032223e3c2f646a693e2feb");
        byte[] integra = HexFormat.of().parseHex(
                "5520047b3c646a692069643d22453354205a56393031223e3c2f646a693e283d");
        if (!"zv902".equals(DumlIdentity.model(goggles3)))
            throw new AssertionError("Goggles 3 identity was not read");
        if (!"zv901".equals(DumlIdentity.model(integra)))
            throw new AssertionError("Integra identity was not distinguished");
        goggles3[goggles3.length - 1] ^= 1;
        if (DumlIdentity.model(goggles3) != null)
            throw new AssertionError("Invalid CRC was accepted as device identity");
        System.out.println("DJI identity Java/Python vectors: PASS");
    }
}
