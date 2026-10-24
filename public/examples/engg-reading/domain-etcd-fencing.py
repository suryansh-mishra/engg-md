"""A lease alone does not stop a paused client; a fencing token checked by the storage does.

Logical ticks stand in for wall-clock time so the run is deterministic.
Run: python3 domain-etcd-fencing.py
"""


class LeaseService:
    """Grants one lease at a time and increases a token on every grant."""

    def __init__(self, ttl):
        self.ttl = ttl
        self.token = 0
        self.holder = None
        self.expires_at = -1

    def acquire(self, client, now):
        if self.holder is not None and now < self.expires_at:
            return None
        self.token += 1
        self.holder, self.expires_at = client, now + self.ttl
        return self.token


class Storage:
    """Remembers the highest token it has accepted when fencing is on.

    The check, the update and the new highest token must happen atomically and
    durably at the resource; this single-threaded toy only models that.
    """

    def __init__(self, fencing):
        self.fencing = fencing
        self.highest = 0
        self.value = None
        self.log = []

    def write(self, client, token, value):
        if self.fencing and token < self.highest:
            self.log.append(f"reject {client} token={token} (highest={self.highest})")
            return False
        self.highest = max(self.highest, token)
        self.value = value
        self.log.append(f"accept {client} token={token} value={value!r}")
        return True


def scenario(fencing, b_writes_first=True):
    leases = LeaseService(ttl=10)
    storage = Storage(fencing)

    token_a = leases.acquire("A", now=0)
    # A stalls (for example a long pause) after checking its lease; the lease lapses at tick 10.
    token_b = leases.acquire("B", now=11)
    if b_writes_first:
        storage.write("B", token_b, "written-by-B")
    # A resumes at tick 12 and still believes it holds the lock.
    storage.write("A", token_a, "stale-write-by-A")
    return storage


for fencing in (False, True):
    result = scenario(fencing)
    print(f"fencing={fencing}")
    for line in result.log:
        print("  " + line)
    print(f"  final value: {result.value!r}\n")

# Limit: the highest token is only registered once B has contacted the resource.
# If A's write arrives first, the resource has seen no higher token and accepts it.
result = scenario(True, b_writes_first=False)
print("fencing=True, A's write arrives before B has contacted the storage")
for line in result.log:
    print("  " + line)
print(f"  final value: {result.value!r}")
