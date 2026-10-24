/*
 * A forked child writes to its own copy of memory; a thread writes to shared memory.
 * Every access is ordered by waitpid() or pthread_join(), so there is no data race.
 *
 * Build: cc -std=c11 -Wall -Wextra -pthread process_vs_thread.c -o process_vs_thread
 */
#define _POSIX_C_SOURCE 200809L
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

static int shared_value = 0;
static pid_t thread_saw_pid;

static void *thread_main(void *arg)
{
    (void)arg;
    shared_value = 42;
    thread_saw_pid = getpid();
    return NULL;
}

static int run_child_process(void)
{
    pid_t child = fork();
    if (child < 0) {
        perror("fork");
        return -1;
    }
    if (child == 0) {
        shared_value = 42; /* modifies the child's private copy */
        _exit(0);
    }
    int status;
    if (waitpid(child, &status, 0) < 0) {
        perror("waitpid");
        return -1;
    }
    if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
        fprintf(stderr, "child failed\n");
        return -1;
    }
    printf("after child process wrote 42: parent sees %d\n", shared_value);
    return 0;
}

static int run_thread(void)
{
    pthread_t thread;
    int rc = pthread_create(&thread, NULL, thread_main, NULL);
    if (rc != 0) {
        fprintf(stderr, "pthread_create: %s\n", strerror(rc));
        return -1;
    }
    rc = pthread_join(thread, NULL);
    if (rc != 0) {
        fprintf(stderr, "pthread_join: %s\n", strerror(rc));
        return -1;
    }
    printf("after thread wrote 42:        main sees   %d\n", shared_value);
    printf("thread's getpid() == main's getpid(): %s\n",
           thread_saw_pid == getpid() ? "yes" : "no");
    return 0;
}

int main(void)
{
    if (run_child_process() != 0) {
        return 1;
    }
    shared_value = 0;
    if (run_thread() != 0) {
        return 1;
    }
    return 0;
}
