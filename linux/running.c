/* What other threads see of one call, on the file system of the directory given. DIR says which file system.
   cc -O2 -pthread running.c -o running && ./running DIR SECONDS_EACH PART... */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static double secs;
static double now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + t.tv_nsec / 1e9; }
static void die(const char *w) { perror(w); exit(1); }
static atomic_int stop, turn, done;
static int fd, n;
static void *with(void *(*f)(void *), void (*g)(void)) {
  pthread_t t; stop = 0; turn = 0; done = 0;
  if (pthread_create(&t, 0, f, 0)) die("thread");
  g(); stop = 1; pthread_join(t, 0); return 0;
}
static int mixed(const char *b, int len) { for (int i = 1; i < len; i++) if (b[i] != b[0]) return 1; return 0; }

/* 1. a read beside a write of the same bytes */
static void *writes(void *_) {
  char *b = malloc(n);
  for (int i = 0; !stop; i++) { memset(b, i & 1 ? 'b' : 'a', n); if (pwrite(fd, b, n, 0) != n) die("pwrite"); }
  free(b); return 0;
}
static void readsMixed(void) {
  char *b = malloc(n); long all = 0, m = 0;
  for (double e = now() + secs; now() < e; all++) { if (pread(fd, b, n, 0) != n) die("pread"); m += mixed(b, n); }
  printf("1. read beside a write, %6d bytes: partly old, partly new %ld of %ld\n", n, m, all); free(b);
}

/* 2. the size while one write lengthens the file */
static void *grows(void *_) {
  char *b = calloc(1, n);
  while (!stop) { if (ftruncate(fd, 0) || pwrite(fd, b, n, 0) != n) die("grow"); }
  free(b); return 0;
}
static void sizes(void) {
  long all = 0, m = 0; struct stat s;
  for (double e = now() + secs; now() < e; all++) { fstat(fd, &s); m += s.st_size != 0 && s.st_size != n; }
  printf("2. size during one write of %d bytes to an empty file: neither 0 nor all %ld of %ld\n", n, m, all);
}

/* 3. a read beside a cut from 8192 to 100 bytes */
static void *cuts(void *_) {
  char b[8192]; memset(b, 'x', sizeof b);
  while (!stop) { if (pwrite(fd, b, sizeof b, 0) != sizeof b || ftruncate(fd, 100)) die("cut"); }
  return 0;
}
static void readsCut(void) {
  char b[4096]; long all = 0, zero = 0, shrt = 0;
  for (double e = now() + secs; now() < e; all++) {
    int r = pread(fd, b, sizeof b, 0);
    if (r > 100 && memchr(b, 0, r)) zero++; else if (r != 100 && r != 4096) shrt++;
  }
  printf("3. read beside ftruncate from 8192 to 100 (no zero was ever written): zeros past byte 100 %ld, another length %ld, of %ld\n", zero, shrt, all);
}

/* 4. open with O_TRUNC: look the name up, then cut */
static void *opensTrunc(void *_) {
  while (!stop) {
    if (turn != 1) continue;
    turn = 2; int f = open("p", O_RDWR | O_TRUNC); if (f < 0) die("p"); close(f); done = 1; while (turn == 2 && !stop); 
  }
  return 0;
}
static void put(const char *p) { int f = open(p, O_WRONLY | O_CREAT | O_TRUNC, 0600); if (f < 0 || write(f, "full", 4) != 4) die(p); close(f); }
static void truncTwoSteps(void) {
  long all = 0, m = 0; char b[8];
  for (double e = now() + secs; now() < e; all++) {
    put("p"); put("q"); int old = open("p", O_RDONLY); done = 0; turn = 1; while (turn != 2);
    for (volatile int i = rand() % 2000; i > 0; i--);
    if (rename("q", "p")) die("rename");
    int before = pread(old, b, 4, 0); while (!done); int after = pread(old, b, 4, 0);
    m += before == 4 && after == 0; close(old); turn = 0;
  }
  printf("4. open(O_TRUNC) beside a rename onto the name: old file still full after the rename, cut later %ld of %ld\n", m, all);
}

/* 5. both names of a rename, by looking them up: the new one, then the old one */
static atomic_long k, seen;
static void *renames(void *_) {
  char a[32], b[32];
  for (long i = 1; !stop; i++) {
    sprintf(a, "x%ld", i); sprintf(b, "y%ld", i); close(open(a, O_CREAT | O_WRONLY, 0600)); k = i;
    for (volatile int j = rand() % 500; j > 0; j--);
    if (rename(a, b)) die("rename");
    while (seen != i && !stop); unlink(b);
  }
  return 0;
}
static void bothNames(void) {
  long all = 0, m = 0; char a[32], b[32]; struct stat s; k = seen = 0;
  for (double e = now() + secs; now() < e;) {
    long i = k; if (i == seen) continue;
    sprintf(a, "x%ld", i); sprintf(b, "y%ld", i); while (stat(b, &s)); m += !stat(a, &s); all++; seen = i;
  }
  printf("5. rename to a name that wasn't there: the new name found, then the old one too %ld of %ld\n", m, all);
}

