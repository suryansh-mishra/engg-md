import { javaLldNotebook } from './java-lld';

export interface NotebookTopic {
  slug: string;
  title: string;
  primaryUrl?: string;
  tier?: 'foundation' | 'deep-dive';
}

export interface NotebookSection {
  slug: string;
  title: string;
  description: string;
  lessons: readonly NotebookTopic[];
}

export interface Notebook {
  slug: string;
  title: string;
  path: string;
  label: string;
  description: string;
  sections: readonly NotebookSection[];
}

export const notebooks: readonly Notebook[] = [
  javaLldNotebook,
  {
    slug: 'engg-reading',
    title: 'Engg Reading',
    path: '/system/reading/',
    label: 'VOLUME 02 / SYSTEM DESIGN COMPANION',
    description: 'Read the original work, trace the mechanism, and connect it to systems you build. Three paths: papers, engineering cases, and technical domains.',
    sections: [
      {
        slug: 'foundational-papers',
        title: 'Seven foundational papers',
        description: 'Causality, end-to-end correctness, recovery, consensus, and distributed storage. Each reading separates the paper’s claims from our analysis.',
        lessons: [
          { slug: 'lamport-time-clocks', title: 'Time, Clocks, and the Ordering of Events', primaryUrl: 'https://lamport.azurewebsites.net/pubs/time-clocks.pdf' },
          { slug: 'end-to-end-arguments', title: 'End-to-End Arguments in System Design', primaryUrl: 'https://web.mit.edu/Saltzer/www/publications/endtoend/endtoend.pdf' },
          { slug: 'aries-recovery', title: 'ARIES: recovery through repeated crashes', primaryUrl: 'https://research.ibm.com/publications/aries-a-transaction-recovery-method-supporting-fine-granularity-locking-and-partial-rollbacks-using-write-ahead-logging' },
          { slug: 'paxos-made-simple', title: 'Paxos Made Simple', primaryUrl: 'https://lamport.azurewebsites.net/pubs/paxos-simple.pdf' },
          { slug: 'google-file-system', title: 'The Google File System', primaryUrl: 'https://research.google/pubs/the-google-file-system/' },
          { slug: 'dynamo-paper', title: 'Dynamo: availability and reconciliation', primaryUrl: 'https://www.allthingsdistributed.com/files/amazon-dynamo-sosp2007.pdf' },
          { slug: 'spanner-paper', title: 'Spanner: uncertainty and external consistency', primaryUrl: 'https://www.usenix.org/conference/osdi12/technical-sessions/presentation/corbett' },
        ],
      },
      {
        slug: 'engineering-cases',
        title: 'Seven engineering case studies',
        description: 'Start with the original constraint or incident, follow the architectural response, and distinguish reported results from general lessons.',
        lessons: [
          { slug: 'netflix-cloud-migration', title: 'Netflix: the seven-year cloud migration', primaryUrl: 'https://about.netflix.com/en/news/completing-the-netflix-cloud-migration' },
          { slug: 'linkedin-data-integration-log', title: 'LinkedIn: the data integration problem behind Kafka', primaryUrl: 'https://www.linkedin.com/blog/engineering/distributed-systems/log-what-every-software-engineer-should-know-about-real-time-datas-unifying' },
          { slug: 'borg-shared-compute', title: 'Google Borg: managing shared compute fleets', primaryUrl: 'https://research.google/pubs/large-scale-cluster-management-at-google-with-borg/' },
          { slug: 'tao-social-graph', title: 'Facebook TAO: serving the social graph', primaryUrl: 'https://www.usenix.org/conference/atc13/technical-sessions/presentation/bronson' },
          { slug: 'uber-hudi-incremental-lakes', title: 'Uber Hudi: mutable, incremental data lakes', primaryUrl: 'https://www.uber.com/blog/hoodie/' },
          { slug: 'aurora-storage-boundary', title: 'Amazon Aurora: redesigning the storage boundary', primaryUrl: 'https://www.allthingsdistributed.com/2017/05/amazon-aurora-design-considerations.html' },
          { slug: 'github-october-2018', title: 'GitHub: a brief partition, a long recovery', primaryUrl: 'https://github.blog/news-insights/company-news/oct21-post-incident-analysis/' },
        ],
      },
      {
        slug: 'technical-domains',
        title: 'Seven technical domains',
        description: 'Understand why a technology exists, how its mechanisms work, what to inspect in practice, and which tradeoffs remain.',
        lessons: [
          { slug: 'postgresql-storage-and-transactions', title: 'Transactional databases and storage engines', primaryUrl: 'https://www.postgresql.org/docs/current/' },
          { slug: 'redis-memory-and-caching', title: 'In-memory serving and caching', primaryUrl: 'https://redis.io/docs/latest/' },
          { slug: 'kafka-flink-logs-and-state', title: 'Durable event logs and stream processing', primaryUrl: 'https://nightlies.apache.org/flink/flink-docs-stable/' },
          { slug: 'spark-parquet-and-lakehouses', title: 'Distributed analytics and lakehouses', primaryUrl: 'https://spark.apache.org/docs/latest/' },
          { slug: 'etcd-raft-and-coordination', title: 'Replication, partitioning, and coordination', primaryUrl: 'https://etcd.io/docs/' },
          { slug: 'networking-and-service-communication', title: 'Networking and service-to-service communication', primaryUrl: 'https://book.systemsapproach.org/' },
          { slug: 'linux-kubernetes-and-reliability', title: 'Resource management and production reliability', primaryUrl: 'https://kubernetes.io/docs/concepts/' },
        ],
      },
    ],
  },
  {
    slug: 'os',
    title: 'Operating systems',
    path: '/os/',
    label: 'SYSTEMS FUNDAMENTALS / OPERATING SYSTEMS',
    description: 'Processes, memory, concurrency, and persistence, connected to the behavior of production services. Original explanations and code, grounded in OSTEP and platform documentation.',
    sections: [
      {
        slug: 'processes',
        title: 'Processes and execution',
        description: 'Follow a program across user space, the kernel, scheduling, and shutdown.',
        lessons: [
          { slug: 'os-boundary-and-system-calls', title: 'The OS boundary and system calls' },
          { slug: 'processes-threads-and-context-switches', title: 'Processes, threads, and context switches' },
          { slug: 'process-lifecycle-fork-exec-and-wait', title: 'Process lifecycle: fork, exec, and wait' },
          { slug: 'scheduling-fairness-and-cpu-affinity', title: 'Scheduling, fairness, and CPU affinity' },
          { slug: 'file-descriptors-pipes-and-ipc', title: 'File descriptors, pipes, and IPC' },
          { slug: 'signals-cancellation-and-shutdown', title: 'Signals, cancellation, and shutdown' },
        ],
      },
      {
        slug: 'memory',
        title: 'Memory and locality',
        description: 'Understand address translation, memory pressure, and the hardware costs hidden behind ordinary allocations.',
        lessons: [
          { slug: 'address-spaces-and-page-tables', title: 'Address spaces and page tables' },
          { slug: 'tlbs-page-faults-and-working-sets', title: 'TLBs, page faults, and working sets' },
          { slug: 'allocation-fragmentation-and-memory-mapping', title: 'Allocation, fragmentation, and memory mapping' },
          { slug: 'copy-on-write-and-process-memory', title: 'Copy-on-write and process memory' },
          { slug: 'memory-pressure-swap-and-oom', title: 'Memory pressure, swap, and OOM' },
          { slug: 'cpu-caches-false-sharing-and-locality', title: 'CPU caches, false sharing, and locality' },
        ],
      },
      {
        slug: 'concurrency',
        title: 'Concurrency and synchronization',
        description: 'Reason about shared state with interleavings, invariants, and small code examples.',
        lessons: [
          { slug: 'data-races-and-happens-before', title: 'Data races and happens-before' },
          { slug: 'mutexes-spinlocks-and-futexes', title: 'Mutexes, spinlocks, and futexes' },
          { slug: 'condition-variables-and-bounded-queues', title: 'Condition variables and bounded queues' },
          { slug: 'semaphores-and-resource-limits', title: 'Semaphores and resource limits' },
          { slug: 'deadlocks-livelocks-and-starvation', title: 'Deadlocks, livelocks, and starvation' },
          { slug: 'atomics-memory-order-and-safe-publication', title: 'Atomics, memory order, and safe publication' },
        ],
      },
      {
        slug: 'io-and-production',
        title: 'I/O, persistence, and production',
        description: 'Connect blocking, buffering, crash consistency, and Linux resource controls to service failures.',
        lessons: [
          { slug: 'blocking-nonblocking-and-event-loops', title: 'Blocking, nonblocking, and event loops' },
          { slug: 'page-cache-buffering-and-fsync', title: 'The page cache, buffering, and fsync' },
          { slug: 'files-inodes-and-atomic-replacement', title: 'Files, inodes, and atomic replacement' },
          { slug: 'crash-consistency-and-journaling', title: 'Crash consistency and journaling' },
          { slug: 'linux-isolation-cgroups-and-namespaces', title: 'Linux isolation: cgroups and namespaces' },
          { slug: 'diagnose-cpu-memory-and-io', title: 'Diagnose CPU, memory, and I/O pressure' },
        ],
      },
    ],
  },
  {
    slug: 'networking',
    title: 'Networking',
    path: '/networking/',
    label: 'SYSTEMS FUNDAMENTALS / NETWORKING',
    description: 'Trace packets, connections, and requests through the host and the network. Based on Computer Networks: A Systems Approach, with RFCs and kernel documentation for precise behavior.',
    sections: [
      {
        slug: 'packet-path',
        title: 'Addresses and the packet path',
        description: 'Get from a name to a reachable endpoint, including the failures between them.',
        lessons: [
          { slug: 'network-models-and-packet-paths', title: 'Network models and packet paths' },
          { slug: 'ethernet-arp-and-neighbor-discovery', title: 'Ethernet, ARP, and neighbor discovery' },
          { slug: 'ip-addresses-cidr-and-private-networks', title: 'IP addresses, CIDR, and private networks' },
          { slug: 'routing-nat-and-firewalls', title: 'Routing, NAT, and firewalls' },
          { slug: 'dns-resolution-caching-and-failures', title: 'DNS resolution, caching, and failures' },
          { slug: 'mtu-fragmentation-and-path-mtu', title: 'MTU, fragmentation, and path MTU' },
        ],
      },
      {
        slug: 'transports',
        title: 'Sockets and transports',
        description: 'Understand TCP inside the host, distinguish flow from congestion, and compare UDP and QUIC.',
        lessons: [
          { slug: 'sockets-and-the-kernel-tcp-path', title: 'Sockets and the kernel TCP path' },
          { slug: 'tcp-handshakes-states-and-close', title: 'TCP handshakes, states, and close' },
          { slug: 'tcp-sequences-retransmission-and-timers', title: 'TCP sequences, retransmission, and timers' },
          { slug: 'flow-control-congestion-control-and-bdp', title: 'Flow control, congestion control, and BDP' },
          { slug: 'udp-quic-and-stream-multiplexing', title: 'UDP, QUIC, and stream multiplexing' },
          { slug: 'connection-limits-queues-and-time-wait', title: 'Connection limits, queues, and TIME_WAIT' },
        ],
      },
      {
        slug: 'application-protocols',
        title: 'Application protocols and trust',
        description: 'Separate transport, encryption, application semantics, and intermediaries.',
        lessons: [
          { slug: 'tls-handshakes-certificates-and-trust', title: 'TLS handshakes, certificates, and trust' },
          { slug: 'http-semantics-and-message-framing', title: 'HTTP semantics and message framing' },
          { slug: 'http2-http3-and-head-of-line-blocking', title: 'HTTP/2, HTTP/3, and head-of-line blocking' },
          { slug: 'grpc-deadlines-streaming-and-cancellation', title: 'gRPC deadlines, streaming, and cancellation' },
          { slug: 'proxies-load-balancers-and-connection-pools', title: 'Proxies, load balancers, and connection pools' },
          { slug: 'http-caches-cdns-and-revalidation', title: 'HTTP caches, CDNs, and revalidation' },
        ],
      },
      {
        slug: 'production-networking',
        title: 'Production networking and code',
        description: 'Bound work, inspect your own traffic, and debug failures with a repeatable method.',
        lessons: [
          { slug: 'timeouts-deadlines-and-retry-amplification', title: 'Timeouts, deadlines, and retry amplification' },
          { slug: 'backpressure-and-bounded-concurrency', title: 'Backpressure and bounded concurrency' },
          { slug: 'networking-in-containers-and-services', title: 'Networking in containers and services' },
          { slug: 'packet-captures-and-network-diagnosis', title: 'Packet captures and network diagnosis' },
          { slug: 'socket-programming-framing-and-partial-io', title: 'Socket programming: framing and partial I/O' },
          { slug: 'network-failure-debugging-lab', title: 'A network failure debugging lab' },
        ],
      },
    ],
  },
  {
    slug: 'deployments',
    title: 'Deployments & Testing',
    path: '/deployments/',
    label: 'PRODUCTION PRACTICE / A SHORT COURSE',
    description: 'A compact guide to testing changes, promoting artifacts, releasing gradually, measuring experiments, and recovering safely.',
    sections: [
      {
        slug: 'testing-and-delivery',
        title: 'Testing and delivery',
        description: 'Choose evidence for a change, keep environments safe, and promote the same artifact.',
        lessons: [
          { slug: 'testing-boundaries-and-a-practical-test-portfolio', title: 'Testing boundaries and a practical test portfolio' },
          { slug: 'unit-integration-contract-and-end-to-end-tests', title: 'Unit, integration, contract, and end-to-end tests' },
          { slug: 'load-stress-soak-and-resilience-testing', title: 'Load, stress, soak, and resilience testing' },
          { slug: 'ci-artifacts-and-environment-promotion', title: 'CI, artifacts, and environment promotion' },
          { slug: 'preview-environments-and-test-data', title: 'Preview environments and test data' },
        ],
      },
      {
        slug: 'releases-and-experiments',
        title: 'Releases and experiments',
        description: 'Deployment topology, release controls, and product experiments solve different problems.',
        lessons: [
          { slug: 'recreate-rolling-and-blue-green-deployments', title: 'Recreate, rolling, and blue-green deployments' },
          { slug: 'canary-rollouts-and-analysis', title: 'Canary rollouts and analysis' },
          { slug: 'feature-flags-and-progressive-delivery', title: 'Feature flags and progressive delivery' },
          { slug: 'ab-testing-and-experiment-validity', title: 'A/B testing and experiment validity' },
          { slug: 'rollback-drains-and-compatible-changes', title: 'Rollback, drains, and compatible changes' },
        ],
      },
    ],
  },
];

