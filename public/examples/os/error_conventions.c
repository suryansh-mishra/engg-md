/*
 * Two error conventions on one POSIX system:
 *   system calls and most libc wrappers return -1 and set errno;
 *   pthread functions return the error number and leave errno alone.
 *
 * Build: cc -std=c11 -Wall -Wextra -pthread error_conventions.c -o error_conventions
 */
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

static int demo_syscall_style(void)
{
    errno = 0;
    int fd = open("/nonexistent-directory/file", O_RDONLY);
    if (fd == -1) {
        int saved = errno; /* read errno immediately; later calls may overwrite it */
        printf("open: returned -1, errno=%d (%s)\n", saved, strerror(saved));
        return 0;
    }
    close(fd);
    fprintf(stderr, "unexpected: the path should not exist\n");
    return 1;
}

static int demo_pthread_style(void)
{
    pthread_mutexattr_t attr;
    pthread_mutex_t mutex;
    int rc;

    if ((rc = pthread_mutexattr_init(&attr)) != 0) {
        fprintf(stderr, "mutexattr_init: %s\n", strerror(rc));
        return 1;
    }
    /* An error-checking mutex reports misuse instead of invoking undefined behavior. */
    if ((rc = pthread_mutexattr_settype(&attr, PTHREAD_MUTEX_ERRORCHECK)) != 0 ||
        (rc = pthread_mutex_init(&mutex, &attr)) != 0) {
        fprintf(stderr, "mutex setup: %s\n", strerror(rc));
        pthread_mutexattr_destroy(&attr);
        return 1;
    }

    errno = 0;
    rc = pthread_mutex_unlock(&mutex); /* we never locked it */
    printf("pthread_mutex_unlock on an unlocked mutex: returned %d (%s), errno=%d\n",
           rc, strerror(rc), errno);

    pthread_mutex_destroy(&mutex);
    pthread_mutexattr_destroy(&attr);
    return rc == EPERM ? 0 : 1;
}

int main(void)
{
    int failures = demo_syscall_style();
    failures += demo_pthread_style();
    return failures == 0 ? 0 : 1;
}
