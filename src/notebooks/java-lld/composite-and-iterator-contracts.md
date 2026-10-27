---
title: "Composite and iterator contracts"
subtitle: "Treat a tree of leaves and containers through one interface, then write down who owns a node, what a cycle does, what mutation during traversal means and what a leaf must refuse."
description: "Build a folder tree as a composite with single-parent ownership, cycle and depth guards, and two fail-fast iterators, and see what the shared-child, cyclic and transparent-interface versions do wrong."
readingTime: "14 min"
---

A **Composite** lets code treat a single thing and a group of things the same way. A file has a size; a folder has a size that is the sum of everything inside it; a caller asks either for `size()` and does not care which it holds. Refactoring.Guru's framing is that you work with products and boxes through a common interface, and the objects pass a request down the tree themselves.[^comp] An **Iterator** is the companion for traversal: it lets a client walk the elements without knowing how they are stored, and it keeps its own position, so several iterators can walk the same collection independently.[^iter] Both patterns are easy to sketch and easy to get subtly wrong, because both hide a contract: the composite about who owns a node and what shapes of tree are legal, the iterator about what happens when the tree changes under it. This lesson writes those contracts down and tests each one.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/composite-and-iterator-contracts.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/composite-and-iterator-contracts.svg" width="960" height="540" loading="lazy" alt="A folder tree with a root, a src folder holding two files, a docs folder and a LICENSE file, with depth-first and breadth-first visit orders numbered beside it, a rejected cycle edge and a rejected second parent, and a note that the iterator fails fast when the tree changes." /></a>
  <figcaption>Figure 1. One tree, two traversal orders, and three edits the composite refuses: a second parent, a cycle and an over-deep subtree.</figcaption>
</figure>

## The composite and its ownership rules

`Entry` is the component. It has a name, a size and at most one parent. `FileEntry` is the leaf. `Folder` is the container, and everything interesting about it is in `add`:

```java
public Folder add(Entry child) {
    Objects.requireNonNull(child, "child");
    if (child == this || root() == child) {
        throw new IllegalArgumentException("adding " + child.name() + " would create a cycle");
    }
    if (child.parent != null) {
        throw new IllegalStateException(child.path() + " already has a parent; remove it first");
    }
    if (children.containsKey(child.name())) {
        throw new IllegalArgumentException("duplicate name in " + path() + ": " + child.name());
    }
    if (depth() + 1 + child.height() > MAX_DEPTH) {
        throw new IllegalArgumentException("tree would be deeper than " + MAX_DEPTH);
    }
    children.put(child.name(), child);
    child.parent = this;
    touch();
    return this;
}
```

Each check closes a failure that a plain `List<Entry>` field would allow. A **second parent** would make one node a child of two folders, so its size would be counted under both and `path()` would have two answers. **Cycles** follow the same logic: if a folder's root is the entry being added, then adding it would make an ancestor a descendant of itself. Because an entry with no parent is the root of its own tree, comparing the target folder's root with the new child catches self-addition and ancestor-addition in one test. **Duplicate sibling names** would make `find("src/a.java")` ambiguous. The **depth limit** of 32 keeps the recursive `size()` bounded; it counts the whole subtree being attached (`child.height()`), not just the child, so attaching a deep branch to a deep spot fails at the `add`, not later at `size()`.

Ownership is single and explicit. `remove(name)` clears the parent and returns the entry, after which it may be added elsewhere. This is composition in the UML sense used in [UML class diagrams and relationships](/java-lld/uml-class-diagrams-and-relationships/): the folder owns its children's place in the tree, and that rule is enforced in code, not only drawn.

### The leaf contract

Where does `add` live? Refactoring.Guru names the trade-off: declaring child-management operations on the component interface lets clients treat everything uniformly, but violates Interface Segregation because the methods are empty or refusing in the leaf.[^comp] The demo `TransparentNode` takes the transparent option, and `Leaf.add` has to throw:

```java
public void add(TransparentNode child) {
    throw new UnsupportedOperationException("a leaf has no children");
}
```

The mistake of adding a child to a leaf then compiles and fails only when executed, as `transparentCompositeFailsOnlyAtRunTime` shows. In the lesson's code, `add` and `remove` exist only on `Folder`, so adding to a `FileEntry` does not compile. The price is that code which wants to add must hold a `Folder` and know it, which is a legitimate thing for it to know. Neither choice is free; this one moves the error from run time to compile time and gives up some uniformity.

### Failure trace: shared child and cycle

