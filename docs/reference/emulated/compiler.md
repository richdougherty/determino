# The compiler

HotSpot's C2 compiler moves, joins and drops a method's loads and stores; the machine does this only when a script asks
it to compile a method. What the quick compiler C1 does is [apart](#the-quick-compiler-c1), and so are
[HotSpot's intrinsics](#hotspots-intrinsics), which are on unless a script switches them off.

## How it works

- No step compiles by itself; nothing counts calls to find out what is hot.
- One compile is one step. It takes a method's instructions, makes a graph of values and states of memory, rewrites it,
  and writes the result as instructions of the same kind. So stepping and looking at a thread work on compiled code as
  on any.
- Compiled code loads and stores through the machine's [memory model](memory.md), so its reorderings add to the
  processor's. This holds on any processor.
- The rules follow C2's behaviour as read in its sources and seen in compiled code.

## Choices

Everywhere C2 could do one thing or another there is a choice. A compile has a number that says how all are taken. The
same number gives the same code. 0 is mostly what C2 does by itself.

In Python:

- `machine.compile("Main.run")` compiles a method; calls from then on run that code. As on a real JVM, what the method
  has never come to is left to the interpreter, so let it run once before.
- `machine.compile(method, number)` or `machine.compile(method, branch=1)` picks the choices. `determino.CHOICES` names
  the kinds: `loop`, `poll`, `branch`, `call`, `load`, `store`, `leaves`, `lock`, `object`, `index`, `place`, `next`.
  A value is a way counted from 0, or a function of the text of what a choice is about.
- The result has `number` and `choices`.
- `machine.compiles(method, "load", "store")` gives the numbers of all different code that comes of letting those kinds
  vary. It is an error if there are more than `most`.
- `machine.code(method)` shows the method's instructions and those of each compile, for a person.
- `thread.compile_loop()` lets a thread go on alone until its loop begins again, compiles there and moves the thread
  over to the compiled code.
- `machine.discard(method)` throws the code away.

## Steps

| Step | What it does |
|---|---|
| `compile 0/0/METHOD/ENTRY/NUMBER` | machine, process, method number (shown by `code`), entry (0, or where a loop begins), choices. With entry 0, later calls take this code |
| `over 0/0/THREAD` | a thread in the interpreter at the head of a loop compiled for that entry goes into the code (on-stack replacement); `world.can()` lists it when possible |
| `discard 0/0/METHOD` | throws the code away; threads in it go back to the interpreter at their next poll (a loop's end) or when a call they are in returns |

## Leaving compiled code

A check in compiled code that fails (null, index, division by zero, cast, a branch that was thought never taken) leaves
for the interpreter at that instruction, with the locals and locks that it needs there. If the check is sure to throw
and nothing in the method catches that, it needs no locals, and so holds no load. A check for null goes if the program
has asked already. So does an exception that comes out of a call.

## What it does

- A load gets the value of the thread's own store, or of an equal load before it. Where paths meet and only one of them
  has the value, the load is made on the others. Equal loads on two paths become one, ahead of the branch.
- A store is left out if it is written over before anything could read it, or if it changes nothing. Stores to the same
  field of other objects between the two don't hinder that.
- A load right after a locked region can be made before the unlock.
- Loads and stores of different fields swap when nothing with an ordering, no lock and no call is between them.
- Loads or stores move past branches, into the way out where only that needs them, and out of loops. So a loop that
  waits for a plain field may go on for ever, and a store can wait until its loop has ended.
- A plain load can go behind a volatile load by bytecode that comes after it; not behind one by a `VarHandle`.
- `fullFence` and the other fences of `VarHandle` are one barrier each, which holds every field.
- On x86 and 32-bit ARM the barrier behind a volatile store goes if another full barrier follows with only plain
  accesses and no branch between: a full fence, a volatile store or an entered monitor. So a plain load between the two
  can come before the first store. Up to JDK 26 a full fence goes the same way, against what Java promises: the
  [quirk](quirks.md) `c2-first-fence`.
- A volatile load whose value nobody uses goes, and only its barrier stays. On 64-bit ARM that is weaker than Java
  promises: the quirk `c2-unused-volatile-load`.
- `getAndAdd` and its kin of `AtomicInteger`, `AtomicLong` and `Unsafe` are taken in as one atomic addition. If nobody
  uses what it gives, C2 of JDK 25 takes a form that doesn't acquire on 64-bit ARM with atomic instructions, against what
  Java promises: the quirk `c2-unused-add`.
- Loops are as they are, or have the test behind, the first turn apart, two or four turns in a row, or groups of two or
  four turns with one test (then only the group's last store to a field is made). Counted loops may have no poll.
- A lock that the thread holds already is left out. Two regions one after the other on the same object become one.
- In an object that never leaves its method, locks, volatile fields and the constructor's fence order nothing.
- Methods without calls of their own that make no objects are inlined. Virtual ones are inlined if only one method can
  be meant, with a check.

## How it was checked

- One thread: 21 small methods give what the interpreter gives, exceptions included: on `plain` with 60 sets of choices
  (a run of 3,000 found no difference), and on `arm`, `arm-mixed` and `views` with 3 each.
- Code thrown away at many points of a run, and entered by `over` at many turns: same output.
- Two threads: for most of the rewrites above a small program is compiled in all the ways that the choices in question
  give, run in all orders of the two threads' loads and stores on `plain` memory, and its set of results compared with
  the expected one.

## Not modelled, or simpler

Our model cannot reproduce some things that real C2 may do:

- loads and stores of array elements that vector instructions make together, over turns of a loop;
- an object that stays in its method but is kept in another such object, or joined with another value, or locked during
  a call: it counts as one that leaves;
- inlining of methods that have calls left in them or make objects: here each stays a call;
- compiled exception handlers: here the interpreter goes on;
- counted loops other than an `int` going up or down by a constant to a fixed limit: here they keep their polls and
  their turns do not come in groups;
- inlining of the other intrinsic methods (compare-and-swap, accesses by `VarHandle` or `Unsafe`): each is a call, which nothing moves past.

- Neighbouring small stores are not made into one wide one. That gives nothing new to see (they would be seen together
  instead of one by one).
- A method can have more choices than one number holds: those at the end of the list are then always taken the usual
  way.

## The quick compiler, C1

A real JVM runs C1's code first, until C2's takes its place. `machine.compile_quickly("Main.run")` compiles a method like
that (the step `quick m/p/method/at`).

- C1 keeps loads and stores in their order. It has no choices, so no number.
- But where a method goes straight on, a load of an object's plain field gets what the method itself has stored there
  before. Only a call, a monitor, or a store to the same field of what may be another object ends that. A volatile access
  doesn't, which is a known fault: [JDK-8391181](https://bugs.openjdk.org/browse/JDK-8391181), on JDK 21 and 25.
- So `a = 1; w = 1; t = v; r = a`, with `w` and `v` volatile, can give `r = 1` though `t` shows that another thread's
  `a = 2` came before. Java forbids that, and real JVMs were seen to do it.
- An object that the method has made itself is thought to be nobody else's until it is stored in another object or an
  array; a static field doesn't count. The first store of a zero to one of its fields is left out. So after
  `x = new X(); shared = x; t = v; x.a = 0` with `shared` static, another thread's `x.a = 2` can stay although `t` shows
  that it came before. This is the same fault, and real JVMs were seen to do it.
- Small methods are taken in and end nothing: up to 35 bytes, up to 9 deep, straight on without branches or loops, and
  without anything that can throw. A virtual one is, if only one method can be meant; then with a check.
- Its barriers are the interpreter's.

Our model cannot reproduce two things here: C1 also takes in methods with branches, and those that can throw; and it makes
one load of two equal ones with nothing between them. The second gives nothing new to see.

How it was checked: test programs with all methods compiled that had run by then, the JDK's too, print the same.

In the code: `src/compiler/mod.rs`, `src/compiler/quick.rs`, `src/compiler/graph.rs`, `src/compiler/rewrite.rs`, `src/compiler/flow.rs`; tests in `tests/compiler.rs`.

## HotSpot's intrinsics

The JDK marks some of its Java methods `@IntrinsicCandidate`: HotSpot may run code of its own in their place, an
intrinsic. For some of them the machine has such code too:

| HotSpot's option | Method | What it does |
|---|---|---|
| `UseMD5Intrinsics` | `sun.security.provider.MD5.implCompress0` | a block of MD5 |
| `UseSHA1Intrinsics` | `sun.security.provider.SHA.implCompress0` | a block of SHA-1 |
| `UseSHA256Intrinsics` | `sun.security.provider.SHA2.implCompress0` | a block of SHA-224 or SHA-256 |
| `UseSHA512Intrinsics` | `sun.security.provider.SHA5.implCompress0` | a block of SHA-384, SHA-512, SHA-512/224 or SHA-512/256 |
| `UseSHA3Intrinsics` | `sun.security.provider.SHA3.implCompress0` | a block of SHA-3 |
| `UseCRC32Intrinsics` | `java.util.zip.CRC32.updateBytes0`, `updateByteBuffer0` | CRC-32 |
| `UseCRC32CIntrinsics` | `java.util.zip.CRC32C.updateBytes`, `updateDirectByteBuffer` | CRC-32C |
| `UseAdler32Intrinsics` | `java.util.zip.Adler32.updateBytes`, `updateByteBuffer` | Adler-32 |
| `UseVectorizedHashCodeIntrinsic` | `jdk.internal.util.ArraysSupport.vectorizedHashCode` | hash codes of strings and of arrays of numbers |
| `SpecialStringEquals` | `java.lang.StringLatin1.equals` | whether two strings are equal |
| `SpecialStringIndexOf` | `java.lang.StringLatin1.indexOf`, `indexOfChar` | where a string or a character is in another |
| `_countPositives` | `java.lang.StringCoding.countPositives` | whether bytes are ASCII, for each string made of bytes |
| `_compressStringC`, `_compressStringB` | `java.lang.StringUTF16.compress` | two bytes for each character to one, if that is enough |
| `_inflateStringC`, `_inflateStringB` | `java.lang.StringLatin1.inflate` | one byte to two |
| `_getCharsStringU`, `_toBytesStringU` | `java.lang.StringUTF16.getChars`, `toBytes` | characters from and to a `char[]` |
| `SpecialEncodeISOArray` | `java.lang.StringCoding.implEncodeISOArray`, `implEncodeAsciiArray`, `sun.nio.cs.ISO_8859_1$Encoder.implEncodeISOArray` | text to ISO 8859-1 or ASCII |
| `UseBASE64Intrinsics` | `java.util.Base64$Encoder.encodeBlock`, `Base64$Decoder.decodeBlock` | Base64 |
| `UseMultiplyToLenIntrinsic`, `UseSquareToLenIntrinsic`, `UseMulAddIntrinsic` | `java.math.BigInteger.implMultiplyToLen`, `implSquareToLen`, `implMulAdd` | products of large numbers, and so RSA |
| `_bigIntegerLeftShiftWorker`, `_bigIntegerRightShiftWorker` | `java.math.BigInteger.shiftLeftImplWorker`, `shiftRightImplWorker` | shifts of large numbers |
| `UseAESIntrinsics` | `com.sun.crypto.provider.AESCrypt.implEncryptBlock`, `implDecryptBlock` | a block of AES, in every mode |
| `UseGHASHIntrinsics` | `com.sun.crypto.provider.GHASH.processBlocks` | the tag of AES/GCM |
| `UseChaCha20Intrinsics`, `UsePoly1305Intrinsics` | `com.sun.crypto.provider.ChaCha20Cipher.implChaCha20Block`, `Poly1305.processMultipleBlocks` | ChaCha20-Poly1305 |
| `UseIntPolyIntrinsics` | `sun.security.util.math.intpoly.MontgomeryIntegerPolynomialP256.mult`, `IntegerPolynomial.conditionalAssign` | the curve P-256; only on JDK 25, as in HotSpot |

A name with `_` is of a method without an option: it is what `-XX:DisableIntrinsic=` calls it.

- They are on from the first call, for every thread, whatever interprets or compiles it. Nothing counts calls. A real
  JVM runs the Java code until its compiler has compiled the method or its caller (seen on JDK 21 on x86-64: after 0.5
  to 1 MB hashed).
- Each element of an array that such code loads or stores (each byte of the message's block, each word of the digest's
  state) is a step of its own, an ordinary one of the [memory model](memory.md). Between the loads and the stores one
  step calculates. So the digest can see a part of what another thread stores into the block meanwhile, as on a real JVM.
  HotSpot loads the block 16 bytes at a time with vector instructions; no manual promises that such a load is one access.
- One block of SHA-256 takes some 100 steps so, and some 17,000 in Java. A hash code or a search takes one step for each
  element, and 10 to 15 in Java: it is a fifth of all steps of a typical library's start.
- Those of strings and of arrays make the same loads and stores as the Java code, in the same order. The others load all that
  they calculate from first, a block or a whole number, and then store.
  `countPositives` gives the exact number, as the Java code does; the JDK also allows a smaller one if a byte is negative.
- No garbage collection and no thread dump comes in the middle of such a method, as HotSpot has no safepoint there. In
  the Java code one can come.
- Results, exceptions and messages are the same both ways, compared with real JDKs 21 and 25 at lengths around a block's
  end.
- The field `W` of the JDK's digest objects, a work array of the Java code, stays null when the intrinsic runs, as it
  does with HotSpot's.
- HotSpot's code for several blocks of a cipher at once isn't there: the JDK's Java code goes from block to block. Nor are
  those for ML-KEM and ML-DSA.
- `CRC32` and `Adler32` have no Java code. Switched off they are C code of zlib's in HotSpot; here nothing changes then.
- `CRC32C` loads 216 bytes and more in the order of HotSpot's code on x86: three pieces side by side, of 2,048, 592 or 72
  bytes each, four bytes of each in turn. So it can see a later store of another thread and miss an earlier one, which the
  Java code can't on x86.

For the three sums a script also chooses how much of the array one step takes, as `steps`:

| `steps` | One step loads | What it leaves out |
|---|---|---|
| `"element"` (the default) | one byte | nothing |
| `"word"` | 8 bytes (`CRC32C`, and any JVM of 32 bits: 4) at an address that is a multiple of that, otherwise one | a store of another thread that comes between two of those bytes |
| `"whole"` | all bytes, each the newest there is | every store of another thread in the middle, and on ARM and POWER every older value |

`machine.intrinsic("UseCRC32Intrinsics", steps="whole")`, in Java `machine.intrinsic("UseCRC32Intrinsics", "whole")`, is for
a part of a run that isn't under test, such as reading a large archive. With `"all"` it changes those that have such steps.

Two more can be done `"whole"`, though they are native code everywhere and can't be switched off: `"java.lang.System.arraycopy"`
for arrays of primitives, where all loads are one step and all stores another, and `"zlib"`, what `Inflater` writes. The start of a program with
many libraries is mostly these: `machine.intrinsic("all", steps="whole")` before it, and `steps="element"` where the test begins.

To switch one off, in Python: `machine.intrinsic("UseSHA256Intrinsics", on=False)`. The name can also be a method
(`"sun.security.provider.SHA2.implCompress0"`) or `"all"`. `machine.intrinsics` is a dict of name to how it is done,
`"element"`, `"word"`, `"whole"` or `"off"`. In Java: `machine.intrinsic(name, false)` and `machine.intrinsics()`. A process has the same
calls as a machine.

A switch counts from the next call of the method on; a call that is under way goes on as it began. It can be done at any
time in a run: for example off when the program gets to `main` or to the part under test. To have one off from the start,
give HotSpot's own option, `options=["-XX:-UseSHA256Intrinsics"]` (Java: `.options("-XX:-UseSHA256Intrinsics")`), or
`-XX:DisableIntrinsic=_countPositives` for what has none. A java process that a program starts takes what its parent has, or the option.

The step is `intrinsic m/p/NAME/element`, or `/word`, `/whole` or `/off` at its end, with `NAME` as above or `all`.
