"""Read-only look at namespaces and cgroup v2 limits for the current process.

On Linux this reads /proc/self/ns, /proc/self/cgroup, /proc/self/mountinfo and
the cgroup v2 files for the process's cgroup and the ancestors it can see. It
writes nothing and changes no limit. On other systems there is no /proc or
cgroup filesystem, so the program runs only the parser self-test on fabricated
trees and says so.

Namespaces change what a process can see. cgroup files change how much it can
use. The program prints them separately for that reason.

Everything about limits is a VISIBLE bound. Inside a cgroup namespace, or with
only a subtree mounted, the ancestors above that view cannot be read from here,
and a tighter limit can sit there. A missing file is reported as missing, never
as "max" (no limit).
"""
import os
import re
import sys

VIEW_NOTE = ("visible bounds only: ancestors outside this view (a cgroup namespace root or a "
             "mounted subtree) cannot be read from here, and a tighter limit may exist there")


def parse_cpu_max(text):
    """Return (quota_us or None, period_us). 'max' means no bandwidth limit."""
    quota, period = text.split()
    return (None if quota == "max" else int(quota)), int(period)


def parse_cgroup_v2_path(text):
    """Find the unified-hierarchy entry ('0::/path') in /proc/PID/cgroup."""
    for line in text.splitlines():
        hierarchy, controllers, path = line.split(":", 2)
        if hierarchy == "0" and controllers == "":
            return path
    return None


def parse_limit(text):
    text = text.strip()
    return None if text == "max" else int(text)


def cpus_from_cpu_max(text):
    quota, period = parse_cpu_max(text)
    return None if quota is None else quota / period


def unescape_mountinfo(field):
    return re.sub(r"\\([0-7]{3})", lambda m: chr(int(m.group(1), 8)), field)


def parse_cgroup2_mounts(text):
    """Return (root_within_cgroupfs, mount_point) for each cgroup2 mount."""
    mounts = []
    for line in text.splitlines():
        left, sep, right = line.partition(" - ")
        fields, tail = left.split(), right.split()
        if sep and len(fields) >= 5 and tail and tail[0] == "cgroup2":
            mounts.append((unescape_mountinfo(fields[3]), unescape_mountinfo(fields[4])))
    return mounts


def map_to_mount(cgroup_path, mounts):
    """Return (mount_point, path relative to it, problem). Reject unmappable layouts."""
    for root, mountpoint in mounts:
        if root == "/":
            rel = cgroup_path
        elif cgroup_path == root:
            rel = "/"
        elif cgroup_path.startswith(root + "/"):
            rel = cgroup_path[len(root):]
        else:
            continue
        if ".." not in rel.split("/"):
            return mountpoint, rel, None
    return None, None, f"no cgroup2 mount in mountinfo maps the cgroup path {cgroup_path!r}"


def build_chain(rel):
    chain = [rel]
    while rel != "/":
        rel = os.path.dirname(rel) or "/"
        chain.append(rel)
    return chain


def locate(cgroup_text, mountinfo_text):
    """Return ({'path', 'mountpoint', 'levels'}, None) or (None, problem).

    levels lists (cgroup path inside the view, directory), own cgroup first,
    stopping at the top of what the mount exposes.
    """
    path = parse_cgroup_v2_path(cgroup_text or "")
    if path is None:
        return None, "no unified cgroup v2 entry in /proc/self/cgroup (cgroup v1, hybrid, or hidden)"
    mountpoint, rel, problem = map_to_mount(path, parse_cgroup2_mounts(mountinfo_text or ""))
    if problem:
        return None, problem
    base = mountpoint.rstrip("/")
    levels = [(entry, base + ("" if entry == "/" else entry)) for entry in build_chain(rel)]
    return {"path": path, "mountpoint": mountpoint, "levels": levels}, None


def read_text(path):
    """Return (text, None) or (None, reason). 'absent' means the file does not exist."""
    try:
        with open(path, encoding="utf-8") as handle:
            return handle.read(), None
    except FileNotFoundError:
        return None, "absent"
    except (OSError, UnicodeDecodeError) as exc:
        return None, f"unreadable ({getattr(exc, 'strerror', None) or exc})"


def collect(levels, filename, convert, read):
    """Read one control file at every visible level; keep failures and values apart."""
    values, problems = [], []
    for level, directory in levels:
        text, problem = read(f"{directory}/{filename}")
        if text is None:
            problems.append((level, problem))
            continue
        try:
            values.append((level, convert(text)))
        except ValueError as exc:
            problems.append((level, f"unparseable ({exc})"))
    return values, problems


def tightest(values):
    """Smallest finite value as (value, level), or None if every value is 'max'."""
    finite = [(v, level) for level, v in values if v is not None]
    return min(finite) if finite else None


