---
title: "Values, references and the heap"
subtitle: "Java passes copies, and for objects the copy is a reference, so two names can reach one object. Most aliasing bugs follow from that one fact."
description: "Trace what a method call copies, show that rebinding a parameter and mutating through it are different acts, expose an array-aliasing bug in a class that thought its state was private, and fix it with copies in and out."
readingTime: "10 min"
---

Every Java bug that begins "but I never changed that object" is a question about who else holds a reference to it. This lesson builds the picture you need: variables hold either a primitive value or a reference, a method call copies whatever the variable holds, and an object lives until nothing can reach it. With that picture you can predict what a call does before you run it, and you can see why a class that stores a caller's array has given away its own state.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/values-references-and-the-heap.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/values-references-and-the-heap.svg" width="960" height="540" loading="lazy" alt="Left panel: a caller variable and a callee parameter each holding a copy of the same arrow, both pointing at one array on the heap, with a second arrow showing rebinding pointing the parameter at a new array while the caller's arrow stays. Right panel: LeakyWindow's field and the caller's variable sharing one array, contrasted with SafeWindow holding its own copy." /></a>
  <figcaption>Figure 1. A call copies the arrow, not the object. Changing the copied arrow is invisible to the caller; changing the thing it points at is not.</figcaption>
</figure>

## Two kinds of values

A Java variable holds one of two kinds of value. A **primitive** variable, such as an `int`, holds the number itself. A **reference** variable holds a reference to an object, or the special value `null` meaning no object. The Java Language Specification defines it this way: the reference values, "often just references", are pointers to objects, and an object is a class instance or an array.[^jls-objects] Notice what this means for the word *variable*: `int[] a` is not an array. It is a variable that can refer to one.

Where do the objects live? The language specification's memory-model chapter says that all instance fields, static fields and array elements are stored in *heap memory*, which is the memory shared between threads.[^jls-heap] The usual teaching picture, a **stack** of method frames holding local variables and a **heap** of objects, is a good model for this course, and it is enough for what follows. The specification itself does not prescribe a layout, so use the picture to reason, not to predict addresses.

## A call copies what the variable holds

When a method is invoked, the specification says the effect is "to assign the argument values to corresponding freshly created parameter variables of the method".[^jls-frame] That is the entire rule, and it is called **pass by value**. For an `int` argument, the callee gets a copy of the number. For a reference argument, the callee gets a copy of the reference. Two consequences follow.

```java
public static int incrementCopy(int n) {
    n++;
    return n;
}

public static void rebind(int[] values) {
    values = new int[] {9, 9, 9};
    values[0] = 100; // touches the new array only
}

public static void mutateThroughReference(int[] values) {
    values[0] = 99;
}
```

If the caller holds `int n = 5` and calls `incrementCopy(n)`, the result is 6 and the caller's `n` is still 5, because the method incremented its own copy. If the caller holds `int[] mine = {1, 2, 3}` and calls `rebind(mine)`, `mine` still contains `{1, 2, 3}`: inside the method, `values = new int[]{9, 9, 9}` pointed the callee's copy of the arrow somewhere new, and the caller's arrow did not move. If the caller instead calls `mutateThroughReference(mine)`, `mine` becomes `{99, 2, 3}`, because both arrows pointed at the same array and the method followed its arrow and wrote to the shared object.

Put the two behaviours side by side and the apparent contradiction ("Java is pass by value" yet a method changed my array) disappears. The value that was copied is the reference. *Rebinding* changes the copy. *Mutating through it* changes the shared target.

## Identity: `==` asks whether it is the same object

For two reference operands, `==` is true only if both are `null` or both refer to the same object or array. The specification adds the example that two distinct `String` objects with the same characters compare false with `==`, and that `s.equals(t)` is how you compare contents.[^jls-eq] So in the test, `int[] a = {1}; int[] b = {1};` gives `a == b` false and `a == a` true. [Identity, equality and hashCode](/java-lld/identity-equality-and-hashcode/) builds a complete treatment of this; for now remember that `==` on references means identity.

## Aliasing: when a class stores your array

An **alias** is a second name for the same object. Here is a class that looks tidy and is not:

