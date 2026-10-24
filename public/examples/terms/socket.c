/*
 * Socket deep dive: a listening socket, the connected sockets it produces, and file descriptors
 * that share one kernel object.
 *
 * One process, loopback only, ephemeral port, no files. A 10 s alarm() is the total deadline and every
 * read waits through poll() with a timeout. Any unexpected result prints FAILED and exits 1.
 *
 *   1. one listener, two clients: the accepted sockets share the listener's local port and differ in the peer;
 *   2. the listening socket carries no data;
 *   3. bytes are demultiplexed by connection, not by port;
 *   4. dup() makes a second descriptor for the same socket: closing one does not close the connection,
 *      and shutdown() through one descriptor affects the other.
 *
 * Needs a POSIX system (developed on macOS arm64; the checks hold on Linux by the documented
 * semantics of accept(2), dup(2) and close(2), but only macOS was run). The exact errno for
 * reading a listening socket differs by OS, so only "it fails" is checked.
 * Build and run:  cc -std=c11 -Wall -Wextra -Werror -o socket_demo socket.c && ./socket_demo && rm socket_demo
 */
#define _POSIX_C_SOURCE 200809L
#include <arpa/inet.h>
#include <errno.h>
#include <netinet/in.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

static void die(const char *msg) {
    printf("FAILED: %s", msg);
    if (errno) printf(" (%s)", strerror(errno));
    printf("\n");
    exit(1);
}

#define CHECK(cond, msg) do { errno = 0; if (!(cond)) die(msg); } while (0)

static struct sockaddr_in local_of(int fd) {
    struct sockaddr_in a;
    socklen_t n = sizeof a;
    CHECK(getsockname(fd, (struct sockaddr *)&a, &n) == 0, "getsockname");
    return a;
}

static struct sockaddr_in peer_of(int fd) {
    struct sockaddr_in a;
    socklen_t n = sizeof a;
    CHECK(getpeername(fd, (struct sockaddr *)&a, &n) == 0, "getpeername");
    return a;
}

static int tcp_socket(void) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    CHECK(fd >= 0, "socket");
    return fd;
}

/* Reads exactly want bytes, or returns the byte count so far with *eof set, within 2 s. */
static int read_within(int fd, char *buf, int want, int *eof) {
    int got = 0;
    *eof = 0;
    while (got < want) {
        struct pollfd p = { fd, POLLIN, 0 };
        int r = poll(&p, 1, 2000);
        CHECK(r == 1, "timed out waiting for data");
        ssize_t n = read(fd, buf + got, (size_t)(want - got));
        CHECK(n >= 0, "read");
        if (n == 0) {
            *eof = 1;
            break;
        }
        got += (int)n;
    }
    return got;
}

static void expect_text(int fd, const char *want) {
    char buf[16];
    int eof;
    int n = read_within(fd, buf, (int)strlen(want), &eof);
    CHECK(!eof && n == (int)strlen(want) && memcmp(buf, want, (size_t)n) == 0, want);
}

static void expect_eof(int fd, const char *msg) {
    char c;
    int eof;
    CHECK(read_within(fd, &c, 1, &eof) == 0 && eof, msg);
}

static void send_text(int fd, const char *text) {
    CHECK(write(fd, text, strlen(text)) == (ssize_t)strlen(text), "write");
}

static void describe(const char *role, int fd) {
    struct sockaddr_in l = local_of(fd), p = peer_of(fd);
    char ls[16], ps[16];
    inet_ntop(AF_INET, &l.sin_addr, ls, sizeof ls);
    inet_ntop(AF_INET, &p.sin_addr, ps, sizeof ps);
    printf("  %-18s local %s:%-5u peer %s:%u\n", role, ls, ntohs(l.sin_port), ps, ntohs(p.sin_port));
}

static int connect_to(struct sockaddr_in server) {
    int fd = tcp_socket();
    CHECK(connect(fd, (struct sockaddr *)&server, sizeof server) == 0, "connect");
    return fd;
}

int main(void) {
    signal(SIGPIPE, SIG_IGN);
    alarm(10);

    int listener = tcp_socket();
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof addr);
    addr.sin_family = AF_INET;
    CHECK(inet_pton(AF_INET, "127.0.0.1", &addr.sin_addr) == 1, "inet_pton");
    addr.sin_port = 0;
    CHECK(bind(listener, (struct sockaddr *)&addr, sizeof addr) == 0, "bind");
    CHECK(listen(listener, 4) == 0, "listen");
    struct sockaddr_in server = local_of(listener);
    unsigned port = ntohs(server.sin_port);
    CHECK(port != 0, "no ephemeral port was assigned");

    puts("1. One listener, two connections");
    int c1 = connect_to(server);
    int s1 = accept(listener, NULL, NULL);
    CHECK(s1 >= 0, "accept 1");
    int c2 = connect_to(server);
    int s2 = accept(listener, NULL, NULL);
    CHECK(s2 >= 0, "accept 2");
    printf("  listener on 127.0.0.1:<port>; accepted sockets reuse that local port\n");
    describe("accepted #1", s1);
    describe("accepted #2", s2);
    struct sockaddr_in a1 = local_of(s1), a2 = local_of(s2), p1 = peer_of(s1), p2 = peer_of(s2);
    CHECK(ntohs(a1.sin_port) == port && ntohs(a2.sin_port) == port, "accepted sockets should share the listener's port");
    CHECK(p1.sin_port != p2.sin_port, "the two peers should have different ports");
    CHECK(p1.sin_port == local_of(c1).sin_port && p2.sin_port == local_of(c2).sin_port, "client/server views should mirror");
    puts("  the pair (local address, local port, peer address, peer port) is what tells them apart");

    puts("2. The listening socket carries no data");
    char scratch;
    errno = 0;
    ssize_t n = read(listener, &scratch, 1);
    int saved = errno;
    printf("  read(listener) returned %zd (%s)\n", n, strerror(saved));
    CHECK(n == -1, "reading a listening socket should fail");

    puts("3. Bytes follow the connection, not the port");
    send_text(c1, "one");
    send_text(c2, "two");
    expect_text(s2, "two");
    expect_text(s1, "one");
    puts("  \"one\" arrived only on accepted #1 and \"two\" only on accepted #2, though both use the same local port");

    puts("4. Two descriptors, one socket");
    int s1b = dup(s1);
    CHECK(s1b >= 0, "dup");
    CHECK(close(s1) == 0, "close original");
    send_text(s1b, "via-dup");
    expect_text(c1, "via-dup");
    puts("  after close(original) the connection still works through the duplicate");
    int s2b = dup(s2);
    CHECK(s2b >= 0, "dup 2");
    CHECK(shutdown(s2b, SHUT_WR) == 0, "shutdown");
    expect_eof(c2, "shutdown on the duplicate should end the stream for the peer");
    puts("  shutdown(SHUT_WR) on the duplicate gave the client EOF although the original descriptor is still open");
    CHECK(close(s1b) == 0, "close duplicate");
    expect_eof(c1, "closing the last descriptor should end the stream");
    puts("  close() of the last descriptor is what finally ended the first connection");

    close(s2);
    close(s2b);
    close(c1);
    close(c2);
    close(listener);
    puts("OK");
    return 0;
}
