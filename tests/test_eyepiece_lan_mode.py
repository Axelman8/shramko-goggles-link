"""The experimental LAN receiver keeps the existing guarded deploy path."""

import deploy_goggles3 as dg
from test_deadman import deploy_armed


def test_lan_receiver_binds_network_without_adb_forward(monkeypatch):
    monkeypatch.setattr(dg, 'SESSION', {'selinux_addr': None, 'selinux_wrote': False,
                                        'blocked': False, 'receiver_started': False,
                                        'unrestorable': False})
    monkeypatch.setattr(dg.time, 'sleep', lambda seconds: None)
    adb = deploy_armed(monkeypatch)
    adb.handlers.insert(0, (r'cat /proc/net/tcp',
                            lambda match: '  0: 00000000:A5B4 00000000:0000 0A\n'))

    dg.deploy(adb, log=lambda line: None, listen_lan=True)

    starts = [call for call in adb.calls if 'exec ' + dg.BRIDGE_REMOTE in call]
    assert len(starts) == 1
    assert f'exec {dg.BRIDGE_REMOTE} -A -l /data/local/tmp/eyepiece.log' in starts[0]
    assert 'forward 42420' not in adb.calls
    assert any('setsid sh ' + dg.WD_REMOTE in call for call in adb.calls)
