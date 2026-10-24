---
title: "Netflix: the seven-year cloud migration"
subtitle: "A three-day DVD outage turned a hosting decision into an architecture rewrite, and the article is precise about how much was actually moved."
description: "A guided reading of Netflix's 2016 article on completing its cloud migration: what failed in 2008, why it rejected a forklift move, what the rebuild changed, and which claims the article does not make."
readingTime: "9 min"
---

Cloud migration stories are usually retold as "they moved to the cloud and got reliable." Netflix's own account, "Completing the Netflix Cloud Migration," is more specific and more useful. It names a concrete failure, a diagnosis, a decision between two kinds of migration, and a deliberately narrow definition of "done." Read it for the decision, not for the slogan.

## What was published

The article was written by three Netflix vice presidents (Yury Izrailevsky, Stevan Vlaovic and Ruslan Meshenberg) and posted on Netflix's company site; the page metadata I retrieved dates it to February 2016. It is a retrospective written by the company that did the work. It reports outcomes without giving data or method, so treat its numbers as claims by the author.[^nf-id]

## The hardship: one failure that took shipping offline

The article says the journey began in August 2008, when Netflix "experienced a major database corruption" and for three days could not ship DVDs to members. Its diagnosis is the part worth underlining: the company concluded it had to move away from vertically scaled single points of failure, such as the relational databases in its datacenter, toward horizontally scalable distributed systems.[^nf-fail]

Notice what the article does not say. It does not say the corruption was caused by the datacenter or by any specific technology; it does not describe the root cause at all. The lesson it draws is about *shape*: a system whose correct operation depends on one large machine has a failure scope as big as the business. That connects directly to the failure-scope thinking in [backups and restore drills](/system/learn/backups-and-restore-drills/) and [monoliths and service boundaries](/system/learn/monoliths-and-service-boundaries/).

## The decision: forklift or rebuild

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-netflix-migration.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-netflix-migration.svg" width="960" height="540" loading="lazy" alt="A timeline with three dates (August 2008, before 2015, early January 2016) above a four-step trace: failure, diagnosis, choice between forklift and rebuild, and the reported bundle of changes. Two notes below list what the 2016 article reports and what it does not establish." />
  </a>
  <figcaption>The trace in the article, redrawn as an original diagram. The two notes at the bottom are this lesson's reading of the scope of the claims.</figcaption>
</figure>

The article asks why the migration took seven years and answers directly. The easiest way to move to the cloud, it says, is to forklift systems out of the datacenter unchanged, but then "all the problems and limitations of the data center" come along. Netflix chose a cloud-native approach instead: rebuilding virtually all of its technology and changing how the company operates.[^nf-decision]

The mechanisms the article lists are specific:

| From | To |
|---|---|
| A monolithic application | Hundreds of microservices |
| A normalized relational data model | A denormalized model on NoSQL databases |
| Budget approvals, centralized release coordination, multi-week hardware provisioning | Continuous delivery, teams deciding independently with self-service tools |

The article reports these as one bundle of changes. It does not claim, and it would be wrong to infer, that denormalizing data or splitting into services removes a shared-database single point of failure by itself: relational databases can be replicated and partitioned, NoSQL stores can still be single points of failure, and distributed services can propagate failures to each other. What narrows the failure scope is separate data ownership per service, redundancy, and graceful degradation when a dependency fails, and the article lists redundancy and degradation among its practices. The change also trades away joins and some consistency, which [choosing a data store](/system/learn/choose-a-data-store/) covers. The article states the direction of the change but does not describe how individual schemas were redesigned.[^nf-decision][^nf-avail]

## What "done" meant

The scope of the final claim is narrow and easy to inflate. The article says the majority of systems, including all customer-facing services, had moved before 2015. Billing infrastructure and "all aspects of our customer and employee data management" took longer, and in early January 2016 Netflix shut down the last remaining datacenter bits *used by its streaming service*.[^nf-scope]

It also states that video is delivered through Netflix Open Connect, its own global content delivery network, while the cloud provider runs business logic, distributed databases, analytics, recommendations, transcoding and other functions. So the sentence "Netflix moved everything to AWS in seven years" is wrong on two counts: the claim is about the streaming service's remaining datacenter use, and video delivery is explicitly outside the cloud provider.[^nf-oc] The article also does not cover the DVD business that suffered in 2008, so it says nothing about whether those systems moved.

## Worked decision trace

Take the article's own sequence and ask what would have happened under each choice.

