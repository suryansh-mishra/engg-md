---
title: "Incident response and learning"
subtitle: "Contain the damage, restore service, keep the evidence, and turn what happened into changes."
description: "Learn how incident roles, containment, recovery, and blameless postmortems work together, and how to make follow-up actions concrete without inventing causes."
readingTime: "7 min"
---

An incident is a period when the system is not doing what users need and the normal process is not enough to fix it. How well you handle it depends less on heroics than on things settled earlier: who decides, what changes are safe, where the evidence is, and what you do with the lessons afterwards. Google's incident guidance puts the priorities in one line: stop the bleeding, restore service, and preserve the evidence for root-causing.[^incidents]

## Roles keep a crowd from becoming a mess

During an outage, many people want to help, and uncoordinated help makes things worse. Google's incident-command model separates responsibilities:[^incidents]

- The **incident commander** holds the overall picture and delegates anything not assigned.
- **Operations** works on the system, and is the only group that should modify it during the incident, so changes are not made at cross purposes.
- **Communications** is the public face: periodic updates to responders and stakeholders, and keeping the incident document current.
- **Planning** handles longer-term items such as filing bugs, arranging handoffs, and tracking how the system has diverged from normal so it can be reverted.

A living incident document, editable by several people, records what is known, what was tried, and when.[^incidents] A small team may have one person in several roles, but the roles should still be named. Rehearse them; the first time you assign roles should not be during a real outage.

## Evidence, containment, recovery

These three overlap, and the order is a judgment call.

| Phase | Goal | Cautions |
|---|---|---|
| **Evidence** | Know what happened and when | Capture logs, metric graphs, traces, deploy and config history, and the state of failing instances before a restart, rotation, or log expiry removes them. See [logs, metrics, and traces](/system/learn/logs-metrics-and-traces/) |
| **Containment** | Limit the damage and stop it spreading | Prefer reversible, narrow actions: turn off a flag, shed load, remove an instance from rotation, revoke a credential. Know what each action does not undo; see [deployments, flags, and rollbacks](/system/learn/deployments-flags-and-rollbacks/) |
| **Recovery** | Return to normal service | Confirm with the signals users feel, such as errors and latency, not only that processes are up. Reconcile data and external effects separately; a restored service may still hold wrong data |

Containment and evidence can pull in opposite directions. Restarting a bad process may fix it and destroy the clue. A common compromise is to take a snapshot, heap dump, or log copy first when that is quick, and say explicitly in the incident document when you chose not to.

<figure class="lesson-figure" tabindex="0" aria-label="Incident lifecycle and roles">
  <a href="/images/lessons/operations/incident-lifecycle-roles.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/operations/incident-lifecycle-roles.svg" width="960" height="540" loading="lazy" alt="Five stages: detect, declare with roles, contain, recover, and learn. A bar says that throughout the team keeps a timeline, preserves evidence, and sends updates. Four role boxes: incident command, operations, communications, and planning." />
  </a>
  <figcaption>Figure 1. The stages are a loop of decisions, not a strict sequence; the roles stay the same.</figcaption>
</figure>

During recovery, remember ambiguity from earlier lessons. Requests that timed out may have taken effect, queues may hold messages from the bad period, and caches may hold stale or wrong values. See [timeouts and unknown outcomes](/system/learn/timeouts-and-unknown-outcomes/) and [replay and rebuild](/system/learn/replay-and-rebuild/). Configuration changes by operators are a leading cause of outages in the field, so the change history is usually the first place to look.[^ddia]

## Learning without blame

A **postmortem** is a written record of an incident: its impact, the actions taken, the causes, and the follow-up actions meant to prevent recurrence.[^postmortem] Google describes blameless postmortems as focusing on contributing causes without blaming any individual or team, assuming everyone acted with good intentions and the information they had.[^postmortem] DDIA likewise describes blameless postmortems, where people share full details without fear of punishment, and says to be suspicious of simplistic answers such as "he should have been more careful"; so-called human error is better treated as a symptom of a systemic problem.[^ddia]

Decide the triggers in advance. Common ones are user-visible downtime beyond a threshold, any data loss, intervention by the on-call engineer such as a rollback or traffic reroute, long resolution time, and a monitoring failure.[^postmortem] The write-up should be reviewed for whether key data was collected, the impact is complete, the cause goes deep enough, and the action plan is appropriate.[^postmortem]

Write only what the evidence supports. If you do not know why something happened, say so and list what would tell you. Do not fill gaps with plausible stories, and do not borrow another company's incident as if it were yours. For real examples, read published case studies such as [the GitLab database incident](/system/learn/case-gitlab-database-incident/) for how recovery paths that existed on paper failed in practice.

Actions are where learning becomes change:

| Weak action | Stronger action |
|---|---|
| "Be more careful with deploys" | Add a canary comparison gate and a one-command rollback that is tested |
| "Improve monitoring" | Alert on the symptom users saw, with a named owner and a date |
| "Restore backups more often" | Run a scheduled isolated restore drill and record measured recovery time; see [backups and restore drills](/system/learn/backups-and-restore-drills/) |

Track each action to completion, because a postmortem whose actions are never done becomes a ritual. Tie reliability targets and error budgets back to what you learned; see [SLOs and error budgets](/system/learn/slos-and-error-budgets/). Even in a design interview, operational concerns such as monitoring metrics and error logs and how to roll out a system are expected topics for the wrap-up.[^xu]

<details class="knowledge-check">
<summary>During an incident, several engineers each restart services and change settings they think will help. Which role principle is being broken, and what would you do?</summary>

Multiple people are modifying the system without coordination, which can mask the cause and make things worse. Have the incident commander assign operations to one group, who alone changes the system, while others investigate, communicate, and record what was done and when.

</details>

**Takeaway:** assign roles, contain with reversible actions, restore service while keeping evidence, and write blameless postmortems whose actions have owners and dates.

## References

[^incidents]: Betsy Beyer et al., Site Reliability Engineering, ch. 14, ["Managing Incidents"](https://sre.google/sre-book/managing-incidents/), read as fetched. Incident command roles; operations as the only group modifying the system; communications and planning duties; the living incident document; "stop the bleeding, restore service, and preserve the evidence for root-causing."
[^postmortem]: Betsy Beyer et al., Site Reliability Engineering, ch. 15, ["Postmortem Culture: Learning from Failure"](https://sre.google/sre-book/postmortem-culture/), read as fetched. Definition of a postmortem; blameless postmortems; common triggers; review criteria; sharing and following up. The action-quality table and evidence-versus-containment advice in this lesson are its own synthesis.
[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (O'Reilly, 2026), faults, human error, and blameless postmortems, printed pp. 43-48 (PDF pp. 67-72). Operator configuration changes as a leading cause of outages; human error as a symptom of systemic problems; blameless postmortems and suspicion of simplistic answers. DDIA PDF offset is printed plus 24.
[^xu]: Alex Xu, System Design Interview: An Insider's Guide, vol. 1, "Step 4 - Wrap up," PDF p. 49 (printed folio not verified, so PDF page only). Operational issues, including monitoring metrics and error logs and how to roll out the system, as wrap-up topics.
