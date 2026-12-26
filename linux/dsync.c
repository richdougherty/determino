/* Does a write in place through O_DSYNC commit the journal when the file's name was just taken away? Counts jbd2's transactions. */
#define _GNU_SOURCE
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
static long tx(const char *info) { FILE *f = fopen(info, "r"); long n = -1; if (f) { fscanf(f, "%ld", &n); fclose(f); } return n; }
int main(int c, char **v) {
    const char *how[] = {"nothing", "O_DSYNC write", "write, fdatasync", "write, fsync"};
    for (int m = 0; m < 4; m++) {
        int hist[4] = {0};
        for (int i = 0; i < 200; i++) {
            char b[4096] = {1};
            int fd = open("dsync.tmp", O_RDWR | O_CREAT | O_TRUNC, 0666), d = open("dsync.tmp", O_RDWR | O_DSYNC);
            pwrite(fd, b, 4096, 0); fsync(fd); int dir = open(".", O_RDONLY | O_DIRECTORY); fsync(dir); close(dir);
            unlink("dsync.tmp");
            long before = tx(v[1]);
            b[0] = 2;
            if (m == 1) pwrite(d, b, 1, 0);
            if (m >= 2) pwrite(fd, b, 1, 0);
            if (m == 2) fdatasync(fd);
            if (m == 3) fsync(fd);
            long n = tx(v[1]) - before; hist[n < 0 ? 3 : n > 3 ? 3 : n]++;
            close(fd); close(d);
        }
        printf("%-18s transactions begun meanwhile: 0: %d, 1: %d, 2: %d, more: %d\n", how[m], hist[0], hist[1], hist[2], hist[3]);
    }
}
