---
title: "GitHub: a brief partition, a long recovery"
subtitle: "In October 2018 a 43-second network interruption led to a failover that the application tier could not live with, and to just over 24 hours of degraded service. The post-incident analysis is a careful lesson in what automation does and does not guarantee."
description: "A guided reading of GitHub's October 2018 post-incident analysis: the 43-second loss of connectivity, Orchestrator's cross-region failover, the decision to fail forward, the backup restore and replica catch-up, and what the company's own account does and does not establish."
readingTime: "11 min"
---

Some incidents are short in cause and long in effect. On October 21, 2018, a loss of connectivity between two GitHub sites lasted 43 seconds. The service did not return to normal for 24 hours and 11 minutes. Those two durations belong to different things, and the engineering lesson lives in the gap between them. This reading follows the company's own post-incident analysis, keeps its claims attributed, and separates what it says from what a reader might be tempted to infer.

## What was published

The source is "October 21 post-incident analysis," written by Jason Warner and published on the GitHub blog, with a page publication date of 30 October 2018 (page metadata; the page shows later modification). It is the company's account, written about a week after the event, and it says several analyses, including reconciliation of some writes, were still in progress. Timestamps are UTC. One internal inconsistency in the post: its 23:13 paragraph says the West Coast cluster had taken writes for "nearly 40 minutes" and later "30+ minutes," but the post's own times put the 22:52 loss and the 23:13 decision about 21 minutes apart. This reading does not reconcile those figures or build a trace on an exact duration; it treats the post's figure as an approximate claim and says "new West writes" instead.[^gh-id]

## The hardship: the system's own topology could not be undone safely

The post's background section describes GitHub's metadata storage: multiple MySQL clusters, each with a primary and up to dozens of read replicas, functionally sharded by area. Applications direct writes to a cluster's primary and most reads to replicas. Orchestrator manages cluster topologies and automated failover, and the post notes it is built on Raft for consensus and that it can create topologies applications cannot support.[^gh-bg] That last sentence turns out to be the story.

At 22:52 UTC, routine maintenance on failing 100G optical equipment cut connectivity between the East Coast network hub and the primary East Coast data center. It was restored within 43 seconds.[^gh-bg] In that window, according to the post, Orchestrator nodes in the West Coast data center and in East Coast public cloud formed a quorum, deselected the old leader and failed clusters over to West Coast primaries. When connectivity returned, the application tier began writing to those West Coast primaries. The East Coast databases held a short period of writes that had never replicated West, and the West Coast now held new writes the East lacked. Because each side had writes the other did not, the post says the primaries could not simply be failed back to the East.[^gh-first]

## The chronology and the decision

The following paraphrases the post's timeline as a sequence of events and decisions.

- **22:54 to 23:13: detection and escalation.** Alerts began at 22:54; by 23:02 responders saw topologies containing only West Coast servers. Deploys were locked at 23:07, status went yellow at 23:09 and red at 23:13.[^gh-detect]
- **23:13: fail forward.** The post says the West Coast cluster had ingested application writes for "nearly 40 minutes" (elsewhere in the paragraph, "30+ minutes"), an approximate claim that does not match its own 22:52 to 23:13 interval, and that several seconds of East Coast writes that had not replicated West also prevented new writes replicating back East. The team judged that the West data prevented it from considering options other than failing forward, and moved on from the West Coast state. The cost was named: East Coast applications that depend on West Coast MySQL clusters could not cope with a cross-country round trip for most of their database calls, so the service would be unusable for many users. The post says the extended degradation was judged worth ensuring the consistency of user data.[^gh-ff]
- **23:19: pause writers of metadata.** Webhook delivery and GitHub Pages builds were paused, prioritizing data integrity over site usability and time to recovery.[^gh-pause]
- **00:05 to ~11:12: restore and rebuild.** The plan was to restore from backups, synchronize replicas in both sites, fall back to a stable topology and resume queued jobs. Backups ran every four hours and were kept remotely in public cloud blob storage; restoring multiple terabytes took hours, much of it transfer and then decompress, checksum, prepare and load. The post says restore is tested daily but a full cluster rebuild had never been needed before, because delayed replicas had sufficed.[^gh-restore] By 11:12, all primaries were back in the East Coast, but dozens of read replicas were hours behind, so users could see inconsistent data.[^gh-11]
- **11:12 to 16:24: catching up.** The post says replication catch-up followed a power-decay shape rather than the linear trajectory behind an earlier two-hour estimate, because workday load increased writes. Additional read replicas provisioned in East Coast public cloud spread read load and let replication catch up.[^gh-catch]
- **16:24 to 23:03: backlog and green.** After a failover to the original topology, status stayed red while a backlog of over five million hook events and 80 thousand Pages builds was processed. About 200,000 webhook payloads outlived an internal time-to-live and were dropped; the TTL was increased. Status went green at 23:03.[^gh-backlog]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-github-partition.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-github-partition.svg" width="960" height="540" loading="lazy" alt="Eight dated steps from the 22:52 loss of connectivity to the 23:03 green status, a scale bar where the 43-second loss is a tiny mark against 24 hours 11 minutes, and a decision trace comparing failing back to the East Coast with failing forward from the West Coast." />
  </a>
  <figcaption>An original timeline and decision summary built from GitHub's post. The post's own section anchors are listed in the references.</figcaption>
