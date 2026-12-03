"""Use WinUSB to test the Android Eyepiece sender on a Windows PC."""

import argparse
import ctypes as C
import socket
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "orchestrator"), str(ROOT / "eyepiece-pc")]
import ep_protocol as ep  # noqa: E402
import winpnp  # noqa: E402
from goggles_usb import UsbGone, WinUsbLink  # noqa: E402

ACCESSORY_GUID = "{0F8DC6C2-9E31-46C9-86A1-A28F11C92952}"


class SetupPacket(C.Structure):
    _fields_ = [
        ("request_type", C.c_uint8), ("request", C.c_uint8),
        ("value", C.c_uint16), ("index", C.c_uint16), ("length", C.c_uint16),
    ]


class PipeInformation(C.Structure):
    _fields_ = [
        ("type", C.c_int), ("address", C.c_uint8),
        ("max_packet", C.c_uint16), ("interval", C.c_uint8),
    ]


def control(link, direction, request, index=0, payload=b""):
    length = len(payload)
    buffer = C.create_string_buffer(payload, length) if payload else None
    done = C.c_uint32()
    transfer = link.w.WinUsb_ControlTransfer
    transfer.argtypes = [C.c_void_p, SetupPacket, C.c_void_p, C.c_uint32,
                         C.POINTER(C.c_uint32), C.c_void_p]
    transfer.restype = C.c_int
    if not transfer(link.wh, SetupPacket(direction, request, 0, index, length), buffer,
                    length, C.byref(done), None):
        raise C.WinError(C.get_last_error())
    if done.value != length:
        raise OSError("Onvolledige USB-besturingsoverdracht")
    return buffer.raw if buffer else b""


def children(serial, accessory):
    prefixes = (("USB\\VID_18D1&PID_2D00\\", "USB\\VID_18D1&PID_2D01\\") if accessory
                else ("USB\\VID_04E8&PID_6860\\",))
    expected = {prefix + serial.upper() for prefix in prefixes}
    nodes = winpnp.usb_nodes()
    parent = [n["id"].upper() for n in nodes if n["id"].upper() in expected]
    if len(parent) != 1:
        raise RuntimeError("De gekozen Fold ontbreekt in de verwachte USB-modus")
    return [n for n in nodes if (n.get("parent") or "").upper() == parent[0]]


def open_interface(nodes, accessory):
    for node in nodes:
        instance = node["id"]
        if (node["service"] or "").lower() != "winusb" or node["problem"]:
            continue
        is_adb = "&ADB\\" in instance.upper() or "&MI_01\\" in instance.upper()
        if accessory == is_adb:
            continue
        for guid in winpnp.interface_guids(instance):
            path = winpnp.interface_path(guid, instance)
            if path:
                link = WinUsbLink(path)
                link.open()
                return link
    hint = ("De accessoiredata-interface heeft een WinUSB-driver nodig" if accessory
            else "De Samsung WinUSB-interface ontbreekt")
    raise RuntimeError(hint)


def bind_accessory(nodes, instance):
    row = next((node for node in nodes if node["id"].upper() == instance.upper()), None)
    if row is None:
        raise RuntimeError("De opgegeven accessoire-interface van de geselecteerde Fold ontbreekt")
    hardware, _, _ = row["id"].upper().rpartition("\\")
    if not (hardware.endswith("&MI_00") or "&MS_COMP_MTP&SAMSUNG_ANDROID" in hardware):
        raise RuntimeError("De geselecteerde interface komt niet overeen met de accessoiredata-interface")
    if (row["service"] or "").lower() not in ("wudfwpdmtp", "winusb", ""):
        raise RuntimeError("De geselecteerde interface heeft een onverwachte USB-driver")
    if not winpnp.is_admin():
        raise RuntimeError("Open PowerShell als administrator voor deze gerichte driverwissel")
    winpnp.bind_winusb(row["id"], guid=ACCESSORY_GUID)


def start(nodes):
    link = open_interface(nodes, accessory=False)
    try:
        link._timeout(0, 1500)
        version = int.from_bytes(control(link, 0xc0, 51, payload=b"\0\0"), "little")
        if version < 1:
            raise RuntimeError("De Fold meldt geen ondersteuning voor Android Open Accessory")
        identity = (b"Shramko Goggles Link", b"Eyepiece USB", b"Eyepiece video receiver", b"1")
        for index, value in enumerate(identity):
            control(link, 0x40, 52, index, value + b"\0")
        control(link, 0x40, 53)
        print(f"Eyepiece USB aangemeld (Android Open Accessory {version}).")
    finally:
        link.close()


