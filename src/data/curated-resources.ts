export type ResourceTrack = 'system' | 'databases' | 'distributed' | 'os' | 'networking' | 'delivery' | 'java';

export interface ResourceLink {
  title: string;
  url: string;
  summary: string;
  lessonPaths: string[];
}

export interface PlaylistResource extends ResourceLink {
  track: ResourceTrack;
  channel: string;
  verificationUrl: string;
  videos: ResourceLink[];
}

export interface ReferenceResource extends ResourceLink {
  track: ResourceTrack;
  kind: 'article' | 'repository' | 'course' | 'documentation';
  publisher: string;
}

export const resourceTracks: { id: ResourceTrack; title: string }[] = [
  { id: 'system', title: 'System design' },
  { id: 'databases', title: 'Databases' },
  { id: 'distributed', title: 'Distributed systems' },
  { id: 'os', title: 'Operating systems' },
  { id: 'networking', title: 'Networking' },
  { id: 'delivery', title: 'Deployments and testing' },
  { id: 'java', title: 'Java & Low-Level Design' },
];

export const resourcesVerifiedOn = '2026-10-24';
export const javaResourcesVerifiedOn = '2026-10-25';

// Each playlist is the publisher's own; videos are a selection, not the whole playlist.
export const curatedPlaylists: PlaylistResource[] = [
  {
    title: 'Cracking the Java Coding Interview',
    url: 'https://www.youtube.com/playlist?list=PLX8CzqL3ArzX0zXLKycnQslZaF6viV0oQ',
    summary: 'Short Java-language interview drills with José Paumard, linked by the official dev.java learning site. Use for vocabulary revision after implementing examples, not as a complete LLD course. Individual clips are not indexed here because their current titles and availability could not be independently confirmed.',
    lessonPaths: ['/java-lld/identity-equality-and-hashcode/', '/java-lld/collection-contracts-and-unmodifiable-views/', '/java-lld/timed-mock-protocol-and-time-budgets/'],
    track: 'java',
    channel: 'Java / José Paumard',
    verificationUrl: 'https://dev.java/learn/watchlisten/',
    videos: [],
  },
  {
    title: 'MIT 6.824 Distributed Systems (Spring 2020)',
    url: 'https://www.youtube.com/playlist?list=PLrw6a1wE39_tb2fErI4-WkMbsvGQk9_UB',
    summary: 'Course lectures that read research systems such as GFS, Raft, Spanner, and Memcached at Facebook, with a Go-based lab sequence. Useful once the basic replication and consistency vocabulary is familiar.',
    lessonPaths: [
      '/system/learn/consensus-and-quorums/',
      '/system/learn/distributed-transactions-and-two-phase-commit/',
      '/system/learn/stampedes-and-concurrent-fills/',
    ],
    track: 'distributed',
    channel: 'MIT 6.824: Distributed Systems',
    verificationUrl: 'https://web.archive.org/web/2020/https://pdos.csail.mit.edu/6.824/schedule.html',
    videos: [
      {
        title: 'Lecture 6: Fault Tolerance: Raft (1)',
        url: 'https://www.youtube.com/watch?v=64Zp3tzNbpE',
        summary: 'Introduces Raft as a replicated-log consensus protocol: terms, majority votes for leader election, and leader-driven log replication that survives crashes.',
        lessonPaths: [
          '/system/learn/consensus-and-quorums/',
          '/system/learn/leader-election-and-failure-detection/',
        ],
      },
      {
        title: 'Lecture 12: Distributed Transactions',
        url: 'https://www.youtube.com/watch?v=aDp99WDIM_4',
        summary: 'Covers atomic commit across machines with two-phase commit, and how participant or coordinator failure interacts with held locks and availability.',
        lessonPaths: ['/system/learn/distributed-transactions-and-two-phase-commit/'],
      },
      {
        title: 'Lecture 16: Cache Consistency: Memcached at Facebook',
        url: 'https://www.youtube.com/watch?v=Myp8z0ybdzM',
        summary: 'Walks through Facebook’s look-aside memcached tier: leases against stale sets and thundering herds, and invalidation across regions.',
        lessonPaths: [
          '/system/learn/stampedes-and-concurrent-fills/',
          '/system/learn/freshness-and-invalidation/',
        ],
      },
    ],
  },
  {
    title: 'Distributed Systems lecture series',
    url: 'https://www.youtube.com/playlist?list=PLeKd45zvjcDFUEv_ohr_HdUFe97RItdiB',
    summary: 'Eight short-lecture units from the author of Designing Data-Intensive Applications, building from networks and fault models through time, replication, consensus, and consistency. Accompanied by lecture notes with exercises.',
    lessonPaths: [
      '/system/learn/fault-models-safety-and-liveness/',
      '/system/learn/clocks-and-causality/',
      '/system/learn/consistency-models/',
    ],
    track: 'distributed',
    channel: 'Martin Kleppmann',
    verificationUrl: 'https://martin.kleppmann.com/2020/11/18/distributed-systems-and-elliptic-curves.html',
    videos: [
      {
        title: 'Distributed Systems 2.3: System models',
        url: 'https://www.youtube.com/watch?v=y8f7ZG_UnGI',
        summary: 'Defines the network, node-failure, and timing assumptions that distributed algorithms are specified against, such as crash versus Byzantine faults and synchronous versus partially synchronous timing.',
        lessonPaths: ['/system/learn/fault-models-safety-and-liveness/'],
      },
      {
        title: 'Distributed Systems 3.3: Causality and happens-before',
        url: 'https://www.youtube.com/watch?v=OKHIdpOAxto',
        summary: 'Presents happens-before as a partial order over events and explains why message-passing systems reason about causality instead of wall-clock time.',
        lessonPaths: ['/system/learn/clocks-and-causality/'],
      },
      {
        title: 'Distributed Systems 7.2: Linearizability',
        url: 'https://www.youtube.com/watch?v=noUNH3jDLC0',
        summary: 'Defines linearizability as behaving like a single copy where each operation takes effect atomically between its invocation and response, and contrasts it with weaker guarantees.',
        lessonPaths: ['/system/learn/consistency-models/'],
      },
    ],
  },
  {
    title: 'CMU Intro to Database Systems (15-445/645 - Fall 2024)',
    url: 'https://www.youtube.com/playlist?list=PLSE8ODhjZXjYDBpQnSymaectKjxCy6BYq',
    summary: 'A full university database-internals course covering storage, indexes, query execution, concurrency control, recovery, and distributed databases. The course schedule links every lecture video and its slides.',
    lessonPaths: [
      '/system/learn/b-tree-pages-and-splits/',
      '/system/learn/mvcc-and-vacuum/',
      '/system/learn/wal-and-crash-recovery/',
    ],
    track: 'databases',
    channel: 'CMU Database Group',
    verificationUrl: 'https://15445.courses.cs.cmu.edu/fall2024/schedule.html',
    videos: [
      {
        title: '#08 - Tree Indexes: B+Trees (CMU Intro to Database Systems)',
        url: 'https://www.youtube.com/watch?v=scUtG_6M_lU',
        summary: 'Explains B+Tree structure, insertion and deletion with node splits and merges, and why the layout suits range scans in a disk-oriented DBMS.',
        lessonPaths: [
          '/system/learn/b-tree-pages-and-splits/',
          '/system/learn/indexes-and-write-cost/',
        ],
      },
      {
        title: '#15 - Query Planning & Optimization (CMU Intro to Database Systems)',
        url: 'https://www.youtube.com/watch?v=X8EHO8VLeG0',
        summary: 'Shows how an optimizer turns a SQL query into a physical plan through rewrites, cost estimation, and join ordering.',
        lessonPaths: ['/system/learn/read-a-query-plan/'],
      },
      {
        title: '#19 - Multi-Version Concurrency Control (CMU Intro to Database Systems)',
        url: 'https://www.youtube.com/watch?v=niLwbfE3V9Q',
        summary: 'Describes multi-version concurrency control: version storage, snapshot visibility, and reclaiming old versions, with the design choices real systems make.',
        lessonPaths: [
          '/system/learn/mvcc-and-vacuum/',
          '/system/learn/isolation-and-anomalies/',
        ],
      },
      {
        title: '#21 - Database Recovery with ARIES (CMU Intro to Database Systems)',
        url: 'https://www.youtube.com/watch?v=yVpzHdAP0TY',
        summary: 'Presents ARIES recovery: write-ahead logging, log sequence numbers, checkpoints, and the analysis, redo, and undo passes after a crash.',
        lessonPaths: [
          '/system/learn/wal-and-crash-recovery/',
          '/os/crash-consistency-and-journaling/',
        ],
      },
    ],
  },
  {
    title: 'CS 162: Operating Systems and Systems Programming - Berkeley',
    url: 'https://www.youtube.com/playlist?list=PLDhRg1n2brICVAFNk4NQGkp4lOSsFmdRZ',
    summary: 'Instructor-published lectures covering processes, threads, synchronization, scheduling, virtual memory, file systems, and an introduction to networking and distributed storage.',
    lessonPaths: [
      '/os/scheduling-fairness-and-cpu-affinity/',
      '/os/tlbs-page-faults-and-working-sets/',
      '/os/mutexes-spinlocks-and-futexes/',
    ],
    track: 'os',
    channel: 'John Kubiatowicz',
    verificationUrl: 'https://cs162.org/',
    videos: [
      {
        title: 'CS162 Lecture 10: Scheduling 1: Concepts and Classic Policies',
        url: 'https://www.youtube.com/watch?v=U7P4FbrraYs',
        summary: 'Sets out scheduling goals and the classic policies, including FCFS, round robin, and shortest-job approaches, and the trade-offs among response time, throughput, and fairness.',
        lessonPaths: ['/os/scheduling-fairness-and-cpu-affinity/'],
      },
      {
        title: 'CS162 Lecture 14: Memory 2: Virtual Memory (Con\'t), Caching and TLBs',
        url: 'https://www.youtube.com/watch?v=aaCeY4YCCmM',
        summary: 'Continues virtual memory with multi-level translation, then shows how caching and the TLB reduce the cost of address translation.',
        lessonPaths: [
          '/os/address-spaces-and-page-tables/',
          '/os/tlbs-page-faults-and-working-sets/',
        ],
      },
      {
        title: 'CS162 Lecture 7: Synchronization 2: Semaphores (Con\'t), Lock Implementation, Atomic Instructions',
        url: 'https://www.youtube.com/watch?v=gRX-YxdFQzk',
        summary: 'Covers semaphores, how locks are implemented, and the atomic instructions that make blocking and spinning primitives possible.',
        lessonPaths: [
          '/os/mutexes-spinlocks-and-futexes/',
          '/os/semaphores-and-resource-limits/',
          '/os/atomics-memory-order-and-safe-publication/',
        ],
      },
    ],
  },
  {
    title: 'Computer Networking: A Top-Down Approach - Jim Kurose',
    url: 'https://www.youtube.com/playlist?list=PL1ya5dD_M8uX-BLUF1FEvUNsYWQL5_l0O',
    summary: 'Chapter-by-chapter lectures from one of the textbook authors, moving from the application layer through transport, network, and link layers. The author’s lecture index links each video with notes and knowledge checks.',
    lessonPaths: [
      '/networking/dns-resolution-caching-and-failures/',
      '/networking/tcp-sequences-retransmission-and-timers/',
      '/networking/flow-control-congestion-control-and-bdp/',
    ],
    track: 'networking',
    channel: 'JimKurose',
    verificationUrl: 'https://gaia.cs.umass.edu/kurose_ross/lectures.php',
    videos: [
      {
        title: '2.4 The Domain Name System (DNS)',
        url: 'https://www.youtube.com/watch?v=6lRcMh5Yphg',
        summary: 'Explains DNS as a distributed, hierarchical name database with root, TLD, and authoritative servers, recursive resolution, and caching.',
        lessonPaths: ['/networking/dns-resolution-caching-and-failures/'],
      },
      {
        title: '3.5-1 TCP Reliability, Flow Control, and Connection Management',
        url: 'https://www.youtube.com/watch?v=UYJP-6mhF6E',
        summary: 'Covers the TCP segment and connection, RTT estimation and timeouts, receive-window flow control, and connection setup and teardown.',
        lessonPaths: [
          '/networking/tcp-handshakes-states-and-close/',
          '/networking/tcp-sequences-retransmission-and-timers/',
        ],
      },
      {
        title: '3 7 TCP Congestion Control',
        url: 'https://www.youtube.com/watch?v=cIHiSR4j3g4',
        summary: 'Shows how TCP grows and cuts its sending window in response to loss, and what that implies for sharing a bottleneck link.',
        lessonPaths: ['/networking/flow-control-congestion-control-and-bdp/'],
      },
    ],
  },
  {
    title: 'Deployment Pipelines',
    url: 'https://www.youtube.com/playlist?list=PLwLLcwQlnXBzhxIXSbtDPX78zYTgvST0B',
    summary: 'Talks and short episodes from a co-author of the book Continuous Delivery on structuring automated build, test, and release stages. Opinionated practitioner material; pair it with the SRE canarying chapter for measurement.',
    lessonPaths: [
      '/deployments/ci-artifacts-and-environment-promotion/',
      '/deployments/unit-integration-contract-and-end-to-end-tests/',
    ],
    track: 'delivery',
    channel: 'Modern Software Engineering',
    verificationUrl: 'https://www.continuous-delivery.co.uk/',
    videos: [
      {
        title: 'How to Build a DEPLOYMENT PIPELINE? (Continuous Delivery)',
        url: 'https://www.youtube.com/watch?v=x9l6yw1PFbs',
        summary: 'Introduces the deployment pipeline as the automated path from commit to a releasable artifact, with stages that give progressively broader feedback.',
        lessonPaths: ['/deployments/ci-artifacts-and-environment-promotion/'],
      },
      {
        title: 'Continuous Delivery Pipelines: How to Build Better Software Faster • Dave Farley • GOTO 2021',
        url: 'https://www.youtube.com/watch?v=eoaDr5PpT2c',
        summary: 'A conference talk on building a continuous-delivery pipeline: automated test stages, fast feedback, and one route to production.',
        lessonPaths: [
          '/deployments/testing-boundaries-and-a-practical-test-portfolio/',
          '/deployments/ci-artifacts-and-environment-promotion/',
        ],
      },
      {
        title: 'The Difference Between Continuous Delivery & Continuous Deployment',
        url: 'https://www.youtube.com/watch?v=7SNbDWob6cI',
        summary: 'Separates continuous delivery, where every change is releasable, from continuous deployment, where every passing change ships automatically, and what each requires of testing and release control.',
        lessonPaths: [
          '/deployments/feature-flags-and-progressive-delivery/',
          '/system/learn/deployments-flags-and-rollbacks/',
        ],
      },
    ],
  },
  {
    title: 'System Design Interview',
    url: 'https://www.youtube.com/playlist?list=PLCRMIe5FDPseVvwzRiCQBmNOVUIZSSkP8',
    summary: 'Short explainer videos from the System Design Interview book authors on estimation, core algorithms, and standard designs. Interview-oriented and compressed, so use it as an orientation and verify mechanisms in primary sources.',
    lessonPaths: [
      '/system/learn/back-of-the-envelope-estimates/',
      '/system/learn/range-hash-and-consistent-hashing/',
      '/system/learn/design-a-rate-limiter/',
    ],
    track: 'system',
    channel: 'ByteByteGo',
    verificationUrl: 'https://www.youtube.com/@ByteByteGo',
    videos: [
      {
        title: 'Back-Of-The-Envelope Estimation / Capacity Planning',
        url: 'https://www.youtube.com/watch?v=UC5xf8FbdJc',
        summary: 'Shows how to estimate request rate, storage, and bandwidth from rough inputs using powers of two and latency figures before choosing components.',
        lessonPaths: ['/system/learn/back-of-the-envelope-estimates/'],
      },
      {
        title: 'Consistent Hashing | Algorithms You Should Know #1',
        url: 'https://www.youtube.com/watch?v=UF9Iqmg94tk',
        summary: 'Explains hash rings and virtual nodes, and why consistent hashing moves only a fraction of keys when nodes join or leave, unlike modulo placement.',
        lessonPaths: ['/system/learn/range-hash-and-consistent-hashing/'],
      },
      {
        title: 'Rate Limiter System Design: Token Bucket, Leaky Bucket, Scaling',
        url: 'https://www.youtube.com/watch?v=YXkOdWBwqaA',
        summary: 'Compares token-bucket and leaky-bucket limiters and discusses how to apply a limit consistently across multiple servers.',
        lessonPaths: [
          '/system/learn/design-a-rate-limiter/',
          '/system/learn/rate-limits-and-load-shedding/',
        ],
      },
    ],
  },
];