</figure>

## Worked decision trace

Consider the state at 23:13 as a small data-consistency puzzle.

1. **The East primary** has a few seconds of writes that exist nowhere else.
2. **The West primary** has new writes from the application tier, which the East lacks. The post's duration for these ("nearly 40 minutes") is approximate and inconsistent with its own timestamps, so none is used here.
3. **To fail back** blindly to the East, one side's extra writes would be lost or conflict with the other's. The post says the unreplicated East writes prevented new writes replicating back East. There is no safe blind failback for these arbitrary MySQL histories without reconciliation or domain rules; the post itself says some of the East writes may be reconciled automatically while others need user outreach. This is the textbook shape of divergent histories after a partition, as in [failover and split brain](/system/learn/failover-and-split-brain/), except that here the interruption had already ended and the divergence came from automated action plus continued application writes.
4. **To fail forward**, keep the West branch and rebuild the East replicas from it. That preserves the West writes, not automatically every East write: the post says binary logs holding the unreplicated East writes were captured and still needed analysis and reconciliation. It also leaves applications in the East paying cross-country latency until the East primaries return.
5. **Protect data already received.** Pause the jobs that write metadata such as pushes (webhooks and Pages builds), accepting reduced functionality instead of risking that data.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-github-divergence-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-github-divergence-trace.svg" width="960" height="540" loading="lazy" alt="Three stages for one database cluster: the East and West hold the same history, then the East holds a few seconds of unreplicated writes while the West promotes a primary, then new writes land on the West so neither site can simply replace the other." />
  </a>
  <figcaption>How two write histories came to exist. Failing forward kept the West branch; the East-only writes were captured for reconciliation.</figcaption>
</figure>

The chosen path therefore shifted the main cost from the risk of choosing between divergent histories to an availability and time-to-recover cost, though not all integrity work disappeared: reconciliation was pending when the post was written, and about 200,000 webhook payloads were later dropped after outliving a TTL. The post states that no user data was lost; this reading attributes that to GitHub and does not add a final-outcome claim. The tradeoff is legitimate and plainly stated, but it was made inside an already constrained situation.

## Tradeoffs, and what the account does not establish

**Automation did what it was configured to do.** The post says Orchestrator "behaved as configured," and that leader election within a region is generally safe. What was unsafe was promotion across regions, since the application tier could not tolerate the new topology's latency. The post calls this emergent behavior, because an internal partition of this size had not been seen before.[^gh-next] The transferable point is not that Raft or Orchestrator was wrong. A correct local mechanism (a quorum can legitimately elect a leader) does not by itself guarantee that the resulting system state is safe for the *callers*. See [consensus and quorums](/system/learn/consensus-and-quorums/).

**The recovery was bounded by restore speed and replica catch-up.** The tested daily restore procedure worked, but the elapsed time was long because of data size and transfer. That is the question [backups and restore drills](/system/learn/backups-and-restore-drills/) asks: not "does a backup exist," but "how long does a full rebuild take under load?" The post's lesson-learned statements on forecasting are also useful: it says its public estimates did not factor in all variables.[^gh-comm] See [replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/) for why hours-behind replicas created inconsistent reads.

**Stated follow-ups.** The post lists changes to Orchestrator configuration to prevent cross-region primary promotion, a richer status mechanism, an active/active/active design begun in the weeks before, and a plan to validate failure scenarios through fault injection and chaos engineering.[^gh-next] Whether these were completed, and how, is not in this document.

**What is not established.**

- **A root cause of the optical equipment failure,** or how maintenance was scoped. The post gives routine maintenance and 43 seconds; this reading does not add more.
- **Data impact.** The post says "no user data was lost," in the same paragraph as manual reconciliation of a few seconds of database writes being still in progress; one busy cluster had 954 unreplicated writes, some may need user outreach, and about 200,000 webhook payloads were dropped after outliving a TTL. The final outcome is not in the post, and this reading does not make a new claim about it.[^gh-recon]
- **Counterfactuals.** The account does not show that any alternative would have been faster or safer.
- **Independent verification.** This is the company's own narrative; This reading did not consult independent accounts.

