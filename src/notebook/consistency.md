---
title: "Consistency"
description: "An overloaded word: what readers see across copies is different from the invariants a database enforces."
---

"Consistency" names several unrelated ideas, so say which one you mean. In replicated systems it describes what readers may observe across copies: a consistency model such as linearizability, read-your-writes, or eventual consistency states which histories of reads and writes are allowed.[^ddia] The "C" in ACID is different. It means a transaction leaves the data satisfying the application's invariants, such as balances never going negative or foreign keys matching; it is a property the application and constraints define, not a visibility guarantee of the database.[^ddia] Others use the word for cache freshness or for consensus agreement. Stronger visibility does not enforce an invariant, and a constraint does not make replicas agree on order. The common pitfall is hearing "the database is consistent" and assuming a reader will see the latest write; ask which writes, which readers, and under what failures. See [consistency models](/system/learn/consistency-models/) and [keys, constraints, and invariants](/system/learn/keys-constraints-and-invariants/).

[^ddia]: Martin Kleppmann and Chris Riccomini, Designing Data-Intensive Applications, 2nd ed. (2026), ch. 8, "Consistency," printed pp. 280-281 (PDF pp. 304-305): the term's several meanings and ACID consistency as application-specific invariants; ch. 10 treats linearizability and other replication guarantees.
