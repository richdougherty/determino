// Does a look without waiting miss an event that is there? cc -O1 -pthread epoll.c -o epoll && ./epoll
#include <pthread.h>
#include <stdio.h>
#include <sys/epoll.h>
#include <unistd.h>
static int ep; static volatile int over;
static void *looks(void *x) { struct epoll_event e[4]; while (!over) epoll_wait(ep, e, 4, 0); return 0; }
int main() {
    for (int others = 0; others < 4; others++) {
        int p[2]; pipe(p); write(p[1], "a", 1); ep = epoll_create1(0); struct epoll_event e = {EPOLLIN}, got[4]; epoll_ctl(ep, EPOLL_CTL_ADD, p[0], &e);
        over = 0; pthread_t t[4]; for (int i = 0; i < others; i++) pthread_create(&t[i], 0, looks, 0);
        long missed = 0, n = 2000000; for (long i = 0; i < n; i++) missed += epoll_wait(ep, got, 4, 0) == 0;
        over = 1; for (int i = 0; i < others; i++) pthread_join(t[i], 0);
        printf("a byte is there all the time, %d other threads look too: %ld of %ld looks without waiting found nothing\n", others, missed, n);
    }
}