```java
public final class LeakyWindow {
    private final int[] slots;

    public LeakyWindow(int[] slots) {
        this.slots = slots;
    }

    public int slot(int index) {
        return slots[index];
    }
}
```

The field is `private` and `final`, and the class has no method that changes it. But `final` means the *variable* `slots` can never point at a different array; it says nothing about the array's elements. The constructor stored the caller's reference, so the caller and the window now alias one array.

1. The caller writes `int[] callerArray = {10, 20};`.
2. It builds `new LeakyWindow(callerArray)`. The window's field now holds a copy of the same arrow.
3. Later the caller writes `callerArray[0] = -1;`, perfectly legitimately, since it owns that array.
4. `window.slot(0)` now returns `-1`. The window's "private" state changed without any call into the window.

The test `aliasingBugCallerEditChangesTheLeakyWindow` asserts exactly this, so the bug is demonstrated, not just claimed. Nothing in the window's code looks wrong, which is what makes this kind of bug expensive: the evidence is in the caller, possibly far away and much later. For the symmetric case, a getter that returns the internal array, the caller can write to the window's state directly.

## The fix: copy in, copy out

```java
public final class SafeWindow {
    private final int[] slots;

    public SafeWindow(int[] slots) {
        this.slots = slots.clone();
    }

    public int slot(int index) { return slots[index]; }

    public int[] slots() { return slots.clone(); }
}
```

An array's `clone` method creates a new array with the same element values; for a multidimensional array the specification points out the copy is shallow, creating only a single new array and sharing the subarrays.[^jls-clone] Because elements here are `int`, one level is enough. The constructor copies the incoming array, so later edits by the caller touch only the caller's array. The accessor `slots()` returns a fresh copy each time, so a caller who edits what it received is editing a throwaway. The test checks all three directions: the caller edits its array, the caller edits the array it got back from `slots()`, and `assertNotSame` confirms that two calls to `slots()` return different arrays. [Encapsulation, immutability and defensive copies](/java-lld/encapsulation-immutability-and-defensive-copies/) generalises this to collections and nested mutable objects, and shows when copying is the wrong tool.

## What happens to objects nobody can reach

You do not free objects in Java. The specification describes a reachable object as one that "can be accessed in any potential continuing computation from any live thread"; storage of an unreachable object may be reclaimed by the garbage collector.[^jls-gc] Two practical points follow. First, if a long-lived collection holds a reference to something you consider finished, the object stays reachable and its memory is not reclaimed; a cache with no eviction is the classic leak. Second, you cannot rely on *when* collection happens, so never use it to release a file or a lock; that is the job of explicit close methods, covered in [exceptions and try-with-resources](/java-lld/exceptions-and-try-with-resources/).

## Edge cases to check in your own code

- **`null` references.** A copied `null` is still `null`; a method that receives `null` can do nothing but compare it or fail. Constructors should reject it early.
- **Strings and boxed numbers** look like values but are objects; their `==` behaviour is a trap covered in [primitives, strings, boxing and overflow](/java-lld/primitives-strings-boxing-and-overflow/).
- **Arrays of objects.** Cloning the array copies references, not the objects, so the elements are still shared.
- **Parameters that shadow fields.** `this.slots = slots` assigns the parameter's value to the field; reading it carelessly as "copying the array" is the root of the bug above.

## Trade-offs

| Option | Gain | Cost | Use when |
| --- | --- | --- | --- |
| Store the caller's array | No copy cost | Hidden aliasing | Almost never, unless ownership is documented as transferred |
| Copy in and copy out | State is truly private | An allocation per call | Small arrays and values at API boundaries |
| Expose a read-only view | No copy of the data | The view reflects later changes by the owner | A large structure that readers only inspect |
| Document "do not modify" | Zero code | Nothing enforces it | Internal code with a single author |

## Exercise: predict, then run

Before reading the answer, write what each line prints or whether it compiles.

```java
int[] a = {1, 2, 3};
int[] b = a;
b[0] = 7;
int[] c = a.clone();
c[1] = 8;
System.out.println(a[0] + " " + a[1] + " " + (a == b) + " " + (a == c));
```

