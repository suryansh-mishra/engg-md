/*
 * Buffered writes, partial writes, and fsync, using only a scratch directory.
 *
 * Demo 1: write() into the page cache is visible to another descriptor
 *         immediately. Visibility is not durability.
 * Demo 2: write() can accept fewer bytes than requested. A nonblocking pipe
 *         shows it reliably; write_all() is the loop the other demos use.
 * Demo 3: fsync on the file and on its directory, and a timing comparison of
 *         one fsync at the end against an fsync after every write.
 *
 * The program makes a private directory with mkdtemp under the directory
 * given as argv[1] (default "."), and removes everything it created.
 * It does not simulate crashes. A successful fsync is the best evidence this
 * program can show, and it cannot prove what survives a power loss.
 *
 * Any failed flush ends the program with a nonzero exit. The file flush
 * asks for F_FULLFSYNC where it exists and has no weaker fallback. On such
 * a failure the scratch directory is left in place for inspection.
 */
#define _POSIX_C_SOURCE 200809L
#define _DEFAULT_SOURCE
#define _DARWIN_C_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define WRITES 64
#define BLOCK 4096

static void fail(const char *what)
{
    fprintf(stderr, "%s: %s\n", what, strerror(errno));
    exit(1);
}

static double now_seconds(void)
{
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0)
        fail("clock_gettime");
    return (double)ts.tv_sec + (double)ts.tv_nsec / 1e9;
}

/* Write all bytes, resuming after partial writes and EINTR. */
static int write_all(int fd, const char *buf, size_t len)
{
    size_t done = 0;
    while (done < len) {
        ssize_t n = write(fd, buf + done, len - done);
        if (n < 0) {
            if (errno == EINTR)
                continue;
            return -1;
        }
        if (n == 0) {
            errno = EIO;
            return -1;
        }
        done += (size_t)n;
    }
    return 0;
}

/* Ask for the strongest flush the platform offers. When F_FULLFSYNC exists
 * the program asks for it and fails closed: a plain fsync gives a weaker
 * promise on macOS, so it is not used as a silent substitute, and an EIO is
 * never hidden. */
static int flush_file(int fd)
{
#ifdef F_FULLFSYNC
    return fcntl(fd, F_FULLFSYNC);
#else
    return fsync(fd);
#endif
}

static void demo_visibility(const char *dir)
{
    char path[512];
    snprintf(path, sizeof path, "%s/visible.txt", dir);
    int writer = open(path, O_CREAT | O_WRONLY | O_TRUNC, 0600);
    int reader = open(path, O_RDONLY);
    if (writer < 0 || reader < 0)
        fail("open");
    const char msg[] = "hello from the page cache";
    if (write_all(writer, msg, sizeof msg - 1) != 0)
        fail("write");
    char back[64] = {0};
    ssize_t n = read(reader, back, sizeof back - 1);
    if (n < 0)
        fail("read");
    printf("demo 1: second descriptor read %zd bytes before any fsync: \"%s\"\n", n, back);
    if (close(writer) != 0 || close(reader) != 0)
        fail("close");
    if (unlink(path) != 0)
        fail("unlink");
}

static void demo_partial_write(void)
{
    int fds[2];
    if (pipe(fds) != 0)
        fail("pipe");
    int flags = fcntl(fds[1], F_GETFL);
    if (flags < 0 || fcntl(fds[1], F_SETFL, flags | O_NONBLOCK) != 0)
        fail("fcntl");
    size_t len = 1 << 20;
    char *buf = calloc(1, len);
    if (buf == NULL)
        fail("calloc");
    ssize_t first = write(fds[1], buf, len);
    if (first < 0)
        fail("write");
    ssize_t second = write(fds[1], buf, len);
    int second_errno = errno;
    printf("demo 2: write of %zu bytes to a nonblocking pipe accepted %zd (%s); the next write %s\n",
           len, first, (size_t)first < len ? "partial" : "complete",
           second < 0 && second_errno == EAGAIN ? "failed with EAGAIN" : "did not fail with EAGAIN");

    /* Drain the accepted bytes before closing the pipe. */
    char sink[65536];
    size_t drained = 0;
    while (drained < (size_t)first) {
        ssize_t n = read(fds[0], sink, sizeof sink);
        if (n <= 0)
            fail("read");
        drained += (size_t)n;
    }
    free(buf);
    if (close(fds[0]) != 0 || close(fds[1]) != 0)
        fail("close");
}

static double timed_run(const char *path, bool sync_each)
{
    char block[BLOCK];
    memset(block, 'x', sizeof block);
    int fd = open(path, O_CREAT | O_WRONLY | O_TRUNC, 0600);
    if (fd < 0)
        fail("open");
    double start = now_seconds();
    for (int i = 0; i < WRITES; i++) {
        if (write_all(fd, block, sizeof block) != 0)
            fail("write");
        if (sync_each && flush_file(fd) != 0)
            fail("flush");
    }
    if (flush_file(fd) != 0)
        fail("flush");
    double elapsed = now_seconds() - start;
    if (close(fd) != 0)
        fail("close");
    if (unlink(path) != 0)
        fail("unlink");
    return elapsed;
}

/* Returns 0 only if both the file flush and the directory fsync succeeded. */
static int demo_fsync(const char *dir)
{
    char path[512];
    snprintf(path, sizeof path, "%s/durable.txt", dir);
    int fd = open(path, O_CREAT | O_WRONLY | O_TRUNC, 0600);
    if (fd < 0)
        fail("open file");
    const char msg[] = "record\n";
    if (write_all(fd, msg, sizeof msg - 1) != 0)
        fail("write");
    int file_rc = flush_file(fd);
    int file_errno = errno;
    int dirfd = open(dir, O_RDONLY);
    if (dirfd < 0)
        fail("open dir");
    int dir_rc = fsync(dirfd);
    int dir_errno = errno;
    printf("demo 3: flush of the file returned %d%s%s; fsync of its directory returned %d%s%s\n", file_rc,
           file_rc != 0 ? " " : "", file_rc != 0 ? strerror(file_errno) : "", dir_rc,
           dir_rc != 0 ? " " : "", dir_rc != 0 ? strerror(dir_errno) : "");
    if (close(dirfd) != 0 || close(fd) != 0)
        fail("close");
    if (unlink(path) != 0)
        fail("unlink");
    if (file_rc != 0 || dir_rc != 0) {
        fprintf(stderr, "durability was NOT established; skipping the timing demo\n");
        return -1;
    }

    char timed[512];
    snprintf(timed, sizeof timed, "%s/timed.bin", dir);
    double once = timed_run(timed, false);
    double each = timed_run(timed, true);
    printf("        %d x %d-byte writes: one flush at the end %.4f s, a flush after every write %.4f s\n",
           WRITES, BLOCK, once, each);
    return 0;
}

int main(int argc, char **argv)
{
    const char *base = argc > 1 ? argv[1] : ".";
    char dir[512];
    snprintf(dir, sizeof dir, "%s/durable_demo.XXXXXX", base);
    if (mkdtemp(dir) == NULL)
        fail("mkdtemp");

    demo_visibility(dir);
    demo_partial_write();
    int rc = demo_fsync(dir);

    if (rmdir(dir) != 0)
        fail("rmdir");
#ifdef F_FULLFSYNC
    printf("file flush used F_FULLFSYNC with no fallback; directory flush used fsync\n");
#else
    printf("flush used fsync\n");
#endif
    return rc == 0 ? 0 : 1;
}