See also the course's [incident response and learning](/system/learn/incident-response-and-learning/), [disaster recovery and failover drills](/system/learn/disaster-recovery-and-failover-drills/) and the engineering-case [GitLab database incident](/system/learn/case-gitlab-database-incident/) for a contrasting backup-focused outage.

## Take it with you

- Keep the two durations separate: a 43-second trigger, then 24 hours 11 minutes of degraded service because of what the trigger set in motion.
- Check that automated failover cannot create a topology your application tier cannot tolerate.
- When two sides each hold writes the other lacks, do not fail back blindly: some writes may reconcile automatically, but arbitrary histories need reconciliation or domain rules, so decide in advance what you will prefer.
- Practice full rebuild, not only backup restore, and time it under realistic load.
- Treat linear recovery estimates with suspicion when catch-up competes with live load.

<details class="knowledge-check">
<summary>The 43-second connectivity loss ended almost immediately, yet recovery took more than 24 hours. Why couldn't GitHub simply fail back to the East Coast primaries, and what does "Orchestrator behaved as configured" teach?</summary>

The East Coast databases held a few seconds of unreplicated writes while the West Coast had taken new application writes, so each side contained data the other lacked. The post says this kept new writes from replicating back East; without reconciliation or domain rules there was no safe blind failback. The team chose to fail forward from the West branch, which meant a long restore and replica catch-up and applications working across a cross-country link. Failing forward preserved the West writes, not automatically the East ones: those were captured in binary logs for reconciliation, which was still pending. The post's "no user data was lost" statement is GitHub's, made alongside that pending work. "Behaved as configured" shows that a locally correct mechanism, a quorum electing a leader, may still produce a state the wider system cannot support, so configuration should encode application-level limits such as no cross-region promotion.

</details>

## References

[^gh-id]: Jason Warner, "October 21 post-incident analysis," GitHub Blog (company news; page publication date 30 October 2018 per page metadata, page later modified), introduction and "Next steps." Supports the 24 hours 11 minutes of degradation, the ongoing analysis and reconciliation, and the nature of the document as the company's own account. Retrieved and read in full 2026-10-23. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/

[^gh-bg]: Same post, "Background." Supports the MySQL cluster description, Orchestrator on Raft, the warning about unsupported topologies, and the 22:52 UTC loss of connectivity that lasted 43 seconds. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#background

[^gh-first]: Same post, "2018 October 21 22:52 UTC." Supports the cross-site quorum and failover to West Coast primaries, application writes to them after connectivity returned, and the divergent writes that prevented a safe failback. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#2018-october-21-2252-utc

[^gh-detect]: Same post, "22:54 UTC" and "23:07 UTC" sections. Supports the alert, 23:02 topology observation, deploy lock and yellow and red status times. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#2018-october-21-2307-utc

[^gh-ff]: Same post, "2018 October 21 23:13 UTC." Supports the "nearly 40 minutes" and "30+ minutes" West Coast write durations (the post's own times put 22:52 and 23:13 about 21 minutes apart, so the lesson treats the duration as an approximate claim), the unreplicated East writes that blocked replication back East, the fail-forward decision and the stated cross-country latency cost. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#2018-october-21-2313-utc

[^gh-pause]: Same post, "2018 October 21 23:19 UTC." Supports pausing webhook delivery and Pages builds and the stated priority of data integrity. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#2018-october-21-2319-utc

[^gh-restore]: Same post, "2018 October 22 00:05 UTC." Supports the restore plan, four-hour backups kept in remote public cloud storage, the hours-long restore and the statement that full cluster rebuilds had not been needed before. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#2018-october-22-0005-utc

[^gh-11]: Same post, "2018 October 22 11:12 UTC." Supports primaries back in the East Coast and the hours-delayed read replicas serving inconsistent data. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#2018-october-22-1112-utc

[^gh-catch]: Same post, "06:51 UTC," "11:12 UTC" and "13:15 UTC" sections. Supports the linearly interpolated two-hour estimate, the power-decay catch-up and extra read replicas. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#2018-october-22-1315-utc

[^gh-backlog]: Same post, "16:24 UTC," "16:45 UTC" and "23:03 UTC" sections. Supports the original-topology failover, the backlog counts, the dropped payloads after the TTL and the green status. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#2018-october-22-1645-utc

[^gh-next]: Same post, "Next steps," "Technical initiatives." Supports "behaved as configured," within-region election being generally safe, the call it emergent behavior, and the listed follow-ups. https://github.blog/news-insights/company-news/oct21-post-incident-analysis/#next-steps

[^gh-comm]: Same post, "Next steps," "Communication." Supports the statement that its estimates did not factor in all variables.

[^gh-recon]: Same post, "Next steps," "Resolving data inconsistencies." Supports the captured binary logs, the 954-write example, the analysis of which writes can be reconciled automatically and which need user outreach, and that reconciliation was ongoing.