def describe(values, problems, fmt):
    best = tightest(values)
    if best:
        text = f"tightest visible bound {fmt(best[0])} at {best[1]}"
    elif values:
        text = "no limit at any visible level"
    else:
        text = "unknown (no visible level reports it)"
    absent = sum(1 for _, why in problems if why == "absent")
    errors = [f"{level}: {why}" for level, why in problems if why != "absent"]
    if absent:
        text += f"; file absent at {absent} visible level(s)"
    if errors:
        text += "; problems: " + ", ".join(errors)
    return text


def own_value(levels, filename, read):
    text, problem = read(f"{levels[0][1]}/{filename}")
    if text is None:
        return {"absent": "absent here (controller not enabled in this cgroup, or not applicable)"}.get(problem, problem)
    return text.strip()


def report(cgroup_text, mountinfo_text, read):
    """Return the output lines for the cgroup part. `read` is injected for testing."""
    found, problem = locate(cgroup_text, mountinfo_text)
    if found is None:
        return [f"    cannot map this process to a readable cgroup v2 directory: {problem}"]
    levels = found["levels"]
    lines = [f"    cgroup path from /proc/self/cgroup: {found['path']}",
             f"    cgroup2 mounted at {found['mountpoint']}; {len(levels)} level(s) visible: {', '.join(l for l, _ in levels)}",
             f"    {VIEW_NOTE}"]
    cpu_values, cpu_problems = collect(levels, "cpu.max", cpus_from_cpu_max, read)
    lines.append(f"    cpu.max in this cgroup: {own_value(levels, 'cpu.max', read)}")
    lines.append("    cpu.max across visible levels: " + describe(cpu_values, cpu_problems, lambda v: f"{v:g} CPUs"))
    lines.append("        (the smallest quota/period ratio is a long-run upper bound on CPU time; levels with "
                 "different periods, or cpu.max.burst, can allow more or less in a short window)")
    lines.append(f"    cpu.weight (a share when CPUs are contended, not a cap): {own_value(levels, 'cpu.weight', read)}")
    for name in ("memory.current", "memory.high", "memory.max", "pids.current", "pids.max"):
        note = "  (counts tasks, including threads)" if name.startswith("pids") else ""
        lines.append(f"    {name:<15} {own_value(levels, name, read)}{note}")
    for name, fmt in (("memory.max", lambda v: f"{v} bytes"), ("pids.max", lambda v: f"{v} tasks")):
        values, problems = collect(levels, name, parse_limit, read)
        lines.append(f"    {name} across visible levels: " + describe(values, problems, fmt))
    events, events_problem = read(f"{levels[0][1]}/memory.events")
    if events is None:
        events = events_problem
    else:
        parts = events.split()
        events = ", ".join(parts[i] + "=" + parts[i + 1] for i in range(0, len(parts) - 1, 2))
    lines.append(f"    memory.events: {events}")
    stat, stat_problem = read(f"{levels[0][1]}/cpu.stat")
    wanted = ("nr_periods", "nr_throttled", "throttled_usec")
    throttled = [line for line in (stat or "").splitlines() if line.startswith(wanted)]
    lines.append("    cpu.stat throttling: " + ("; ".join(throttled) if stat is not None else stat_problem))
    return lines


def fake_reader(files):
    def read(path):
        value = files.get(path, "absent")
        if value == "absent":
            return None, "absent"
        if isinstance(value, Exception):
            return None, f"unreadable ({value.strerror})"
        return value, None
    return read