def find_bulk_pipes(link):
    query = link.w.WinUsb_QueryInterfaceSettings
    query.argtypes = [C.c_void_p, C.c_uint8, C.c_void_p]
    descriptor = (C.c_uint8 * 9)()
    if not query(link.wh, 0, descriptor):
        raise C.WinError(C.get_last_error())
    if descriptor[2] != 0 or descriptor[5] != 0xff:
        raise RuntimeError("WinUSB is niet gekoppeld aan Android-accessoire-interface 0")
    pipe = link.w.WinUsb_QueryPipe
    pipe.argtypes = [C.c_void_p, C.c_uint8, C.c_uint8, C.POINTER(PipeInformation)]
    bulk = {}
    for index in range(descriptor[4]):
        info = PipeInformation()
        if not pipe(link.wh, 0, index, C.byref(info)):
            raise C.WinError(C.get_last_error())
        if info.type == 2:
            bulk[bool(info.address & 0x80)] = info.address
    if len(bulk) != 2:
        raise RuntimeError("De accessoire-interface mist USB-bulkeindpunten")
    link.ep_in, link.ep_out = bulk[True], bulk[False]


def write_usb(link, data):
    while data:
        # A partial USB packet terminates Android's read at every USB speed.
        size = len(data) - 1 if len(data) % 64 == 0 else len(data)
        link.write(data[:size], timeout_ms=2000)
        data = data[size:]


def relay(link, receiver, ready):
    stop = threading.Event()
    failures = []

    def replies():
        while not stop.is_set():
            try:
                data = receiver.recv(4096)
            except socket.timeout:
                continue
            except OSError as exc:
                if not stop.is_set():
                    failures.append(exc)
                break
            if not data:
                break
            try:
                write_usb(link, data)
            except (OSError, UsbGone) as exc:
                failures.append(exc)
                break
        stop.set()

    receiver.settimeout(2)
    return_path = None
    header = bytearray()
    session_open = False
    last_data = time.monotonic()
    expected = ep.stream_msg(1920, 1080, 60)
    ready()
    try:
        while not stop.is_set():
            if time.monotonic() - last_data > (20 if session_open else 90):
                raise TimeoutError("Geen Eyepiece-data van de Fold")
            data = link.read(16384, timeout_ms=250)
            if not data:
                continue
            last_data = time.monotonic()
            if not session_open:
                header.extend(data)
                if len(header) < len(expected):
                    continue
                if header[:len(expected)] != expected:
                    raise ValueError("De Fold stuurde geen Eyepiece 1080p60 H.264-stream")
                data = header
                session_open = True
                return_path = threading.Thread(target=replies, name="EyepieceUsbReplies")
                return_path.start()
            receiver.sendall(data)
    finally:
        stop.set()
        if return_path is not None:
            return_path.join()
    if failures:
        raise failures[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["start", "status", "bind", "relay"])
    parser.add_argument("--serial", required=True, help="USB-serienummer van de aangesloten Fold")
    parser.add_argument("--instance", help="Exacte Windows-ID van de accessoiredata-interface voor bind")
    args = parser.parse_args()
    if (args.command == "bind") != (args.instance is not None):
        parser.error("--instance is verplicht en alleen geldig bij bind")
    try:
        nodes = children(args.serial, accessory=args.command != "start")
        if args.command == "status":
            for node in nodes:
                print(node["id"], node["service"], node["problem"])
        elif args.command == "start":
            start(nodes)
        elif args.command == "bind":
            bind_accessory(nodes, args.instance)
        else:
            link = open_interface(nodes, accessory=True)
            try:
                find_bulk_pipes(link)
                with socket.create_connection(("127.0.0.1", 42420), timeout=2) as receiver:
                    relay(link, receiver, lambda: print("Tik op Start Eyepiece via USB op de Fold.", flush=True))
            finally:
                link.close()
    except (OSError, RuntimeError, ValueError) as exc:
        parser.exit(1, f"{exc}\n")


if __name__ == "__main__":
    main()