export const curatedReferences: ReferenceResource[] = [
  {
    title: 'Java Programming MOOC: structured practice',
    url: 'https://java-programming.mooc.fi/',
    summary: 'University of Helsinki’s exercise-led Java Programming I and II, fourteen parts from programming fundamentals through object orientation and collections. Already know loops? Use the course exercises selectively alongside our Java fluency gate. The publisher explicitly marks this course legacy and unmaintained; it is not a Java 21 reference, and legacy TMC/IDE setup is not required for this notebook.',
    lessonPaths: ['/java-lld/java-21-baseline-and-project-layout/', '/java-lld/values-references-and-the-heap/', '/java-lld/collection-contracts-and-unmodifiable-views/'],
    track: 'java', kind: 'course', publisher: 'University of Helsinki',
  },
  {
    title: 'MOOC part 4: objects and file data',
    url: 'https://java-programming.mooc.fi/part-4/',
    summary: 'Focused practice connecting classes and objects to data read from files. Use after the values/references lesson, then compare the legacy examples with our Java 21 resource-ownership and charset rules. Exercise availability and account requirements belong to the external course.',
    lessonPaths: ['/java-lld/classes-construction-and-initialization-order/', '/java-lld/text-io-charsets-and-resource-ownership/'],
    track: 'java', kind: 'course', publisher: 'University of Helsinki',
  },
  {
    title: 'MOOC part 9: inheritance and interfaces',
    url: 'https://java-programming.mooc.fi/part-9/',
    summary: 'Practice subtype relationships, inherited behavior, and implementing interfaces. Pair with our dispatch tests and composition trade-offs; completing inheritance exercises does not mean inheritance is always the right design.',
    lessonPaths: ['/java-lld/interfaces-inheritance-and-dynamic-dispatch/', '/java-lld/composition-delegation-and-strategy/'],
    track: 'java', kind: 'course', publisher: 'University of Helsinki',
  },
  {
    title: 'Getting to know the Java language',
    url: 'https://dev.java/learn/language/',
    summary: 'Official tutorial map for language basics, object orientation, generics, lambdas, pattern matching, annotations, and exceptions. Good explanatory companion to the foundation chapters; check newer language features against the course’s Java 21 baseline before using them.',
    lessonPaths: ['/java-lld/records-enums-and-sealed-types/', '/java-lld/generics-bounds-and-type-erasure/', '/java-lld/lambdas-functional-interfaces-and-streams/'],
    track: 'java', kind: 'documentation', publisher: 'dev.java',
  },
  {
    title: 'Collections and streams: official learning path',
    url: 'https://dev.java/learn/api/collections-and-streams/',
    summary: 'Separates storing and retrieving data in collection structures from processing it through stream pipelines. Use to reinforce collection contracts and stream semantics rather than replacing every straightforward loop with a pipeline.',
    lessonPaths: ['/java-lld/collection-contracts-and-unmodifiable-views/', '/java-lld/lambdas-functional-interfaces-and-streams/'],
    track: 'java', kind: 'documentation', publisher: 'dev.java',
  },
  {
    title: 'Java equals() and hashCode() contracts',
    url: 'https://www.baeldung.com/java-equals-hashcode-contracts',
    summary: 'Readable secondary explanation of equality, hash consistency, and symmetry failures with inheritance. Reproduce the failure with our tests, then use the Java 21 Object API as the authority for the exact contract.',
    lessonPaths: ['/java-lld/identity-equality-and-hashcode/', '/java-lld/hash-tables-and-mutable-keys/'],
    track: 'java', kind: 'article', publisher: 'Baeldung',
  },
  {
    title: 'SOLID principles: examples to evaluate',
    url: 'https://www.baeldung.com/solid-principles',
    summary: 'An accessible first vocabulary pass over SOLID. Read critically: extending a class does not by itself prove safe substitutability, and more classes do not automatically mean better cohesion. Compare each example with the course’s behavioral contracts, change scenarios, and rejected abstractions.',
    lessonPaths: ['/java-lld/cohesion-coupling-and-srp/', '/java-lld/ocp-and-extension-points/', '/java-lld/liskov-isp-and-behavioral-contracts/'],
    track: 'java', kind: 'article', publisher: 'Baeldung',
  },
  {
    title: 'Java design patterns: supplementary topic index',
    url: 'https://www.baeldung.com/design-patterns-series',
    summary: 'A browsable index of creational, structural, and behavioral pattern explanations, useful when you need a second worked example. Select the plain-Java articles; Lombok, Spring, and paid-course promotions are not prerequisites. Return to the course to justify the pattern against a real change pressure.',
    lessonPaths: ['/java-lld/construction-factories-and-builders/', '/java-lld/adapter-and-facade-at-boundaries/', '/java-lld/command-visitor-and-the-pattern-budget/'],
    track: 'java', kind: 'article', publisher: 'Baeldung',
  },
  {
    title: 'ExecutorService: API walkthrough and lifecycle',
    url: 'https://www.baeldung.com/java-executor-service-tutorial',
    summary: 'A secondary walkthrough of task submission, futures, and shutdown. Do not copy its snippets as a bounded production executor: fixed pools may use unbounded queues, interruption must be handled deliberately, and shutdown does not guarantee work has stopped. Use our bounded executor tests and Java 21 API contracts for those guarantees.',
    lessonPaths: ['/java-lld/executors-bounded-queues-and-rejection/', '/java-lld/interruption-cancellation-and-timeouts/'],
    track: 'java', kind: 'article', publisher: 'Baeldung',
  },
  {
    title: 'Threads and locks: Java 21 memory model',
    url: 'https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html',
    summary: 'The normative source for monitors, wait sets, happens-before (§17.4.5), final-field semantics (§17.5), and long/double access (§17.7). Use after the worked interleavings; name the actual ordering edge instead of treating wall-clock timing as synchronization.',
    lessonPaths: ['/java-lld/the-java-memory-model-in-practice/', '/java-lld/volatile-final-fields-and-safe-publication/'],
    track: 'java', kind: 'documentation', publisher: 'Java Language Specification, SE 21',
  },
  {
    title: 'JUnit Jupiter 6.1.3: writing tests',
    url: 'https://docs.junit.org/6.1.3/writing-tests/intro.html',
    summary: 'Version-pinned official entry point for the test framework used by the downloadable project. Follow its assertions and test-lifecycle documentation alongside the course’s contract, state-machine, property, and bounded concurrency tests.',
    lessonPaths: ['/java-lld/first-tests-with-junit/', '/java-lld/table-driven-and-state-machine-tests/', '/java-lld/testing-concurrent-code-honestly/'],
    track: 'java', kind: 'documentation', publisher: 'JUnit',
  },
  {
    title: 'Maven getting started: layout, compile, test',
    url: 'https://maven.apache.org/guides/getting-started/',
    summary: 'Official explanation of the conventional source/test layout, build lifecycle, dependency declarations, and test execution. Start with our supplied pom.xml rather than an unrelated archetype; the course pins Java 21 and plugin versions explicitly.',
    lessonPaths: ['/java-lld/java-21-baseline-and-project-layout/', '/java-lld/first-tests-with-junit/'],
    track: 'java', kind: 'documentation', publisher: 'Apache Maven',
  },
  {
    title: 'Caffeine design: beyond a textbook LRU',
    url: 'https://github.com/ben-manes/caffeine/wiki/Design',
    summary: 'Engineering notes on access/write ordering, maintenance buffers, lock amortization, entry states, and relaxed cache policy. Read after implementing our small strict in-process cache; Caffeine’s production policies and consistency choices are not interchangeable with a simple locked LRU.',
    lessonPaths: ['/java-lld/case-in-memory-cache/', '/java-lld/reviewing-a-concurrent-design/'],
    track: 'java', kind: 'repository', publisher: 'Caffeine',
  },
  {
    title: 'Service Level Objectives (Google SRE Book)',
    url: 'https://sre.google/sre-book/service-level-objectives/',
    summary: 'Defines SLIs, SLOs, and SLAs and shows how to choose indicators, set targets, and use them to decide how a service is operated.',
    lessonPaths: ['/system/learn/slos-and-error-budgets/', '/system/learn/tail-latency-and-saturation/'],
    track: 'delivery',
    kind: 'article',
    publisher: 'Google SRE',
  },
  {
    title: 'Canarying Releases (Google SRE Workbook)',
    url: 'https://sre.google/workbook/canarying-releases/',
    summary: 'Explains how to release a change to a small population, choose metrics to compare against a control, and decide whether to proceed or roll back.',
    lessonPaths: ['/deployments/canary-rollouts-and-analysis/', '/deployments/rollback-drains-and-compatible-changes/'],
    track: 'delivery',
    kind: 'article',
    publisher: 'Google SRE',
  },
  {
    title: 'Deployments (Kubernetes documentation)',
    url: 'https://kubernetes.io/docs/concepts/workloads/controllers/deployment/',
    summary: 'The reference for declarative rollouts, including rolling update parameters, rollout status, and rollback to a previous revision.',
    lessonPaths: ['/deployments/recreate-rolling-and-blue-green-deployments/', '/deployments/rollback-drains-and-compatible-changes/'],
    track: 'delivery',
    kind: 'article',
    publisher: 'Kubernetes',
  },
  {
    title: 'Timeouts, retries, and backoff with jitter',
    url: 'https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/',
    summary: 'Amazon engineers explain how to choose timeouts, why unbounded retries amplify an outage, and how exponential backoff with jitter spreads retry load.',
    lessonPaths: ['/system/learn/errors-and-retry-contracts/', '/networking/timeouts-deadlines-and-retry-amplification/'],
    track: 'distributed',
    kind: 'article',
    publisher: 'Amazon Web Services',
  },
  {
    title: 'Consistency models (Jepsen)',
    url: 'https://jepsen.io/consistency',
    summary: 'A reference map of consistency and isolation models with formal definitions and the implications between them, maintained by the Jepsen testing project.',
    lessonPaths: ['/system/learn/consistency-models/', '/system/learn/isolation-and-anomalies/'],
    track: 'distributed',
    kind: 'article',
    publisher: 'Jepsen',
  },
  {
    title: 'Designing robust and predictable APIs with idempotency',
    url: 'https://stripe.com/blog/idempotency',
    summary: 'Stripe describes idempotency keys for safely retrying requests that may or may not have taken effect, and the server-side bookkeeping this requires.',
    lessonPaths: ['/system/learn/errors-and-retry-contracts/', '/system/learn/idempotent-consumers/', '/system/learn/case-stripe-idempotency/'],
    track: 'system',
    kind: 'article',
    publisher: 'Stripe',
  },
  {
    title: 'Concurrency Control (PostgreSQL documentation)',
    url: 'https://www.postgresql.org/docs/current/mvcc.html',
    summary: 'The authoritative description of PostgreSQL’s MVCC model, transaction isolation levels, explicit locking, and the anomalies each level permits.',
    lessonPaths: ['/system/learn/mvcc-and-vacuum/', '/system/learn/isolation-and-anomalies/', '/system/learn/locks-and-deadlocks/'],
    track: 'databases',
    kind: 'article',
    publisher: 'PostgreSQL Global Development Group',
  },
  {
    title: 'Use The Index, Luke',
    url: 'https://use-the-index-luke.com/',
    summary: 'A free online guide to SQL indexing and query performance, covering how B-tree indexes are used by the optimizer and where they stop helping.',
    lessonPaths: ['/system/learn/indexes-and-write-cost/', '/system/learn/read-a-query-plan/'],
    track: 'databases',
    kind: 'article',
    publisher: 'Markus Winand',
  },
  {
    title: 'fsync(2) (Linux manual page)',
    url: 'https://man7.org/linux/man-pages/man2/fsync.2.html',
    summary: 'Specifies what fsync and fdatasync guarantee about flushing file data and metadata, including the need to sync the containing directory for new files.',
    lessonPaths: ['/os/page-cache-buffering-and-fsync/', '/os/files-inodes-and-atomic-replacement/'],
    track: 'os',
    kind: 'article',
    publisher: 'Linux man-pages project',
  },
  {
    title: 'Control Group v2 (Linux kernel documentation)',
    url: 'https://docs.kernel.org/admin-guide/cgroup-v2.html',
    summary: 'The kernel’s reference for cgroup v2 controllers, including CPU, memory, and I/O limits, which underlie container resource isolation.',
    lessonPaths: ['/os/linux-isolation-cgroups-and-namespaces/', '/os/memory-pressure-swap-and-oom/'],
    track: 'os',
    kind: 'article',
    publisher: 'Linux kernel project',
  },
  {
    title: 'Computer Networks: A Systems Approach',
    url: 'https://book.systemsapproach.org/',
    summary: 'An open online edition of the networking textbook by Peterson and Davie, organized around mechanisms and design trade-offs from links through transport and applications.',
    lessonPaths: ['/networking/network-models-and-packet-paths/', '/networking/flow-control-congestion-control-and-bdp/'],
    track: 'networking',
    kind: 'article',
    publisher: 'Peterson and Davie (Systems Approach)',
  },
  {
    title: 'RFC 9293: Transmission Control Protocol (TCP)',
    url: 'https://www.rfc-editor.org/rfc/rfc9293.html',
    summary: 'The current TCP specification, with the connection state machine, sequence numbers, retransmission, and window management as the standard defines them.',
    lessonPaths: ['/networking/tcp-handshakes-states-and-close/', '/networking/tcp-sequences-retransmission-and-timers/'],
    track: 'networking',
    kind: 'article',
    publisher: 'IETF (RFC Editor)',
  },
  {
    title: 'System Design (Karan Pratap Singh) — community notes',
    url: 'https://github.com/karanpratapsingh/system-design',
    summary: 'Community notes: a long course in one README on networking, caching, databases, messaging, and worked interview designs such as a URL shortener. Good as a vocabulary map; verify mechanisms against primary sources.',
    lessonPaths: ['/system/learn/vertical-and-horizontal-scaling/', '/system/learn/choose-a-data-store/', '/system/learn/design-a-url-shortener/'],
    track: 'system',
    kind: 'repository',
    publisher: 'Karan Pratap Singh (community)',
  },
  {
    title: 'System Design In Depth — community curriculum',
    url: 'https://github.com/innovatorved/system-design-in-depth',
    summary: 'Community notes: an open-source curriculum with roughly 200 topic units, simulators, and from-scratch builds. It lists primary papers in a bibliography file, but treat the unit text as secondary and check it against those sources.',
    lessonPaths: ['/system/learn/partition-keys-and-hot-spots/', '/system/learn/cap-and-pacelc/'],
    track: 'system',
    kind: 'repository',
    publisher: 'innovatorved (community)',
  },
  {
    title: 'SystemDesignNotes — community notes',
    url: 'https://github.com/Dodesimo/SystemDesignNotes',
    summary: 'Community notes: a small personal collection on contention, real-time updates, Redis, and chapters of Designing Data-Intensive Applications. No license is declared; read it as one learner’s study notes.',
    lessonPaths: ['/system/learn/polling-sse-and-websockets/', '/system/learn/cache-layers-and-cache-keys/'],
    track: 'system',
    kind: 'repository',
    publisher: 'Dodesimo (community)',
  },
  {
    title: 'InterviewVault — community notes',
    url: 'https://github.com/cartmancodes/InterviewVault',
    summary: 'Community notes: a personal interview-preparation vault of system design patterns, technology deep dives, and worked problem breakdowns, plus data-structure notes. No license is declared; cross-check claims before relying on them.',
    lessonPaths: ['/system/learn/design-a-social-feed/', '/system/learn/design-chat-and-messaging/'],
    track: 'system',
    kind: 'repository',
    publisher: 'cartmancodes (community)',
  },
  {
    title: 'SWE preparation repository (Alfurquan) — community notes',
    url: 'https://github.com/Alfurquan/SWE',
    summary: 'Community notes: a personal repository of system design fundamentals, patterns, and practice designs alongside coding practice. No license is declared; use it for practice prompts, not as authority.',
    lessonPaths: ['/system/learn/design-a-notification-system/', '/system/learn/design-a-rate-limiter/'],
    track: 'system',
    kind: 'repository',
    publisher: 'Alfurquan (community)',
  },
];
