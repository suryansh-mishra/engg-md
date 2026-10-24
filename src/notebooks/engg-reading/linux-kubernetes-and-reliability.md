---
title: "Resource management and production reliability"
subtitle: "Requests place a Pod, limits throttle or kill it, probes gate traffic and an autoscaler reacts after the load arrives, so none of them is perfect isolation and none gives linear capacity."
description: "How Linux cgroups and Kubernetes turn CPU and memory settings into scheduling, throttling, OOM kills, eviction, readiness, autoscaling and rollouts, with an arithmetic CPU-throttling trace, and how SLOs and restore drills frame reliability."
readingTime: "13 min"
---

A Linux container is, in this study's definition, one or more processes isolated with kernel namespaces and security restrictions and constrained by **cgroup** controls, a kernel group with resource controls attached; a cgroup alone is not a container. Kubernetes adds a scheduler that decides where Pods go, a kubelet that starts and judges them, and controllers that roll out or scale them. Reliability comes from knowing which number is used by which component: the scheduler reads **requests**, the kernel enforces **limits**, the load balancer follows **readiness**, and the autoscaler usually divides a utilization metric by **requests** again. Confusing them is how a "healthy" cluster still throttles, evicts and tips over.

Version note: Kubernetes pages were read at `kubernetes.io/docs` on 2026-10-23 (some mention v1.34 and v1.35 features), together with the Linux kernel's cgroup v2 and CFS bandwidth control documents. Anything marked "This study's synthesis" is interpretation or the author's arithmetic, and nothing here was benchmarked on a cluster. The kernel and Kubernetes pages differ in detail by version, so check your own versions.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/domain-k8s-requests-limits-throttling.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/domain-k8s-requests-limits-throttling.svg" width="960" height="540" loading="lazy" alt="Left: the scheduler fits Pod requests against node allocatable while a CPU limit becomes a quota per period that throttles threads and a memory limit leads to an OOM kill. Right: a rolling deployment waits for readiness, and a horizontal autoscaler computes replicas from a ratio of metric to target after a delay."/>
  </a>
  <figcaption>Which setting is read by whom: requests by the scheduler and autoscaler, limits by the kernel, readiness by the traffic router.</figcaption>
</figure>

## Who reads which number

| Setting | Read by | Effect |
| --- | --- | --- |
| CPU and memory **request** | Scheduler, autoscaler (for utilization metrics), eviction ranking | Placement; CPU weight under contention; utilization percentage |
| CPU **limit** | Kernel (cgroup quota) | Throttling when the quota is spent |
| Memory **limit** | Kernel | Possible OOM kill when exceeded |
| **Readiness** probe | Kubelet, then Service endpoints | Pod removed from or added to traffic |
| **Liveness** probe | Kubelet | Container restart |

Kubernetes' resource page says the scheduler places Pods by their requests, even if real usage is low, and that a container may use more than its request unless a limit stops it. It says a CPU limit is enforced by throttling, so the container cannot use more CPU than the limit, and that memory limits are enforced by the kernel with out-of-memory kills, *reactively*: a container over its memory limit may not be killed until the kernel detects pressure.[^k8s-res] The scheduler works in two steps: it filters nodes that cannot fit the Pod's requests, then scores the remainder.[^k8s-sched] "Fit" means the Pod's computed request (for ordinary sequential init containers, the larger of the highest init-container request and the sum of the app-container requests, so an init container can reserve resources the running Pod never uses)[^k8s-init] against the node's `status.allocatable`, the schedulable amount after system reservations, not the raw physical capacity and not a naive sum of every container's field.[^k8s-res]

## CPU: shares versus a quota, and throttling

The cgroup v2 documentation describes two different CPU controls. `cpu.weight` gives a *proportional share* when CPUs are contended. `cpu.max` is a quota written as "$MAX $PERIOD", with a default of `max 100000`, meaning no cap, in a 100,000 microsecond period. The statistics file records `nr_throttled` and `throttled_usec`.[^cgroup2] The CFS bandwidth document says that once a group has used its quota in a period, its threads are throttled until the next period.[^cfsbw] Kubernetes says a CPU request acts as a weight under contention while a CPU limit is a ceiling enforced by the kernel.[^k8s-res] A memory request is mainly a scheduling and eviction-ranking input; it is not documented here as a generic kernel guarantee of a memory share. The exact conversion from Pod fields to cgroup files belongs to the kubelet and container runtime and was not verified here.

A trace, as this study's own arithmetic rather than a measurement. Take `cpu.max` of `50000 100000`: 50 ms of CPU time per 100 ms period, or half a CPU.