1. **Failure.** A relational database in the datacenter is corrupted; shipping halts for three days.
2. **Diagnosis.** The article points at the *topology*: one vertically scaled system that everything depends on.
3. **Option A, forklift.** Move the same application and the same database to rented machines. Provisioning gets faster, but the single point of failure and the coordination overhead stay. The article rejects this because the limitations move with the systems.
4. **Option B, rebuild.** Adopt the article's bundle: services, denormalized NoSQL data, redundancy and graceful degradation, aiming to shrink the failure scope of any one dependency. None of those guarantees it alone; the design still has to give each service its own data and decide what happens when a dependency is down. The cost is years of work, new tooling and new skills, which the article admits.
5. **Validation.** The article credits redundancy, graceful degradation and regular production drills with the "Simian Army" for surviving failures without hurting members. It reports availability "nearing" a four-nines goal, and says there were "inevitable rough patches" early on.[^nf-avail]

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/engg-reading/case-netflix-forklift-vs-rebuild-trace.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/engg-reading/case-netflix-forklift-vs-rebuild-trace.svg" width="960" height="540" loading="lazy" alt="Two panels compare the forklift option, where a monolith and one relational database move unchanged to rented machines, with the rebuild option, where several services each own a data store and redundancy and degradation are designed in." />
  </a>
  <figcaption>The two options side by side: forklifting moves the failure scope along with the system, while rebuilding narrows it only if the pieces are actually designed.</figcaption>
</figure>

Option B follows from the diagnosis, which is the logic to copy: choose the migration strategy that removes the failure you actually had. The practices behind the drills are covered in [disaster recovery and failover drills](/system/learn/disaster-recovery-and-failover-drills/).

## Tradeoffs and what the source does not establish

- **Cost.** The article says cost was not the main reason for moving, though cost per streaming start ended up a fraction of the datacenter's, which it calls a welcome side benefit. It gives no figures or method.[^nf-cost]
- **Growth.** It credits cloud elasticity with letting Netflix add thousands of virtual servers and petabytes of storage within minutes, and says it "could not have racked the servers fast enough" in its own datacenters. This is an argument about growth rate, not about steady-state savings.[^nf-growth]
- **Not shown.** The article does not report downtime incidents, migration failures, rollback attempts, team sizes or intermediate designs. It cannot tell you whether a rebuild is right for a smaller company, or whether the availability gain came from the cloud, the microservices, the NoSQL stores or the drills. Those are four separate changes bundled into one story.

## Take it with you

- Name the failure you are escaping, then pick the migration that removes it. A forklift move can leave the original failure scope intact, and a rebuild only narrows it if data ownership, redundancy and degradation are designed in.
- Read "migrated" claims for scope: which services, which data, which delivery paths.
- Rewrites change organization and release process as well as code; the article counts those among the hard parts.

<details class="knowledge-check">
<summary>A colleague says, "Netflix moved everything to AWS in seven years because of a three-day outage." Which parts does the article not support?</summary>

Three parts are overstated. First, the seven years end with the shutdown of the last datacenter bits used by the *streaming service*, and the article notes that most systems, including all customer-facing services, moved before 2015. Second, "everything" is wrong: the article says video is delivered by Netflix's own Open Connect content delivery network, not by the cloud provider. Third, the outage was the starting point for the diagnosis, not the sole cause of the move; the article also credits growth and elasticity and says cost was not the main reason. The article ties the 2008 corruption to the decision to leave vertically scaled single points of failure, and does not give a root cause for the corruption.

</details>

## References

[^nf-id]: Yury Izrailevsky, Stevan Vlaovic and Ruslan Meshenberg, "Completing the Netflix Cloud Migration" (Netflix; page metadata dated 2016-02-12; the page has no section anchors), byline and whole article. Supports the authorship and date; the date comes from page metadata, not the article text. Retrieved and read in full 2026-10-23. https://about.netflix.com/en/news/completing-the-netflix-cloud-migration

[^nf-fail]: Same article, opening paragraph. Supports the August 2008 "major database corruption," three days without DVD shipments, and the diagnosis of "vertically scaled single points of failure" such as relational databases in the datacenter.

[^nf-decision]: Same article, paragraphs beginning "Given the obvious benefits of the cloud" and the one that follows. Supports the forklift-versus-cloud-native choice, the monolith-to-microservices and denormalized NoSQL changes, and the move from budget approvals and multi-week provisioning to continuous delivery and self-service tools.

[^nf-scope]: Same article, opening paragraph. Supports "majority of systems, including all customer-facing services" migrated before 2015, billing and customer and employee data management coming later, and the early January 2016 shutdown of the last datacenter bits used by the streaming service after seven years.

[^nf-oc]: Same article, paragraph beginning "We rely on the cloud for all of our scalable computing." Supports the list of workloads that run in the cloud and the statement that video is delivered through Netflix Open Connect.

[^nf-avail]: Same article, paragraph beginning "The cloud also allowed us to significantly increase our service availability." Supports "nearing our desired goal of four nines," the "inevitable rough patches," redundancy, graceful degradation and Simian Army drills.

[^nf-cost]: Same article, paragraph beginning "Cost reduction was not the main reason." Supports the cost side-benefit and the absence of figures.

[^nf-growth]: Same article, paragraph beginning "The Netflix product itself has continued to evolve." Supports the elasticity and "could not have racked the servers fast enough" claims.
