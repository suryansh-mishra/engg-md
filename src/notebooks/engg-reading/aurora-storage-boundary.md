---
title: "Amazon Aurora: redesigning the storage boundary"
subtitle: "The 2017 Aurora paper moves the redo log to the center of the design, so the database ships log records instead of pages and a six-copy storage tier does the recovery work."
description: "A guided reading of the SIGMOD 2017 Amazon Aurora paper: why mirrored MySQL amplifies writes, the 6-copy 4-of-6 write and 3-of-6 read quorum, log sequence points, recovery, and what the quorum argument does and does not protect."
readingTime: "12 min"
---

Where should a database stop and its storage begin? A traditional engine writes pages, a write-ahead log and sometimes a double-write buffer to local or network disks, and relies on the disks to be reliable. The 2017 Aurora paper argues that in a cloud with many availability zones, the network is the bottleneck, so the boundary should move: the database sends only redo log records and a distributed storage service builds pages and handles repair. This reading follows that argument and its quorum proof under their stated assumptions.

## What was published

The paper is Alexandre Verbitski and colleagues, "Amazon Aurora: Design Considerations for High Throughput Cloud-Native Relational Databases," SIGMOD 2017, pages 1041 to 1052. The manifest points to a Werner Vogels blog post dated 19 May 2017. That page is only a landing page with the abstract and a link to the PDF, and the PDF link and the ACM page returned a block (HTTP 403) to my retrieval. I read the same paper in full from Amazon Science's hosted copy, identified in the first reference. Page numbers below are PDF pages of that copy.[^au-id]

## The hardship: network amplification in a mirrored design

The authors start from a bottleneck shift. When storage is spread across nodes, the limiting resource is no longer disk I/O but the network between the database and the storage. A MySQL deployment mirrored across availability zones (AZs) sends many kinds of writes for one change: redo log, binary log, modified pages, a double-write copy to protect against torn pages, and metadata, with synchronous steps chained across replicas.[^au-amp] Their measurement for a 30-minute write-only SysBench run reports 780,000 transactions at 7.4 I/Os per transaction for mirrored MySQL against 27,378,000 at 0.95 for Aurora. These are the authors' own numbers on one benchmark and one 2017 instance type (r3.8xlarge); I report them as the paper's claim, not as a general speedup.[^au-t1]

## The architectural response

**Log is the database.** Aurora's writer sends redo records to a multi-tenant storage service. Storage nodes apply them in the background to materialize pages, and the engine does not write pages to storage on its own for normal operation. Only the first steps on a storage node, receiving the record and making it durable, are on the foreground path; the rest, including gossip with peer copies to fill gaps, is asynchronous.[^au-log] This links directly to [write-ahead logging and crash recovery](/system/learn/wal-and-crash-recovery/): the redo log was always the durable truth, and Aurora makes the storage service responsible for turning it into pages.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-aurora-boundary-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-aurora-boundary-trace.svg" width="960" height="540" loading="lazy" alt="Two write paths compared: a mirrored MySQL engine sends redo log, binary log, pages, double-write copy and metadata to mirrored storage, while Aurora sends only redo log records to a storage service that builds pages in the background. The paper's own benchmark figures are shown as the authors' claim." />
  </a>
  <figcaption>Where the engine-to-storage boundary moves: from shipping pages and logs to shipping redo records. The benchmark numbers are the authors' 2017 claim on one instance type.</figcaption>
</figure>

**Six copies, three zones.** The paper first rejects two-out-of-three replication because losing an AZ together with an ordinary node failure elsewhere would break quorum. It picks six copies of each data item, two in each of three AZs, a write quorum of four and a read quorum of three. It checks the standard conditions: reads and writes must overlap (3 + 4 > 6), and writes must be a majority (4 > 6/2). The stated design goal is to survive loss of an AZ plus one more node without losing read availability, and loss of any two nodes, including an AZ, without losing write availability.[^au-quorum] See [consensus and quorums](/system/learn/consensus-and-quorums/) for the underlying reasoning.

