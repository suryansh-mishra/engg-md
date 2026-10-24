/*
 * malloc() size is not resident memory.
 *
 * Phase 1: allocate 64 MiB but touch nothing, then touch half of it.
 * Phase 2: allocate many small blocks, free every other one, and watch
 *          resident size: freed holes inside the heap are reusable by the
 *          allocator but are not necessarily returned to the OS.
 *
 * Resident size is read from task_info() on macOS and /proc/self/statm on
 * Linux. The Linux branch was not compiled or run on the macOS host used for
 * this lesson. Allocator behavior (thresholds, trimming) is implementation
 * specific, so treat the numbers as observations about one system.
 *
 * Build: cc -std=c11 -Wall -Wextra malloc_vs_resident.c -o malloc_vs_resident
 */
#define _POSIX_C_SOURCE 200809L
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#ifdef __APPLE__
#include <mach/mach.h>
#endif

#define BIG ((size_t)64 * 1024 * 1024)
#define SMALL_COUNT 80000
#define SMALL_SIZE 512

static long resident_kib(void)
{
#ifdef __APPLE__
    mach_task_basic_info_data_t info;
    mach_msg_type_number_t count = MACH_TASK_BASIC_INFO_COUNT;
    if (task_info(mach_task_self(), MACH_TASK_BASIC_INFO, (task_info_t)&info, &count) != KERN_SUCCESS) {
        return -1;
    }
    return (long)(info.resident_size / 1024);
#else
    FILE *f = fopen("/proc/self/statm", "r");
    if (f == NULL) {
        return -1;
    }
    long total_pages = 0, resident_pages = 0;
    int n = fscanf(f, "%ld %ld", &total_pages, &resident_pages);
    fclose(f);
    if (n != 2) {
        return -1;
    }
    return resident_pages * (sysconf(_SC_PAGESIZE) / 1024);
#endif
}

static void report(const char *label)
{
    printf("%-44s resident %7ld KiB\n", label, resident_kib());
}

int main(void)
{
    report("start");

    char *big = malloc(BIG);
    if (big == NULL) {
        perror("malloc");
        return 1;
    }
    report("after malloc(64 MiB), nothing touched");
    memset(big, 1, BIG / 2);
    report("after writing 32 MiB of it");
    free(big);
    report("after free(64 MiB block)");

    char **blocks = malloc(SMALL_COUNT * sizeof *blocks);
    if (blocks == NULL) {
        perror("malloc");
        return 1;
    }
    for (int i = 0; i < SMALL_COUNT; i++) {
        blocks[i] = malloc(SMALL_SIZE);
        if (blocks[i] == NULL) {
            perror("malloc");
            return 1;
        }
        memset(blocks[i], 2, SMALL_SIZE);
    }
    report("after 80000 x 512 B blocks, all touched");
    for (int i = 0; i < SMALL_COUNT; i += 2) {
        free(blocks[i]);
        blocks[i] = NULL;
    }
    report("after freeing every other block");
    for (int i = 1; i < SMALL_COUNT; i += 2) {
        free(blocks[i]);
    }
    free(blocks);
    report("after freeing the rest");
    return 0;
}