```text
period = 100 ms, quota = 50 ms, 4 runnable threads
t = 0 ms      4 threads run in parallel, spending 4 ms of quota per ms
t = 12.5 ms   quota exhausted (50 / 4)
t = 12.5-100  all threads throttled
t = 100 ms    new period, quota refilled
```

Average CPU use over the period is exactly 0.5 CPU, so a dashboard showing "50% of one core" looks healthy, while a request that arrives at t = 20 ms waits about 80 ms before any thread may run. The quota limits CPU time averaged over each period, not instantaneous parallelism, so a burst of threads can exhaust it early. Throttling can raise **mean and tail latency** and lower throughput; it is most visible at the tail for bursty, multi-threaded services. Look at `nr_throttled` and `throttled_usec` as well as average utilization.[^cgroup2] The kernel document also describes a burst feature that lets a group borrow against earlier unused quota, which softens but does not remove this.[^cfsbw] This is why "set a limit equal to the request so it's safe" is not free; and "no CPU limit" is not free either, because without it a noisy neighbour is held back only by the weights.

## Memory: OOM, eviction, and pressure

cgroup v2 distinguishes `memory.high`, a throttle limit that never invokes the OOM killer and can be breached under extreme conditions, from `memory.max`, a hard limit that invokes the OOM killer inside that cgroup when reclaim cannot keep the group under it; the `oom_kill` counter records kills.[^cgroup2] Kubernetes adds a second, node-level layer. The kubelet watches signals such as `memory.available` and evicts Pods under node-pressure. Its documented ranking uses three inputs: whether usage exceeds requests, Pod priority, and usage relative to requests. So BestEffort or Burstable Pods that exceed their requests go first (ordered by priority, then by how far over), and Guaranteed Pods and Burstable Pods within their requests go last, also by priority. The page says the kubelet does not use QoS class itself for the order; QoS only helps estimate it, and it does not apply to ephemeral-storage pressure, where disk differs. Even a Guaranteed Pod can be chosen if system daemons use more than their reservations and nothing else is left to evict.[^k8s-evict][^k8s-qos]

So there are two ways to lose a Pod to memory: the container hits its own limit and is killed by the kernel, or the node runs low and the kubelet evicts it. The first is visible as an OOM kill in the container status, the second as an eviction event. A request set far below real use makes a Pod a cheap target for the second, and a memory limit at or near the working set makes it a candidate for the first. Setting the request to what the workload actually needs at peak is the lever this study recommends; the sources describe the mechanisms, not the right values.

## Readiness, liveness, and a graceful stop

A failing **readiness** probe marks the Pod unready so Services stop sending it traffic, while a **liveness** probe failure restarts the container.[^k8s-probes] Removal from endpoints propagates asynchronously and connections that are already open can keep sending, so the application still needs its own admission control and drain behaviour. Do not make liveness depend on a downstream service: a shared database slowdown would then restart every replica at once and turn a partial failure into a full one. This is the author's operational reading, not a documentation claim.

On deletion, the kubelet asks the runtime to stop containers by sending `SIGTERM` with a grace period, and then kills them forcefully when it expires.[^k8s-life] The application must therefore stop accepting new work and finish in-flight requests within that grace period; connections drawn from [pools](/system/learn/connection-pools-and-database-limits/) should be drained rather than cut. Voluntary disruptions, such as a node drain or autoscaler action, are different from involuntary ones like hardware failure. A PodDisruptionBudget is honoured for evictions made through the Eviction API (as `kubectl drain` does); it does not stop direct deletion, and the Disruptions page says Deployments and StatefulSets are not limited by PDBs during rolling updates, though those Pods count against the budget. It cannot prevent involuntary disruptions.[^k8s-pdb]

## Autoscaling reacts late and is not linear

The HorizontalPodAutoscaler computes `desiredReplicas = ceil[currentReplicas × currentMetricValue / desiredMetricValue]`, skips changes when the ratio is within a tolerance of 1.0 (0.1 by default), and sets aside Pods that are shutting down or not yet ready for some computations. The formula is per metric: a *utilization* target for a resource metric is a percentage of the Pods' **requests**, so a Pod with no request has undefined utilization for that metric, while external or raw-value targets compare against their own units, not requests. With several metrics it computes each and takes the largest; if one metric cannot be fetched and the others suggest a scale-down it skips the scale-down, but a valid metric can still drive a scale-up.[^k8s-hpa] Worked example, this study's arithmetic: four replicas averaging 90% of request against a 60% target gives ceil(4 × 90/60) = 6.

Three limits remain. First, it observes load that has already arrived and then needs time to schedule and ready new Pods, so a sudden spike hurts before capacity appears. Second, the formula treats capacity as proportional to replicas, which is false when a shared bottleneck exists, such as a database or a connection limit; six replicas may bring no extra throughput and more contention. Third, a utilization metric is only as meaningful as the requests it divides by. See [Concurrency and capacity](/system/learn/concurrency-and-capacity/) and [Tail latency and saturation](/system/learn/tail-latency-and-saturation/).

