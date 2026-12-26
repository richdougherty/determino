// What pipes and one TCP connection on this machine do. cc -O1 -pthread net.c -o net && ./net
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

static char big[4 << 20];
static void ms(int n) { usleep(n * 1000); }
static const char *said(ssize_t n) {
    static char s[8][64]; static int i; char *b = s[i++ & 7];
    if (n < 0) snprintf(b, 64, "%s", strerrorname_np(errno)); else snprintf(b, 64, "%zd", n);
    return b;
}
static void nonblocking(int fd) { fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_NONBLOCK); }
static int events(int fd, int want) { struct pollfd p = {fd, want, 0}; poll(&p, 1, 0); return p.revents; }

static int port, listener;
static void listens(int backlog) {
    struct sockaddr_in a = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)}; socklen_t n = sizeof a;
    listener = socket(AF_INET, SOCK_STREAM, 0); bind(listener, (void *)&a, n); listen(listener, backlog); getsockname(listener, (void *)&a, &n); port = ntohs(a.sin_port);
}
static int connects(int fd) {
    struct sockaddr_in a = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK), .sin_port = htons(port)};
    return connect(fd, (void *)&a, sizeof a);
}
static void both(int *a, int *b) { listens(8); *a = socket(AF_INET, SOCK_STREAM, 0); connects(*a); *b = accept(listener, 0, 0); close(listener); }

struct job { int fd; char c; int size, times; };
static void *writes(void *p) { // whole records of one letter
    struct job *j = p; char *b = malloc(j->size); memset(b, j->c, j->size);
    for (int i = 0; i < j->times; i++) for (int at = 0; at < j->size;) { ssize_t n = write(j->fd, b + at, j->size - at); if (n < 0) return 0; at += n; }
    return 0;
}
/** Two threads write records at once; how many records have another letter in them? Every write call was asked for the whole record. */
static void mixed(const char *what, int in, int out, int size, int times) {
    struct job a = {out, 'a', size, times}, b = {out, 'b', size, times}; pthread_t t, u;
    pthread_create(&t, 0, writes, &a); pthread_create(&u, 0, writes, &b);
    long left = 2L * size * times, run = 0; int odd = 0; char last = 0; char *buf = malloc(1 << 16);
    while (left > 0) { ssize_t n = read(in, buf, 1 << 16); for (ssize_t i = 0; i < n; i++) { if (buf[i] != last) { odd += run % size != 0; run = 0; last = buf[i]; } run++; } left -= n; }
    pthread_join(t, 0); pthread_join(u, 0);
    printf("%s, two writers, %d records of %d each: a change of writer inside a record %d times\n", what, times, size, odd);
}

static void *reads(void *p) { int *q = p; char b[16]; errno = 0; ssize_t n = read(q[0], b, 16); q[1] = n < 0 ? -errno : (int)n; q[2] = 1; return 0; }