**Small segments for fast repair.** The volume is split into 10 GB segments, grouped six ways into protection groups. The paper says a 10 GB segment can be repaired in about ten seconds on a 10 Gbps link, which shrinks the window in which a second independent failure could coincide with an AZ failure.[^au-seg]

**Tracking durability with log points.** The writer assigns log sequence numbers (LSNs). Each storage segment tracks its own segment complete LSN (SCL): the greatest LSN below which it has received every record of its protection group, used when copies gossip to fill gaps. The *storage service* determines the volume complete LSN (VCL), the highest LSN for which it can guarantee availability of all prior records. That guarantee is volume-level and about availability of all prior records through the service's six-copy, quorum-based design; I read it as more than one node having received a prefix, which the paper does not spell out in those words. The database tags the last record of each mini-transaction as a consistency point (CPL), and the volume durable LSN (VDL) is the highest CPL at or below the VCL. In the normal path the database advances its VDL as it receives acknowledgements that establish the write quorum for each batch; on recovery it works with the storage service to establish each protection group's durable point and derives the VDL. In the paper's example, a log complete to 1007 with consistency points at 900, 1000 and 1100 is truncated at 1000: complete to 1007, durable only to 1000.[^au-vdl]

Two acknowledgements are easy to confuse. A storage node's acknowledgement of a log record, counted toward the four-of-six write quorum, is not the SQL transaction's COMMIT acknowledgement to the client. The paper completes commits asynchronously: a transaction's commit is acknowledged to the client only once the VDL is at or beyond its commit LSN. Records beyond the last safe CPL can be truncated at recovery, and since a commit is acknowledged only once the VDL has passed its commit LSN, truncating them does not retract a commit the application was told succeeded.[^au-vdl]

**Reads mostly avoid quorums.** Because the engine tracks which copies have which records, it normally reads a page from a single copy known to be complete up to the read point rather than doing a quorum read; quorum reads are used for recovery. The writer also throttles itself: it will not allocate LSNs more than a set limit (10 million in the paper) beyond the durable point.[^au-read] Up to 15 read replicas can attach to the same storage, and the paper reports replica lag typically 20 ms or less.[^au-replica]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-aurora-quorum.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-aurora-quorum.svg" width="960" height="540" loading="lazy" alt="One protection group with two segment copies in each of three zones. Zone B is lost and one node in Zone C has failed, leaving three copies: the read quorum is met and the write quorum is not. A second panel shows a log complete to 1007 but durable only to 1000, and a worked trace lists the four steps." />
  </a>
  <figcaption>An original diagram of the paper's quorum parameters and log-point example. The paper's Figure 4 shows its own storage-node steps; read it next to this one.</figcaption>
</figure>

## Worked failure and decision trace

Follow the diagram for one protection group of six copies, labelled S1 to S6.

1. **Healthy.** The writer sends a batch of redo records to all six copies. It treats the batch as durable once four acknowledge. Page reads typically go to one copy that is known to be complete.
2. **A zone is lost.** Four copies remain (say S1, S2, S5, S6). Four acknowledgements are still possible, so writes continue while repair re-creates the lost copies elsewhere.
3. **One more node fails before repair finishes.** Three copies remain. Take any single write that was acknowledged by four copies: the three survivors must include at least one of those four, because 3 + 4 > 6. That holds for *each* acknowledged write separately. It does not mean one surviving copy holds *every* acknowledged write; different survivors may hold different ones. Recovery reads a quorum and combines what they hold, and gossip fills gaps, to reconstruct a consistent prefix. But three is less than four, so no new write can be acknowledged until repair brings the group back to four copies. This intersection is only one ingredient: it is not a full proof of linearizability or of fencing a stale writer, which the paper handles with other mechanisms (a single writer, epoch-versioned truncation ranges) that this lesson does not examine.
4. **Recovery after a writer crash.** The restarted engine contacts a read quorum for each group, which the paper says suffices to discover any data that could have reached a write quorum, recalculates the VDL from the consistency points and tells storage to annul every record above it, up to a bound the database can prove exceeds any outstanding LSN. Anything above the VDL was never acknowledged as committed to a client. The paper reports recovery generally under 10 seconds at over 100,000 writes per second, because redo application is spread across normal operation rather than replayed at startup.[^au-recover]

