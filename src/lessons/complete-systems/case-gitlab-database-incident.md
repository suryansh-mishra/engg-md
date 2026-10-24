---
title: "Case study: the GitLab database incident"
subtitle: "A standby, a nightly dump, an email alert and a snapshot were all called backups. When the primary's data was removed, only one of them restored anything."
description: "What GitLab's February 2017 postmortem reports about the January 31 database outage: which recovery paths existed, why each was unavailable, how the loss window is stated, and what the case teaches about replication versus restorable backups."
readingTime: "10 min"
---

Replication copies mistakes quickly, and a backup nobody has restored is a hypothesis. GitLab's public account of a 2017 outage shows both points through a set of ordinary operational gaps, not one dramatic failure.

## What was reported

On January 31, 2017, GitLab.com, the company's hosted service, went down after data was removed from its primary PostgreSQL database server. GitLab published a short initial report on February 1 and a longer postmortem on February 10, 2017. This lesson prefers the postmortem, which is the later and fuller account, and uses the February 1 report only where it adds a detail or differs.[^post][^initial]

The postmortem describes a single primary with one hot standby that was "only used for failover purposes." Its recovery inventory had four items: a nightly logical dump uploaded to object storage, a nightly disk snapshot copied to staging, cloud disk snapshots for some servers, and replication between database hosts. It states plainly that replication was for failover, not disaster recovery.[^post]

## The sequence, as reported

All times below are the postmortem's approximate UTC values.

- About 17:20: an engineer took a snapshot of the production database and loaded it into staging, ahead of load-testing work.
- About 19:00: database load rose, which the postmortem attributes to suspected spam plus a background job removing an account that had been flagged for abuse.
- About 23:00: the standby fell behind and replication failed because the primary had already removed log segments the standby still needed. WAL archiving was not in use, so the standby had to be rebuilt by hand.
- About 23:30: while trying to restore replication, a data directory was wiped on the primary instead of the standby. Roughly 300 GB had been removed before it was stopped, according to the postmortem.[^post]

The postmortem's own root-cause analysis treats the removal as a symptom of a manual, undocumented rebuild procedure, and not as an individual failing. Following that framing, this lesson names no individuals and omits the commands.[^post]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/complete-systems/case-gitlab-recovery-timeline.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/complete-systems/case-gitlab-recovery-timeline.svg" width="960" height="540" loading="lazy" alt="A to-scale UTC timeline from January 31 17:00 to about February 1 18:00. Marks: 17:20 snapshot, about 19:00 load spike, about 23:00 replication fails, about 23:30 data directory removed on the primary. A bar from 17:20 to 23:30 is the data-loss window, and a bar from about 23:30 to about 18:00 the next day is the roughly 18 hour outage. A note says the sources state the loss window's end in three different ways." />
  </a>
  <figcaption>Figure 1. The reported timeline. The loss window and outage are different intervals, and they end for different reasons.</figcaption>
</figure>

## Five recovery paths, five different gaps

The postmortem walks through why each path could not simply be used.[^post]

| Path | What the postmortem reports |
| --- | --- |
| Standby | Its data had been wiped as part of the rebuild, so it could not take over. It existed for failover, not disaster recovery. |
| Nightly logical dump | The job ran with PostgreSQL 9.2 tools against a 9.6 database, so it failed. The storage bucket was empty. |
| Failure notice | Cron failure emails were rejected by the receiving mail system because of a DMARC setting, so nobody saw the failures. |
| Cloud disk snapshots | Enabled for file servers but not for the database servers, on the assumption that other backups were sufficient. |
| Staging snapshot | Existed, but was built to seed staging, not for disaster recovery. One was about 24 hours old and a manual one about 6 hours old. |

The postmortem's 5 Whys adds that the backup procedure was not tested regularly because there was no ownership, so nobody was responsible for testing it.[^post]

