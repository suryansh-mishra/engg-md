/*
 * Length-prefixed framing over TCP, with partial I/O, EINTR handling and a
 * total monotonic deadline. Loopback only: 127.0.0.1, OS-chosen ports.
 * Each scenario forks a short-lived peer and waits for it before moving on.
 * The exit status is nonzero if any scenario does not produce its expected result
 * (an expected "frame too large", "EOF mid-frame" or "deadline exceeded" is a success).
 *
 * Build: cc -Wall -Wextra -O2 framing_demo.c -o framing_demo
 * Run:   ./framing_demo
 */
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define MAX_FRAME 1024

enum { OK, EOF_CLEAN, EOF_MID, TOO_BIG, DEADLINE, IO_ERROR };

static const char *names[] = { "ok", "clean EOF", "EOF mid-frame", "frame too large", "deadline exceeded", "I/O error" };
static volatile long eintr_count;

static long long now_ms(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000LL + ts.tv_nsec / 1000000;
}

static void sleep_ms(int ms)
{
    struct timespec ts = { ms / 1000, (ms % 1000) * 1000000L };
    while (nanosleep(&ts, &ts) == -1 && errno == EINTR) {
    }
}

/* Wait until fd is ready or the absolute deadline passes. EINTR recomputes the time left. */
static int wait_fd(int fd, short events, long long deadline)
{
    for (;;) {
        long long remaining = deadline - now_ms();
        if (remaining <= 0)
            return 0;
        struct pollfd p = { fd, events, 0 };
        int r = poll(&p, 1, (int)remaining);
        if (r > 0)
            return 1;
        if (r == 0)
            return 0;
        if (errno == EINTR) {
            eintr_count++;
            continue;
        }
        return -1;
    }
}

static int recv_exact(int fd, unsigned char *buf, size_t n, long long deadline, size_t *got_out)
{
    size_t got = 0;
    *got_out = 0;
    while (got < n) {
        int w = wait_fd(fd, POLLIN, deadline);
        if (w == 0)
            return DEADLINE;
        if (w < 0)
            return IO_ERROR;
        ssize_t r = recv(fd, buf + got, n - got, 0);
        if (r > 0) {
            got += (size_t)r;
            *got_out = got;
            continue;
        }
        if (r == 0)
            return got == 0 ? EOF_CLEAN : EOF_MID;
        if (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK)
            continue;
        return IO_ERROR;
    }
    return OK;
}

static int read_frame(int fd, unsigned char *buf, size_t *len_out, long long deadline)
{
    uint32_t be;
    size_t got;
    int rc = recv_exact(fd, (unsigned char *)&be, sizeof be, deadline, &got);
    if (rc != OK)
        return rc;
    uint32_t len = ntohl(be);
    if (len > MAX_FRAME)
        return TOO_BIG;
    *len_out = len;
    if (len == 0)
        return OK;
    rc = recv_exact(fd, buf, len, deadline, &got);
    return rc == EOF_CLEAN ? EOF_MID : rc;
}

static int send_all(int fd, const unsigned char *buf, size_t n, long long deadline, long *partial, long *blocked)
{
    size_t sent = 0;
    while (sent < n) {
        if (now_ms() >= deadline) /* absolute deadline, checked on every iteration */
            return DEADLINE;
        ssize_t r = send(fd, buf + sent, n - sent, 0);
        if (r > 0) {
            if ((size_t)r < n - sent)
                (*partial)++;
            sent += (size_t)r;
            continue;
        }
        if (r == 0)
            return IO_ERROR; /* no progress: do not spin */
        if (errno == EINTR)
            continue;
        if (errno == EAGAIN || errno == EWOULDBLOCK) {
            (*blocked)++;
            int w = wait_fd(fd, POLLOUT, deadline);
            if (w == 0)
                return DEADLINE;
            if (w < 0)
                return IO_ERROR;
            continue;
        }
        return IO_ERROR;
    }
    return OK;
}

