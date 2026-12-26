// One TCP connection between two network stacks with a link of 50 ms each way that can be made to lose everything.
// The link is this program: it carries packets between two TUN devices.
// cc -O1 -pthread far.c -o far && ./far   (needs root, ip and /dev/net/tun; makes network namespaces of its own and nothing outside them)
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/if.h>
#include <linux/if_tun.h>
#include <linux/sockios.h>
#include <poll.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>
static int near, far, listener; static char big[1 << 20], buf[1 << 20];
static double now() { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1e3 + t.tv_nsec / 1e6; }
static const char *said(ssize_t n) { static char s[8][64]; static int i; char *b = s[i++ & 7]; if (n < 0) snprintf(b, 64, "%s", errno == EAGAIN ? "nothing within the limit" : strerrorname_np(errno)); else snprintf(b, 64, "%zd", n); return b; }
static void in(int ns) { setns(ns, CLONE_NEWNET); }
static void sh(const char *c) { if (system(c)) { printf("failed: %s\n", c); exit(1); } }
/** One way of the link: what comes out of one device goes into the other 50 ms later, unless it is lost. */
struct way { int from, to; volatile int loses; int head, tail; struct { double due; int n; char b[2000]; } q[8192]; } there, back;
static void *takes(void *p) { struct way *w = p; char b[2000]; for (int n; (n = read(w->from, b, sizeof b)) > 0;) if (!w->loses && w->tail - w->head < 8192) { int i = w->tail & 8191; memcpy(w->q[i].b, b, n); w->q[i].n = n; w->q[i].due = now() + 50; __sync_synchronize(); w->tail++; } return 0; }
static void *gives(void *p) { struct way *w = p; for (;;) { if (w->head == w->tail) { usleep(200); continue; } int i = w->head & 8191; double d = w->q[i].due - now(); if (d > 0) usleep(d * 1000); write(w->to, w->q[i].b, w->q[i].n); w->head++; } }
static int device(int ns, const char *up) { in(ns); int fd = open("/dev/net/tun", O_RDWR); struct ifreq r = {.ifr_flags = IFF_TUN | IFF_NO_PI}; strcpy(r.ifr_name, "far0"); if (ioctl(fd, TUNSETIFF, &r)) { perror("tun"); exit(1); } sh(up); return fd; }
static void farLoses(int all) { back.loses = all; }
static void nearLoses(int all) { there.loses = all; }
static int unacked(int fd) { int n; ioctl(fd, SIOCOUTQ, &n); return n; }
static void limit(int fd, int ms) { struct timeval t = {ms / 1000, ms % 1000 * 1000}; setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &t, sizeof t); }
static void both(int *a, int *b) {
    struct sockaddr_in s = {.sin_family = AF_INET, .sin_addr.s_addr = inet_addr("10.9.9.2"), .sin_port = htons(7000)}; int one = 1;
    in(far); listener = socket(AF_INET, SOCK_STREAM, 0); setsockopt(listener, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one); if (bind(listener, (void *)&s, sizeof s)) perror("bind"); listen(listener, 8);
    in(near); *a = socket(AF_INET, SOCK_STREAM, 0); if (connect(*a, (void *)&s, sizeof s)) perror("connect"); *b = accept(listener, 0, 0); close(listener); limit(*a, 1500); limit(*b, 1500);
}
int main() {
    signal(SIGPIPE, SIG_IGN); unshare(CLONE_NEWNET); near = open("/proc/self/ns/net", O_RDONLY); unshare(CLONE_NEWNET); far = open("/proc/self/ns/net", O_RDONLY);
    int f = device(far, "ip addr add 10.9.9.2/24 dev far0 && ip link set far0 up"), g = device(near, "ip addr add 10.9.9.1/24 dev far0 && ip link set far0 up"); pthread_t u;
    there.from = back.to = g; there.to = back.from = f; pthread_create(&u, 0, takes, &there); pthread_create(&u, 0, gives, &there); pthread_create(&u, 0, takes, &back); pthread_create(&u, 0, gives, &back); usleep(200000);
    int a, b; double t = now(); both(&a, &b); printf("1. connect and then accept took %.0f ms", now() - t); t = now(); ssize_t n = write(a, "hello", 5); double w = now(); n = read(b, buf, 9); printf("; a write of 5 returned after %.1f ms, the other had it after %.0f ms\n", w - t, now() - t);
    close(b); n = write(a, "x", 1); usleep(200000); printf("2. the other closes, nothing unread; a write straight after: %s", said(n)); printf(", 200 ms later: %s", said(write(a, "x", 1))); printf(", read %s\n", said(read(a, buf, 9))); close(a);
    both(&a, &b); nearLoses(1); farLoses(1); n = write(a, "hello", 5); usleep(500000); struct pollfd p = {a, POLLIN | POLLOUT, 0}; poll(&p, 1, 0); printf("3. the link loses everything: write %s, 500 ms later %d not acknowledged, poll %#x", said(n), unacked(a), p.revents); printf(", the other reads: %s", said(read(b, buf, 9))); nearLoses(0); farLoses(0); limit(b, 20000); t = now(); n = read(b, buf, 9); printf("; the link is back: %s after %.0f ms\n", said(n), now() - t); close(a); close(b);
    both(&a, &b); farLoses(1); struct linger l = {1, 0}; setsockopt(b, SOL_SOCKET, SO_LINGER, &l, sizeof l); close(b); usleep(100000); farLoses(0); printf("4. the other resets, the reset is lost, the link is back: read %s", said(read(a, buf, 9))); n = write(a, "x", 1); printf("; write %s", said(n)); printf(", then read %s\n", said(read(a, buf, 9))); close(a);
    both(&a, &b); farLoses(1); n = write(b, "data", 4); usleep(100000); farLoses(0); setsockopt(b, SOL_SOCKET, SO_LINGER, &l, sizeof l); close(b); printf("5. the other wrote %s, which was lost on the way, then reset over a good link: read %s", said(n), said(read(a, buf, 9))); printf(", %s\n", said(read(a, buf, 9))); close(a);
    both(&a, &b); farLoses(1); n = write(b, "data", 4); usleep(100000); farLoses(0); close(b); t = now(); printf("6. the same with an ordinary close: read %s", said(read(a, buf, 9))); printf(", %s, after %.0f ms\n", said(read(a, buf, 9)), now() - t); close(a);
    both(&a, &b); write(b, "data", 4); setsockopt(b, SOL_SOCKET, SO_LINGER, &l, sizeof l); close(b); printf("7. the other writes 4 and resets at once, nothing lost: read %s", said(read(a, buf, 9))); printf(", %s\n", said(read(a, buf, 9))); close(a);
    both(&a, &b); { long all = 0; fcntl(b, F_SETFL, O_NONBLOCK); while ((n = write(b, big, sizeof big)) > 0) all += n; setsockopt(b, SOL_SOCKET, SO_LINGER, &l, sizeof l); close(b); long got = 0; while ((n = read(a, buf, sizeof buf)) > 0) got += n; printf("8. the other writes %ld and resets at once: read %ld, then %s\n", all, got, said(n)); close(a); }
    both(&a, &b); { nearLoses(1); shutdown(b, SHUT_WR); usleep(100000); printf("9. the other ends its side: read %s; what is sent here is lost: write %s", said(read(a, buf, 9)), said(write(a, "x", 1))); printf(", close %s: the program is told of nothing\n", said(close(a))); close(b); }
    return 0;
}
