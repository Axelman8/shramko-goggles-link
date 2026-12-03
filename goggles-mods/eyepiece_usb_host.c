// SPDX-License-Identifier: AGPL-3.0-or-later
// Relay a cooperating Android app over Android Open Accessory to local Eyepiece.
#include <arpa/inet.h>
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/usb/ch9.h>
#include <linux/usbdevice_fs.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

#define TRANSFER_SIZE 16384
#define AOA_VENDOR 0x18d1
#ifndef USB_DEVICES
#define USB_DEVICES "/sys/bus/usb/devices"
#endif
#ifndef EYEPIECE_PORT
#define EYEPIECE_PORT 42420
#endif

struct device {
    unsigned bus, number, vendor, product;
};

static _Noreturn void fail(const char *message) {
    fprintf(stderr, "%s\n", message);
    exit(EXIT_FAILURE);
}

static _Noreturn void syscall_failed(const char *message) {
    perror(message);
    exit(EXIT_FAILURE);
}

static bool read_attribute(const char *port, const char *name, int base, unsigned *out) {
    char path[128], line[32], *end;
    snprintf(path, sizeof(path), USB_DEVICES "/%s/%s", port, name);
    FILE *file = fopen(path, "r");
    if (!file) return false;
    bool read = fgets(line, sizeof(line), file) != NULL;
    fclose(file);
    if (!read) return false;
    unsigned long value = strtoul(line, &end, base);
    if (end == line || (*end && *end != '\n') || value > 0xffff) return false;
    *out = (unsigned)value;
    return true;
}

static bool device_at(const char *port, struct device *device) {
    return read_attribute(port, "busnum", 10, &device->bus)
        && read_attribute(port, "devnum", 10, &device->number)
        && read_attribute(port, "idVendor", 16, &device->vendor)
        && read_attribute(port, "idProduct", 16, &device->product);
}

static int open_device(struct device device) {
    char path[64];
    snprintf(path, sizeof(path), "/dev/bus/usb/%03u/%03u", device.bus, device.number);
    int fd = open(path, O_RDWR | O_CLOEXEC);
    if (fd < 0) syscall_failed(path);
    unsigned char descriptor[USB_DT_DEVICE_SIZE];
    if (read(fd, descriptor, sizeof(descriptor)) != sizeof(descriptor)
            || descriptor[1] != USB_DT_DEVICE
            || (unsigned)(descriptor[8] | descriptor[9] << 8) != device.vendor
            || (unsigned)(descriptor[10] | descriptor[11] << 8) != device.product)
        fail("USB device changed while opening.");
    return fd;
}

static int control(int fd, unsigned type, unsigned request, unsigned index,
                   void *data, unsigned length) {
    struct usbdevfs_ctrltransfer transfer = {
        .bRequestType = type, .bRequest = request, .wIndex = index,
        .wLength = length, .timeout = 1500, .data = data,
    };
    return ioctl(fd, USBDEVFS_CONTROL, &transfer);
}

static bool accessory(struct device device) {
    return device.vendor == AOA_VENDOR && (device.product == 0x2d00 || device.product == 0x2d01);
}

static bool valid_port(const char *name) {
    return strlen(name) <= 31 && isdigit((unsigned char)name[0]) &&
           strspn(name, "0123456789-.") == strlen(name) && strchr(name, '-') != NULL;
}

static bool has_serial(const char *port, const char *serial) {
    char path[128], actual[65];
    snprintf(path, sizeof(path), USB_DEVICES "/%s/serial", port);
    FILE *file = fopen(path, "r");
    if (!file) return false;
    bool read = fgets(actual, sizeof(actual), file) != NULL;
    fclose(file);
    if (!read) return false;
    actual[strcspn(actual, "\r\n")] = '\0';
    return strcmp(serial, actual) == 0;
}

static bool find_fold(const char *serial, char port[32]) {
    DIR *usb = opendir(USB_DEVICES);
    if (!usb) syscall_failed("Read USB ports");
    unsigned matches = 0;
    struct dirent *entry;
    while ((entry = readdir(usb)) != NULL) {
        const char *name = entry->d_name;
        if (!valid_port(name)) continue;
        struct device phone;
        if (device_at(name, &phone) && phone.vendor == 0x04e8 && phone.product == 0x6860
                && has_serial(name, serial)) {
            memcpy(port, name, strlen(name) + 1);
            matches++;
        }
    }
    closedir(usb);
    if (matches > 1) fail("More than one USB phone matches the configured serial.");
    return matches == 1;
}