/* 6. two writers through two opens */
static int fd2;
static void *writes2(void *_) { char *b = malloc(n); memset(b, 'b', n); while (!stop) if (pwrite(fd2, b, n, 0) != n) die("w2"); free(b); return 0; }
static void writers(void) {
  char *a = malloc(n), *b = malloc(n); memset(a, 'a', n); long all = 0, m = 0;
  for (double e = now() + secs; now() < e; all++) { /* race, let both end, then look */
    pthread_t t; stop = 0; pthread_create(&t, 0, writes2, 0);
    for (int i = 0; i < 20; i++) if (pwrite(fd, a, n, 0) != n) die("w1");
    stop = 1; if (pwrite(fd, a, n, 0) != n) die("w1");
    pthread_join(t, 0); if (pread(fd, b, n, 0) != n) die("r"); m += mixed(b, n);
  }
  printf("6. two writers of the same %d bytes: bytes of both in the file afterwards %ld of %ld\n", n, m, all); free(a); free(b);
}

static void onAlarm(int _) {}
static void signals(void) {
  size_t big = 256u << 20; char *b = malloc(big); memset(b, 'z', big);
  struct sigaction sa = {.sa_handler = onAlarm}; sigaction(SIGALRM, &sa, 0);
  struct itimerval iv = {{0, 500}, {0, 500}}, off = {{0, 0}, {0, 0}}; int shortw = 0, shortr = 0;
  setitimer(ITIMER_REAL, &iv, 0);
  for (int i = 0; i < 5; i++) { shortw += pwrite(fd, b, big, 0) != (ssize_t)big; shortr += pread(fd, b, big, 0) != (ssize_t)big; }
  setitimer(ITIMER_REAL, &off, 0);
  printf("7. a handled signal each 0.5 ms, 256 MB at a time: short writes %d of 5, short reads %d of 5\n", shortw, shortr);
  int part = 0; fflush(stdout);
  for (int i = 0; i < 10; i++) {
    if (ftruncate(fd, 0)) die("t"); pid_t p = fork(); if (!p) { if (pwrite(fd, b, big, 0) < 0) _exit(1); _exit(0); }
    usleep(5000 + 5000 * i); kill(p, SIGKILL); waitpid(p, 0, 0); struct stat s; fstat(fd, &s); part += s.st_size > 0 && s.st_size < (off_t)big;
  }
  printf("   killed during a write of 256 MB: part of it in the file %d of 10\n", part); free(b);
}

/* 8. a limit; stdout must not be written meanwhile, it may be a file too */
static void limit(void) {
  char b[100] = {0}; struct rlimit old, rl; getrlimit(RLIMIT_FSIZE, &old); rl = old; rl.rlim_cur = 1000;
  signal(SIGXFSZ, SIG_IGN); fflush(stdout); setrlimit(RLIMIT_FSIZE, &rl); if (ftruncate(fd, 990)) die("t");
  ssize_t w1 = pwrite(fd, b, 100, 990), w2 = pwrite(fd, b, 100, 1000); int e = errno; setrlimit(RLIMIT_FSIZE, &old);
  printf("8. limit of 1000 bytes: 100 bytes at 990 give %zd, 100 at 1000 give %zd (%s)\n", w1, w2, strerror(e));
}

int main(int c, char **v) {
  if (c < 4 || chdir(v[1])) die("usage: running DIR SECONDS_EACH PART...");
  secs = atof(v[2]); fd = open("f", O_RDWR | O_CREAT | O_TRUNC, 0600); if (fd < 0) die("f");
  for (int a = 3; a < c; a++) switch (atoi(v[a])) {
    case 1: { int ns[] = {64, 4096, 65536};
      for (int i = 0; i < 3; i++) { n = ns[i]; char *b = malloc(n); memset(b, 'a', n); if (pwrite(fd, b, n, 0) != n) die("w"); with(writes, readsMixed); free(b); } break; }
    case 2: n = 1 << 20; with(grows, sizes); break;
    case 3: with(cuts, readsCut); break;
    case 4: with(opensTrunc, truncTwoSteps); break;
    case 5: with(renames, bothNames); break;
    case 6: n = 65536; fd2 = open("f", O_RDWR); writers(); break;
    case 7: signals(); break;
    case 8: limit(); break;
  }
  return 0;
}
