"""Protocol-only Eyepiece receiver for the Android sender.

Run on the PC, then `adb reverse tcp:42420 tcp:42420` and enter 127.0.0.1 in
the Android Eyepiece field. This never decodes video or touches the goggles.
"""

import socket
import struct
import time

PORT = 42420
HEADER = struct.Struct("<BBBBI")
STREAM = struct.Struct("<HHBBH")
VIDEO = struct.Struct("<QBBBB")
INFO = struct.Struct("<IHHBBH")
FRAME = struct.Struct("<QQQIIII")


def read_exact(connection, count):
    result = bytearray()
    while len(result) < count:
        part = connection.recv(count - len(result))
        if not part:
            raise EOFError("sender closed")
        result.extend(part)
    return bytes(result)


def message(connection):
    magic0, magic1, kind, flags, length = HEADER.unpack(read_exact(connection, 8))
    if (magic0, magic1) != (ord("E"), ord("P")) or length > 4 << 20:
        raise ValueError("invalid Eyepiece header")
    return kind, flags, read_exact(connection, length)


def send(connection, kind, body):
    connection.sendall(HEADER.pack(ord("E"), ord("P"), kind, 0, len(body)) + body)


def nal_units(data):
    offsets = []
    index = 0
    while index + 3 <= len(data):
        if data[index:index + 4] == b"\x00\x00\x00\x01":
            offsets.append((index, 4))
            index += 4
        elif data[index:index + 3] == b"\x00\x00\x01":
            offsets.append((index, 3))
            index += 3
        else:
            index += 1
    for position, (start, prefix) in enumerate(offsets):
        end = offsets[position + 1][0] if position + 1 < len(offsets) else len(data)
        if start + prefix < end:
            yield data[start + prefix:end]


class Bits:
    def __init__(self, value):
        self.data = value
        self.position = 0

    def read(self, count):
        result = 0
        for _ in range(count):
            index = self.position >> 3
            if index >= len(self.data):
                raise ValueError("truncated SPS")
            result = (result << 1) | ((self.data[index] >> (7 - (self.position & 7))) & 1)
            self.position += 1
        return result

    def ue(self):
        zeros = 0
        while self.read(1) == 0:
            zeros += 1
            if zeros > 31:
                raise ValueError("invalid Exp-Golomb")
        return (1 << zeros) - 1 + self.read(zeros)


def sps_constraints(nal):
    # The Android sender requests AVC Baseline. These are the fields the
    # Goggles hardware decoder is known to constrain most strictly.
    rbsp = bytearray()
    for byte in nal[1:]:
        if len(rbsp) >= 2 and rbsp[-2:] == b"\x00\x00" and byte == 3:
            continue
        rbsp.append(byte)
    bits = Bits(rbsp)
    profile = bits.read(8)
    bits.read(8)  # constraint flags
    level = bits.read(8)
    bits.ue()  # seq_parameter_set_id
    if profile != 66:
        return f"profile={profile}, level={level}; Baseline requested but not delivered"
    frame_num_bits = bits.ue() + 4
    pic_order_count_type = bits.ue()
    if pic_order_count_type == 0:
        bits.ue()
    elif pic_order_count_type == 1:
        bits.read(1)
        bits.ue()  # offset_for_non_ref_pic (signed Exp-Golomb)
        bits.ue()  # offset_for_top_to_bottom_field
        for _ in range(bits.ue()):
            bits.ue()
    refs = bits.ue()
    return f"profile={profile}, level={level}, frame_num_bits={frame_num_bits}, refs={refs}"


def run(seconds=20):
    frames = keys = size = pings = 0
    first_sps = None
    with socket.socket() as listener:
        listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        listener.bind(("127.0.0.1", PORT))
        listener.listen(1)
        print(f"Protocol receiver ready on 127.0.0.1:{PORT}", flush=True)
        connection, _ = listener.accept()
        with connection:
            # The USB relay connects before the user grants screen sharing.
            connection.settimeout(100)
            kind, _, body = message(connection)
            if kind != 4 or len(body) != STREAM.size:
                raise ValueError("first message is not EP_STREAM")
            width, height, codec, fps, _ = STREAM.unpack(body)
            print(f"EP_STREAM {width}x{height}@{fps} codec={codec}", flush=True)
            connection.settimeout(seconds + 5)
            send(connection, 0x85, INFO.pack(1, 1920, 1080, 0, 0, 0))
            start = time.monotonic()
            while time.monotonic() - start < seconds:
                try:
                    kind, flags, body = message(connection)
                except EOFError:
                    break
                if kind == 2:
                    if len(body) != 8:
                        raise ValueError("invalid EP_PING")
                    pings += 1
                    send(connection, 0x82, body + struct.pack("<Q", time.monotonic_ns() // 1000))
                    continue
                if kind != 1:
                    continue
                if len(body) < VIDEO.size:
                    raise ValueError("short EP_VIDEO")
                pts, codec, _, _, _ = VIDEO.unpack_from(body)
                access_unit = body[VIDEO.size:]
                frames += 1
                keys += bool(flags & 1)
                size += len(access_unit)
                if first_sps is None:
                    for nal in nal_units(access_unit):
                        if nal[0] & 31 == 7:
                            first_sps = sps_constraints(nal)
                            print("SPS " + first_sps, flush=True)
                            break
                now_us = time.monotonic_ns() // 1000
                send(connection, 0x84, FRAME.pack(pts, now_us, now_us, 0, 0, 0, 0))
            print(f"received frames={frames} keys={keys} bytes={size} pings={pings}", flush=True)


if __name__ == "__main__":
    run()
