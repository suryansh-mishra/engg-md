/*
 * Atomic file replacement: temp file, flush, rename, flush the directory.
 *
 * Shows, in a private scratch directory:
 *   1. A reader that opened the old file keeps seeing the old contents, and a
 *      new open sees the new contents. Replacement swaps inodes.
 *   2. If the update fails before rename, the destination is untouched.
 *   3. A hard link to the old file does not follow the replacement.
 *
 * The program makes a directory with mkdtemp under argv[1] (default ".")
 * and removes everything it created. It does not crash the machine. The
 * rename is atomic for other processes. Whether it survives a power loss
 * depends on the flushes below, the filesystem, and the hardware. Any flush
 * failure stops the program with a nonzero exit; it is never treated as
 * equivalent to success. The scratch directory is left in place on failure.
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
#include <unistd.h>

static void fail(const char *what)
{
    fprintf(stderr, "%s: %s\n", what, strerror(errno));
    exit(1);
}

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

/* Fail closed: with F_FULLFSYNC available it is the only flush used, so an
 * error is reported and a weaker fsync is never substituted silently. */
static int flush_file(int fd)
{
#ifdef F_FULLFSYNC
    return fcntl(fd, F_FULLFSYNC);
#else
    return fsync(fd);
#endif
}

/* Persist a directory's own entries, such as a new or renamed name. */
static int flush_dir(const char *dir)
{
    int fd = open(dir, O_RDONLY);
    if (fd < 0)
        return -1;
    int rc = fsync(fd);
    int saved = errno;
    close(fd);
    errno = saved;
    return rc;
}

#define REPLACE_NOT_DONE (-1)  /* destination untouched, temp file removed */
#define REPLACE_UNSURE (-2)    /* renamed, but the directory flush failed */

/* Replace `path` with `data`. If fail_before_rename is set, abandon the
 * update after writing the temp file, as if an error had occurred.
 * Returns 0, REPLACE_NOT_DONE, or REPLACE_UNSURE. After REPLACE_UNSURE the
 * new name may already be visible, and whether it survives a crash is not
 * known, so the caller must not treat it as rolled back. */
static int replace_file(const char *dir, const char *path, const char *data, bool fail_before_rename)
{
    char tmp[512];
    snprintf(tmp, sizeof tmp, "%s.tmp.%ld", path, (long)getpid());

    struct stat old;
    mode_t mode = stat(path, &old) == 0 ? (old.st_mode & 07777) : 0600;

    int fd = open(tmp, O_WRONLY | O_CREAT | O_EXCL, 0600);
    if (fd < 0)
        return REPLACE_NOT_DONE;
    if (fchmod(fd, mode) != 0 || write_all(fd, data, strlen(data)) != 0 || flush_file(fd) != 0) {
        int saved = errno;
        close(fd);
        unlink(tmp);
        errno = saved;
        return REPLACE_NOT_DONE;
    }
    if (close(fd) != 0) {
        int saved = errno;
        unlink(tmp);
        errno = saved;
        return REPLACE_NOT_DONE;
    }
    if (fail_before_rename) {
        unlink(tmp);
        errno = EIO;
        return REPLACE_NOT_DONE;
    }
    if (rename(tmp, path) != 0) {
        int saved = errno;
        unlink(tmp);
        errno = saved;
        return REPLACE_NOT_DONE;
    }
    if (flush_dir(dir) != 0)
        return REPLACE_UNSURE;
    return 0;
}

static void replace_or_exit(const char *dir, const char *path, const char *data, const char *what)
{
    int rc = replace_file(dir, path, data, false);
    if (rc == REPLACE_UNSURE) {
        fprintf(stderr, "%s: renamed, but the directory flush failed (%s); the new name may be visible and its durability is unknown\n",
                what, strerror(errno));
        exit(1);
    }
    if (rc != 0)
        fail(what);
}

static void read_text(const char *path, char *out, size_t cap)
{
    int fd = open(path, O_RDONLY);
    if (fd < 0)
        fail("open for read");
    ssize_t n = read(fd, out, cap - 1);
    if (n < 0)
        fail("read");
    out[n] = '\0';
    close(fd);
}

static ino_t inode_of(const char *path, nlink_t *links)
{
    struct stat st;
    if (stat(path, &st) != 0)
        fail("stat");
    if (links != NULL)
        *links = st.st_nlink;
    return st.st_ino;
}

int main(int argc, char **argv)
{
    const char *base = argc > 1 ? argv[1] : ".";
    char dir[512], path[600], link_path[600];
    snprintf(dir, sizeof dir, "%s/replace_demo.XXXXXX", base);
    if (mkdtemp(dir) == NULL)
        fail("mkdtemp");
    snprintf(path, sizeof path, "%s/config.txt", dir);
    snprintf(link_path, sizeof link_path, "%s/config.link", dir);

    replace_or_exit(dir, path, "version 1\n", "create version 1");
    ino_t inode_v1 = inode_of(path, NULL);

    int old_fd = open(path, O_RDONLY);
    if (old_fd < 0)
        fail("open old");

    replace_or_exit(dir, path, "version 2\n", "replace with version 2");
    ino_t inode_v2 = inode_of(path, NULL);

    char via_old[64] = {0}, via_new[64] = {0};
    ssize_t n = read(old_fd, via_old, sizeof via_old - 1);
    if (n < 0)
        fail("read old fd");
    read_text(path, via_new, sizeof via_new);
    printf("demo 1: inode changed: %s; the old descriptor reads \"%.*s\", a new open reads \"%.*s\"\n",
           inode_v1 != inode_v2 ? "yes" : "no", (int)strcspn(via_old, "\n"), via_old,
           (int)strcspn(via_new, "\n"), via_new);
    close(old_fd);

    errno = 0;
    bool failed = replace_file(dir, path, "version 3 (abandoned)\n", true) == REPLACE_NOT_DONE;
    char after_fail[64] = {0};
    read_text(path, after_fail, sizeof after_fail);
    char tmp_probe[600];
    snprintf(tmp_probe, sizeof tmp_probe, "%s.tmp.%ld", path, (long)getpid());
    bool tmp_gone = access(tmp_probe, F_OK) != 0 && errno == ENOENT;
    printf("demo 2: update failed before rename: %s; destination still reads \"%.*s\"; temp file removed: %s\n",
           failed ? "yes" : "no", (int)strcspn(after_fail, "\n"), after_fail, tmp_gone ? "yes" : "no");

    if (link(path, link_path) != 0)
        fail("link");
    nlink_t links_before = 0, links_after = 0;
    inode_of(path, &links_before);
    replace_or_exit(dir, path, "version 4\n", "replace with version 4");
    char via_path[64] = {0}, via_link[64] = {0};
    read_text(path, via_path, sizeof via_path);
    read_text(link_path, via_link, sizeof via_link);
    inode_of(path, &links_after);
    printf("demo 3: before replace the file had %lu links; after, the name reads \"%.*s\" but the hard link reads \"%.*s\" (links now %lu)\n",
           (unsigned long)links_before, (int)strcspn(via_path, "\n"), via_path,
           (int)strcspn(via_link, "\n"), via_link, (unsigned long)links_after);

    if (unlink(path) != 0 || unlink(link_path) != 0 || rmdir(dir) != 0)
        fail("cleanup");
    return 0;
}
