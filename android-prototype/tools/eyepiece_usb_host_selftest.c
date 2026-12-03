// SPDX-License-Identifier: AGPL-3.0-or-later
// Exercise the real relay with USB I/O simulated and a real socket in its place.
#include <assert.h>
#include <stdarg.h>
#include <sys/ioctl.h>
#include <poll.h>

static int fake_usb_ioctl(int fd, unsigned long request, ...);
static int fake_poll(struct pollfd *fds, nfds_t count, int timeout);
#define main eyepiece_usb_main
#define ioctl fake_usb_ioctl
#define poll fake_poll
#include "../../goggles-mods/eyepiece_usb_host.c"
#undef poll
#undef ioctl
#undef main

static const unsigned char phone_data[] = {
    'E','P',4,0,8,0,0,0,0x80,0x07,0x38,0x04,0,60,0,0,
    'E','P',2,0,8,0,0,0,1,2,3,4,5,6,7,8,
};
static unsigned char expected_reply[128], actual_reply[128];
static struct usbdevfs_urb *submitted;
static size_t usb_bytes;
static int tick, writes;

static int fake_poll(struct pollfd *fds, nfds_t count, int timeout) {
    assert(count == 2 && timeout == 1000);
    tick++;
    fds[0].revents = tick <= 2 ? POLLOUT : 0;
    fds[1].revents = tick == 3 ? POLLIN : tick == 4 ? POLLHUP : 0;
    assert((fds[1].fd < 0) == (tick <= 2));
    return 1;
}

static int fake_usb_ioctl(int fd, unsigned long request, ...) {
    assert(fd == 100);
    va_list args;
    va_start(args, request);
    if (request == USBDEVFS_SUBMITURB) {
        submitted = va_arg(args, struct usbdevfs_urb *);
        assert(submitted->endpoint == 0x81);
    } else if (request == USBDEVFS_REAPURBNDELAY) {
        struct usbdevfs_urb **completed = va_arg(args, struct usbdevfs_urb **);
        size_t offset = tick == 1 ? 0 : 5;
        size_t length = tick == 1 ? 5 : sizeof(phone_data) - offset;
        memcpy(submitted->buffer, phone_data + offset, length);
        submitted->actual_length = (int)length;
        *completed = submitted;
    } else {
        assert(request == USBDEVFS_BULK);
        struct usbdevfs_bulktransfer *transfer = va_arg(args, struct usbdevfs_bulktransfer *);
        assert(transfer->ep == 0x02 && transfer->len == (writes == 0 ? 127u : 1u));
        memcpy(actual_reply + usb_bytes, transfer->data, transfer->len);
        usb_bytes += transfer->len;
        writes++;
        va_end(args);
        return (int)transfer->len;
    }
    va_end(args);
    return 0;
}

int main(void) {
    int pair[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM, 0, pair) == 0);
    for (size_t i = 0; i < sizeof(expected_reply); i++) expected_reply[i] = (unsigned char)i;
    assert(send_all(pair[1], expected_reply, sizeof(expected_reply)));
    relay(100, 0x81, 0x02, pair[0]);
    close(pair[0]);

    unsigned char received[sizeof(phone_data)];
    assert(recv(pair[1], received, sizeof(received), MSG_WAITALL) == sizeof(received));
    close(pair[1]);
    assert(memcmp(received, phone_data, sizeof(received)) == 0);
    assert(usb_bytes == sizeof(expected_reply) && memcmp(actual_reply, expected_reply, usb_bytes) == 0);
    puts("Eyepiece USB relay: fragmented stream header, phone data, and bidirectional transfers PASS");
}