static size_t put_frame(unsigned char *out, const char *payload)
{
    uint32_t len = (uint32_t)strlen(payload);
    uint32_t be = htonl(len);
    memcpy(out, &be, 4);
    memcpy(out + 4, payload, len);
    return 4 + len;
}

typedef void (*peer_fn)(int fd);

/* Listen on an OS-chosen loopback port, fork a peer that connects, accept it (nonblocking). */
static int start(peer_fn peer, pid_t *pid)
{
    int ls = socket(AF_INET, SOCK_STREAM, 0);
    struct sockaddr_in a;
    memset(&a, 0, sizeof a);
    a.sin_family = AF_INET;
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    socklen_t alen = sizeof a;
    if (ls < 0 || bind(ls, (struct sockaddr *)&a, sizeof a) < 0 || listen(ls, 1) < 0 ||
        getsockname(ls, (struct sockaddr *)&a, &alen) < 0) {
        perror("listen");
        exit(1);
    }
    fflush(stdout);
    *pid = fork();
    if (*pid < 0) {
        perror("fork");
        close(ls);
        exit(1);
    }
    if (*pid == 0) {
        close(ls);
        alarm(10);
        int fd = socket(AF_INET, SOCK_STREAM, 0);
        if (connect(fd, (struct sockaddr *)&a, sizeof a) < 0)
            _exit(2);
        peer(fd);
        close(fd);
        _exit(0);
    }
    int conn = -1;
    if (wait_fd(ls, POLLIN, now_ms() + 5000) > 0)
        conn = accept(ls, NULL, NULL);
    close(ls);
    int flags = conn >= 0 ? fcntl(conn, F_GETFL) : -1;
    if (flags < 0 || fcntl(conn, F_SETFL, flags | O_NONBLOCK) < 0) {
        perror("accept or fcntl");
        if (conn >= 0)
            close(conn);
        kill(*pid, SIGKILL);
        waitpid(*pid, NULL, 0);
        exit(1);
    }
    return conn;
}

static int finish(int conn, pid_t pid)
{
    int status = 0;
    close(conn);
    waitpid(pid, &status, 0);
    return WIFEXITED(status) ? WEXITSTATUS(status) : 99;
}

static void peer_coalesced(int fd)
{
    unsigned char buf[64];
    size_t n = put_frame(buf, "one");
    n += put_frame(buf + n, "two");
    n += put_frame(buf + n, "three");
    send(fd, buf, n, 0);
}

static void peer_dribble(int fd)
{
    unsigned char buf[64];
    size_t n = put_frame(buf, "slowly arriving");
    for (size_t i = 0; i < n; i++) {
        send(fd, buf + i, 1, 0);
        sleep_ms(2);
    }
}

static void peer_oversize(int fd)
{
    uint32_t be = htonl(0x7FFFFFFFu);
    send(fd, &be, 4, 0);
    send(fd, "junk", 4, 0);
    sleep_ms(200);
}

static void peer_truncated(int fd)
{
    unsigned char buf[44];
    uint32_t be = htonl(100);
    memcpy(buf, &be, 4);
    memset(buf + 4, 'x', 40);
    send(fd, buf, sizeof buf, 0);
}

static void peer_header_only(int fd)
{
    uint32_t be = htonl(100);
    send(fd, &be, 4, 0);
}

static void peer_drip(int fd)
{
    unsigned char buf[64];
    size_t n = put_frame(buf, "yyyyyyyyyyyyyyyyyyyyyyyyyyyyyy");
    for (size_t i = 0; i < n; i++) {
        if (send(fd, buf + i, 1, 0) < 0)
            return;
        sleep_ms(50);
    }
}

static void peer_late(int fd)
{
    unsigned char buf[64];
    size_t n = put_frame(buf, "worth the wait");
    sleep_ms(300);
    send(fd, buf, n, 0);
}

