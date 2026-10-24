---
title: "Google Borg: managing shared compute fleets"
subtitle: "The 2015 paper explains how one cluster manager packs services and batch work onto the same machines, and where that sharing stops being free."
description: "A guided reading of the EuroSys 2015 Borg paper: cells, priorities and quota, the replicated Borgmaster, scheduling, resource reclamation and isolation, with a worked reclamation trace and the limits of what the paper establishes."
readingTime: "11 min"
---

Dedicating machines to single services can leave reserved capacity idle whenever peak demand is rare; how much depends on the workload. Sharing machines between services and batch jobs can keep them busier, but then someone has to decide who runs where, who gets evicted and how one task is kept from harming another. The Borg paper describes how Google answered those questions, and its evaluation puts rough numbers on the answers. Read it as a 2015 account of a mature internal system, not as a description of Kubernetes or of Google today.

## What was published

"Large-scale cluster management at Google with Borg" was written by Abhishek Verma, Luis Pedrosa, Madhukar Korupolu, David Oppenheimer, Eric Tune and John Wilkes, and presented at EuroSys 2015 in Bordeaux (April 21 to 24, 2015). The authors describe lessons from "a decade of operational experience." I read the PDF from Google's research archive, covering the body and references.[^bg-id]

## The hardship: two kinds of work, one fleet

Section 2 sets out the workload. Borg runs *long-running services* (latency-sensitive, user-facing or shared infrastructure) and *batch jobs*. In a representative cell the paper reports that production jobs were allocated about 70% of the cell's total CPU allocation and accounted for about 60% of its total CPU usage; they were allocated about 55% of the total memory allocation and accounted for about 85% of total memory usage.[^bg-load] The two denominators differ: one is everything allocated in the cell, the other everything used. So the figures compare production's share of reservations with its share of consumption, on CPU and on memory separately. They are not a utilization rate for production tasks, and they do not show how much of its own allocation production leaves unused. The paper's evidence for unused reservation comes later, in its resource-reclamation analysis (Figure 11).

The organizing units are:

- **Cell.** A set of machines managed together; the median cell was about 10,000 machines, excluding test cells.[^bg-cell]
- **Job and task.** A job is a set of tasks; tasks run as Linux processes inside containers, mostly not in virtual machines.
- **Priority bands and quota.** In decreasing priority: monitoring, production, batch, best effort. Tasks in the production band cannot preempt each other, which avoids cascades of preemptions. Quota is checked at admission, not at scheduling.[^bg-prio]

## The mechanism, in three pieces

**A replicated master per cell.** The Borgmaster is logically one process but replicated five times. State is kept in memory and recorded in a Paxos-based store, and one elected master handles changes. The paper says electing and failing over takes about 10 seconds, though it can take up to a minute in a big cell because in-memory state must be rebuilt.[^bg-master] Each machine runs a local agent, the Borglet, which the Borgmaster polls every few seconds. Tasks already running keep running if the Borgmaster is down.[^bg-borglet] This is a worked example of the leader-and-quorum ideas in [consensus and quorums](/system/learn/consensus-and-quorums/) and [failover and split brain](/system/learn/failover-and-split-brain/).

**A scheduler that scores feasible machines.** Scheduling has a feasibility phase and a scoring phase. The paper reports that a hybrid scoring model gave about 3 to 5% better packing than best fit. To scale, it caches scores, groups equivalent tasks and examines machines in relaxed random order. Scheduling a cell's entire workload from scratch took a few hundred seconds in the paper's experiments, but did not finish after more than three days with those techniques disabled.[^bg-sched]

**Reclamation of reserved-but-unused resources.** A task gets a *limit*, and Borg tracks a *reservation* estimate that starts at the limit and, after 300 seconds, decays slowly toward actual usage plus a safety margin; if usage exceeds the reservation, the reservation is increased rapidly. High-priority latency-sensitive production tasks are scheduled against their limits and do not rely on reclaimed resources; non-production tasks are scheduled using reservations and may use reclaimed resources. If a machine runs short because the reservations (predictions) were wrong, Borg kills or throttles non-production tasks, never production ones. That sentence is about the reclamation policy: the paper also says Borg normally kills any task, production included, that exceeds its own memory or disk limit, and it does not claim production tasks survive host failure or a kernel out-of-memory event. About 20% of the workload in a median cell ran in reclaimed resources.[^bg-reclaim]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-borg-cell.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-borg-cell.svg" width="960" height="540" loading="lazy" alt="Three stacked bars showing one machine's memory in three steps: a production task admitted at its limit, the reservation decaying so a batch task uses reclaimed memory, and a usage spike that forces the batch task to be killed. Two panels summarize the trace and what the 2015 paper reports." />
  </a>
  <figcaption>An original trace of the reclamation mechanism with invented numbers. Section 5.5 of the paper describes the rules; the figures in the bars are illustrative.</figcaption>
