// SPDX-License-Identifier: AGPL-3.0-or-later
// Start and supervise one Eyepiece session from an already running menu.
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <unistd.h>

#ifndef USB_APP_DIR
#define USB_APP_DIR "/vendor/natartos/apps/eyepiece-usb"
#endif
#ifndef USB_STATE_DIR
#define USB_STATE_DIR "/data/local/tmp"
#endif
#define MENU_PORT "42421"

static volatile sig_atomic_t stopping;

static void on_stop(int signal_number) {
    (void)signal_number;
    stopping = 1;
}

static pid_t start_child(const char *path, char *const arguments[]) {
    pid_t parent = getpid();
    pid_t child = fork();
    if (child != 0) return child;
    // Let the receiver's own SIGTERM handler release the display if the menu
    // supervisor disappears. Check the parent again after setting the signal.
    signal(SIGTERM, SIG_DFL);
    if (prctl(PR_SET_PDEATHSIG, SIGTERM) < 0 || getppid() != parent) _exit(1);
    unsetenv("LD_PRELOAD");
    execv(path, arguments);
    perror(path);
    _exit(1);
}

static void stop_child(pid_t child) {
    if (child <= 0) return;
    kill(child, SIGTERM);
    for (int attempt = 0; attempt < 50; attempt++) {
        pid_t ended = waitpid(child, NULL, WNOHANG);
        if (ended == child || (ended < 0 && errno == ECHILD)) return;
        usleep(100000);
    }
    // Only the child of this session can be signaled here. No PID from a file.
    kill(child, SIGKILL);
    while (waitpid(child, NULL, 0) < 0 && errno == EINTR) {}
}

int main(void) {
    setvbuf(stdout, NULL, _IOLBF, 0);
    int lock = open(USB_STATE_DIR "/eyepiece-usb-session.lock",
                    O_WRONLY | O_CREAT | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (lock < 0 || flock(lock, LOCK_EX | LOCK_NB) < 0) {
        fprintf(stderr, "Cannot start another Eyepiece USB session.\n");
        return EXIT_FAILURE;
    }
    char serial[64];
    FILE *phone = fopen(USB_APP_DIR "/phone-serial", "r");
    if (!phone || !fgets(serial, sizeof(serial), phone)) {
        fprintf(stderr, "Set phone-serial to the Fold's USB serial before using the menu.\n");
        return EXIT_FAILURE;
    }
    fclose(phone);
    serial[strcspn(serial, "\r\n")] = '\0';
    if (!*serial || strlen(serial) > 48 || strspn(serial,
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789") != strlen(serial)) {
        fprintf(stderr, "Invalid Fold USB serial in phone-serial.\n");
        return EXIT_FAILURE;
    }

    struct sigaction action = {.sa_handler = on_stop};
    sigemptyset(&action.sa_mask);
    sigaction(SIGTERM, &action, NULL);
    sigaction(SIGINT, &action, NULL);

    char *receiver[] = {"eyepiece_bridge", "-b", "-1", "-H", "-p", MENU_PORT,
                        "-l", USB_STATE_DIR "/eyepiece-usb-receiver.log", NULL};
    char *bridge[] = {"eyepiece_usb_host", "--fold-serial", serial, NULL};
    pid_t rx_pid = start_child(USB_APP_DIR "/eyepiece_bridge", receiver);
    if (rx_pid < 0) {
        perror("Start Eyepiece receiver");
        return EXIT_FAILURE;
    }
    pid_t usb_pid = start_child(USB_APP_DIR "/eyepiece_usb_host", bridge);
    if (usb_pid < 0) {
        perror("Start Eyepiece USB host");
        stop_child(rx_pid);
        return EXIT_FAILURE;
    }

    int status = 0;
    while (!stopping) {
        pid_t child = waitpid(-1, &status, WNOHANG);
        if (child == rx_pid) {
            rx_pid = 0;
            break;
        }
        if (child == usb_pid) {
            usb_pid = 0;
            break;
        }
        if (child < 0 && errno != EINTR) {
            status = 1;
            break;
        }
        usleep(50000);
    }
    // Return the video plane and buttons using the existing receiver shutdown.
    stop_child(rx_pid);
    stop_child(usb_pid);
    puts("Eyepiece USB session ended.");
    return WIFEXITED(status) ? WEXITSTATUS(status) : EXIT_FAILURE;
}