static int start_accessory(const char *port, unsigned vendor, unsigned product, const char *serial) {
    struct device phone;
    if (!device_at(port, &phone)) fail("No USB device found on the specified physical port.");
    if (phone.vendor == AOA_VENDOR || phone.vendor != vendor || phone.product != product)
        fail("Expected the selected phone in normal USB mode. An existing accessory is left alone.");
    if (serial && !has_serial(port, serial)) fail("The selected USB device changed.");
    int fd = open_device(phone);
    unsigned char version[2];
    if (control(fd, USB_DIR_IN | USB_TYPE_VENDOR, 51, 0, version, sizeof(version)) != 2
            || (version[0] | version[1] << 8) == 0)
        fail("The selected phone did not answer the Android Open Accessory version request.");

    char manufacturer[] = "Shramko Goggles Link";
    char model[] = "Eyepiece USB";
    char description[] = "Eyepiece video receiver";
    char revision[] = "1";
    char *strings[] = {manufacturer, model, description, revision};
    for (unsigned i = 0; i < sizeof(strings) / sizeof(strings[0]); i++) {
        int length = (int)strlen(strings[i]) + 1;
        if (control(fd, USB_DIR_OUT | USB_TYPE_VENDOR, 52, i, strings[i], length) != length)
            syscall_failed("Android accessory identity");
    }
    if (control(fd, USB_DIR_OUT | USB_TYPE_VENDOR, 53, 0, NULL, 0) != 0)
        syscall_failed("Android accessory start");
    close(fd);

    for (int attempt = 0; attempt < 50; attempt++) {
        struct device ready;
        if (device_at(port, &ready) && ready.bus == phone.bus && ready.number != phone.number
                && accessory(ready) && (!serial || has_serial(port, serial))) {
            return open_device(ready);
        }
        usleep(100000);
    }
    fail("The phone did not return on the selected port in accessory mode.");
}

static void accessory_endpoints(int fd, unsigned *in, unsigned *out) {
    unsigned char descriptors[4096];
    // AOA defines the accessory interface first. The optional second interface is ADB.
    struct usbdevfs_ctrltransfer get_config = {
        .bRequestType = USB_DIR_IN, .bRequest = USB_REQ_GET_DESCRIPTOR,
        .wValue = USB_DT_CONFIG << 8, .wLength = sizeof(descriptors),
        .timeout = 1500, .data = descriptors,
    };
    int length = ioctl(fd, USBDEVFS_CONTROL, &get_config);
    if (length < USB_DT_CONFIG_SIZE || descriptors[1] != USB_DT_CONFIG)
        fail("Cannot read the accessory USB configuration.");

    bool selected = false;
    for (int offset = 0; offset + 2 <= length;) {
        const unsigned char *descriptor = descriptors + offset;
        int size = descriptor[0];
        if (size < 2 || size > length - offset) fail("Invalid USB descriptor size.");
        if (descriptor[1] == USB_DT_INTERFACE && size >= USB_DT_INTERFACE_SIZE)
            selected = descriptor[2] == 0 && descriptor[3] == 0;
        if (selected && descriptor[1] == USB_DT_ENDPOINT && size >= USB_DT_ENDPOINT_SIZE
                && (descriptor[3] & USB_ENDPOINT_XFERTYPE_MASK) == USB_ENDPOINT_XFER_BULK) {
            unsigned endpoint = descriptor[2];
            if (endpoint & USB_DIR_IN) *in = endpoint;
            else *out = endpoint;
        }
        offset += size;
    }
    if (!*in || !*out) fail("The Android accessory bulk endpoints are missing.");
    unsigned interface = 0;
    if (ioctl(fd, USBDEVFS_CLAIMINTERFACE, &interface) < 0)
        syscall_failed("Accessory interface in use or permission denied");
}

static int connect_receiver(void) {
    struct sockaddr_in local = {
        .sin_family = AF_INET, .sin_port = htons(EYEPIECE_PORT),
        .sin_addr.s_addr = htonl(INADDR_LOOPBACK),
    };
    for (int attempt = 0; attempt < 60; attempt++) {
        int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (fd < 0) syscall_failed("Eyepiece socket");
        if (connect(fd, (struct sockaddr *)&local, sizeof(local)) == 0) {
            int one = 1;
            struct timeval limit = {.tv_sec = 2};
            setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
            setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &limit, sizeof(limit));
            return fd;
        }
        int error = errno;
        close(fd);
        if (error != ECONNREFUSED) {
            errno = error;
            syscall_failed("Connect to local Eyepiece receiver");
        }
        usleep(100000);
    }
    fail("Local Eyepiece receiver did not start.");
}

static bool send_all(int fd, const unsigned char *data, size_t length) {
    while (length > 0) {
        ssize_t sent = send(fd, data, length, MSG_NOSIGNAL);
        if (sent < 0 && errno == EINTR) continue;
        if (sent <= 0) return false;
        data += sent;
        length -= (size_t)sent;
    }
    return true;
}

static void write_to_phone(int fd, unsigned endpoint, unsigned char *data, unsigned length) {
    while (length > 0) {
        // A short packet finishes the transfer even if the data was packet-aligned.
        unsigned size = length % 64 == 0 ? length - 1 : length;
        struct usbdevfs_bulktransfer transfer = {
            .ep = endpoint, .len = size, .timeout = 2000, .data = data,
        };
        int sent = ioctl(fd, USBDEVFS_BULK, &transfer);
        if (sent < 0) syscall_failed("USB write to phone");
        if (sent != (int)size) fail("Incomplete USB transfer to phone.");
        data += sent;
        length -= (unsigned)sent;
    }
}