The anti-example `NaiveGroup` stores children in a list and checks nothing. Trace two things it permits:

1. A `shared` group of size 5 is added to both `a` and `b` (each of size 1), and `root` holds `a` and `b`. The total is `1 + 5 + 1 + 5 = 12`, not 7, because the same node is reachable on two paths.
2. Two groups `x` and `y` are added to each other. Any traversal that follows children never reaches an end; the demo caps visits at 1000 and reports exactly 1000, which is the cap and not a real answer.
3. In the real `Folder`, step 1's second `add` throws `IllegalStateException` and step 2's first `add` throws `IllegalArgumentException`. The tests `anEntryHasOneParentSoSizesAreNotCountedTwice` and `cyclesAreRefused` assert both and that the tree is unchanged after the refusal.

## Iterators: traversal with a contract

`Folder` implements `Iterable<Entry>`, so a caller writes a for-each loop. Java's enhanced `for` statement is defined over `Iterable`, whose `iterator()` returns an `Iterator`.[^iterable] The default order is depth first, parents before children, in insertion order; `breadthFirst()` returns a second `Iterable` that walks level by level. Both use an explicit `ArrayDeque` instead of recursion, so the traversal itself cannot overflow the stack however deep the tree is, although `size()` still recurses and relies on the depth limit.

The contracts follow the JDK's own iterator rules. `next()` past the end throws `NoSuchElementException`, and `remove()` is not supported, which is the default behaviour of `Iterator.remove`.[^iterator] Both are asserted in `iteratorEndsCleanlyAndDoesNotSupportRemove`. Mutation is the hard one. Each `Folder` carries a `modCount`, and a structural change bumps it on the folder *and every ancestor*:

```java
private void touch() {
    for (Folder f = this; f != null; f = f.parent) {
        f.modCount++;
    }
}
```

An iterator over the root remembers the count at its creation and checks it on every `next()`, throwing `ConcurrentModificationException` if the tree changed. Walking up the parent chain is what makes a change in a nested folder visible to an iterator started higher up; `iteratorFailsFastWhenTheTreeChangesEvenInANestedFolder` adds a file to `docs` and expects the root iterator to refuse. This is the fail-fast behaviour the JDK describes for collection iterators, and like the JDK's it is a best-effort bug detector: the documentation says it cannot be guaranteed in the presence of unsynchronised concurrent modification and should be used only to detect bugs.[^cme] The tree is explicitly not thread-safe. If you need concurrent readers, take a snapshot while holding a lock, which `children()` does at a single level by returning `List.copyOf`, so the list a caller holds cannot change when the folder does.

Independence is tested too. `iteratorsOverTheSameTreeAreIndependent` advances one iterator twice, then another once, and each reports its own position, matching the source's point that each iterator object carries its own iteration state.[^iter]

## Trade-offs and when not to use them

| Choice | Gain | Cost |
| --- | --- | --- |
| Composite with safe interface | Compile-time protection from adding to a leaf | Callers must distinguish folders from files to add |
| Composite with transparent interface | Uniform treatment | Runtime failures in leaves; a wide interface |
| Single-parent ownership | No double counting, one path per node | Moving an entry is remove then add |
| Explicit-stack iterator | No stack growth from traversal | More code than a recursive walk |
| Fail-fast iterator | Surfaces bugs where the tree was edited mid-walk | Not a thread-safety guarantee; detects only structural change |
| Snapshot iterator | Safe under change | Copy cost and stale data |

- **When the structure is not really a tree.** A graph with shared nodes, such as a dependency graph, is not a composite. Forcing it into one means either duplicating shared nodes or dropping the single-parent rule and detecting cycles on every traversal.
- **When leaves and containers differ a lot.** Refactoring.Guru warns that it can be difficult to provide a common interface for classes whose functionality differs too much, and that you may overgeneralise the component interface and make it harder to understand.[^comp] If `Entry` grows `permissions()` that only means something for files, stop and split.
- **When a list will do.** The source says applying Iterator can be overkill when the app only works with simple collections, and it may be less efficient than going through the elements of a specialised collection directly.[^iter] For one flat `List`, a for-each loop is already the iterator.
- **When the tree is large and long-lived.** Computing `size()` on every call is linear in the subtree. Caching it needs invalidation up the parent chain, exactly like `modCount`, and is a separate design.
- **When another object mutates the tree during the walk.** Decide whether to forbid it (fail fast, as here), snapshot it, or use a concurrent structure. Do not leave it unspecified.
- **When you only need an operation over the tree.** A new operation across many node types is the Visitor's job, covered in [command, visitor and the pattern budget](/java-lld/command-visitor-and-the-pattern-budget/); Refactoring.Guru lists Iterator and Visitor as natural partners for composite trees.[^comp]

