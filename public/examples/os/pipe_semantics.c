/*
 * Pipe semantics that surprise people:
 *   1. a pipe is a byte stream, not a message queue;
 *   2. end-of-file needs every write end closed, including copies;
 *   3. a writer sending more than a typical pipe capacity may have to wait for the reader.
 *
 * Build: cc -std=c11 -Wall -Wextra pipe_semantics.c -o pipe_semantics
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

static int write_all(int fd, const unsigned char *buf, size_t len)
{
    while (len > 0) {
        ssize_t n = write(fd, buf, len);
        if (n < 0) {
            if (errno == EINTR) {
                continue;
            }
            return -1;
        }
        if (n == 0) {
            errno = EIO; /* no progress for a nonzero request: fail instead of spinning */
            return -1;
        }
        buf += (size_t)n; /* a short write is normal: continue with the rest */
        len -= (size_t)n;
    }
    return 0;
}

static int demo_byte_stream(void)
{
    int p[2];
    if (pipe(p) != 0) {
        perror("pipe");
        return -1;
    }
    if (write_all(p[1], (const unsigned char *)"one\n", 4) != 0 ||
        write_all(p[1], (const unsigned char *)"two\n", 4) != 0) {
        perror("write");
        return -1;
    }
    unsigned char buf[64];
    ssize_t n = read(p[0], buf, sizeof buf);
    printf("two writes of 4 bytes, one read returned %zd bytes\n", n);
    close(p[0]);
    close(p[1]);
    return n == 8 ? 0 : -1;
}

static int demo_eof(void)
{
    int p[2];
    if (pipe(p) != 0) {
        perror("pipe");
        return -1;
    }
    int flags = fcntl(p[0], F_GETFL);
    if (flags < 0 || fcntl(p[0], F_SETFL, flags | O_NONBLOCK) != 0) {
        perror("fcntl");
        return -1;
    }
    if (write_all(p[1], (const unsigned char *)"abc", 3) != 0) {
        perror("write");
        return -1;
    }
    unsigned char buf[16];
    ssize_t n = read(p[0], buf, sizeof buf);
    printf("data present:            read -> %zd\n", n);
    n = read(p[0], buf, sizeof buf);
    printf("writer still open:       read -> %zd (%s)\n", n,
           n < 0 && errno == EAGAIN ? "EAGAIN, no data yet" : "unexpected");
    close(p[1]);
    n = read(p[0], buf, sizeof buf);
    printf("all write ends closed:   read -> %zd (end-of-file)\n", n);
    close(p[0]);
    return n == 0 ? 0 : -1;
}

static int child_sum(int data_fd, int result_fd)
{
    unsigned char buf[4096];
    uint64_t total = 0, sum = 0;
    for (;;) {
        ssize_t n = read(data_fd, buf, sizeof buf);
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n < 0) {
            return 1;
        }
        if (n == 0) {
            break; /* every write end is closed */
        }
        for (ssize_t i = 0; i < n; i++) {
            sum += buf[i];
        }
        total += (uint64_t)n;
    }
    char line[64];
    int len = snprintf(line, sizeof line, "%llu %llu\n",
                       (unsigned long long)total, (unsigned long long)sum);
    return write_all(result_fd, (const unsigned char *)line, (size_t)len) == 0 ? 0 : 1;
}

static int demo_transfer(void)
{
    enum { TOTAL = 300000 }; /* often more than a pipe holds, so the writer may have to wait */
    int data[2], result[2];
    if (pipe(data) != 0 || pipe(result) != 0) {
        perror("pipe");
        return -1;
    }
    pid_t pid = fork();
    if (pid < 0) {
        perror("fork");
        return -1;
    }
    if (pid == 0) {
        close(data[1]); /* the child must not keep a write end of the data pipe */
        close(result[0]);
        _exit(child_sum(data[0], result[1]));
    }
    close(data[0]);
    close(result[1]);

    unsigned char chunk[1000];
    uint64_t expected_sum = 0;
    int rc = 0;
    for (int sent = 0; sent < TOTAL && rc == 0; sent += (int)sizeof chunk) {
        for (size_t i = 0; i < sizeof chunk; i++) {
            chunk[i] = (unsigned char)((sent + (int)i) % 251);
            expected_sum += chunk[i];
        }
        if (write_all(data[1], chunk, sizeof chunk) != 0) {
            perror("write");
            rc = -1;
        }
    }
    close(data[1]); /* signals end-of-file to the child */

    char line[64] = { 0 };
    ssize_t n = read(result[0], line, sizeof line - 1);
    close(result[0]);
    int status;
    waitpid(pid, &status, 0);
    if (rc != 0 || n <= 0 || !WIFEXITED(status) || WEXITSTATUS(status) != 0) {
        fprintf(stderr, "transfer failed\n");
        return -1;
    }
    unsigned long long got_total = 0, got_sum = 0;
    if (sscanf(line, "%llu %llu", &got_total, &got_sum) != 2) {
        return -1;
    }
    printf("child counted %llu bytes, checksum %s\n", got_total,
           got_sum == expected_sum && got_total == TOTAL ? "matches" : "DIFFERS");
    return got_sum == expected_sum && got_total == TOTAL ? 0 : -1;
}

int main(void)
{
    signal(SIGPIPE, SIG_IGN); /* report EPIPE through write() instead of dying */
    int failures = 0;
    failures += demo_byte_stream() != 0;
    failures += demo_eof() != 0;
    failures += demo_transfer() != 0;
    return failures == 0 ? 0 : 1;
}