def self_test():
    assert parse_cpu_max("max 100000") == (None, 100000)
    assert cpus_from_cpu_max("50000 100000") == 0.5
    assert parse_cgroup_v2_path("0::/system.slice/app.service\n") == "/system.slice/app.service"
    assert parse_cgroup_v2_path("5:cpu,cpuset:/old\n") is None
    assert parse_limit("max\n") is None and parse_limit("1073741824\n") == 1073741824
    assert tightest([("/a", None), ("/b", 512), ("/c", 2048)]) == (512, "/b")
    assert tightest([("/a", None)]) is None

    host = "36 25 0:30 / /sys/fs/cgroup rw,nosuid - cgroup2 cgroup2 rw\n"
    # 1. Full tree: own cgroup /a/b, parent /a limits, root has no cpu.max.
    full = fake_reader({
        "/sys/fs/cgroup/a/b/cpu.max": "max 100000\n",
        "/sys/fs/cgroup/a/cpu.max": "50000 100000\n",
        "/sys/fs/cgroup/a/b/memory.max": "max\n",
        "/sys/fs/cgroup/a/memory.max": "1073741824\n",
    })
    found, problem = locate("0::/a/b\n", host)
    assert problem is None and [lvl for lvl, _ in found["levels"]] == ["/a/b", "/a", "/"]
    text = "\n".join(report("0::/a/b\n", host, full))
    assert "tightest visible bound 0.5 CPUs at /a" in text
    assert "memory.max across visible levels: tightest visible bound 1073741824 bytes at /a" in text
    assert "cpu.max in this cgroup: max 100000" in text, "own value must come from the own cgroup"

    # 2. Subtree mount: mountinfo root /a, so the view stops at /a and never reads above it.
    subtree = "40 25 0:31 /a /sys/fs/cgroup rw - cgroup2 cgroup2 rw\n"
    found, problem = locate("0::/a/b\n", subtree)
    assert problem is None and [lvl for lvl, _ in found["levels"]] == ["/b", "/"]
    assert found["levels"][0][1] == "/sys/fs/cgroup/b" and found["levels"][1][1] == "/sys/fs/cgroup"
    text = "\n".join(report("0::/a/b\n", subtree, fake_reader({"/sys/fs/cgroup/memory.max": "2147483648\n"})))
    assert "2 level(s) visible: /b, /" in text
    assert "tightest visible bound 2147483648 bytes at /" in text and VIEW_NOTE in text

    # 3. Cgroup namespace: the process sees itself as "/", and says nothing about hidden ancestors.
    ns_files = {"/sys/fs/cgroup/memory.max": "max\n"}
    text = "\n".join(report("0::/\n", host, fake_reader(ns_files)))
    assert "memory.max across visible levels: no limit at any visible level" in text
    assert "may exist there" in text, "a visible 'max' must carry the incomplete-view label"

    # 4. Missing controller: absent is unknown, never 'max'.
    text = "\n".join(report("0::/a/b\n", host, fake_reader({})))
    assert "memory.max across visible levels: unknown (no visible level reports it); file absent at 3" in text
    assert "no limit at any visible level" not in text

    # 5. Unmappable layout is rejected with a reason instead of guessed.
    other = "40 25 0:31 /x /sys/fs/cgroup rw - cgroup2 cgroup2 rw\n"
    assert locate("0::/y\n", other)[0] is None and "maps the cgroup path" in locate("0::/y\n", other)[1]
    assert locate("0::/x/../y\n", other)[0] is None
    assert locate("0::/a\n", "")[0] is None
    assert locate("5:cpu:/old\n", host)[0] is None

    # 6. A permission error is shown with its reason and does not look like 'max'.
    denied = fake_reader({"/sys/fs/cgroup/a/memory.max": PermissionError(13, "Permission denied")})
    text = "\n".join(report("0::/a\n", host, denied))
    assert "/a: unreadable (Permission denied)" in text and "no limit at any visible level" not in text

    # 7. Different periods: the smallest ratio is reported as a long-run bound.
    mixed = fake_reader({"/sys/fs/cgroup/a/b/cpu.max": "100000 100000\n", "/sys/fs/cgroup/a/cpu.max": "10000 20000\n"})
    assert "tightest visible bound 0.5 CPUs at /a" in "\n".join(report("0::/a/b\n", host, mixed))

    # 8. Mount point escapes from mountinfo are decoded.
    assert parse_cgroup2_mounts("1 2 0:3 / /mnt/my\\040cg rw - cgroup2 none rw\n") == [("/", "/mnt/my cg")]


def show_namespaces():
    print("namespaces (identity of what this process shares):")
    ns_dir = "/proc/self/ns"
    try:
        names = sorted(os.listdir(ns_dir))
    except OSError as exc:
        print(f"    cannot list {ns_dir}: {exc}")
        return
    for name in names:
        try:
            target = os.readlink(f"{ns_dir}/{name}")
        except OSError as exc:
            target = f"unreadable ({exc.strerror})"
        print(f"    {name:<18} {target}")


def show_cgroup():
    print("cgroup v2 (how much this process may use):")
    cgroup_text, cgroup_problem = read_text("/proc/self/cgroup")
    mountinfo_text, mountinfo_problem = read_text("/proc/self/mountinfo")
    if cgroup_text is None or mountinfo_text is None:
        print(f"    cannot read /proc/self/cgroup ({cgroup_problem}) or /proc/self/mountinfo ({mountinfo_problem})")
        return
    for line in report(cgroup_text, mountinfo_text, read_text):
        print(line)


def show_cpu_views():
    print("CPU counts as different APIs report them:")
    print(f"    os.cpu_count()            {os.cpu_count()}")
    if hasattr(os, "sched_getaffinity"):
        print(f"    len(sched_getaffinity)    {len(os.sched_getaffinity(0))}")
    print("    A cpu.max bandwidth limit changes neither count; it throttles run time instead.")


def main():
    self_test()
    print("parser self-test on fabricated trees (full, subtree mount, cgroup namespace, missing controller, "
          "unmappable, unreadable): ok")
    if not sys.platform.startswith("linux"):
        print(f"platform is {sys.platform}: no namespaces or cgroups here, nothing else to read")
        return
    show_namespaces()
    show_cgroup()
    show_cpu_views()


if __name__ == "__main__":
    main()
