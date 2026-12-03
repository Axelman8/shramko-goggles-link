"""One selected DJI device can expose only generic libusb child product names."""

from types import SimpleNamespace

import goggles_usb


def test_generic_child_name_is_accepted_only_for_single_dji_device(monkeypatch):
    import usb.core

    endpoint = lambda address: SimpleNamespace(bEndpointAddress=address)
    class Interface:
        bInterfaceNumber = 4
        bInterfaceClass = 0xff
        bInterfaceSubClass = 0x43
        bInterfaceProtocol = 1

        def __iter__(self):
            return iter((endpoint(0x04), endpoint(0x85)))

    class Device:
        iProduct = 1

        def get_active_configuration(self):
            return (Interface(),)

    backend = SimpleNamespace(shramko_layout={'name': 'dji'})
    monkeypatch.setattr(goggles_usb, '_libusb0_backend', lambda dll: backend)
    monkeypatch.setattr(usb.core, 'find', lambda **kwargs: [Device()])
    monkeypatch.setattr(goggles_usb, '_product_of', lambda dev: 'BULK Interface')

    links, _, _, _, _ = goggles_usb._libusb0_links('libusb0_device.dll',
                                                   {(0x04, 0x85)}, 'Goggles3-ABC', strict=False)
    assert len(links) == 1

    links, _, _, _, _ = goggles_usb._libusb0_links('libusb0_device.dll',
                                                   {(0x04, 0x85)}, 'Goggles3-ABC', strict=True)
    assert links == []