</figure>

## Worked decision trace

Use the diagram's invented numbers: a machine has 48 memory units; a production task has a limit of 30; other tasks use 18.

1. **Admit.** Feasibility for the production task counts the 30-unit limit, so the scheduler does not oversubscribe against it.
2. **Decay.** Observed usage is 16. After the 300-second startup allowance the reservation decays slowly toward 16 plus a margin of 4, or 20. Ten units are now reclaimed, and a batch task may use them.
3. **Spike.** The production task's usage rises to 28, which is below its limit but above its reservation. The paper says a reservation is increased rapidly when usage exceeds it, in contrast to the slow downward decay, so assume it rises to 28. Reservations now sum to 28 + 10 + 18 = 56 against 48 units. (Before the spike they summed to 20 + 10 + 18 = 48, which fits, so nothing needed to be killed.)
4. **Resolve.** Memory is *non-compressible*: you cannot make a task use less without killing it or something else. The Borglet terminates tasks from lowest to highest priority until the remaining reservations can be met, so the batch task goes and the sum falls to 46. CPU is *compressible* and would instead be throttled, with latency-sensitive work favored.[^bg-iso]

The cost of the bet lands on the batch task, not on the production task, in this scenario. That is the policy: batch work accepts lower-quality resources in exchange for cheap capacity. The paper notes that in a one-cell experiment, more aggressive reclamation settings slightly raised the rate of out-of-memory events, and that its authors judged the net gains worth it and deployed the medium setting to other cells. So the setting is a tunable tradeoff, not a constant.[^bg-reclaim]

## Evaluation: what sharing buys

Section 5 evaluates policies by *cell compaction*: it asks how small a cell could be and still hold the workload, using checkpoints from a snapshot on October 1, 2014 replayed in a simulator called Fauxmaster, on 15 cells. Three results are worth keeping, each tied to that method.[^bg-eval]

- Segregating production and non-production work into separate cells would need 20 to 30% more machines in the median cell, because production jobs reserve for spikes that they rarely use.
- Sharing cost something: mean cycles per instruction was 1.58 in shared cells and 1.53 in dedicated cells, about 3% worse CPU performance, though the paper cautions that performance comparisons at this scale are tricky and concludes that sharing is still a win.
- Rounding production requests up to the next power of two, as fixed-size containers would, would need 30 to 50% more resources in the median case.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-borg-cell-compaction-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-borg-cell-compaction-trace.svg" width="960" height="540" loading="lazy" alt="Bars compare a shared cell baseline of 100 percent with segregated cells needing 20 to 30 percent more machines and power-of-two rounding needing 30 to 50 percent more resources, plus a note on the 1.58 versus 1.53 cycles per instruction result." />
  </a>
  <figcaption>The paper's compaction results drawn from one baseline. The first two bars count machines and resources respectively, so they should not be added together.</figcaption>
</figure>

These are measurements of Google's cells at one date under its policies. They do not show what a different company, workload or scheduler would see, and the compaction method assumes the replayed workload is representative.

## Isolation is engineering, not a property of containers

Section 6 is explicit that isolation takes work. Borg uses cgroup-based containers, a chroot jail as the primary security isolation between tasks on a machine, and Borglet control loops that adjust memory and CPU for tasks according to class and priority. Even so, the paper says occasional low-level interference, such as memory bandwidth or L3 cache pollution, still happens.[^bg-iso] So "we use containers" does not mean "tasks cannot affect each other." Isolation limits the damage; it does not remove shared hardware.

## Tradeoffs and what the paper does not establish

- **Operational lessons are Borg's, not Kubernetes'.** Section 8 lists design choices Google regretted, such as jobs as the only grouping and one IP address per machine, and says Kubernetes handles those differently through labels and a separate address per pod.[^bg-lessons] The paper describes Kubernetes only as of 2015, so nothing here should be read as a description of its current behavior.
- **Not a recipe.** The paper does not say how a small cluster should set priorities or reservation margins, or what happens at other scales.
- **Self-reported.** The evaluation is by the system's own authors, on internal workloads that outsiders cannot reproduce.

## Take it with you