The practical reading: the system's *read* guarantee survives a worse failure than its *write* guarantee does (reads tolerate losing three copies, an AZ plus one node; writes tolerate losing two, including an AZ), and that asymmetry is deliberate, since a read quorum lets the service rebuild a write quorum.[^au-quorum]

## Tradeoffs and what the paper does not establish

- **The quorum argument is about copies.** It assumes failures of storage copies, with an AZ as the correlated unit and nodes failing independently in the background. It says nothing about software bugs that corrupt every copy, or operator error.
- **Compute is not covered.** In the paper's architecture there is one writer instance, and the paper notes that its isolation-level support relies on that single-writer assumption. The writer's own failure is handled by crash recovery (above), not by the storage quorum; the paper does not claim the storage argument protects compute.[^au-single]
- **Not every read is a quorum read.** Quorum reads are for recovery; normal page reads use a single copy chosen by tracked completeness.[^au-read]
- **The benchmarks are the vendor's, from 2017.** Reported results (for example up to 5 times the throughput of MySQL 5.7 on r3.8xlarge instances, 67 times in one write-only table at 100 GB, and replica lag in milliseconds against up to 300 seconds in one MySQL configuration) are the authors' measurements with particular workloads and configurations. They are not independent benchmarks or current figures.[^au-bench]
- **Product history is separate.** The paper describes Aurora as a fork of MySQL/InnoDB 5.6; later engines, features and limits are outside it.[^au-single]

## Take it with you

- Moving the boundary can remove work: if a log is the source of truth, ship the log and let storage build pages.
- Derive quorum sizes from the failure you must survive, including correlated failures such as a whole zone, not just independent node loss.
- Distinguish *complete* from *durable*, and a storage acknowledgement from a client commit: a log can be complete past the last point the database considers consistent, and a commit is acknowledged only once the durable point passes it.
- Ask what a quorum guarantee covers. Here it covers storage copies (each acknowledged write intersects the survivors), not the single writer, writer fencing or every software fault.

Related: [replication and the log](/system/learn/replication-and-the-log/), [failover and split brain](/system/learn/failover-and-split-brain/), [replica lag and read guarantees](/system/learn/replica-lag-and-read-guarantees/) and [choosing a data store](/system/learn/choose-a-data-store/).

<details class="knowledge-check">
<summary>With six copies, a write quorum of four and a read quorum of three, an availability zone is lost and then one more node fails. What still works, and why does the quorum argument not make the database immune to failure?</summary>

Three copies remain. A read quorum of three can still be formed. For each write acknowledged by four copies, the three survivors must include at least one of its four holders (3 + 4 > 6), so recovery can union what the survivors hold, fill gaps and reconstruct a consistent prefix; no single survivor is guaranteed to hold every write. A write quorum of four cannot be formed, so new writes cannot be acknowledged until repair restores enough copies. The argument covers copy failures in the storage tier; the overlap alone is not a proof of linearizability or writer fencing. It does not cover the single writer instance failing, correlated software bugs or operator mistakes, and it does not mean every query performs a quorum read.

</details>

## References

[^au-id]: Alexandre Verbitski et al., "Amazon Aurora: Design Considerations for High Throughput Cloud-Native Relational Databases," Proceedings of the 2017 ACM SIGMOD International Conference on Management of Data, pp. 1041-1052, DOI 10.1145/3035918.3056101. The manifest's Werner Vogels blog post (19 May 2017) is an abstract and PDF link only; the PDF on allthingsdistributed.com and the ACM page returned HTTP 403, so the same paper was read in full from Amazon Science's hosted PDF. Retrieved and read in full 2026-10-23. https://cdn.amazon.science/dc/2b/4ef2b89649f9a393d37d3e042f4e/amazon-aurora-design-considerations-for-high-throughput-cloud-native-relational-databases.pdf (publication page: https://www.amazon.science/publications/amazon-aurora-design-considerations-for-high-throughput-cloud-native-relational-databases; blog: https://www.allthingsdistributed.com/2017/05/amazon-aurora-design-considerations.html)

