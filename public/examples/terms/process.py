"""Process deep dive: fork copies memory but shares open file descriptions; exec keeps the process.

Three small experiments on POSIX (Linux, macOS). Python standard library only.
Run: python3 process.py   (exits nonzero if an invariant fails)

The program reads its own source file, writes only to pipes, and waits for every child it creates.
"""
import os
import signal
import sys

CHUNK = 8
DEADLINE_SECONDS = 20
children = set()


def on_deadline(signum, frame):
    """Fail fast instead of hanging: kill and reap any child this program started."""
    for child in list(children):
        try:
            os.kill(child, signal.SIGKILL)
            os.waitpid(child, 0)
        except OSError:
            pass
    os.write(2, b"FAILED: overall deadline exceeded\n")
    os._exit(3)


signal.signal(signal.SIGALRM, on_deadline)
signal.alarm(DEADLINE_SECONDS)


def read_exact(fd, n):
    data = b""
    while len(data) < n:
        piece = os.read(fd, n - len(data))
        if not piece:
            break
        data += piece
    return data


def fail(message):
    print("FAILED:", message)
    sys.exit(1)


def run_child(body):
    """Fork; run body(write_fd) in the child; return (exit_code, bytes the child sent)."""
    r, w = os.pipe()
    pid = os.fork()
    if pid == 0:
        try:
            os.close(r)
            body(w)
            os._exit(0)
        except BaseException as exc:
            os.write(2, f"child failed: {exc!r}\n".encode())
            os._exit(99)
    children.add(pid)
    os.close(w)
    sent = b""
    while True:
        piece = os.read(r, 4096)
        if not piece:
            break
        sent += piece
    os.close(r)
    _, status = os.waitpid(pid, 0)
    children.discard(pid)
    return os.waitstatus_to_exitcode(status), sent, pid


# 1. Memory is copied: the child's write lands in the child's copy only.
state = {"counter": 0}


def bump(w):
    state["counter"] = 99
    os.write(w, str(state["counter"]).encode())


code, sent, child_pid = run_child(bump)
print(f"1. child saw counter={sent.decode()}, parent still has counter={state['counter']}")
if code != 0 or sent != b"99" or state["counter"] != 0:
    fail("fork must copy memory, not share it")
if child_pid == os.getpid():
    fail("a child is a different process")

# 2. Descriptors are copied but the open file description, and its offset, is shared.
fd = os.open(__file__, os.O_RDONLY)
with open(__file__, "rb") as f:
    text = f.read()
first = read_exact(fd, CHUNK)


def child_reads(w):
    os.write(w, read_exact(fd, CHUNK))


code, child_chunk, _ = run_child(child_reads)
parent_chunk = read_exact(fd, CHUNK)
offset = os.lseek(fd, 0, os.SEEK_CUR)
os.close(fd)
print(f"2. offset after parent, child, parent reads of {CHUNK} bytes each: {offset}")
print(f"   child read bytes 8..16: {child_chunk == text[8:16]}; parent's second read is bytes 16..24: {parent_chunk == text[16:24]}")
if code != 0 or first != text[0:8] or child_chunk != text[8:16] or parent_chunk != text[16:24] or offset != 24:
    fail("parent and child should share one file offset")

# 3. exec replaces the program but keeps the process: same PID, new memory.
r, w = os.pipe()
before = os.getpid()
pid = os.fork()
if pid == 0:
    try:
        os.close(r)
        os.dup2(w, 1)
        os.close(w)
        my_pid = os.getpid()
        os.execv(sys.executable, [sys.executable, "-c",
                                  "import os, sys; print(os.getpid() == int(sys.argv[1]))", str(my_pid)])
    except BaseException as exc:
        os.write(2, f"child failed before exec completed: {exc!r}\n".encode())
    os._exit(98)
children.add(pid)
os.close(w)
answer = read_exact(r, 5).decode().strip()
os.close(r)
_, status = os.waitpid(pid, 0)
children.discard(pid)
print(f"3. PID before exec equals PID inside the new program: {answer}; parent PID unchanged: {before == os.getpid()}")
if os.waitstatus_to_exitcode(status) != 0 or answer != "True":
    fail("exec must keep the process identity")

print("OK")
