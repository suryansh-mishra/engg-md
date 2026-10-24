/*
 * Count page faults caused by first touch of freshly mapped anonymous memory.
 *
 * A mapping is a promise. The kernel normally supplies a frame when a page is
 * first touched, which the process observes as a (minor) page fault. A second
 * pass over the same pages should cause far fewer faults, because the
 * translations now exist. Counts are approximate: the runtime itself and the
 * kernel (for example fault-around or huge pages) can change them.
 *
 * Build: cc -std=c11 -Wall -Wextra page_faults.c -o page_faults
 */
#define _POSIX_C_SOURCE 200809L
#define _DEFAULT_SOURCE
#define _DARWIN_C_SOURCE
#include <stdio.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <unistd.h>

#define MAPPING_BYTES ((size_t)32 * 1024 * 1024)

static long minor_faults(void)
{
    struct rusage ru;
    if (getrusage(RUSAGE_SELF, &ru) != 0) {
        perror("getrusage");
        return -1;
    }
    return ru.ru_minflt;
}

static void touch_every_page(volatile unsigned char *base, size_t bytes, size_t page)
{
    for (size_t off = 0; off < bytes; off += page) {
        base[off] = 1;
    }
}

int main(void)
{
    long ps = sysconf(_SC_PAGESIZE);
    if (ps <= 0) {
        perror("sysconf");
        return 1;
    }
    size_t page = (size_t)ps;
    size_t pages = MAPPING_BYTES / page;

    long fb = minor_faults();
    unsigned char *base = mmap(NULL, MAPPING_BYTES, PROT_READ | PROT_WRITE,
                               MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (base == MAP_FAILED) {
        perror("mmap");
        return 1;
    }

    long f0 = minor_faults();
    touch_every_page(base, MAPPING_BYTES, page);
    long f1 = minor_faults();
    touch_every_page(base, MAPPING_BYTES, page);
    long f2 = minor_faults();
    if (fb < 0 || f0 < 0 || f1 < 0 || f2 < 0) {
        munmap(base, MAPPING_BYTES);
        return 1;
    }

    printf("page size %zu bytes, mapping %zu pages\n", page, pages);
    printf("faults during mmap call        : %ld\n", f0 - fb);
    printf("faults during first-touch pass : %ld\n", f1 - f0);
    printf("faults during second pass      : %ld\n", f2 - f1);

    if (munmap(base, MAPPING_BYTES) != 0) {
        perror("munmap");
        return 1;
    }
    return 0;
}