[^au-amp]: Same paper, §3.1 "The Burden of Amplified Writes," PDF page 3. Supports the kinds of writes in mirrored MySQL and the chained synchronous steps. https://cdn.amazon.science/dc/2b/4ef2b89649f9a393d37d3e042f4e/amazon-aurora-design-considerations-for-high-throughput-cloud-native-relational-databases.pdf#page=3

[^au-t1]: Same paper, §3.2 and Table 1, PDF page 4. Supports 780,000 transactions at 7.4 I/Os per transaction against 27,378,000 at 0.95 in a 30-minute SysBench write-only test on r3.8xlarge. Vendor-reported, 2017. https://cdn.amazon.science/dc/2b/4ef2b89649f9a393d37d3e042f4e/amazon-aurora-design-considerations-for-high-throughput-cloud-native-relational-databases.pdf#page=4

[^au-log]: Same paper, §3.2 and §3.3, PDF page 4, and Figure 4, PDF page 5. Supports redo-only network traffic, background page materialization and the foreground versus background steps on a storage node.

[^au-quorum]: Same paper, §2.1 "Replication and Correlated Failures," PDF page 2. Supports rejecting 2-of-3, the 6-copy 3-AZ layout, Vw = 4 and Vr = 3, the two quorum rules, and the stated goals: writes remain available if two copies fail, including an AZ, and reads remain available if three copies fail, that is an AZ plus one more node. https://cdn.amazon.science/dc/2b/4ef2b89649f9a393d37d3e042f4e/amazon-aurora-design-considerations-for-high-throughput-cloud-native-relational-databases.pdf#page=2

[^au-seg]: Same paper, §2.2 "Segmented Storage," PDF pages 2-3. Supports 10 GB segments, protection groups of six segments and the roughly 10-second repair claim on a 10 Gbps link.

[^au-vdl]: Same paper, §4.1 "The Log Marches Forward," PDF page 5. Supports SCL per segment, VCL determined by the storage service, CPLs tagged by the database, VDL as the highest CPL at or below VCL, the 1007 versus 1000 example, the VDL advancing on write-quorum acknowledgements and commit acknowledgement only when the VDL reaches the commit LSN (§4.2.1-§4.2.2, PDF pages 5-6). The separation of storage acknowledgement from client commit acknowledgement is stated in these sections; the lesson's wording of its consequence for truncated records is its own inference.

[^au-read]: Same paper, §4.1 and §4.2, PDF page 5. Supports single-copy reads outside recovery, read points based on the durable LSN and the LSN allocation limit of 10 million. https://cdn.amazon.science/dc/2b/4ef2b89649f9a393d37d3e042f4e/amazon-aurora-design-considerations-for-high-throughput-cloud-native-relational-databases.pdf#page=5

[^au-replica]: Same paper, §4.2.4 (replicas), PDF page 6. Supports up to 15 read replicas on shared storage and typical lag of 20 ms or less.

[^au-recover]: Same paper, §4.3 "Recovery," PDF page 6. Supports contacting a read quorum per group (sufficient to discover any data that could have reached a write quorum), recomputing the VDL, truncation ranges versioned with epoch numbers, and recovery generally under 10 seconds at over 100,000 writes per second.

[^au-single]: Same paper, §5 "Putting It All Together," PDF page 7, and §8 "Related Work," PDF page 10. Supports the MySQL/InnoDB 5.6 fork, a single writer with read replicas, and the dependence of isolation levels on the single-writer assumption. This is the authors' 2017 description.

[^au-bench]: Same paper, §6.1 including Tables 2 and 4, PDF pages 7-8. Supports the reported throughput and replica-lag comparisons, run on r3.8xlarge instances against MySQL 5.6 and 5.7 with the authors' configurations. https://cdn.amazon.science/dc/2b/4ef2b89649f9a393d37d3e042f4e/amazon-aurora-design-considerations-for-high-throughput-cloud-native-relational-databases.pdf#page=8
