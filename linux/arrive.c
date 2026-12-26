// On one machine: once write (or close) has returned, is it there for the other side? cc -O1 -pthread arrive.c -o arrive && ./arrive [seconds]
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>
static atomic_long told, seen; static atomic_int over; static int out;
static void both(int *a, int *b) { struct sockaddr_in s = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)}; socklen_t n = sizeof s; int l = socket(AF_INET, SOCK_STREAM, 0); bind(l, (void *)&s, n); listen(l, 1); getsockname(l, (void *)&s, &n); *a = socket(AF_INET, SOCK_STREAM, 0); connect(*a, (void *)&s, n); *b = accept(l, 0, 0); close(l); }
static void *writes(void *x) { for (long i = 1; !over; i++) { write(out, "a", 1); told = i; while (seen < i && !over) ; } return 0; }
static void *busy(void *x) { int a, b; char c[65536]; both(&a, &b); while (!over) { write(a, c, sizeof c); for (int n = 0; n < sizeof c;) n += read(b, c, sizeof c); } return 0; }
int main(int argc, char **argv) {
    int secs = argc > 1 ? atoi(argv[1]) : 10;
    for (int part = 0; part < 4; part++) {
        int a, b, p[2]; if (part < 2) { both(&a, &b); } else { pipe(p); a = p[1]; b = p[0]; }
        out = a; told = seen = 0; over = 0; pthread_t t, u[4]; int load = part % 2 ? 4 : 0;
        if (part >= 2) { extern int fcntl(int, int, ...); fcntl(b, 4, 04000); }
        for (int i = 0; i < load; i++) pthread_create(&u[i], 0, busy, 0);
        pthread_create(&t, 0, writes, 0); time_t end = time(0) + secs; long i = 1, late = 0; char c;
        for (; time(0) < end; i++) { while (told < i) ; ssize_t n = part < 2 ? recv(b, &c, 1, MSG_DONTWAIT) : read(b, &c, 1); if (n < 0) { late++; while ((part < 2 ? recv(b, &c, 1, MSG_DONTWAIT) : read(b, &c, 1)) < 0) ; } seen = i; }
        over = 1; pthread_join(t, 0); for (int k = 0; k < load; k++) pthread_join(u[k], 0);
        printf("%s, %d other pairs busy: write had returned and a read found nothing, %ld of %ld times\n", part < 2 ? "TCP" : "pipe", load, late, i - 1);
    }
}
