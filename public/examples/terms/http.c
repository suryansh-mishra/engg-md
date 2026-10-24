/*
 * HTTP deep dive: PUT is idempotent, but that does not stop two writers from losing an update.
 *
 * A child process is a tiny HTTP/1.1 origin holding one document at /doc, and the parent is two
 * clients, "A" and "B". Four scenarios use real requests over 127.0.0.1 (ephemeral port, one
 * connection per request, Connection: close). The server is a teaching toy: it implements only
 * GET, PUT and If-Match on /doc, frames bodies with Content-Length only, and has a demo-only header,
 * X-Demo-Drop-Reply, that makes it apply a PUT and then close without answering, standing in for a
 * lost response. It is not a conforming HTTP server (no chunked coding, no persistent connections).
 *
 * Needs a POSIX system (Linux or macOS) and a C compiler. Bounded by alarm(20); sockets and the
 * child are cleaned up; writes no files.
 * Build and run:  cc -std=c11 -Wall -Wextra -Werror -o http http.c && ./http && rm http
 * Exits 0 after printing OK; exits 1 if an expectation fails.
 */
#define _POSIX_C_SOURCE 200809L
#include <arpa/inet.h>
#include <netinet/in.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#define CAP 2048

static pid_t g_child; /* set only in the parent, so die() in the server child never signals anything */

static void die(const char *msg) {
    printf("FAILED: %s\n", msg);
    fflush(stdout);
    if (g_child > 0) kill(g_child, SIGTERM);
    exit(1);
}

#define CHECK(cond, msg) do { if (!(cond)) die(msg); } while (0)

static void make_etag(const char *content, char *out, size_t cap) {
    uint32_t h = 2166136261u; /* FNV-1a over the representation: a strong validator for this toy */
    for (const char *p = content; *p; p++) h = (h ^ (uint8_t)*p) * 16777619u;
    snprintf(out, cap, "\"%08x\"", (unsigned)h);
}

static int header_value(const char *head, const char *name, char *out, size_t cap) {
    size_t n = strlen(name);
    for (const char *line = strstr(head, "\r\n"); line; line = strstr(line + 2, "\r\n")) {
        const char *h = line + 2;
        if (strncasecmp(h, name, n) == 0 && h[n] == ':') {
            h += n + 1;
            while (*h == ' ') h++;
            size_t len = strcspn(h, "\r");
            if (len >= cap) len = cap - 1;
            memcpy(out, h, len);
            out[len] = 0;
            return 1;
        }
    }
    return 0;
}

static void set_timeout(int fd) {
    struct timeval tv = {3, 0};
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof tv);
}

static void send_all(int fd, const char *buf, size_t len) {
    while (len > 0) {
        ssize_t n = send(fd, buf, len, 0);
        if (n <= 0) die("send failed");
        buf += n;
        len -= (size_t)n;
    }
}

/* Read one message head and then Content-Length body bytes. Returns 0 if the peer closed first. */
static int read_message(int fd, char *head, size_t cap, char *body, size_t bodycap) {
    size_t have = 0;
    char *end = NULL;
    while (!(end = strstr(head, "\r\n\r\n"))) {
        ssize_t n = recv(fd, head + have, cap - 1 - have, 0);
        CHECK(n >= 0, "recv error or timeout while reading a head");
        if (n == 0) return 0;
        have += (size_t)n;
        head[have] = 0;
        CHECK(have < cap - 1, "head too large");
    }
    size_t head_len = (size_t)(end - head) + 4;
    char value[32];
    size_t want = header_value(head, "Content-Length", value, sizeof value) ? (size_t)atoi(value) : 0;
    CHECK(want < bodycap, "body too large");
    size_t got = have - head_len;
    memcpy(body, head + head_len, got);
    while (got < want) {
        ssize_t n = recv(fd, body + got, want - got, 0);
        CHECK(n > 0, "connection ended inside a Content-Length body");
        got += (size_t)n;
    }
    body[want] = 0;
    head[head_len] = 0;
    return 1;
}