static void peer_slow_reader(int fd)
{
    static unsigned char buf[65536];
    size_t total = 0;
    ssize_t r;
    sleep_ms(400);
    while ((r = recv(fd, buf, sizeof buf, 0)) > 0)
        total += (size_t)r;
    _exit(total == 8u * 1024 * 1024 ? 0 : 1);
}

static void on_alarm(int sig)
{
    (void)sig;
}

/* Returns 1 if the final result and frame count are the expected ones and the peer exited cleanly. */
static int read_all(const char *label, peer_fn peer, long long budget_ms, int want_rc, int want_count)
{
    pid_t pid;
    int conn = start(peer, &pid);
    unsigned char buf[MAX_FRAME + 1];
    size_t len;
    long long deadline = now_ms() + budget_ms;
    int rc, count = 0;
    printf("%s:", label);
    while ((rc = read_frame(conn, buf, &len, deadline)) == OK) {
        buf[len] = 0;
        printf(" [%s]", buf);
        count++;
    }
    printf(" -> %s after %d frame(s)\n", names[rc], count);
    int peer_status = finish(conn, pid);
    return rc == want_rc && count == want_count && peer_status == 0;
}

int main(void)
{
    int ok = 1;
    signal(SIGPIPE, SIG_IGN);
    ok &= read_all("1. three frames in one send ", peer_coalesced, 3000, EOF_CLEAN, 3);
    ok &= read_all("2. one frame, byte by byte  ", peer_dribble, 3000, EOF_CLEAN, 1);
    ok &= read_all("3. length header of 2 GiB   ", peer_oversize, 3000, TOO_BIG, 0);
    ok &= read_all("4. EOF mid-frame (40 of 100)", peer_truncated, 3000, EOF_MID, 0);
    ok &= read_all("5. drip, 500 ms total budget", peer_drip, 500, DEADLINE, 0);
    ok &= read_all("6. header says 100, then EOF", peer_header_only, 3000, EOF_MID, 0);

    {
        pid_t pid;
        int conn = start(peer_late, &pid);
        struct sigaction sa;
        memset(&sa, 0, sizeof sa);
        sa.sa_handler = on_alarm; /* no SA_RESTART: blocked calls fail with EINTR */
        sigaction(SIGALRM, &sa, NULL);
        struct itimerval tv = { { 0, 50000 }, { 0, 50000 } };
        eintr_count = 0;
        setitimer(ITIMER_REAL, &tv, NULL);
        unsigned char buf[MAX_FRAME + 1];
        size_t len = 0;
        int rc = read_frame(conn, buf, &len, now_ms() + 2000);
        struct itimerval off = { { 0, 0 }, { 0, 0 } };
        setitimer(ITIMER_REAL, &off, NULL);
        buf[len] = 0;
        printf("7. timer signals while waiting: %s [%s]; poll was interrupted (EINTR): %s\n", names[rc], buf,
               eintr_count > 0 ? "yes" : "no");
        ok &= rc == OK && strcmp((char *)buf, "worth the wait") == 0;
        ok &= finish(conn, pid) == 0;
    }

    {
        pid_t pid;
        int conn = start(peer_slow_reader, &pid);
        int small = 16384;
        setsockopt(conn, SOL_SOCKET, SO_SNDBUF, &small, sizeof small);
        size_t n = 8u * 1024 * 1024;
        unsigned char *data = malloc(n);
        memset(data, 'z', n);
        long partial = 0, blocked = 0;
        int rc = send_all(conn, data, n, now_ms() + 10000, &partial, &blocked);
        shutdown(conn, SHUT_WR);
        int peer_status = finish(conn, pid);
        printf("8. 8 MiB to a slow reader: %s, partial sends seen=%s, would-block seen=%s, peer got every byte=%s\n",
               names[rc], partial > 0 ? "yes" : "no", blocked > 0 ? "yes" : "no", peer_status == 0 ? "yes" : "no");
        ok &= rc == OK && peer_status == 0;
        free(data);
    }
    if (!ok)
        printf("FAILED: a scenario did not produce its expected result\n");
    return ok ? 0 : 1;
}