Our reading is that these are separate properties, and a system needs each one. *Replication* keeps a second copy current, which is exactly why it replicates a destructive change. A *backup* is a separate, point-in-time copy that survives that change. *Alert delivery* tells a human when the backup stops. A *verified restore* shows that the copy can really be brought back, within a time someone has chosen. The postmortem shows what happens when each is assumed from another: a standby was treated as safety, a dump as a backup, and an email as monitoring.

See [Replication and the log](/system/learn/replication-and-the-log/) for why a replica is not a history, and [Failover and split-brain](/system/learn/failover-and-split-brain/) for what a standby is for. Practices for backup verification belong to a later section on backups and restore drills, which is planned and not yet linked.

## How much was lost, and for how long

The loss window is stated three different ways, and we do not merge them into one recovery point.

- The postmortem's introduction says changes between 17:20 and 00:00 UTC were lost.
- The same postmortem's "Data loss impact" section says 17:20 to 23:30.
- The initial report on February 1 said about six hours of data, from 17:20 to about 23:25.[^post][^initial]

The postmortem estimates about 5,000 projects, 5,000 comments and 700 users affected, with "at least" and "roughly" qualifiers in its two statements. Git repositories and wikis were stored separately and were not affected by the data loss, though they were unavailable during the outage. We do not use any of these windows as a recovery point objective, because the sources do not give one and because the loss was a result of what happened to be on hand, not a target.[^post]

GitLab chose to restore from the roughly six-hour-old manual snapshot over the 24-hour one. Copying data from staging to production took about 18 hours, because the staging disks were slow, network-attached, and throttled to around 60 Mbps, with no way to move to faster storage. The database came back without webhooks on February 1 at about 17:00. Webhooks were rebuilt from a separate snapshot-derived database and the final steps finished around 18:00. Database sequences were advanced by 100,000 so identifiers could not be reused.[^post] The initial report gave 18:14 for the site returning, so the sources differ slightly by a few minutes.[^initial]

## What the report observes and what we conclude

Reported: the data directory removal, the missing and failed backups, the slow copy, and the planned changes. The postmortem lists improvements including hourly snapshots, automated testing of backup restores, backup monitoring, an owner for data durability, and clearer host differentiation. It also says its main focus is disaster recovery and making the host obvious, not blocking commands.[^post]

Our analysis: the recovery time was set long before the incident, by where the only usable copy lived and how fast it could be read. A restore plan should state its time as well as its data loss, and that time should be measured on the actual path. Throttled disks in a staging environment were a fine choice for staging and a poor one for production recovery; the same setting changed role without anyone deciding it had. The case shows no universal rule on snapshot frequency or storage tier. Those depend on the loss and downtime a system can tolerate.

<details class="knowledge-check">
<summary>A team has a hot standby, a nightly dump, and failure alerts by email. Which question tells you most about whether data survives a mistaken deletion on the primary?</summary>

"When did we last restore the dump to a clean host, and how long did it take?" The standby would likely mirror the deletion, and an alert only helps if it is delivered and the dump is valid. Only a restore exercises the whole path, including the tool versions, storage, permissions and the time needed.

</details>

**Takeaway:** Copies, alerts and procedures are not backups until a restore has succeeded. Measure the restore time and the loss window separately, and have someone own both.

## References

Web sources retrieved October 24, 2026.

[^post]: GitLab, ["Postmortem of database outage of January 31,"](https://about.gitlab.com/blog/postmortem-of-database-outage-of-january-31/) published February 10, 2017. Sections read: introduction, "Database setup," "Timeline," "Broken recovery procedures" (including pg_dump, Azure disk snapshots, LVM snapshots), "Recovering GitLab.com," "Data loss impact," and the "Root cause analysis" 5 Whys, plus the improvements list. The report gives its loss window as 17:20 to 00:00 in the introduction and 17:20 to 23:30 under "Data loss impact."
[^initial]: GitLab, ["GitLab.com database incident,"](https://about.gitlab.com/blog/gitlab-dot-com-database-incident/) published February 1, 2017. Initial account: the loss described as about six hours from 17:20 to about 23:25 UTC and the 18:14 return of the site. Superseded by the February 10 postmortem where they differ.