- Limits gate admission and production scheduling; reservations are a revisable estimate, and reclaiming unused reservation is a bet. The design must say who pays when it loses.
- Separate classes of work by who can be throttled or killed: compressible versus non-compressible resources.
- A scheduler's hard parts are scale and policy: caching, grouping and ordering matter as much as the scoring function.
- Treat container isolation as a set of mechanisms with measured gaps. See [rate limits and load shedding](/system/learn/rate-limits-and-load-shedding/) for the same idea applied to requests, and the [technical domains](/system/reading/#technical-domains) section for where this course will cover resource management directly.

<details class="knowledge-check">
<summary>A teammate says Borg proves containers give perfect isolation, so shared clusters are always safe. What does the 2015 paper actually say?</summary>

The paper says the opposite: isolation required a stack of mechanisms, including a chroot jail for security, cgroup containers, Borglet control loops that treat latency-sensitive and batch work differently, and tuning of the Linux CPU scheduler. Even with these, it says occasional low-level interference, such as memory-bandwidth contention or L3 cache pollution, still happens. Its own measurement found about 3% worse CPU performance in shared cells than in dedicated ones, with caveats. Sharing was judged worthwhile because segregating production from non-production work would need 20 to 30% more machines in the median cell. That result is Google's, from 2015, under its own policies.

</details>

## References

[^bg-id]: Abhishek Verma, Luis Pedrosa, Madhukar Korupolu, David Oppenheimer, Eric Tune and John Wilkes, "Large-scale cluster management at Google with Borg," *Proceedings of the Tenth European Conference on Computer Systems (EuroSys '15)*, Bordeaux, April 21-24, 2015, doi:10.1145/2741948.2741964, abstract and §1. Supports authorship, venue, date and the "decade of operational experience" statement. PDF retrieved and read 2026-10-23 (PDF pages are the paper's own pages 1 to 14 plus references). https://research.google.com/pubs/archive/43438.pdf. Publication page: https://research.google/pubs/large-scale-cluster-management-at-google-with-borg/

[^bg-load]: Same paper, §2.1 "The workload," PDF page 2. Supports the long-running service versus batch split and the representative-cell shares: production jobs "allocated about 70% of the total CPU resources and represent about 60% of the total CPU usage," and about 55% of total memory allocation and 85% of total memory usage (shares of cell totals, not per-task utilization). https://research.google.com/pubs/archive/43438.pdf#page=2

[^bg-cell]: Same paper, §2.2 "Clusters and cells," PDF page 2, and §2.3 "Jobs and tasks." Supports the median cell size of about 10,000 machines excluding test cells and tasks running in containers rather than VMs.

[^bg-prio]: Same paper, §2.5 "Priority, quota, and admission control," PDF page 3. Supports the priority bands, no preemption within the production band, and quota being admission control. https://research.google.com/pubs/archive/43438.pdf#page=3

[^bg-master]: Same paper, §3.1 "Borgmaster," PDF page 4. Supports five-way replication, the Paxos-based store, a single elected master, and failover typically about 10 seconds and up to a minute in a big cell. https://research.google.com/pubs/archive/43438.pdf#page=4

[^bg-borglet]: Same paper, §3.3 "Borglet," PDF page 5. Supports the per-machine agent, polling every few seconds, and running tasks continuing when the Borgmaster is unavailable. https://research.google.com/pubs/archive/43438.pdf#page=5

[^bg-sched]: Same paper, §3.2 "Scheduling" and §3.4 "Scalability," PDF pages 5 and 6. Supports feasibility and scoring, the 3 to 5% packing improvement, the scalability techniques and the few-hundred-second versus more-than-three-days comparison. https://research.google.com/pubs/archive/43438.pdf#page=6

[^bg-reclaim]: Same paper, §5.5 "Resource reclamation," PDF page 10. Supports limits and reservations, the 300-second decay, rapid increase when usage exceeds the reservation, high-priority latency-sensitive production tasks scheduled against limits, the kill-or-throttle of non-production tasks when predictions are wrong, a task exceeding its memory limit being first to be preempted regardless of priority, about 20% of the workload in reclaimed resources, and the Figure 12 experiment with more aggressive settings (slightly more OOM events, medium setting deployed). https://research.google.com/pubs/archive/43438.pdf#page=10

[^bg-eval]: Same paper, §5.1 "Evaluation methodology" through §5.4 "Fine-grained resource requests," PDF pages 7 to 10, with the segregation result in Figure 5 on PDF page 8 and the cell-sharing comparison in §5.2. Supports cell compaction on 15 cells using Fauxmaster and checkpoints, the 20 to 30% result, the 1.58 versus 1.53 cycles-per-instruction comparison, the "tricky" caveat, and the 30 to 50% power-of-two bucketing result for production jobs and allocs. https://research.google.com/pubs/archive/43438.pdf#page=8

[^bg-iso]: Same paper, §6 "Isolation," Security isolation and Performance isolation, PDF pages 10 and 11. Supports the chroot jail, cgroup containers, compressible versus non-compressible resources, the Borglet's kill and throttle behavior, and "occasional low-level resource interference." https://research.google.com/pubs/archive/43438.pdf#page=11

[^bg-lessons]: Same paper, §8.1 "Lessons learned: the bad," PDF pages 13 and 14. Supports the cited weaknesses of jobs and one IP address per machine and the described contrast with Kubernetes labels and per-pod addresses. https://research.google.com/pubs/archive/43438.pdf#page=13
