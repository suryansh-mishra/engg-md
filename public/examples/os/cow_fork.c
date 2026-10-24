/*
 * Copy-on-write after fork().
 *
 * The parent fills 16 MiB with a pattern, then forks. The child reads every
 * page, then writes every page. The program reports the child's minor page
 * faults for each phase and checks that the parent still sees the original
 * bytes afterwards.
 *
 * fault counts depend on the kernel (fault-around, huge pages, how COW
 * mappings are established), so read them as observations on one system.
 *
 * Build: cc -std=c11 -Wall -Wextra cow_fork.c -o cow_fork
 */
#define _POSIX_C_SOURCE 200809L
#define _DEFAULT_SOURCE
#define _DARWIN_C_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <unistd.h>

#define BYTES ((size_t)16 * 1024 * 1024)

static long minor_faults(void)
{
    struct rusage ru;
    if (getrusage(RUSAGE_SELF, &ru) != 0) {
        return -1;
    }
    return ru.ru_minflt;
}

static unsigned char pattern(size_t i)
{
    return (unsigned char)(i * 31u + 7u);
}

static int child_main(unsigned char *buf, size_t page)
{
    unsigned long sum = 0;
    long f0 = minor_faults();
    for (size_t off = 0; off < BYTES; off += page) {
        sum += buf[off];
    }
    long f1 = minor_faults();
    for (size_t off = 0; off < BYTES; off += page) {
        buf[off] = 0xEE; /* first write to each shared page forces a private copy */
    }
    long f2 = minor_faults();
    if (f0 < 0 || f1 < 0 || f2 < 0) {
        return 2;
    }
    printf("child: read pass faults  %ld (checksum %lu)\n", f1 - f0, sum);
    printf("child: write pass faults %ld\n", f2 - f1);
    fflush(stdout);
    return 0;
}

int main(void)
{
    long ps = sysconf(_SC_PAGESIZE);
    if (ps <= 0) {
        perror("sysconf");
        return 1;
    }
    size_t page = (size_t)ps;

    unsigned char *buf = mmap(NULL, BYTES, PROT_READ | PROT_WRITE,
                              MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (buf == MAP_FAILED) {
        perror("mmap");
        return 1;
    }
    for (size_t off = 0; off < BYTES; off += page) {
        buf[off] = pattern(off);
    }
    printf("parent: %zu pages written before fork (page size %zu)\n", BYTES / page, page);
    fflush(stdout);

    pid_t pid = fork();
    if (pid < 0) {
        perror("fork");
        munmap(buf, BYTES);
        return 1;
    }
    if (pid == 0) {
        _exit(child_main(buf, page));
    }

    int status;
    if (waitpid(pid, &status, 0) < 0) {
        perror("waitpid");
        return 1;
    }
    int ok = WIFEXITED(status) && WEXITSTATUS(status) == 0;

    size_t damaged = 0;
    for (size_t off = 0; off < BYTES; off += page) {
        if (buf[off] != pattern(off)) {
            damaged++;
        }
    }
    printf("parent: pages changed by the child's writes: %zu\n", damaged);
    munmap(buf, BYTES);
    return ok && damaged == 0 ? 0 : 1;
}