Then write a class `Roster` that stores an `int[]` of seat numbers, with a constructor and a `seats()` accessor, such that neither the constructor argument nor the accessor result can change `Roster`'s state.

Acceptance criteria: you can explain each printed value by naming which arrow was copied or which object was written; your `Roster` has a test that edits the array after construction and a test that edits the array returned by `seats()`, and both tests pass.

<details class="knowledge-check">
<summary>Check your answer</summary>

It prints `7 2 true false`. The assignment `b = a` copies the arrow, so `b[0] = 7` writes to the shared array and `a[0]` is 7. `a.clone()` makes a separate array, so `c[1] = 8` leaves `a[1]` at 2. `a == b` is true because both refer to the same array; `a == c` is false because `c` refers to a different one.

For `Roster`: copy with `clone()` in the constructor and return `seats.clone()` from `seats()`, exactly as `SafeWindow` does. Test one: build from an array, set its first element to a new value, and assert `Roster`'s first seat is unchanged. Test two: call `seats()`, change the result, call `seats()` again and assert it still holds the original values. If your second test passes but the first fails, you copied on the way out and forgot to copy on the way in.

</details>

**Takeaway:** A call copies what the variable holds, and for objects that is a reference, so rebinding a parameter is invisible to the caller while mutating through it is not. A class that keeps the caller's array has handed out its state; copy on the way in and out, or do not share the array at all.

Evidence: [ArgumentPassing.java](/examples/java-lld/src/main/java/lld/m02/valuesreferencesandtheheap/ArgumentPassing.java), [LeakyWindow.java](/examples/java-lld/src/main/java/lld/m02/valuesreferencesandtheheap/LeakyWindow.java), [SafeWindow.java](/examples/java-lld/src/main/java/lld/m02/valuesreferencesandtheheap/SafeWindow.java), [ValuesReferencesAndTheHeapTest.java](/examples/java-lld/src/test/java/lld/m02/valuesreferencesandtheheap/ValuesReferencesAndTheHeapTest.java). Run `mvn -Dtest='lld.m02.valuesreferencesandtheheap.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13.0.2 with JUnit 6.1.3: 6 tests, 0 failures. The exercise snippet's output was derived from the rules above and not executed. Related: [first tests with JUnit](/java-lld/first-tests-with-junit/), next lesson [classes, construction and initialization order](/java-lld/classes-construction-and-initialization-order/).

## References

[^jls-objects]: Oracle, [The Java Language Specification, Java SE 21 Edition](https://docs.oracle.com/javase/specs/jls/se21/html/jls-4.html), §4.3.1 Objects, as retrieved: "An object is a class instance or an array. The reference values (often just references) are pointers to these objects, and a special null reference, which refers to no object."
[^jls-heap]: Oracle, JLS SE 21, [§17.4.1 Shared Variables](https://docs.oracle.com/javase/specs/jls/se21/html/jls-17.html): "All instance fields, static fields, and array elements are stored in heap memory."
[^jls-frame]: Oracle, JLS SE 21, [§15.12.4.5 Create Frame, Synchronize, Transfer Control](https://docs.oracle.com/javase/specs/jls/se21/html/jls-15.html): "The effect of this is to assign the argument values to corresponding freshly created parameter variables of the method."
[^jls-eq]: Oracle, JLS SE 21, §15.21.3 Reference Equality Operators `==` and `!=`: true if both operands are null or both refer to the same object or array; distinct `String` objects with the same characters compare false, and contents are compared with `s.equals(t)`, as retrieved.
[^jls-clone]: Oracle, JLS SE 21, [§10.7 Array Members](https://docs.oracle.com/javase/specs/jls/se21/html/jls-10.html): the `clone` method of an array type; "A clone of a multidimensional array is shallow, which is to say that it creates only a single new array. Subarrays are shared."
[^jls-gc]: Oracle, JLS SE 21, [§12.6 Finalization of Class Instances](https://docs.oracle.com/javase/specs/jls/se21/html/jls-12.html), §12.6.1: a reachable object is "any object that can be accessed in any potential continuing computation from any live thread", as retrieved.