## Rollouts, SLOs and restore

A Deployment's rolling update replaces Pods gradually, bounded by `maxUnavailable` (25% by default) and `maxSurge`, and Pods count toward availability only when Ready.[^k8s-deploy] A readiness probe that always passes lets a bad version take traffic; one that is too strict stalls the rollout. Rollback is a new rollout of the previous version and does not undo data changes, which is covered in [Deployments, flags, and rollbacks](/system/learn/deployments-flags-and-rollbacks/) and the Deployments notebook's [testing and delivery](/deployments/#testing-and-delivery) section.

The SRE book defines a **service level indicator** as a carefully defined quantitative measure of some aspect of service, such as latency or error rate, often aggregated over a window, and a service level objective as a target for it.[^sre-slo] This study's arithmetic for an **error budget**, as a time-based illustration that assumes uniform traffic: a 99.9% availability objective over 30 days allows 0.1% of 43,200 minutes, or 43.2 minutes of full outage. A request-based SLO instead allows a fraction of failed requests, and a partial degradation spends budget according to what the SLI actually counts (for example the share of failed or slow requests), not automatically in proportion to time. Use the budget to decide whether to ship or stabilise; see [SLOs and error budgets](/system/learn/slos-and-error-budgets/).

None of this helps if the data cannot be restored. A backup that has never been restored is an untested assumption, and the restore time is part of your real recovery time. See [Backups and restore drills](/system/learn/backups-and-restore-drills/) and the Operating Systems notebook's [production I/O](/os/#io-and-production) and [memory](/os/#memory) sections for the kernel mechanisms beneath all this.

## Limits of the isolation model

- **Not perfect isolation.** cgroup CPU and memory controls do not by themselves divide every shared resource. This study's synthesis: cache, memory bandwidth, disk and network contention are outside the controls read here, so a noisy neighbour can slow a Pod that stays within its limits.
- **Not linear capacity.** Bin-packing by requests says a node *fits* Pods, not that it will serve their load.
- **Settings drift from behaviour.** Requests copied from a template, or limits set once and never revisited, give the autoscaler, scheduler and kernel false inputs.

## What to inspect

`kubectl describe pod` for QoS class, OOM kill and eviction reasons; per-container `nr_throttled` and `throttled_usec` in `cpu.stat`; requests against p95 and peak actual use; readiness transition history during deploys; HPA conditions and the ratio it computed; and the last date you restored a backup into a fresh environment.

<details class="knowledge-check">
<summary>A service with a CPU limit of 500m averages 25% of a core but shows p99 latency spikes. What could explain it, and what would you look at first?</summary>

Throttling. With a quota of 50 ms per 100 ms period and several busy threads, the quota can be spent in a few milliseconds and the container then waits for the next period, so average utilization stays low while some requests wait close to a full period; throttling can raise the mean as well as the tail. Check `nr_throttled` and `throttled_usec` in the cgroup's `cpu.stat` alongside the averages. Raise the limit, spread work over more replicas, or reduce bursty parallelism, and re-measure.

</details>

## Reading sequence

1. Kubernetes, [Resource Management for Pods and Containers](https://kubernetes.io/docs/concepts/configuration/manage-resources-containers/), the sections on requests, limits and how limits are enforced.
2. Linux kernel documentation, [Control Group v2](https://docs.kernel.org/admin-guide/cgroup-v2.html), the CPU and Memory controller sections, and [CFS Bandwidth Control](https://docs.kernel.org/scheduler/sched-bwc.html).
3. Kubernetes, [Pod Quality of Service Classes](https://kubernetes.io/docs/concepts/workloads/pods/pod-qos/) and [Node-pressure Eviction](https://kubernetes.io/docs/concepts/scheduling-eviction/node-pressure-eviction/).
4. Kubernetes, [Configure Liveness, Readiness and Startup Probes](https://kubernetes.io/docs/tasks/configure-pod-container/configure-liveness-readiness-startup-probes/) and [Pod Lifecycle](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/), the termination section.
5. Kubernetes, [Horizontal Pod Autoscaling](https://kubernetes.io/docs/tasks/run-application/horizontal-pod-autoscale/), the algorithm details.
6. Kubernetes, [Deployments](https://kubernetes.io/docs/concepts/workloads/controllers/deployment/), rolling update; and [Disruptions](https://kubernetes.io/docs/concepts/workloads/pods/disruptions/).
7. Google SRE book, [Service Level Objectives](https://sre.google/sre-book/service-level-objectives/).
8. In this course, [SLOs and error budgets](/system/learn/slos-and-error-budgets/), [Deployments, flags, and rollbacks](/system/learn/deployments-flags-and-rollbacks/) and [Backups and restore drills](/system/learn/backups-and-restore-drills/); engineering case studies are collected under [Engineering cases](/system/reading/#engineering-cases).

## Take it with you

Requests decide placement and CPU weight, limits decide throttling and kills, readiness decides new traffic (not already-open connections), and an autoscaler arrives late and, for utilization metrics, divides by requests. Measure throttling, OOM kills and restore time on your own system, because the defaults describe the mechanism and not your capacity.

## References

[^k8s-res]: Kubernetes documentation, "Resource Management for Pods and Containers" (retrieved 2026-10-23): scheduling by requests, `status.allocatable` as the value the scheduler uses for fit, CPU limits enforced by throttling, memory limits enforced reactively by OOM kills, and the request as a contention weight. The memory-request runtime semantics beyond that were not checked. https://kubernetes.io/docs/concepts/configuration/manage-resources-containers/
[^k8s-init]: Kubernetes documentation, "Init Containers", "Resource sharing within containers": the effective init request is the highest request across init containers, the Pod's effective request is the higher of that and the sum of app-container requests, and scheduling uses effective requests. Native sidecar containers and Pod-level resources are not covered here. https://kubernetes.io/docs/concepts/workloads/pods/init-containers/#resource-sharing-within-containers
[^k8s-sched]: Kubernetes documentation, "Kubernetes Scheduler": filtering and scoring. https://kubernetes.io/docs/concepts/scheduling-eviction/kube-scheduler/
[^cgroup2]: Linux kernel documentation, "Control Group v2": `cpu.weight`, `cpu.max` and its default, `cpu.stat` throttling fields, `memory.high`, `memory.max`, and the `oom_kill` counter. https://docs.kernel.org/admin-guide/cgroup-v2.html The throttling trace is this study's arithmetic.
[^cfsbw]: Linux kernel documentation, "CFS Bandwidth Control": quota per period, throttling until the next period, and the burst feature. https://docs.kernel.org/scheduler/sched-bwc.html
[^k8s-evict]: Kubernetes documentation, "Node-pressure Eviction": eviction signals such as `memory.available`, the ranking by usage over requests, Pod priority and usage relative to requests, the note that QoS class is not used for the order and does not apply to ephemeral storage, and that Guaranteed or within-request Pods can be evicted when system daemons exceed their reservations. https://kubernetes.io/docs/concepts/scheduling-eviction/node-pressure-eviction/
[^k8s-qos]: Kubernetes documentation, "Pod Quality of Service Classes": Guaranteed, Burstable and BestEffort definitions. The eviction order is taken from the node-pressure page above, which is more precise than a QoS-only reading. https://kubernetes.io/docs/concepts/workloads/pods/pod-qos/
[^k8s-probes]: Kubernetes documentation, "Configure Liveness, Readiness and Startup Probes": readiness failure stops Service traffic, and liveness is for containers that need a restart. https://kubernetes.io/docs/tasks/configure-pod-container/configure-liveness-readiness-startup-probes/ The advice on liveness dependencies is this study's operational reading.
[^k8s-life]: Kubernetes documentation, "Pod Lifecycle", termination of Pods: `SIGTERM` with a grace period, then forceful kill. https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/
[^k8s-pdb]: Kubernetes documentation, "Disruptions": voluntary and involuntary disruptions, PDBs honoured via the Eviction API rather than direct deletion, PDBs not preventing involuntary disruptions, and Deployments and StatefulSets not limited by PDBs during rolling updates. https://kubernetes.io/docs/concepts/workloads/pods/disruptions/
[^k8s-hpa]: Kubernetes documentation, "Horizontal Pod Autoscaling": the replica formula, the 0.1 tolerance, per-metric calculation, the largest desired count across metrics, behaviour when a metric cannot be fetched, utilization as a percentage of requests and the missing-request behaviour. The note on readiness propagation to already-open connections in the lesson is this study's operational reading; the EndpointSlice documentation was read for the serving, terminating and ready conditions only. https://kubernetes.io/docs/tasks/run-application/horizontal-pod-autoscale/ The worked example and the limits that follow are this study's synthesis.
[^k8s-deploy]: Kubernetes documentation, "Deployments": rolling update with `maxUnavailable` and `maxSurge`, and availability bounds. https://kubernetes.io/docs/concepts/workloads/controllers/deployment/
[^sre-slo]: Google, Site Reliability Engineering, "Service Level Objectives": the definition of an SLI. https://sre.google/sre-book/service-level-objectives/ The error-budget arithmetic is this study's own.