static time_t monotonic_seconds(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) < 0) syscall_failed("Read monotonic clock");
    return now.tv_sec;
}

static void relay(int usb, unsigned in, unsigned out, int receiver) {
    unsigned char from_phone[TRANSFER_SIZE], to_phone[4096];
    struct usbdevfs_urb read = {
        .type = USBDEVFS_URB_TYPE_BULK, .endpoint = in,
        .buffer = from_phone, .buffer_length = sizeof(from_phone),
    };
    struct pollfd ready[] = {{.fd = usb, .events = POLLOUT}, {.fd = -1}};
    time_t last_input = monotonic_seconds();
    unsigned char stream[16];
    size_t stream_size = 0;
    if (ioctl(usb, USBDEVFS_SUBMITURB, &read) < 0) syscall_failed("Start USB read");
    for (;;) {
        if (poll(ready, 2, 1000) < 0) {
            if (errno == EINTR) continue;
            syscall_failed("Wait for USB or Eyepiece");
        }
        if (monotonic_seconds() - last_input > (ready[1].fd < 0 ? 90 : 20))
            fail("No Eyepiece data from the phone. Session closed.");
        if (ready[0].revents & (POLLERR | POLLHUP | POLLNVAL)) fail("USB cable disconnected.");
        if (ready[0].revents & POLLOUT) {
            struct usbdevfs_urb *completed = NULL;
            if (ioctl(usb, USBDEVFS_REAPURBNDELAY, &completed) < 0)
                syscall_failed("Read USB transfer");
            if (completed != &read || read.status != 0 || read.actual_length < 0
                    || read.actual_length > (int)sizeof(from_phone))
                fail("USB transfer failed or cable disconnected.");
            size_t length = (size_t)read.actual_length;
            size_t offset = 0;
            if (length) last_input = monotonic_seconds();
            if (stream_size < sizeof(stream)) {
                offset = sizeof(stream) - stream_size;
                if (offset > length) offset = length;
                memcpy(stream + stream_size, from_phone, offset);
                stream_size += offset;
                if (stream_size == sizeof(stream)) {
                    static const unsigned char header[] = {
                        'E','P',4,0,8,0,0,0,0x80,0x07,0x38,0x04,0,
                    };
                    if (memcmp(stream, header, sizeof(header)) || stream[13] == 0
                            || stream[14] != 0 || stream[15] != 0)
                        fail("The phone did not start an Eyepiece 1080p H.264 stream.");
                    if (!send_all(receiver, stream, sizeof(stream))) fail("Eyepiece receiver disconnected.");
                    ready[1] = (struct pollfd){.fd = receiver, .events = POLLIN};
                    puts("Eyepiece video session connected over USB.");
                    fflush(stdout);
                }
            }
            if (length > offset && !send_all(receiver, from_phone + offset, length - offset))
                fail("Eyepiece receiver disconnected.");
            if (ioctl(usb, USBDEVFS_SUBMITURB, &read) < 0) syscall_failed("Continue USB read");
        }
        if (ready[1].revents & POLLIN) {
            ssize_t length = recv(receiver, to_phone, sizeof(to_phone), 0);
            if (length == 0) return;
            if (length < 0) syscall_failed("Read from Eyepiece receiver");
            write_to_phone(usb, out, to_phone, (unsigned)length);
        }
        if (ready[1].revents & (POLLERR | POLLHUP | POLLNVAL)) return;
    }
}

int main(int argc, char **argv) {
    unsigned vendor, product;
    char extra;
    const char *serial = NULL;
    const char *port = argc == 3 ? argv[1] : "";
    char selected[32] = {0};
    if (argc == 3 && !strcmp(port, "--fold-serial")) {
        serial = argv[2];
        if (!*serial || strlen(serial) > 48 || strspn(serial,
                "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789") != strlen(serial))
            fail("Invalid Fold USB serial.");
        for (int attempt = 0; attempt < 300 && !find_fold(serial, selected); attempt++) {
            selected[0] = '\0';
            usleep(100000);
        }
        if (!selected[0]) fail("Configured Fold not found in normal USB mode. Existing DJI accessories are left alone.");
        port = selected;
        vendor = 0x04e8;
        product = 0x6860;
    } else if (argc != 3 || !valid_port(port)
            || sscanf(argv[2], "%4x:%4x%c", &vendor, &product, &extra) != 2 || vendor == 0 || product == 0) {
        fail("Usage: eyepiece_usb_host <physical USB port> <phone VID:PID> or --fold-serial <USB serial>");
    }
    int receiver = connect_receiver();
    int usb = start_accessory(port, vendor, product, serial);
    unsigned in = 0, out = 0;
    accessory_endpoints(usb, &in, &out);
    puts("Accessory ready. Start Eyepiece via USB in the Android app.");
    fflush(stdout);
    relay(usb, in, out, receiver);
    close(usb);
    close(receiver);
    return EXIT_SUCCESS;
}
