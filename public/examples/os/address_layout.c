/*
 * Look at a process's virtual address space from the inside.
 *
 * Prints the page size, a few addresses from different regions, how an address
 * splits into page number and offset, and shows that touching a page whose
 * protection forbids access ends the offending process with SIGSEGV.
 * The faulting access runs in a short-lived child so this program survives.
 * Addresses differ between runs when address-space randomization is enabled.
 *
 * Build: cc -std=c11 -Wall -Wextra address_layout.c -o address_layout
 */
#define _POSIX_C_SOURCE 200809L
#define _DEFAULT_SOURCE /* MAP_ANONYMOUS on glibc */
#define _DARWIN_C_SOURCE /* MAP_ANON on macOS */
#include <inttypes.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <unistd.h>

static int global_counter = 42;

static void show(const char *label, const void *p, uintptr_t page)
{
    uintptr_t a = (uintptr_t)p;
    printf("%-12s 0x%012" PRIxPTR "  page 0x%" PRIxPTR "  offset 0x%03" PRIxPTR "\n",
           label, a, a / page, a % page);
}

static int fault_child(void *guard)
{
    pid_t pid = fork();
    if (pid < 0) {
        perror("fork");
        return -1;
    }
    if (pid == 0) {
        struct rlimit no_core = { 0, 0 };
        setrlimit(RLIMIT_CORE, &no_core); /* do not litter core files */
        *(volatile char *)guard = 1;      /* deliberately forbidden: the page is PROT_NONE */
        _exit(0);                         /* only reached if the fault did not happen */
    }
    int status;
    if (waitpid(pid, &status, 0) < 0) {
        perror("waitpid");
        return -1;
    }
    if (WIFSIGNALED(status)) {
        printf("child touching the PROT_NONE page was killed by signal %d (%s)\n",
               WTERMSIG(status),
               WTERMSIG(status) == SIGSEGV ? "SIGSEGV"
               : WTERMSIG(status) == SIGBUS ? "SIGBUS" : "other");
        return WTERMSIG(status) == SIGSEGV || WTERMSIG(status) == SIGBUS ? 0 : -1;
    }
    printf("child exited normally: access unexpectedly allowed\n");
    return -1;
}

int main(void)
{
    long ps = sysconf(_SC_PAGESIZE);
    if (ps <= 0) {
        perror("sysconf");
        return 1;
    }
    uintptr_t page = (uintptr_t)ps;
    printf("page size: %ld bytes\n", ps);

    int local = 7;
    void *heap = malloc(64);
    void *mapped = mmap(NULL, 4 * page, PROT_READ | PROT_WRITE,
                        MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (heap == NULL || mapped == MAP_FAILED) {
        perror("allocation");
        return 1;
    }
    show("code", (const void *)(uintptr_t)&main, page);
    show("global", &global_counter, page);
    show("malloc", heap, page);
    show("mmap", mapped, page);
    show("stack", &local, page);

    /* Make the second page of the mapping inaccessible: a hole inside the region. */
    int rc = mprotect((char *)mapped + page, page, PROT_NONE);
    if (rc != 0) {
        perror("mprotect");
        return 1;
    }
    int failed = fault_child((char *)mapped + page) != 0;

    ((char *)mapped)[0] = 1; /* neighbouring pages are still usable */
    printf("page 0 of the same mapping is still writable\n");

    munmap(mapped, 4 * page);
    free(heap);
    return failed ? 1 : 0;
}
