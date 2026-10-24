/*
 * CIDR deep dive: a prefix is a mask, a block is an aligned range, and routing picks the longest match.
 *
 * Pure integer arithmetic on IPv4 prefixes (inet_pton/inet_ntop only for text). No sockets, no
 * files, no network. Checks every result against a hard-coded expectation and exits 1 on mismatch.
 *
 *   1. the mask and range for several prefixes, including /0, /31 and /32 edge cases;
 *   2. why 10.1.5.0/22 is not a valid block start (host bits set);
 *   3. longest-prefix match over overlapping routes.
 *
 * Needs a POSIX system and a C compiler.
 * Build and run:  cc -std=c11 -Wall -Wextra -Werror -o cidr cidr.c && ./cidr && rm cidr
 */
#define _POSIX_C_SOURCE 200809L
#include <arpa/inet.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void die(const char *msg) {
    printf("FAILED: %s\n", msg);
    exit(1);
}

#define CHECK(cond, msg) do { if (!(cond)) die(msg); } while (0)

typedef struct { uint32_t addr; int prefix; } Cidr;

/* Shifting a 32-bit value by 32 is undefined in C, so /0 needs its own case. */
static uint32_t mask_of(int prefix) {
    return prefix == 0 ? 0u : 0xFFFFFFFFu << (32 - prefix);
}

static void text_of(uint32_t host_order, char *out, size_t cap) {
    struct in_addr a = { htonl(host_order) };
    CHECK(inet_ntop(AF_INET, &a, out, (socklen_t)cap) != NULL, "inet_ntop");
}

/* Returns 0 on success, -1 if malformed. Sets *host_bits to 1 when bits below the prefix are not zero. */
static int parse_cidr(const char *text, Cidr *c, int *host_bits) {
    char ip[32];
    const char *slash = strchr(text, '/');
    if (!slash || (size_t)(slash - text) >= sizeof ip) return -1;
    memcpy(ip, text, (size_t)(slash - text));
    ip[slash - text] = 0;
    char *end = NULL;
    long prefix = strtol(slash + 1, &end, 10);
    if (*end != 0 || end == slash + 1 || prefix < 0 || prefix > 32) return -1;
    struct in_addr a;
    if (inet_pton(AF_INET, ip, &a) != 1) return -1;
    c->addr = ntohl(a.s_addr);
    c->prefix = (int)prefix;
    *host_bits = (c->addr & ~mask_of(c->prefix)) != 0;
    return 0;
}

static void show(const char *text, const char *want_first, const char *want_last, uint64_t want_count) {
    Cidr c;
    int host_bits;
    CHECK(parse_cidr(text, &c, &host_bits) == 0 && !host_bits, "expected a valid block start");
    uint32_t first = c.addr & mask_of(c.prefix);
    uint32_t last = first | ~mask_of(c.prefix);
    uint64_t count = (uint64_t)1 << (32 - c.prefix);
    char m[16], f[16], l[16];
    text_of(mask_of(c.prefix), m, sizeof m);
    text_of(first, f, sizeof f);
    text_of(last, l, sizeof l);
    printf("  %-16s mask %-15s %-15s - %-15s %llu addresses\n", text, m, f, l, (unsigned long long)count);
    CHECK(strcmp(f, want_first) == 0 && strcmp(l, want_last) == 0 && count == want_count, text);
}

typedef struct { Cidr net; const char *via; } Route;

static const char *lookup(const Route *routes, int n, const char *dest) {
    struct in_addr a;
    CHECK(inet_pton(AF_INET, dest, &a) == 1, "bad destination");
    uint32_t d = ntohl(a.s_addr);
    const char *best = NULL;
    int best_len = -1;
    for (int i = 0; i < n; i++) {
        if ((d & mask_of(routes[i].net.prefix)) == routes[i].net.addr && routes[i].net.prefix > best_len) {
            best = routes[i].via;
            best_len = routes[i].net.prefix;
        }
    }
    return best;
}

int main(void) {
    puts("1. Mask and range");
    show("10.1.4.0/22", "10.1.4.0", "10.1.7.255", 1024);
    show("172.16.0.0/12", "172.16.0.0", "172.31.255.255", 1048576);
    show("192.168.0.0/16", "192.168.0.0", "192.168.255.255", 65536);
    show("192.0.2.0/31", "192.0.2.0", "192.0.2.1", 2);
    show("192.0.2.77/32", "192.0.2.77", "192.0.2.77", 1);
    show("0.0.0.0/0", "0.0.0.0", "255.255.255.255", 4294967296ULL);

    puts("2. A block must start on a boundary its size allows");
    Cidr c;
    int host_bits;
    CHECK(parse_cidr("10.1.5.0/22", &c, &host_bits) == 0 && host_bits, "10.1.5.0/22 should have host bits set");
    char canonical[16];
    text_of(c.addr & mask_of(c.prefix), canonical, sizeof canonical);
    printf("  10.1.5.0/22 has host bits set; the block containing it starts at %s/22\n", canonical);
    CHECK(strcmp(canonical, "10.1.4.0") == 0, "canonical start");
    CHECK(parse_cidr("10.0.0.0/33", &c, &host_bits) == -1, "/33 must be rejected");
    CHECK(parse_cidr("10.0.0/24", &c, &host_bits) == -1, "a short dotted quad must be rejected");
    puts("  10.0.0.0/33 and 10.0.0/24 are rejected as malformed");

    puts("3. Longest-prefix match");
    Route routes[4];
    const char *specs[4] = { "0.0.0.0/0", "10.0.0.0/8", "10.1.0.0/16", "10.1.4.0/22" };
    const char *vias[4] = { "default gateway", "corp core", "site 1", "lab VLAN" };
    for (int i = 0; i < 4; i++) {
        CHECK(parse_cidr(specs[i], &routes[i].net, &host_bits) == 0 && !host_bits, "route");
        routes[i].via = vias[i];
    }
    const char *dests[5] = { "10.1.5.9", "10.1.9.9", "10.200.0.1", "8.8.8.8", "10.1.8.0" };
    const char *want[5] = { "lab VLAN", "site 1", "corp core", "default gateway", "site 1" };
    for (int i = 0; i < 5; i++) {
        const char *got = lookup(routes, 4, dests[i]);
        printf("  %-11s -> %s\n", dests[i], got);
        CHECK(got && strcmp(got, want[i]) == 0, dests[i]);
    }
    puts("OK");
    return 0;
}