## Exercise

1. Add `Folder.move(String name, Folder target)` that removes and adds atomically from the caller's point of view: if the target rejects the entry, the entry must be back in its original folder in its original position. Write the test for the failing case.
2. Add a `FileEntry`-only iterator, `files()`, that yields leaves in depth-first order. Decide whether it should be a method on `Folder` or a `Stream` pipeline over `iterator()`.
3. Make `size()` cached and correctly invalidated. State what must be invalidated when a file's size cannot change but a folder is added, and write a test that fails without invalidation.
4. Show that an iterator created before `remove("docs")` is refused afterwards even if the iterator has not yet reached `docs`.

**Acceptance criteria:** `Entry`, `FileEntry` and the demo classes keep their current contracts; every refusal leaves the tree unchanged; the traversal stays iterative; and no test depends on timing.

<details class="knowledge-check">
<summary>What contracts must a composite and its iterator state, and why are a second parent, a cycle and a leaf's add dangerous?</summary>

A composite must state ownership (one parent per node, with an explicit way to move it), what tree shapes are legal (no cycles, a depth bound, unique sibling names) and what a leaf offers. A second parent counts a node twice; a cycle makes traversal and recursion unbounded; and a transparent `add` on a leaf turns a mistake into a run-time `UnsupportedOperationException`. An iterator must state its order, what it does at the end, whether it supports removal, and what happens when the structure changes: here it fails fast with `ConcurrentModificationException`, as a best-effort check, not a thread-safety guarantee.

For the exercise: `move` must remember the original position and restore it when the target throws, because `remove` then `add` can fail half way; a `files()` iterator can be a method returning an `Iterable` that filters the depth-first traversal; a cached size must be invalidated on the folder and every ancestor, the same walk as `modCount`; and an iterator started before `remove("docs")` sees a changed `modCount` on its next call and throws.

</details>

**Takeaway:** a composite is a set of ownership and shape rules enforced at `add`, and an iterator is a promise about order, ending and change; enforce them in code, test every refusal, and use neither pattern when the data is a flat list or a graph.

Evidence: [Entry.java](/examples/java-lld/src/main/java/lld/m05/compositeanditeratorcontracts/Entry.java), [Folder.java](/examples/java-lld/src/main/java/lld/m05/compositeanditeratorcontracts/Folder.java), [FileEntry.java](/examples/java-lld/src/main/java/lld/m05/compositeanditeratorcontracts/FileEntry.java), [TransparentNode.java](/examples/java-lld/src/main/java/lld/m05/compositeanditeratorcontracts/demo/TransparentNode.java), [NaiveGroup.java](/examples/java-lld/src/main/java/lld/m05/compositeanditeratorcontracts/demo/NaiveGroup.java). Run `mvn -Dtest='lld.m05.compositeanditeratorcontracts.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 16 tests, 0 failures. Related: previous lesson [bridge and independent variation](/java-lld/bridge-and-independent-variation/), next lesson [proxy and controlled access](/java-lld/proxy-and-controlled-access/), and [aggregates and ownership](/java-lld/aggregates-and-ownership/).

## References

[^comp]: Refactoring.Guru, [Composite](https://refactoring.guru/design-patterns/composite): the common interface for leaves and containers, the recursive behaviour, the note on declaring child operations in the component interface and Interface Segregation, the con on overgeneralised interfaces and the relations with Iterator, Visitor and Decorator. Secondary source; the sections named here were read.
[^iter]: Refactoring.Guru, [Iterator](https://refactoring.guru/design-patterns/iterator): intent, per-iterator traversal state, applicability, the parallel-iteration pro and the overkill and efficiency cons. Secondary source; the sections named here were read.
[^iterable]: Oracle, [Iterable (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/Iterable.html): the interface description linking `iterator()` to the enhanced for statement. Primary source.
[^iterator]: Oracle, [Iterator (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Iterator.html): `next()` throwing `NoSuchElementException` and the default `remove()` throwing `UnsupportedOperationException`. Primary source.
[^cme]: Oracle, [ConcurrentModificationException (Java SE 21 API)](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/ConcurrentModificationException.html): fail-fast iterators and the statement that fail-fast behaviour cannot be guaranteed. Primary source.
