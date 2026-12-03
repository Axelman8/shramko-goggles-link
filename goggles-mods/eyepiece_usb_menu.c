// SPDX-License-Identifier: AGPL-3.0-or-later
// An opt-in menu entry for an already active natartos session.
#define NTLOG_PREFIX "eyepiece-usb"
#include "natartos_common.h"

int natartos_mod_register(void *(*loader_dlsym)(void *, const char *)) {
    natartos_menu_register_fn reg =
        (natartos_menu_register_fn)loader_dlsym(RTLD_DEFAULT, "natartos_menu_register");
    if (!reg) return 0;
    natartos_menu_entry entry = {
        .id = "eyepiece_usb",
        .name = "Eyepiece via USB",
        .subtitle = "Android-scherm via de kabel",
        .icon_path = "/vendor/natartos/icons/natartos_icon_stream.rgba",
        .command = "nohup /vendor/natartos/apps/eyepiece-usb/eyepiece_usb_session "
                   ">>/data/local/tmp/eyepiece-usb-session.log 2>&1 &",
        .priority = 211,
    };
    return reg(&entry) >= 0;
}