int main() {
    signal(SIGPIPE, SIG_IGN); int p[2], a, b; char buf[1 << 16]; ssize_t n;
    puts("--- pipes");
    pipe(p); mixed("1. pipe", p[0], p[1], 4096, 50000); mixed("   pipe", p[0], p[1], 4097, 50000); mixed("   pipe", p[0], p[1], 100, 200000);
    for (int size = 1; size <= 5000; size = size == 1 ? 100 : size == 100 ? 2048 : size == 2048 ? 3000 : size == 3000 ? 4096 : 5000 + (size == 5000)) {
        pipe(p); nonblocking(p[1]); long all = 0; int calls = 0, last = 0; while ((n = write(p[1], big, size)) > 0) { all += n; calls++; last = n; }
        printf("2. pipe, nobody reads, writes of %d: %ld bytes in %d calls, the last took %d, then %s; writable by poll %d\n", size, all, calls, last, said(n), !!(events(p[1], POLLOUT) & POLLOUT));
        if (size == 3000) { n = read(p[0], buf, 3000 - 1); printf("   one byte short of a record read: writable %d; ", !!(events(p[1], POLLOUT) & POLLOUT)); read(p[0], buf, 1); printf("the last byte too: writable %d\n", !!(events(p[1], POLLOUT) & POLLOUT)); }
        close(p[0]); close(p[1]);
    }
    pipe(p); write(p[1], "abc", 3); write(p[1], "de", 2); n = read(p[0], buf, 100); printf("3. pipe, writes of 3 and 2, one read of 100: %s\n", said(n));
    write(p[1], "xyz", 3); close(p[1]); { int left = events(p[0], POLLIN); printf("   writer gone with 3 left: poll %#x, reads %s", left, said(read(p[0], buf, 100))); const char *more = said(read(p[0], buf, 100)); printf(", %s", more); more = said(read(p[0], buf, 100)); printf(", %s; poll %#x\n", more, events(p[0], POLLIN)); } close(p[0]);
    pipe(p); close(p[0]); printf("   reader gone: write %s, poll %#x\n", said(write(p[1], "a", 1)), events(p[1], POLLOUT)); close(p[1]);
    { pipe(p); struct job j = {p[1], 'x', 200000, 1}; (void)j; int q[3] = {p[1], 0, 0}; pid_t c = fork(); if (!c) { close(p[1]); ms(100); _exit(0); } close(p[0]); n = write(q[0], big, 200000); int w = n; printf("   a write of 200000 waits for room, the reader goes: %d, the next %s\n", w, said(write(p[1], big, 1))); close(p[1]); }

    puts("--- TCP");
    listens(1); a = socket(AF_INET, SOCK_STREAM, 0); n = connects(a); printf("4. nobody accepts: connect %s, write %s", said(n), said(write(a, "hello", 5))); close(listener); printf("; the listener closes: read %s", said(read(a, buf, 9))); printf(", then %s\n", said(read(a, buf, 9))); close(a);
    listens(1); { int s[6]; printf("5. listen(1), nobody accepts, connects one after another:"); for (int i = 0; i < 4; i++) { s[i] = socket(AF_INET, SOCK_STREAM, 0); nonblocking(s[i]); connects(s[i]); struct pollfd f = {s[i], POLLOUT, 0}; printf(" %s", poll(&f, 1, 500) ? "up" : "not in 500 ms"); }
        close(accept(listener, 0, 0)); struct pollfd f = {s[2], POLLOUT, 0}; printf("; one is accepted, the third: %s\n", poll(&f, 1, 3000) ? "up" : "not in 3 s"); for (int i = 0; i < 4; i++) close(s[i]); close(listener); }
    a = socket(AF_INET, SOCK_STREAM, 0); printf("6. nobody listens: connect %s\n", said(connects(a))); close(a);

    both(&a, &b); write(a, "abc", 3); write(a, "de", 2); ms(20); printf("7. writes of 3 and 2, one read: %s", said(read(b, buf, 100)));
    { int q[3] = {b, 0, 0}; pthread_t t; long got = 0; int reads_ = 0, least = 1 << 30; struct job j = {a, 'x', 1 << 20, 1}; pthread_create(&t, 0, writes, &j); while (got < 1 << 20) { n = read(b, buf, sizeof buf); got += n; reads_++; if (n < least) least = n; } pthread_join(t, 0); (void)q; printf("; one write of 1048576, reads of 65536: %d reads, the least %d\n", reads_, least); }
    mixed("8. TCP", b, a, 100, 200000); mixed("   TCP", b, a, 4096, 50000); mixed("   TCP", b, a, 1 << 20, 200); close(a); close(b);
    both(&a, &b); nonblocking(a); { long all = 0; int calls = 0, last = 0; while ((n = write(a, big, 1 << 20)) > 0) { all += n; calls++; last = n; } printf("9. nobody reads: %ld bytes taken in %d calls of 1048576, the last took %d, then %s; all of it counts as written\n", all, calls, last, said(n)); } close(a); close(b);

    both(&a, &b); close(b); ms(20); printf("10. the other closed, nothing unread: write %s", said(write(a, "a", 1))); ms(20); printf(", then %s", said(write(a, "a", 1))); printf(", then %s; read %s\n", said(write(a, "a", 1)), said(read(a, buf, 9))); close(a);
    both(&a, &b); write(b, "data", 4); write(a, "unread", 6); ms(20); close(b); ms(20); printf("11. the other sent 4 and closed with 6 unread: read %s", said(read(a, buf, 100))); printf(", %s", said(read(a, buf, 100))); printf(", %s; write %s\n", said(read(a, buf, 100)), said(write(a, "a", 1))); close(a);
    both(&a, &b); write(b, "data", 4); write(a, "unread", 6); ms(20); close(b); ms(20); printf("12. the same, but writing first: write %s", said(write(a, "a", 1))); printf(", %s", said(write(a, "a", 1))); printf("; read %s", said(read(a, buf, 100))); printf(", %s\n", said(read(a, buf, 100))); close(a);
    both(&a, &b); write(a, "unread", 6); write(b, "data", 4); ms(20); shutdown(b, SHUT_WR); close(b); ms(20); printf("13. shutdown for writing, then close with 6 unread: read %s", said(read(a, buf, 100))); printf(", %s", said(read(a, buf, 100))); printf(", %s; write %s", said(read(a, buf, 100)), said(write(a, "a", 1))); printf(", %s\n", said(write(a, "a", 1))); close(a);
    both(&a, &b); { struct linger l = {1, 0}; setsockopt(b, SOL_SOCKET, SO_LINGER, &l, sizeof l); write(b, "data", 4); ms(20); close(b); ms(20); printf("14. linger 0, sent 4, closed: read %s", said(read(a, buf, 100))); printf(", %s", said(read(a, buf, 100))); printf(", %s\n", said(read(a, buf, 100))); close(a); }
    both(&a, &b); { nonblocking(b); long all = 0; while ((n = write(b, big, 1 << 20)) > 0) all += n; write(a, "u", 1); ms(20); close(b); ms(20); long got = 0; while ((n = read(a, buf, sizeof buf)) > 0) got += n; printf("15. wrote %ld, closed with 1 unread: the other reads %ld, then %s\n", all, got, said(n)); close(a); }
    both(&a, &b); { nonblocking(b); long all = 0; while ((n = write(b, big, 1 << 20)) > 0) all += n; close(b); ms(20); long got = 0; while ((n = read(a, buf, sizeof buf)) > 0) got += n; printf("16. wrote %ld, closed, nothing unread: the other reads %ld, then %s\n", all, got, said(n)); close(a); }
    both(&a, &b); { int q[3] = {b, 0, 0}; pthread_t t; pthread_create(&t, 0, reads, q); ms(50); shutdown(b, SHUT_RD); ms(50); printf("17. shut for reading while a thread waits in read: over %d with %d", q[2], q[1]); write(a, "late", 4); ms(20); printf("; the other writes 4, read %s", said(read(b, buf, 9))); printf(", then %s\n", said(read(b, buf, 9))); pthread_join(t, 0); close(a); close(b); }
    both(&a, &b); shutdown(a, SHUT_WR); ms(20); printf("18. shut for writing: the other reads %s", said(read(b, buf, 9))); printf(", writes %s", said(write(b, "back", 4))); ms(20); printf(", and that is read: %s; own write %s; poll there %#x\n", said(read(a, buf, 9)), said(write(a, "a", 1)), events(b, POLLIN | POLLOUT | POLLRDHUP)); close(a); close(b);
    both(&a, &b); { struct sockaddr_in s; socklen_t l = sizeof s; close(b); ms(20); close(a); ms(20); s = (struct sockaddr_in){.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK), .sin_port = htons(port)}; int f = socket(AF_INET, SOCK_STREAM, 0); printf("19. the accepting side closed first, then both: bind that port again %s", said(bind(f, (void *)&s, l))); int one = 1; setsockopt(f, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one); printf(", with SO_REUSEADDR %s\n", said(bind(f, (void *)&s, l))); close(f); }
    { int tries = 0; int f; struct sockaddr_in s = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)}; socklen_t l = sizeof s; f = socket(AF_INET, SOCK_STREAM, 0); bind(f, (void *)&s, l); getsockname(f, (void *)&s, &l); port = ntohs(s.sin_port); n = connects(f); printf("20. a socket connects to its own port, nobody listens: %s", said(n)); if (!n) { write(f, "me", 2); printf(", reads %s", said(read(f, buf, 9))); } puts(""); (void)tries; close(f); }
    return 0;
}
