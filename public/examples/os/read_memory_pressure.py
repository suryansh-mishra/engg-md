#!/usr/bin/env python3
"""Read Linux memory-pressure signals without changing anything.

Reports: pressure stall information (PSI) for memory, a few /proc/meminfo
fields, the overcommit policy, this process's OOM score adjustment, and the
memory.events counters of the current cgroup (cgroup v2).

Linux-only. On other systems the script says so and exits with status 0.
Field availability depends on the kernel version and configuration
(PSI may be disabled), so every read is optional.
"""
import os
import sys


def read_text(path):
    try:
        with open(path, "r", encoding="utf-8") as handle:
            return handle.read()
    except OSError as err:
        return "unavailable: %s" % err.strerror


def parse_psi(text):
    result = {}
    for line in text.splitlines():
        parts = line.split()
        if len(parts) < 2 or parts[0] not in ("some", "full"):
            continue
        result[parts[0]] = dict(item.split("=", 1) for item in parts[1:])
    return result


def meminfo_fields(wanted):
    found = {}
    for line in read_text("/proc/meminfo").splitlines():
        name, _, rest = line.partition(":")
        if name in wanted:
            found[name] = rest.strip()
    return found


def current_cgroup_dir():
    text = read_text("/proc/self/cgroup")
    for line in text.splitlines():
        hierarchy, _, path = line.partition("::")
        if hierarchy == "0":  # cgroup v2 unified hierarchy entry
            return "/sys/fs/cgroup" + path
    return None


def main():
    if not sys.platform.startswith("linux"):
        print("This example reads Linux /proc and cgroup files; nothing to do on %s." % sys.platform)
        return 0

    psi = parse_psi(read_text("/proc/pressure/memory"))
    if psi:
        for kind in ("some", "full"):
            if kind in psi:
                print("memory PSI %-4s avg10=%s%% avg60=%s%% total=%sus"
                      % (kind, psi[kind].get("avg10"), psi[kind].get("avg60"), psi[kind].get("total")))
    else:
        print("memory PSI: " + read_text("/proc/pressure/memory").strip())

    for name, value in meminfo_fields(
            {"MemAvailable", "SwapTotal", "SwapFree", "CommitLimit", "Committed_AS"}).items():
        print("%-13s %s" % (name, value))

    print("overcommit_memory:", read_text("/proc/sys/vm/overcommit_memory").strip())
    print("oom_score_adj (self):", read_text("/proc/self/oom_score_adj").strip())

    cgroup = current_cgroup_dir()
    if cgroup:
        for name in ("memory.max", "memory.high", "memory.current"):
            print("%s: %s" % (name, read_text(os.path.join(cgroup, name)).strip()))
        print("memory.events:")
        for line in read_text(os.path.join(cgroup, "memory.events")).splitlines():
            print("   " + line)
    else:
        print("cgroup v2 path not found for this process")
    return 0


if __name__ == "__main__":
    sys.exit(main())
