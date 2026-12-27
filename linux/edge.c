// What an edge-triggered epoll tells, step by step, beside one that tells the level. cc -O1 -pthread edge.c -o edge && ./edge
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/tcp.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/eventfd.h>
#include <sys/socket.h>
#include <sys/timerfd.h>
#include <unistd.h>
#define ALL (EPOLLIN | EPOLLOUT | EPOLLRDHUP)
static int edge, level;
static void words(unsigned e) {
    struct { unsigned bit; const char *name; } b[] = {{EPOLLIN, "IN"}, {EPOLLOUT, "OUT"}, {EPOLLRDHUP, "RDHUP"}, {EPOLLHUP, "HUP"}, {EPOLLERR, "ERR"}, {EPOLLPRI, "PRI"}};
    int any = 0; for (int i = 0; i < 6; i++) if (e & b[i].bit) printf("%s%s", any++ ? "|" : "", b[i].name);
}
static void ask(int ep, int max) {
    struct epoll_event e[8]; int n = epoll_wait(ep, e, max, 20);
    if (!n) printf("-"); for (int i = 0; i < n; i++) { printf(i ? ", " : ""); if (e[i].data.u32) printf("#%d ", e[i].data.u32); words(e[i].events); }
}
/** Both are asked twice: what the second answer repeats is a level. */
static void say(const char *step) { usleep(20000); printf("  %-52s edge: ", step); ask(edge, 8); printf("; again: "); ask(edge, 8); printf("   level: "); ask(level, 8); printf("\n"); }
static void ctl(int op, int fd, unsigned e, int name) {
    struct epoll_event x = {e | EPOLLET, {.u32 = name}}, y = {e, {.u32 = name}};
    if (epoll_ctl(edge, op, fd, &x)) printf("  epoll_ctl: %s\n", strerror(errno)); epoll_ctl(level, op, fd, &y);
}
static void fresh(const char *title) { printf("%s\n", title); close(edge); close(level); edge = epoll_create1(0); level = epoll_create1(0); }
static int listener(struct sockaddr_in *a) {
    int l = socket(AF_INET, SOCK_STREAM | SOCK_NONBLOCK, 0); socklen_t n = sizeof *a; memset(a, 0, n); a->sin_family = AF_INET; a->sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    bind(l, (void *) a, n); listen(l, 8); getsockname(l, (void *) a, &n); return l;
}
static void pair(int *a, int *b) {
    struct sockaddr_in at; int l = listener(&at), one = 1; *a = socket(AF_INET, SOCK_STREAM, 0); connect(*a, (void *) &at, sizeof at); usleep(1000); *b = accept(l, 0, 0); close(l);
    fcntl(*a, F_SETFL, O_NONBLOCK); fcntl(*b, F_SETFL, O_NONBLOCK); setsockopt(*b, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
}
static char buf[1 << 20];
static long all(int fd) { long n, s = 0; while ((n = read(fd, buf, sizeof buf)) > 0) s += n; return s; }
int main() {
    int a, b; setvbuf(stdout, 0, _IONBF, 0);
    fresh("One end of a connection, asked for IN, OUT and RDHUP"); pair(&a, &b);
    ctl(EPOLL_CTL_ADD, a, ALL, 0); say("added");
    write(b, "x", 1); say("a byte came"); write(b, "y", 1); say("another came, none was read");
    write(b, "z", 1); usleep(20000); write(b, "z", 1); say("two came one after the other, before the look");
    read(a, buf, 1); say("one of four was read"); all(a); say("all were read"); read(a, buf, 1); say("a read found nothing");
    write(b, "x", 1); usleep(20000); read(a, buf, 1); say("a byte came and was read before the look");
    write(b, "x", 1); say("a byte came"); ctl(EPOLL_CTL_MOD, a, ALL, 0); say("the same interest set again, the byte still there");
    ctl(EPOLL_CTL_MOD, a, EPOLLOUT | EPOLLRDHUP, 0); say("interest without IN"); write(b, "x", 1); say("a byte came"); ctl(EPOLL_CTL_MOD, a, ALL, 0); say("interest with IN again");
    all(a); shutdown(b, SHUT_WR); say("the other end shut its output"); read(a, buf, 1); say("a read said: the end"); close(b); say("the other end closed"); write(a, "x", 1); say("a write to it"); close(a); say("closed here");

    fresh("Room to send, OUT only"); pair(&a, &b); int small = 1 << 16; setsockopt(b, SOL_SOCKET, SO_RCVBUF, &small, sizeof small); setsockopt(a, SOL_SOCKET, SO_SNDBUF, &small, sizeof small);
    ctl(EPOLL_CTL_ADD, a, EPOLLOUT, 0); say("added"); long n, sent = 0; write(a, buf, 100); say("a small write");
    while ((n = write(a, buf, 4096)) > 0) sent += n; say("written until \"would block\""); while ((n = write(a, buf, 4096)) > 0) sent += n;
    n = read(b, buf, 4096); say("the other end read 4,096"); long got = n; int looks = 0; struct epoll_event e;
    while (epoll_wait(edge, &e, 1, 5) == 0 && (n = read(b, buf, 4096)) > 0) { got += n; looks++; } printf("  the first OUT came when the other had read %ld of %ld\n", got, sent); all(b); say("the other end read all");
    close(a); close(b);

    fresh("A reset"); pair(&a, &b); ctl(EPOLL_CTL_ADD, a, ALL, 0); say("added"); struct linger li = {1, 0}; setsockopt(b, SOL_SOCKET, SO_LINGER, &li, sizeof li); close(b); say("the other end closed with linger 0"); read(a, buf, 1); say("a read told it"); close(a);
    fresh("A reset, asked for nothing"); pair(&a, &b); ctl(EPOLL_CTL_ADD, a, 0, 0); say("added"); setsockopt(b, SOL_SOCKET, SO_LINGER, &li, sizeof li); close(b); say("the other end closed with linger 0"); close(a);

    fresh("Connecting"); struct sockaddr_in at; int l = listener(&at); a = socket(AF_INET, SOCK_STREAM | SOCK_NONBLOCK, 0);
    ctl(EPOLL_CTL_ADD, a, ALL, 0); say("added before connect"); connect(a, (void *) &at, sizeof at); say("connect"); close(a);
    int gone = listener(&at); close(gone); a = socket(AF_INET, SOCK_STREAM | SOCK_NONBLOCK, 0); ctl(EPOLL_CTL_ADD, a, EPOLLRDHUP, 0); say("another, only RDHUP, added before connect"); connect(a, (void *) &at, sizeof at); say("connect to a port where nobody is"); int er; socklen_t el = sizeof er; getsockopt(a, SOL_SOCKET, SO_ERROR, &er, &el); printf("  SO_ERROR: %s\n", strerror(er)); say("after that"); close(a); close(l);

    fresh("A listener"); l = listener(&at); ctl(EPOLL_CTL_ADD, l, EPOLLIN, 0); say("added"); int c[3]; for (int i = 0; i < 3; i++) { c[i] = socket(AF_INET, SOCK_STREAM, 0); }
    connect(c[0], (void *) &at, sizeof at); say("one client"); connect(c[1], (void *) &at, sizeof at); say("a second, the first not accepted"); accept(l, 0, 0); say("one accepted"); connect(c[2], (void *) &at, sizeof at); say("a third"); accept(l, 0, 0); accept(l, 0, 0); say("all accepted"); close(l);

    fresh("An eventfd"); int v = eventfd(0, EFD_NONBLOCK); ctl(EPOLL_CTL_ADD, v, EPOLLIN, 0); say("added"); unsigned long one = 1, most = -2ul; write(v, &one, 8); say("written"); write(v, &one, 8); say("written again, never read"); most -= 2; write(v, &most, 8); say("written up to its limit");
    n = write(v, &one, 8); printf("  one more: %s\n", n < 0 ? strerror(errno) : "went"); say("after that"); read(v, &one, 8); say("read");
    fresh("A timerfd"); int t = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK); ctl(EPOLL_CTL_ADD, t, EPOLLIN, 0); say("added"); struct itimerspec ts = {{0, 0}, {0, 1000000}}; timerfd_settime(t, 0, &ts, 0); say("set to 1 ms, and that is over"); timerfd_settime(t, 0, &ts, 0); say("set again, never read, over again"); struct itimerspec off = {{0, 0}, {0, 0}}; timerfd_settime(t, 0, &ts, 0); usleep(5000); timerfd_settime(t, 0, &off, 0); say("over, and then switched off before the look");
    fresh("A pipe"); int p[2]; pipe2(p, O_NONBLOCK); ctl(EPOLL_CTL_ADD, p[0], EPOLLIN, 1); ctl(EPOLL_CTL_ADD, p[1], EPOLLOUT, 2); say("added, #1 to read, #2 to write"); write(p[1], "x", 1); say("a byte came"); write(p[1], "x", 1); say("another came, none was read"); while (write(p[1], buf, 4096) > 0); say("written until full"); read(p[0], buf, 100); say("100 read"); read(p[0], buf, 4096); say("4,096 read"); close(p[1]); say("the writing end closed");

    fresh("Three ready at once, two taken at a time"); int s[3][2]; for (int i = 0; i < 3; i++) { pipe2(s[i], O_NONBLOCK); ctl(EPOLL_CTL_ADD, s[i][0], EPOLLIN, i + 1); }
    write(s[2][1], "x", 1); write(s[0][1], "x", 1); write(s[1][1], "x", 1);
    printf("  written to 3, 1, 2; edge:"); for (int i = 0; i < 3; i++) { printf(" ["); ask(edge, 2); printf("]"); } printf("; level:"); for (int i = 0; i < 4; i++) { printf(" ["); ask(level, 2); printf("]"); } printf("\n");
    fresh("Two numbers for one end"); pair(&a, &b); ctl(EPOLL_CTL_ADD, a, EPOLLIN, 1); int d = dup(a); ctl(EPOLL_CTL_ADD, d, EPOLLIN, 2); write(b, "x", 1); say("a byte came"); close(a); write(b, "x", 1); say("the first number closed, a byte came"); close(d); say("both closed");
    fresh("One epoll inside another"); int inner = epoll_create1(0); pipe2(p, O_NONBLOCK); struct epoll_event x = {EPOLLIN, {0}}; epoll_ctl(inner, EPOLL_CTL_ADD, p[0], &x); ctl(EPOLL_CTL_ADD, inner, EPOLLIN, 0); say("added"); write(p[1], "x", 1); say("a byte came to the inner one's pipe");
}
