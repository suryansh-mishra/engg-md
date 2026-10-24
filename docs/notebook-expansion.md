# Notebook expansion

The existing 16-section, 155-lesson system-design curriculum remains Volume 01.
Its URLs, order, original diagrams, and review work are preserved.
`src/data/notebooks.ts` is the canonical manifest for the additional curricula.

## Organization

| Collection | Location | Scope |
| --- | --- | --- |
| Engg Reading, Volume 02 | `/system/reading/` | System-design companion only: seven papers, seven engineering cases, seven technical domains |
| Operating systems | `/os/` | 24 lessons: execution, memory, synchronization, I/O and production behavior |
| Networking | `/networking/` | 24 lessons: packet paths, kernel TCP, application protocols, production diagnosis and code |
| Deployments & Testing | `/deployments/` | 10 short lessons: test evidence, delivery, rollout topology, flags, experiments and rollback |
| Term Refreshers | `/terms/` | 28 short references, including the four existing protocol notes |

The reading companion is reached through System design, not presented as an
independent top-level subject. OS and Networking are full courses, not glossary
entries. Refreshers link to deeper material without becoming prerequisites in
the 155-lesson core.

## Gap and source review

The additional repositories are discovery and cross-checking resources, not
authoritative specifications. Initial inspection covered their directory/topic
maps and selected excerpts, not every file.

| Resource | Material inspected | Action |
| --- | --- | --- |
| [system-design-in-depth](https://github.com/innovatorved/system-design-in-depth) | README, license, curriculum and source-methodology excerpts | Much of the architecture/storage/coordination coverage already exists. Use the map to find omissions, not to import another overlapping course. |
| [SystemDesignNotes](https://github.com/Dodesimo/SystemDesignNotes) | Topic map, Networking Essentials, Dealing With Contention | Add deeper host/network coverage and concurrency code. Re-check simplifications against RFCs and PostgreSQL documentation. |
| [InterviewVault](https://github.com/cartmancodes/InterviewVault) | README, topic map, networking and Spark-on-Kubernetes excerpts | Add the missing analytics/lakehouse and resource-management connections; follow original engineering sources. |
| [SWE](https://github.com/Alfurquan/SWE) | Topic map, caching strategies and TCP/UDP notes | Caching strategies already have core lessons; add a refresher and links rather than duplicate the section. Validate transport and consistency claims independently. |

Specific claims must not be imported unchecked: synchronous write-through does
not alone make a cache transactionally fresh; TCP acknowledgments do not prove
application processing; UDP does not guarantee lower latency; an SSE event is
not necessarily one line; and a row lock does not normally block an ordinary
PostgreSQL MVCC read.

The first repository licenses written material under CC BY-NC-SA 4.0, separately
from its MIT-licensed code. The other three did not declare a repository license
in the inspected root metadata. Do not copy their prose or diagrams. Write
original explanations of mechanisms and cite the primary sources.

## Books and reference precision

- **OSTEP:** the supplied local PDF has 675 pages with mixed chapter versions:
  the contents says 0.90, while the inspected condition-variable chapter says
  0.91, copyright 2014. Its creation metadata is not its publication edition.
  Chapter text uses chapter-local pagination; table-of-contents numbers
  must not be treated as a universal printed-to-PDF offset. Locate chapters with
  PDF bookmarks and cite verified PDF positions. Use current Linux/POSIX
  documentation for platform behavior absent from this older version.
- **Computer Networks: A Systems Approach:** use the supplied
  [sixth-edition web book](https://book.systemsapproach.org/), with chapter,
  subsection and stable page links. Its linked seventh-edition preview is a
  different source. The project reports CC BY 4.0 and asks for attribution to
  Larry Peterson and Bruce Davie, *Computer Networks: A Systems Approach*,
  Elsevier, 2012. Our explanations and diagrams remain original.
- The seven papers and seven cases retain the user's original source links in
  the manifest. Read the actual paper/article before explaining its mechanism.
  A publication landing page or abstract is not evidence of a full-paper read.
  Distinguish historical claims from current product behavior.
- Link original articles and relevant figures/sections. Do not reproduce
  copyrighted paragraphs or source figures without verified permission.
  Source discovery, source reading, authored content and reviewed content are
  separate states.

## Writing and publication

All lesson and refresher prose is authored by **Claude Sonnet 5.5, high effort**.
Keep introductions short, retain technical terms, and explain mechanisms with
original neutral SVGs, failure traces and useful tables. Each full lesson needs
claim-level citations, one knowledge check and a concise takeaway.

OS code emphasizes synchronization and failure handling. Networking code
emphasizes framing, partial I/O, bounded buffers, deadlines and clean shutdown.
Use small original examples with explicit platform assumptions. Compile/run
portable examples locally; label Linux-only examples accurately rather than
claiming they ran on macOS. Never run destructive, privileged or production
experiments to illustrate a lesson.

Deployment topology, release control and product experimentation are different
axes: A/B testing is not a synonym for a canary deployment. Explain blue-green,
rolling updates, feature flags, previews and test types without conflating them.

Only authored lessons receive internal reader links. Planned reading items may
still link to their original external source. A visible authored count is not a
claim that technical review is finished. The existing visual design and semantic
theme variables stay unchanged.