static void respond(int fd, int status, const char *reason, const char *doc) {
    char etag[16], buf[CAP];
    make_etag(doc, etag, sizeof etag);
    int n = snprintf(buf, sizeof buf,
                     "HTTP/1.1 %d %s\r\nETag: %s\r\nContent-Length: %zu\r\nConnection: close\r\n\r\n%s",
                     status, reason, etag, strlen(doc), doc);
    send_all(fd, buf, (size_t)n);
}

static void serve(int listener) {
    char doc[64] = "base";
    alarm(20); /* a pending alarm is not inherited across fork, so bound the child separately */
    for (;;) {
        int fd = accept(listener, NULL, NULL);
        if (fd < 0) _exit(2);
        set_timeout(fd);
        char head[CAP] = {0}, body[CAP] = {0}, cond[32], drop[8], etag[16];
        if (read_message(fd, head, sizeof head, body, sizeof body)) {
            make_etag(doc, etag, sizeof etag);
            if (strncmp(head, "GET /doc ", 9) == 0) {
                respond(fd, 200, "OK", doc);
            } else if (strncmp(head, "PUT /doc ", 9) == 0) {
                if (header_value(head, "If-Match", cond, sizeof cond) && strcmp(cond, etag) != 0) {
                    respond(fd, 412, "Precondition Failed", doc);
                } else {
                    snprintf(doc, sizeof doc, "%s", body);
                    if (!header_value(head, "X-Demo-Drop-Reply", drop, sizeof drop)) respond(fd, 200, "OK", doc);
                }
            } else if (strncmp(head, "POST /quit ", 11) == 0) {
                respond(fd, 200, "OK", "bye");
                close(fd);
                _exit(0);
            } else {
                respond(fd, 404, "Not Found", "no such resource");
            }
        }
        close(fd);
    }
}

typedef struct { int status; char etag[16]; char body[CAP]; } Reply;

/* One request on a fresh connection. status is -1 if the server closed without a response. */
static Reply request(int port, const char *method, const char *target, const char *if_match, const char *body, int drop) {
    Reply r = {0};
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    CHECK(fd >= 0, "socket");
    set_timeout(fd);
    struct sockaddr_in a = {0};
    a.sin_family = AF_INET;
    a.sin_port = htons((uint16_t)port);
    CHECK(inet_pton(AF_INET, "127.0.0.1", &a.sin_addr) == 1, "inet_pton");
    CHECK(connect(fd, (struct sockaddr *)&a, sizeof a) == 0, "connect");
    char buf[CAP];
    int n = snprintf(buf, sizeof buf, "%s %s HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: %zu\r\n", method, target, strlen(body));
    if (if_match) n += snprintf(buf + n, sizeof buf - (size_t)n, "If-Match: %s\r\n", if_match);
    if (drop) n += snprintf(buf + n, sizeof buf - (size_t)n, "X-Demo-Drop-Reply: 1\r\n");
    n += snprintf(buf + n, sizeof buf - (size_t)n, "\r\n%s", body);
    send_all(fd, buf, (size_t)n);
    char head[CAP] = {0};
    if (!read_message(fd, head, sizeof head, r.body, sizeof r.body)) {
        r.status = -1;
    } else {
        CHECK(sscanf(head, "HTTP/1.1 %d", &r.status) == 1, "unparseable status line");
        header_value(head, "ETag", r.etag, sizeof r.etag);
    }
    close(fd);
    return r;
}

static void put(int port, const char *if_match, const char *body, Reply *out, int drop) {
    *out = request(port, "PUT", "/doc", if_match, body, drop);
}

static void reset(int port, char *etag0) {
    Reply r;
    put(port, NULL, "base", &r, 0);
    CHECK(r.status == 200, "reset");
    strcpy(etag0, r.etag);
}

