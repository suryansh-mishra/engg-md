/*
 * Kernel deep dive: the boundary between your code and the kernel.
 *
 * Experiment 1: hand the kernel a pointer to a page this process may not touch.
 *               A direct access would be a fault; a system call reports EFAULT
 *               and the process carries on. The kernel checks user pointers
 *               before it trusts them.
 * Experiment 2: split time into computing in user mode, many small calls into
 *               the kernel, and waiting inside the kernel. Waiting takes wall
 *               time but almost no CPU time: a slow request is not always busy.
 *
 * Build: cc -std=c11 -Wall -Wextra -Werror kernel.c -o kernel
 * Exit status is nonzero if an invariant fails. Everything is bounded (about 1 s).
 */
#if defined(__linux__)
#define _GNU_SOURCE
#elif defined(__APPLE__)
#define _DARWIN_C_SOURCE
#endif
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/time.h>
#include <unistd.h>

static int failures;

static void check(bool ok, const char *what)
{
    if (!ok) {
        printf("FAILED: %s\n", what);
        failures++;
    }
}

static double ms_of(struct timeval tv)
{
    return tv.tv_sec * 1000.0 + tv.tv_usec / 1000.0;
}

static double wall_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1e6;
}

struct snapshot {
    double wall, user, sys;
};

static struct snapshot snap(void)
{
    struct rusage ru;
    getrusage(RUSAGE_SELF, &ru);
    return (struct snapshot){ wall_ms(), ms_of(ru.ru_utime), ms_of(ru.ru_stime) };
}

static void report(const char *name, struct snapshot a, struct snapshot b)
{
    printf("   %-22s wall %7.1f ms   user %7.1f ms   sys %7.1f ms\n", name,
           b.wall - a.wall, b.user - a.user, b.sys - a.sys);
}

static void experiment_bad_pointer(void)
{
    int fds[2];
    if (pipe(fds) != 0) {
        perror("pipe");
        failures++;
        return;
    }
    long page = sysconf(_SC_PAGESIZE);
    void *guard = mmap(NULL, (size_t)page, PROT_NONE, MAP_PRIVATE | MAP_ANON, -1, 0);
    if (guard == MAP_FAILED) {
        perror("mmap");
        failures++;
        return;
    }
    errno = 0;
    ssize_t bad = write(fds[1], guard, 16);   /* the kernel must copy from this address */
    int bad_errno = errno;
    ssize_t good = write(fds[1], "ok", 2);
    printf("1. write() from a PROT_NONE page: returned %zd, errno %s; write() from a valid buffer: %zd\n",
           bad, bad_errno == EFAULT ? "EFAULT" : strerror(bad_errno), good);
    check(bad == -1 && bad_errno == EFAULT, "bad user pointer should fail with EFAULT");
    check(good == 2, "the process keeps running and the next call works");
    munmap(guard, (size_t)page);
    close(fds[0]);
    close(fds[1]);
}

static void experiment_where_time_goes(void)
{
    puts("2. where the time goes:");
    struct snapshot t0 = snap();

    volatile uint64_t acc = 1;                 /* user mode: no kernel entry */
    for (uint64_t i = 0; i < 150000000u; i++)
        acc = acc * 6364136223846793005ULL + 1442695040888963407ULL;
    struct snapshot t1 = snap();
    report("compute in user mode", t0, t1);

    int null_fd = open("/dev/null", O_WRONLY);
    if (null_fd < 0) {
        perror("open /dev/null");
        failures++;
        return;
    }
    for (int i = 0; i < 300000; i++)           /* many short entries into the kernel */
        if (write(null_fd, "x", 1) != 1) {
            failures++;
            break;
        }
    close(null_fd);
    struct snapshot t2 = snap();
    report("300000 small writes", t1, t2);

    poll(NULL, 0, 150);                        /* blocked inside the kernel; nothing to compute */
    struct snapshot t3 = snap();
    report("wait 150 ms in poll()", t2, t3);

    double wait_wall = t3.wall - t2.wall, wait_cpu = (t3.user - t2.user) + (t3.sys - t2.sys);
    check(wait_wall >= 140.0, "poll should wait about 150 ms of wall time");
    check(wait_cpu < wait_wall / 2, "waiting in the kernel should use little CPU time");
    check(t1.user - t0.user > t1.sys - t0.sys, "pure computation should be mostly user time");
}

int main(void)
{
    experiment_bad_pointer();
    experiment_where_time_goes();
    puts(failures ? "FAILED" : "OK");
    return failures ? 1 : 0;
}
