"""Show how CPU, memory, and I/O pressure appear in different counters.

The program runs four short, bounded phases in this process: a CPU burn, first
touch of fresh memory, a write with fsync, and a sleep. It prints wall time
and getrusage() deltas for each, then applies a deliberately simple rule of
thumb to label the phase. On Linux it also prints load average and the
pressure-stall files. It reads system files only and writes one scratch file
in a directory it creates and removes.

The labels are a teaching heuristic, not a diagnosis tool. Real triage needs
system-wide and per-cgroup counters, as the lesson explains.
"""
import os
import resource
import shutil
import sys
import tempfile
import time

CPU_SECONDS = 0.25
MEMORY_BYTES = 64 * 1024 * 1024
IO_BYTES = 8 * 1024 * 1024
SLEEP_SECONDS = 0.20
FIELDS = ("ru_utime", "ru_stime", "ru_minflt", "ru_majflt", "ru_inblock", "ru_oublock",
          "ru_nvcsw", "ru_nivcsw")


def parse_pressure(text):
    """Parse '/proc/pressure/*' text into {'some': {...}, 'full': {...}}."""
    result = {}
    for line in text.splitlines():
        kind, *pairs = line.split()
        result[kind] = {k: float(v) for k, v in (p.split("=") for p in pairs)}
    return result


def self_test():
    sample = ("some avg10=1.50 avg60=0.40 avg300=0.10 total=12345\n"
              "full avg10=0.00 avg60=0.00 avg300=0.00 total=0\n")
    parsed = parse_pressure(sample)
    assert parsed["some"]["avg10"] == 1.5 and parsed["full"]["total"] == 0.0


def measure(label, work):
    before = resource.getrusage(resource.RUSAGE_SELF)
    start = time.perf_counter()
    work()
    wall = time.perf_counter() - start
    after = resource.getrusage(resource.RUSAGE_SELF)
    delta = {f: getattr(after, f) - getattr(before, f) for f in FIELDS}
    cpu = delta["ru_utime"] + delta["ru_stime"]
    return {"label": label, "wall": wall, "cpu": cpu, **delta}


def burn_cpu():
    end = time.perf_counter() + CPU_SECONDS
    total = 0
    while time.perf_counter() < end:
        for i in range(1000):
            total += i * i
    return total


def touch_memory():
    block = bytearray(MEMORY_BYTES)
    page = resource.getpagesize()
    for offset in range(0, MEMORY_BYTES, page):
        block[offset] = 1


def make_io_work(scratch):
    def work():
        path = os.path.join(scratch, "data.bin")
        chunk = b"x" * 65536
        with open(path, "wb") as handle:
            for _ in range(IO_BYTES // len(chunk)):
                handle.write(chunk)
            handle.flush()
            os.fsync(handle.fileno())
    return work


def label(row):
    share = row["cpu"] / row["wall"] if row["wall"] > 0 else 0.0
    if row["ru_majflt"] > 0:
        return "memory: major faults waited on I/O"
    if row["ru_minflt"] >= 1000:
        return "memory: many minor faults, which cost CPU time but no I/O wait"
    if share > 0.8:
        return "CPU-bound: on-CPU nearly all the time"
    if row["ru_oublock"] > 0 or row["ru_inblock"] > 0:
        return "waiting, with block I/O counted"
    if row["ru_nvcsw"] > 0:
        return "blocked voluntarily (I/O, lock, or sleep); counters do not say which"
    if share < 0.2:
        return "mostly waiting, no resource counter explains it"
    return "mixed"


def show_system_files():
    print("system views (Linux only):")
    for path in ("/proc/loadavg", "/proc/pressure/cpu", "/proc/pressure/memory", "/proc/pressure/io"):
        try:
            with open(path, encoding="utf-8") as handle:
                text = handle.read().strip()
        except OSError as exc:
            print(f"    {path}: unavailable ({exc.strerror})")
            continue
        if "pressure" in path:
            parsed = parse_pressure(text)
            summary = ", ".join(f"{kind} avg10={vals['avg10']}% avg60={vals['avg60']}%" for kind, vals in parsed.items())
            print(f"    {path}: {summary}")
        else:
            print(f"    {path}: {text}")


def main():
    self_test()
    base = sys.argv[1] if len(sys.argv) > 1 else "."
    scratch = tempfile.mkdtemp(prefix="pressure_demo.", dir=base)
    try:
        rows = [
            measure("cpu burn", burn_cpu),
            measure("touch fresh memory", touch_memory),
            measure("write + fsync", make_io_work(scratch)),
            measure("sleep", lambda: time.sleep(SLEEP_SECONDS)),
        ]
    finally:
        shutil.rmtree(scratch)
    print(f"loadavg (1, 5, 15 min): {tuple(round(x, 2) for x in os.getloadavg())}")
    print(f"{'phase':<20}{'wall s':>8}{'cpu s':>8}{'minflt':>9}{'majflt':>8}{'inblk':>7}{'outblk':>8}{'vcsw':>7}{'ivcsw':>7}")
    for row in rows:
        print(f"{row['label']:<20}{row['wall']:>8.3f}{row['cpu']:>8.3f}{row['ru_minflt']:>9}{row['ru_majflt']:>8}"
              f"{row['ru_inblock']:>7}{row['ru_oublock']:>8}{row['ru_nvcsw']:>7}{row['ru_nivcsw']:>7}")
    for row in rows:
        print(f"  {row['label']:<20} -> {label(row)}")
    if sys.platform.startswith("linux"):
        show_system_files()
    else:
        print(f"platform is {sys.platform}: /proc/loadavg and /proc/pressure are Linux-only and were not read")


if __name__ == "__main__":
    main()