static Reply get(int port) {
    Reply r = request(port, "GET", "/doc", NULL, "", 0);
    CHECK(r.status == 200, "GET /doc");
    return r;
}

static void scenarios(int port) {
    Reply a, b, g;
    char e0[16];

    reset(port, e0);
    put(port, NULL, "A-edit", &a, 0);
    put(port, NULL, "A-edit", &b, 0);
    g = get(port);
    printf("1. same PUT twice: %d then %d, same ETag: %s, document: %s\n", a.status, b.status,
           strcmp(a.etag, b.etag) == 0 ? "yes" : "no", g.body);
    CHECK(a.status == 200 && b.status == 200 && strcmp(a.etag, b.etag) == 0 && strcmp(g.body, "A-edit") == 0, "scenario 1");

    reset(port, e0);
    put(port, NULL, "A-edit", &a, 0);
    put(port, NULL, "B-edit", &b, 0);
    g = get(port);
    printf("2. A and B both read %s, both PUT unconditionally: %d, %d; document: %s\n", e0, a.status, b.status, g.body);
    CHECK(a.status == 200 && b.status == 200 && strcmp(g.body, "B-edit") == 0, "scenario 2");

    reset(port, e0);
    put(port, e0, "A-edit", &a, 0);
    put(port, e0, "B-edit", &b, 0);
    g = get(port);
    printf("3. same race with If-Match %s: A gets %d, B gets %d; document: %s\n", e0, a.status, b.status, g.body);
    CHECK(a.status == 200 && b.status == 412 && strcmp(g.body, "A-edit") == 0, "scenario 3");

    for (int conditional = 0; conditional < 2; conditional++) {
        reset(port, e0);
        put(port, e0, "A-edit", &a, 1);
        CHECK(a.status == -1, "the dropped reply should leave A without a response");
        Reply seen = get(port); /* B reads what A's lost reply had applied, then writes on top of it */
        put(port, seen.etag, "B-edit", &b, 0);
        CHECK(b.status == 200, "B's conditional write should succeed");
        put(port, conditional ? e0 : NULL, "A-edit", &a, 0);
        g = get(port);
        printf("4%c. A's reply was lost, B then wrote, A retried %s: status %d; document: %s\n",
               conditional ? 'b' : 'a', conditional ? "with If-Match" : "unconditionally", a.status, g.body);
        if (conditional) CHECK(a.status == 412 && strcmp(g.body, "B-edit") == 0, "scenario 4b");
        else CHECK(a.status == 200 && strcmp(g.body, "A-edit") == 0, "scenario 4a");
    }
}

int main(void) {
    signal(SIGPIPE, SIG_IGN);
    alarm(20);
    int listener = socket(AF_INET, SOCK_STREAM, 0);
    CHECK(listener >= 0, "socket");
    struct sockaddr_in a = {0};
    a.sin_family = AF_INET;
    CHECK(inet_pton(AF_INET, "127.0.0.1", &a.sin_addr) == 1, "inet_pton");
    CHECK(bind(listener, (struct sockaddr *)&a, sizeof a) == 0, "bind");
    CHECK(listen(listener, 4) == 0, "listen");
    socklen_t len = sizeof a;
    CHECK(getsockname(listener, (struct sockaddr *)&a, &len) == 0, "getsockname");
    int port = ntohs(a.sin_port);

    pid_t child = fork();
    CHECK(child >= 0, "fork");
    if (child == 0) serve(listener);
    g_child = child;
    close(listener);
    /* The child holds the listener; connections queue in the kernel until it accepts. */

    scenarios(port);

    Reply q = request(port, "POST", "/quit", NULL, "", 0);
    CHECK(q.status == 200, "quit");
    int status = 0;
    CHECK(waitpid(child, &status, 0) == child && WIFEXITED(status) && WEXITSTATUS(status) == 0, "child exit");
    puts("OK");
    return 0;
}