export const notebookLessons = notebooks.flatMap((notebook) =>
  notebook.sections.flatMap((section, sectionIndex) =>
    section.lessons.map((lesson, lessonIndex) => ({
      ...lesson,
      notebook,
      sectionSlug: section.slug,
      sectionTitle: section.title,
      sectionNumber: sectionIndex + 1,
      number: lessonIndex + 1,
      path: `${notebook.path}${lesson.slug}/`,
    })),
  ),
);

export const termGroups: readonly NotebookSection[] = [
  {
    slug: 'network-terms',
    title: 'Networking and protocols',
    description: 'Short definitions, not substitutes for the Networking course.',
    lessons: [
      { slug: 'tcp', title: 'TCP' },
      { slug: 'tls', title: 'TLS' },
      { slug: 'http', title: 'HTTP' },
      { slug: 'dns', title: 'DNS' },
      { slug: 'private-ip', title: 'Private IP addresses' },
      { slug: 'cidr', title: 'CIDR' },
      { slug: 'nat', title: 'NAT' },
      { slug: 'socket', title: 'Socket' },
      { slug: 'port', title: 'Port' },
      { slug: 'connection-pool', title: 'Connection pool' },
    ],
  },
  {
    slug: 'data-and-service-terms',
    title: 'Data and service behavior',
    description: 'Refresh the distinction before following it into a full lesson.',
    lessons: [
      { slug: 'cache', title: 'Cache' },
      { slug: 'caching-strategies', title: 'Caching strategies' },
      { slug: 'cache-invalidation', title: 'Cache invalidation' },
      { slug: 'ttl-and-eviction', title: 'TTL and eviction' },
      { slug: 'backpressure', title: 'Backpressure' },
      { slug: 'idempotency', title: 'Idempotency' },
      { slug: 'consistency', title: 'Consistency' },
      { slug: 'quorum', title: 'Quorum' },
    ],
  },
  {
    slug: 'os-terms',
    title: 'Processes and concurrency',
    description: 'Connect the vocabulary to the mechanism that enforces it.',
    lessons: [
      { slug: 'process', title: 'Process' },
      { slug: 'thread', title: 'Thread' },
      { slug: 'kernel', title: 'Kernel' },
      { slug: 'system-call', title: 'System call' },
      { slug: 'mutex', title: 'Mutex' },
      { slug: 'semaphore', title: 'Semaphore' },
      { slug: 'condition-variable', title: 'Condition variable' },
      { slug: 'futex', title: 'Futex' },
      { slug: 'atomic-operation', title: 'Atomic operation' },
      { slug: 'deadlock', title: 'Deadlock' },
    ],
  },
];
