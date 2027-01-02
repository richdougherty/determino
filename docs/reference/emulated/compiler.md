# The compiler

HotSpot's C2 compiler moves, joins, and drops a method's loads and stores. The machine does this only when a script asks it to compile a method. What the quick compiler C1 does is covered [separately](#the-quick-compiler-c1), and so are [HotSpot's intrinsics](#hotspots-intrinsics), which are on unless a script switches them off.

## Compilation as a step

- No step compiles automatically; nothing counts calls to detect hot methods.
- One compile is one step. It takes a method's instructions, builds a graph of values and memory states, rewrites the graph, and writes the result as instructions of the same kind. Stepping and inspecting a thread work on compiled code as on any other code.
- Compiled code loads and stores through the machine's [memory model](memory.md), so its reorderings add to the processor's. This holds on any processor.
- The rules follow C2's behaviour as read in its sources and seen in compiled code.

## Choices

Wherever C2 could do one thing or another, there is a choice. A compile takes a number that determines how all choices are taken. The same number gives the same code. 0 is mostly what C2 does on its own.

In Python:

- `machine.compile("Main.run")` compiles a method; later calls run that code. As on a real JVM, paths the method has never reached are left to the interpreter, so run the method once first. `uncompiled` in the result lists the instructions without code, each with the reason: `unresolved` if the compiler does not know the class, field, or method it names: C2 if it has not run yet, C1 if the class is not loaded; or `branch never taken` if a `branch` choice said so. It is empty if the whole method is compiled.
- `machine.compile(method, number)` or `machine.compile(method, branch=1)` sets the choices. `determino.COMPILE_CHOICES` names the kinds: `loop`, `poll`, `branch`, `call`, `nested`, `receiver`, `load`, `store`, `leaves`, `lock`, `object`, `index`, `place`, `next`, `vector`, `recursion`. A value is a 0-based index, or a function of the text describing what a choice is about.
- The result has `number` and `choices`.
- `machine.code_variants(method, "load", "store")` gives the choice numbers for all distinct compiled versions produced by varying those kinds. It is an error if there are more than `max_variants`.
- `machine.code(method)` shows the method's instructions and those of each compile, formatted for reading.
- `thread.compile_loop()` runs a thread alone until its loop begins again, compiles at that point, and moves the thread over to the compiled code.
- `machine.discard_code(method)` discards the compiled code.

## Steps

| Step | What it does |
|---|---|
| `compile 0/0/METHOD/ENTRY/NUMBER` | machine, process, method number (shown by `code`), entry (0, or where a loop begins), choices. With entry 0, later calls use this code |
| `over 0/0/THREAD` | moves a thread in the interpreter at the head of a loop compiled for that entry into the compiled code (on-stack replacement); `world.possible_steps()` lists this step when possible |
| `discard 0/0/METHOD` | discards the compiled code; threads in it return to the interpreter at their next poll (the end of a loop) or when a call they are in returns |

## Leaving compiled code

If a check in compiled code fails (null, index, division by zero, cast, or a branch expected never to be taken), execution leaves for the interpreter at that instruction with the locals and locks needed there. If the check is sure to throw and nothing in the method catches it, the check needs no locals and so holds no load. A check for null goes if the program has asked already. So does an exception that comes out of a call.

## Optimizations

- A load takes the value of the thread's own earlier store, or of an earlier equal load. Where paths meet and only one path has the value, the load is inserted on the other paths. Equal loads on two paths become one load ahead of the branch.
- A store is omitted if it is overwritten before anything can read it, or if it changes nothing. Stores to the same field of other objects between the two do not prevent this.
- A load immediately after a locked region can move before the unlock. A load of a field can also take the value that the thread stored inside the region, but a load of an array element cannot.
- Loads and stores of different fields can swap when nothing with an ordering, no lock, and no call is between them.
- Loads or stores can move past branches, into an exit path when only that path needs them, and out of loops. Because of this, a loop that waits for a plain field may run forever, and a store can wait until after its loop ends.
- A plain load can move after a following volatile load from bytecode, though not after one from a `VarHandle`.
- `fullFence` and the other fences of `VarHandle` are one barrier each, which holds every field.
- On x86 and 32-bit ARM, the barrier after a volatile store is removed if another full barrier follows with only plain accesses and no branch between them: a full fence or a volatile store. As a result, a plain load between the two can move before the first store. Up to JDK 26, a full fence is removed in the same way, against what Java promises: the [quirk](quirks.md) `c2-first-fence`.
- A volatile load whose value is unused is removed, leaving only its barrier. On 64-bit ARM, that is weaker than Java promises: the quirk `c2-unused-volatile-load`.
- Accesses by a `VarHandle` in a `static final` field are inlined, in every access mode except those listed [below](#not-modelled-or-simpler). `get` and `set` become ordinary loads and stores of the field or array element: they are reordered, merged, moved out of loops, and removed as described above, also together with accesses in bytecode to the same field.
- For the compiler, every other access mode (`getOpaque`, `setRelease`, `getAcquire`, `getVolatile`, `compareAndSet`, and so on) is an instruction that no load or store crosses in either direction, not even an opaque one. What the processor can still reorder around it depends on the mode, with the instructions C2 uses on that processor.
- The same goes for the ordered and compare-and-set methods of `Unsafe`, and so for `AtomicInteger`, `ConcurrentHashMap`, and the other classes in `java.util.concurrent` that use either.
- Plain accesses by `Unsafe` are single instructions as well. Which accesses can move past one depends on the place: see [Plain accesses by `Unsafe`](#plain-accesses-by-unsafe).
- Loads move past a call of a method that has to do with no Java memory, and out of loops with such calls: `System.nanoTime`, `System.currentTimeMillis`, `Object.getClass`, questions to a `Class` such as `isInstance`, `isAssignableFrom` and `getSuperclass`, the conversions between a floating-point number and its bits, and `Math.sin`, `sqrt`, `pow`, and the like. Thus `while (!done && System.nanoTime() < end)` with a plain field `done` loads it once and runs until the time is up, as on real HotSpot 21 and 25. A method that makes no other calls than these is inlined like one without calls, so a loop with `while (!isLate(end))` behaves the same. Any other native method is a call that holds all loads, `System.identityHashCode` included.
- A `static final` field of an initialized class is a constant.
- A call through a `MethodHandle` in a `static final` field is inlined down to the method or field behind it, also through handles made of others, such as `insertArguments` and `guardWithTest`. A getter becomes the field's own load, so a loop that waits for a plain field this way may run forever. A handle in any other field or variable is a call.
- The target of a `MutableCallSite` or `VolatileCallSite` is a constant too, if the site is in a `static final` field or belongs to an `invokedynamic`, as in Groovy and JRuby. `setTarget` discards the code that depends on it, and returns once no thread runs that code. So a loop sees a new target, but may never see a change of a plain field that the target reads. OpenJ9 loads the target each time.
- A call through a `Field` (`get`, `getInt`, `set`, and so on), `Method.invoke`, or `Constructor.newInstance` is inlined down to the field, method, or constructor as well, if the object is in a `static final` field, `setAccessible(true)` was called on it, and it has been used before. A loop that waits for a plain field this way may run forever, as on real HotSpot 21 and 25. OpenJ9 calls them.
- `getAndAdd`, `getAndSet`, and related methods on `VarHandle`, the atomic classes, and `Unsafe` are inlined as one atomic instruction. If nobody uses the return value of an addition, C2 in JDK 25 uses a form that does not acquire on 64-bit ARM with atomic instructions, against what Java promises: the quirk `c2-unused-add`.
- Loops stay as written, or have the test moved to the end, the first iteration peeled, two or four iterations unrolled in a row, or groups of two or four iterations combined under one test (in which case only the group's last store to a field is emitted). Counted loops may have no poll: HotSpot leaves it out with the Serial and Parallel collectors. With G1, ZGC, and Shenandoah its code has one about every 1000 iterations.
- Where iterations are grouped (the three highest values of `loop`: by two, four, then eight), C2 can turn their accesses to an array into [vector instructions](#vector-instructions) with `vector=1`. The index checks of a group are then made before its first access. Accesses to different elements of one array no longer hold each other, so whole instructions can change places too (the choice `next`).
- A lock that the thread already holds is omitted. Two consecutive locked regions on the same object become one.
- In an object that never leaves its method, or that only another such object refers to, locks, volatile fields, and the constructor's fence enforce no ordering.
- The stores that initialize a new object (its constructor's, before anything else uses the object) stay where the object is made. A later store to the same field does not replace them, and they are not placed after the object is handed on.
- On ARM and POWER, a store-store barrier follows the allocation of an object that other threads can reach, after the stores that initialize it. A thread that finds the object in a plain field therefore sees what its constructor stored. Java itself promises this only for final fields. The barrier is left out if the constructor ends in one of its own, as with a final field.
- Methods are inlined if everything they call can be inlined as well and they allocate no objects. Virtual methods are inlined with a check if only one target method is possible.
- Methods larger than 325 bytes of bytecode (175 bytes on POWER, s390x, and ARMv7) are not inlined unless annotated with the JDK's `@ForceInline` (`FreqInlineSize`). OpenJ9's compiler has no equivalent limit here.
- Methods that would still contain calls, or that allocate objects, are inlined if a script asks for it: `machine.compile(method, nested=1)`. HotSpot decides this by how often each call ran and how large the methods are. Inlining matters for races, since a call that stays a call holds all loads and stores in place: inlined, the stores of a constructor can come after the store that publishes the object.
- A method that calls itself, directly or through others, is inlined in itself once if a script asks for it: `machine.compile(method, recursion=1)`. This is the limit of HotSpot too (`MaxRecursiveInlineLevel`).
- Where several classes have the method, the call stays a call unless a script names the class whose method is inlined: `machine.compile(method, receiver="DirectByteBuffer")`. HotSpot takes the classes that it saw at the call. An object of another class leaves the compiled code for the interpreter, as when HotSpot saw only one class or two. With `receiver="DirectByteBuffer or a call"` it gets a call, as when HotSpot saw more.
- Stack traces, `StackWalker`, and thread dumps show inlined methods whenever the thread is in a call.

### Buffers and memory segments

With `nested=1` and `receiver="DirectByteBuffer"` (or `"HeapByteBuffer"`), a `getInt` or `putInt` of a `ByteBuffer` is inlined down to the instruction that accesses the memory, with the checks of the index and of the arena before it. The rules for [plain accesses by `Unsafe`](#plain-accesses-by-unsafe) apply to that instruction. The byte order is checked after a load, which holds the load before all that follows it.

A thread that closes a shared arena waits until every other thread can be looked at. In compiled code that is at a poll or a call, never between the check of the arena and the access. A thread that waits at a poll of a loop with such accesses continues in the interpreter and checks the arena again, so its next access throws `IllegalStateException`.

### Plain accesses by `Unsafe`

`getInt`, `putLong` and the other plain methods of `Unsafe` are single instructions, and so are `getIntUnaligned` and its relatives. Libraries with their own buffers use them. Which other accesses can move past one, or be joined or left out across it, depends on the place:

| The access is to | What it counts as |
|---|---|
| A field at a constant offset, in an object whose class is known, with the field's own type | The field's own access. For a volatile field it is a plain one, with no barrier |
| An array whose type is known, at any offset and of any size | An access to an element of such an array |
| An address outside the heap, as in `getInt(address)` or `getInt(null, address)` | A place of its own, which no field or array element shares |
| Anything else, such as a field with another type or an object of unknown class | An access that no load or store crosses, like an opaque one |

- A load from an array or from outside the heap is not made before a branch that precedes it in the program, or ahead of its loop. A load from a constant array can be.
- A load from outside the heap is not made before the unlock of a region that precedes it, and no access outside the heap crosses the making of an object.
- An array that may be `null`, with an offset that may be an address, is either an array access or one outside the heap. C2 decides by what it saw while the method was interpreted. That is a choice (`branch`): both, never `null`, or always `null`. With one of the last two, execution continues in the interpreter if the other case occurs.
- A reference outside the heap, a reference in an array of numbers, and a number in an array of references stay calls.

A class is known from the declared type of a parameter, a field or a method's result, from `new`, from a cast, or from a constant. OpenJ9 has [other rules](openj9.md#plain-accesses-by-unsafe).

## How the compiler model was checked

- One thread: 25 small methods give the same results as the interpreter, including exceptions: on `plain` with 60 sets of choices (a run of 3,000 found no difference), and on `arm`, `arm-mixed`, and `views` with 3 sets each.
- Discarding code at many points in a run, and entering via `over` on many iterations, gives the same output.
- Two threads: for most of the rewrites above, a small program is compiled in all combinations produced by the choices in question, run in all orders of the two threads' loads and stores on `plain` memory, and its set of results is compared with the expected set.
- Programs without data races: generated two-thread programs (volatile fields, a lock, a `VarHandle` in the volatile mode, plain data handed over by a volatile flag, loops over arrays, small methods) are run interpreted and compiled with several sets of choices, in all orders of the two threads' steps. None prints anything that the interpreter on `plain` memory cannot: `tests/raceless.rs`. Programs with too many states are left out.
- Programs with data races: for 60 generated programs, every result that real JVMs printed on x86-64 (JDK 17, 21 and 25, also with only C1 or only C2, and OpenJ9 21; 300,000 to 3,000,000 runs each) is among the model's results on `x86` memory.

## Not modelled, or simpler

Our model cannot reproduce some things that real C2 may do:

- an object that stays in its method but is stored in an array, merged with another value, or locked across a call: it counts as escaping;
- compiled exception handlers: here execution continues in the interpreter;
- counted loops other than an `int` stepping up or down by a constant to a fixed limit, or to one in a field that nothing in the loop changes: here they keep their polls and their iterations are not grouped. That includes a limit in a field if the loop has any call, such as `i < list.size()`;
- a store by `Unsafe` to an array or outside the heap that moves out of its loop: here it stays in the loop;
- inlining of a method that finds its caller, such as `Class.forName`, and of reflection other than [described above](#optimizations), such as `Array.newInstance` and a `Field`, `Method`, or `Constructor` that was not made accessible;
- inlining of an interface method that a `MethodHandle` calls.

These stay calls, which gives nothing new to observe: the bitwise modes of a `VarHandle`, the acquire and release forms of `getAndAdd` and `getAndSet`, and `getAndAdd` for types other than `int` and `long`. C2 inlines them as the JDK's loops around a compare-and-set, which no load or store crosses either. An access by a `VarHandle` that is not a constant is a call in C2 as well.

- Adjacent small stores are not merged into one wide store. That gives nothing new to observe (they would be seen together instead of one by one).
- A method can have more choices than one number holds: those at the end of the list always take the usual option.

## The quick compiler, C1

A real JVM runs C1's code first until C2's code takes its place. `machine.compile_c1("Main.run")` compiles a method with C1 (the step `quick m/p/method/at`).

- C1 keeps loads and stores in order. It has no choices, and therefore no choice number.
- However, along straight-line code, a load of an object's plain field gets what the method itself has stored there before. Only a call, a monitor, or a store to the same field of what may be another object ends this tracking. A volatile access does not, which is a known fault: [JDK-8391181](https://bugs.openjdk.org/browse/JDK-8391181), on JDK 21 and 25.
- Thus `a = 1; w = 1; t = v; r = a`, with `w` and `v` volatile, can give `r = 1` even though `t` shows that another thread's `a = 2` came before. Java forbids that, and real JVMs have been seen to do it.
- An object allocated by the method is treated as unshared until it is stored in another object or an array; a static field does not count. The first store of zero to one of its fields is omitted. Thus after `x = new X(); shared = x; t = v; x.a = 0` with `shared` static, another thread's `x.a = 2` can remain even though `t` shows that it came before. This is the same fault, and real JVMs have been seen to do it.
- Two loads of the same field, static field or array element become one: the second gets the value of the first. Other loads, branches, new objects, casts, and stores to other fields between them do not prevent this. A volatile access, a monitor, a call, or a store to the same field prevents it, and so does a store to any array of the same kind. The creation of a lambda that captures a value counts as a call. Thus `a = x; b = y; c = x` can give the new `y` and then the old `x`, which Java allows.
- A handler takes only values that were loaded before the basic block that throws, and so does the code after a `catch` that continues. A `try` does not begin a basic block. Thus in `a = x; try { b = n[0]; } catch (Exception e) { b = 0; } c = x`, the second load of `x` remains. It takes the first value if there is a branch between `a = x` and the `try`, or if the `catch` returns or throws. HotSpot 21 and 25 were seen to do this.
- Code that has not run yet is compiled too, as far as its classes are loaded. A branch by a constant, such as an argument of an inlined method, has one way only.
- A loop keeps a value that was loaded ahead of it, so `a = x; while (x == a) {}` may run forever. Without the load ahead of the loop, each iteration loads again. In a loop of more than 8 basic blocks, each iteration always loads again.
- Small methods are inlined without ending tracking: up to 35 bytes, up to 9 deep, straight-line without branches or loops, and without anything that can throw. A virtual method is inlined with a check if only one target method is possible.
- Methods with branches or loops, methods that can throw, and methods that call others are inlined as well, and a method once within itself. The size limit is 35 bytes in the compiled method and a tenth lower at each level below it; methods of the JDK with `@ForceInline` have none. Equal loads become one across such a method, or with one inside it, where a call would prevent it. Methods with a `try` are inlined too, but not those with a `synchronized` block. Synchronized methods remain calls; C1 inlines them, but their monitor prevents the same things as a call. Constructors of exceptions remain calls.
- If inlined code throws, the interpreter goes on from there, with a frame for each method, so the stack trace is the usual one. This also applies if the inlined method catches the exception itself.
- Its barriers are the same as the interpreter's.

Our model cannot reproduce two things here: what a method has stored itself is tracked only up to an inlined method with branches or one that can throw, and C1 can track it further; and where C1 is the only compiler (`-XX:TieredStopAtLevel=1`), it moves plain loads out of loops.

How it was checked: test programs with all executed methods compiled, including JDK methods, print the same output.

In the code: `crates/jvm/src/compiler/mod.rs`, `crates/jvm/src/compiler/quick.rs`, `crates/jvm/src/compiler/graph.rs`, `crates/jvm/src/compiler/rewrite.rs`, `crates/jvm/src/compiler/flow.rs`; tests in `tests/compiler.rs`.

## HotSpot's intrinsics

This section is about HotSpot. OpenJ9 has [its own list](openj9.md#its-intrinsics).

The JDK marks some of its Java methods `@IntrinsicCandidate`: HotSpot may run code of its own in their place, an intrinsic. The machine has intrinsics for several of these:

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
| `UseVectorizedMismatchIntrinsic` | `jdk.internal.util.ArraysSupport.vectorizedMismatch` | `Arrays.equals`, `mismatch`, and `compare` of arrays, ranges, and buffers |
| `SpecialArraysEquals` | `java.util.Arrays.equals(byte[], byte[])`, `equals(char[], char[])` | whether two arrays are the same |
| `SpecialStringEquals`, `_equalsU` | `java.lang.StringLatin1.equals`, `StringUTF16.equals` | whether two strings are equal |
| `_compareToL`, `_compareToU` | `java.lang.StringLatin1.compareTo`, `StringUTF16.compareTo` | the order of two strings whose characters take the same number of bytes |
| `_compareToLU` | `java.lang.StringLatin1.compareToUTF16`, `StringUTF16.compareToLatin1` | the order of two strings, one with one byte per character and one with two |
| `_indexOfIU`, `_indexOfIUL`, `_indexOfU_char` | `java.lang.StringUTF16.indexOf`, `indexOfLatin1`, `indexOfChar` | where a string or a character is in a string with two bytes per character |
| `_getCharStringU`, `_putCharStringU` | `java.lang.StringUTF16.getChar`, `putChar` | one character of two bytes, in one access |
| `SpecialStringIndexOf` | `java.lang.StringLatin1.indexOf`, `indexOfChar` | where a string or a character is in another |
| `_countPositives` (JDK 17: `_hasNegatives`) | `java.lang.StringCoding.countPositives`, `hasNegatives` | whether bytes are ASCII, for each string made of bytes |
| `_compressStringC`, `_compressStringB` | `java.lang.StringUTF16.compress` | two bytes for each character to one, if that is enough |
| `_inflateStringC`, `_inflateStringB` | `java.lang.StringLatin1.inflate` | one byte to two |
| `_getCharsStringU`, `_toBytesStringU` | `java.lang.StringUTF16.getChars`, `toBytes` | characters from and to a `char[]` |
| `SpecialEncodeISOArray` | `java.lang.StringCoding.implEncodeISOArray`, `implEncodeAsciiArray`, `sun.nio.cs.ISO_8859_1$Encoder.implEncodeISOArray` | text to ISO 8859-1 or ASCII |
| `UseBASE64Intrinsics` | `java.util.Base64$Encoder.encodeBlock`, `Base64$Decoder.decodeBlock` | Base64 |
| `UseMultiplyToLenIntrinsic`, `UseSquareToLenIntrinsic`, `UseMulAddIntrinsic` | `java.math.BigInteger.implMultiplyToLen`, `implSquareToLen`, `implMulAdd` | products of large numbers, and so RSA |
| `UseMontgomeryMultiplyIntrinsic`, `UseMontgomerySquareIntrinsic` | `java.math.BigInteger.implMontgomeryMultiply`, `implMontgomerySquare` | `modPow`, and so RSA and Diffie-Hellman |
| `_bigIntegerLeftShiftWorker`, `_bigIntegerRightShiftWorker` | `java.math.BigInteger.shiftLeftImplWorker`, `shiftRightImplWorker` | shifts of large numbers |
| `UseAESIntrinsics` | `com.sun.crypto.provider.AESCrypt.implEncryptBlock`, `implDecryptBlock` | a block of AES, in every mode |
| `UseGHASHIntrinsics` | `com.sun.crypto.provider.GHASH.processBlocks` | the tag of AES/GCM |
| `UseChaCha20Intrinsics`, `UsePoly1305Intrinsics` | `com.sun.crypto.provider.ChaCha20Cipher.implChaCha20Block`, `Poly1305.processMultipleBlocks` | ChaCha20-Poly1305 |
| `UseIntPolyIntrinsics` | `sun.security.util.math.intpoly.MontgomeryIntegerPolynomialP256.mult`, `IntegerPolynomial.conditionalAssign` | the curve P-256; only on JDK 25, as in HotSpot |

Methods that only calculate take one step each, besides loading their parameters and returning:

| HotSpot's name | Methods |
|---|---|
| `_iabs`, `_labs`, `_fabs`, `_dabs`, `_max`, `_min`, `_maxL`, `_minL`, `_maxF`, `_minF`, `_maxD`, `_minD` | `Math.abs`, `max`, `min` |
| `_addExactI`, `_subtractExactI`, `_multiplyExactI`, `_incrementExactI`, `_decrementExactI`, `_negateExactI`, and the same ending with `L` | `Math.addExact` and the others that throw on overflow |
| `_multiplyHigh`, `_unsignedMultiplyHigh`, `_fmaD`, `_fmaF`, `_dsqrt`, `_dsqrt_strict` | `Math.multiplyHigh`, `unsignedMultiplyHigh`, `fma`, `sqrt`, `StrictMath.sqrt` |
| `_max_strict`, `_min_strict`, `_maxF_strict`, `_minF_strict`, `_maxD_strict`, `_minD_strict` | `StrictMath.max`, `min`, except those of `long` |
| `_floor`, `_ceil`, `_rint`, `_roundD`, `_roundF`, `_dsignum`, `_fsignum`, `_dcopySign`, `_fcopySign` | `Math.floor`, `ceil`, `rint`, `round`, `signum`, `copySign` |
| `_dsin`, `_dcos`, `_dtan`, `_dtanh`, `_dlog`, `_dlog10`, `_dexp`, `_dpow`, `_dcbrt` | `Math.sin`, `cos`, `tan`, `tanh` (JDK 25), `log`, `log10`, `exp`, `pow`, `cbrt` (JDK 25) |
| `_float16ToFloat`, `_floatToFloat16` | `Float.float16ToFloat`, `floatToFloat16` |
| `_doubleToLongBits`, `_floatToIntBits`, `_doubleIsFinite`, `_doubleIsInfinite`, `_floatIsFinite`, `_floatIsInfinite` | the same methods of `Double` and `Float` |
| `_bitCount_i`, `_numberOfLeadingZeros_i`, `_numberOfTrailingZeros_i`, `_reverse_i`, `_reverseBytes_i`, `_compress_i`, `_expand_i`, `_compareUnsigned_i`, `_divideUnsigned_i`, `_remainderUnsigned_i`, and the same ending with `_l` | the same methods of `Integer` and `Long` |
| `_reverseBytes_c`, `_reverseBytes_s` | `Character.reverseBytes`, `Short.reverseBytes` |
| `_isDigit`, `_isLowerCase`, `_isUpperCase`, `_isWhitespace` | the same methods of `Character`, for the first 256 characters |
| `_Preconditions_checkIndex`, `_Preconditions_checkLongIndex` | `Objects.checkIndex`, `String.charAt`, and other checks of an index |

A name starting with `_` belongs to a method without an option: it is the name used with `-XX:DisableIntrinsic=`. The option takes several names separated by commas, and HotSpot accepts it only after `-XX:+UnlockDiagnosticVMOptions`. A name that is not in these tables is refused. OpenJ9 ignores the option, as a real one does.

The machine also has code of its own for `String.equals`, `String.charAt`, and `String.length`, which HotSpot does not replace as a whole. Each makes the loads of the Java code in its order (the coders, the arrays, then the bytes) and nothing else takes a step: 3 loads for `charAt`. Their names in `machine.intrinsic` are those of the methods, such as `"java.lang.String.charAt"`. They are not there with OpenJ9, whose class library has other code.

- Intrinsics are on from the first call for every thread, whether interpreted or compiled. Nothing counts calls. A real JVM runs the Java code until its compiler compiles the method or its caller (seen on JDK 21 on x86-64 after 0.5 to 1 MB hashed).
- Each array element loaded or stored by an intrinsic (each byte of the message block, each word of the digest state) is its own step, an ordinary access in the [memory model](memory.md). One step performs the computation between the loads and the stores. As a result, the digest can observe part of a concurrent store by another thread into the block, as on a real JVM. HotSpot loads the block 16 bytes at a time with vector instructions; no manual promises that such a load is one access.
- One block of SHA-256 takes some 100 steps this way, compared to some 17,000 in Java. A hash code or search takes one step per element instead of 10 to 15 in Java: it accounts for a fifth of all steps in a typical library's startup.
- String and array intrinsics make the same loads and stores as the Java code, in the same order. Where two arrays or strings are compared, one step loads up to 8 bytes, as HotSpot's code does. The others load all inputs first, a block or a whole number, and then store. `countPositives` returns the exact number, as the Java code does; the JDK also allows a smaller number if a byte is negative.
- No garbage collection and no thread dump can occur in the middle of an intrinsic, because HotSpot has no safepoint there. In the Java code, one can occur.
- When a calculation or a check would throw, the JDK's Java code runs instead and throws, with its own message and stack trace.
- `Math.sin`, `cos`, `tan`, `tanh`, `log`, `log10`, `exp`, `pow`, and `cbrt` give the results of `StrictMath`. HotSpot's own versions can differ from it in the last digit.
- When the machine [compiles](#compilation-as-a-step) a method, calls to methods that only calculate, to `getChar` and `putChar`, and to the three methods of `String` are inlined from the JDK's Java code.
- Results, exceptions, and messages are the same both ways, compared with real JDKs 21 and 25 at lengths around a block's end.
- The field `W` of the JDK's digest objects, a work array of the Java code, stays null when the intrinsic runs, as it does with HotSpot's.
- HotSpot's intrinsics for several blocks of a cipher at once are not implemented: the JDK's Java code loops from block to block. Intrinsics for ML-KEM and ML-DSA, for sorting, and for the [Vector API](jvm.md#the-vector-api) are not implemented either.
- `CRC32` and `Adler32` have no Java code. When switched off, HotSpot uses zlib's C code; here nothing changes when switched off.
- For 216 bytes or more, `CRC32C` loads bytes in the order of HotSpot's code on x86: three adjacent pieces of 2,048, 592, or 72 bytes each, reading four bytes from each in turn. As a result, it can observe a later store by another thread and miss an earlier one, which the Java code cannot do on x86.

For the three sums, a script can also choose how much of the array one step loads using `steps`:

| `steps` | One step loads | What it leaves out |
|---|---|---|
| `"element"` (the default) | one byte | nothing |
| `"word"` | 8 bytes (`CRC32C`, and any 32-bit JVM: 4) at an address that is a multiple of that size, otherwise one | a store by another thread that comes between two of those bytes |
| `"whole"` | all bytes, each the newest value there is | every store by another thread in between, and on ARM and POWER every older value |

`machine.intrinsic("UseCRC32Intrinsics", steps="whole")` (in Java, `machine.intrinsic("UseCRC32Intrinsics", "whole")`) is for parts of a run not under test, such as reading a large archive. Race detection and the access log do not see the loads and stores of such a step. Passing `"all"` changes all intrinsics that support `steps` and are not off.

The digests, AES, GHASH, ChaCha20, Poly1305, Base64, and the arithmetic of `BigInteger` and P-256 support `"whole"` as well: each block or number they take is one load, and each result is one store.

`"bignum"` stands for methods that only calculate and for which HotSpot has no intrinsic: the arithmetic of elliptic curves (`sun.security.util.math.intpoly`: the NIST curves, X25519, X448, Ed25519, Ed448) and some helper methods of `BigInteger`. It is `"off"` unless a script asks for `"whole"`. Then a call loads its arrays, runs the method's Java code in one step, and stores the arrays that changed. The results are the same. An elliptic curve signature takes hundreds of millions of steps on JDK 21 without it.

`"java.lang.System.arraycopy"` also supports `"vector"`: see [vector instructions](#vector-instructions).

Two more operations support `"whole"`, even though they are native code everywhere and cannot be switched off: `"java.lang.System.arraycopy"` for primitive arrays (where all loads happen in one step and all stores in another), and `"zlib"` (what `Inflater` writes). Startup in a program with many libraries consists mostly of these: call `machine.intrinsic("all", steps="whole")` before startup, and `steps="element"` where the test begins.

To switch an intrinsic off in Python, call `machine.intrinsic("UseSHA256Intrinsics", on=False)`. The name can also be a method (`"sun.security.provider.SHA2.implCompress0"`) or `"all"`. `machine.intrinsics` is a dict mapping each name to its mode: `"element"`, `"word"`, `"whole"`, `"vector"`, or `"off"`, and on OpenJ9 also `"compiled"`. In Java, use `machine.intrinsic(name, false)` and `machine.intrinsics()`. A process has the same calls as a machine.

A change takes effect from the next call to the method; any call under way continues as it began. You can toggle intrinsics at any time in a run, such as turning them off when the program reaches `main` or the part under test. To turn one off from the start, pass HotSpot's own option, `options=["-XX:-UseSHA256Intrinsics"]` (Java: `.options("-XX:-UseSHA256Intrinsics")`), or `-XX:DisableIntrinsic=_countPositives` for intrinsics without an option. A Java process started by a program inherits what its parent has, or the option.

The step is `intrinsic m/p/NAME/element`, or ending with `/word`, `/whole`, `/vector`, `/compiled`, or `/off`, with `NAME` as above or `all`.

## Vector instructions

One vector instruction loads or stores several neighbouring array elements. Each element is accessed whole, but no processor manual promises that other threads see all the elements of such an instruction at once, or in which order. This holds on x86 as well: Intel promises it only for 16-byte accesses at a multiple of 16 by the aligned forms of the instructions, and HotSpot uses the unaligned forms.

A thread in a vector instruction therefore performs one step per element, and other threads can run in between. The lowest element goes first, unless the step [`element`](../points-and-steps.md#steps) picks another (Python `thread.access_element_first(3)`, Java `elementFirst(3)`). Each step is an ordinary access in the [memory model](memory.md): on ARM and POWER it can also be deferred.

Two things create vector instructions on HotSpot (for OpenJ9's compiler see [vector loops](openj9.md#vector-loops)):

- C2, with `vector=1`, for the array accesses of a loop with grouped iterations. An instruction covers a group: the same access in each iteration, to neighbouring elements, 8 to 64 bytes in total. Accesses with gaps, and those where one iteration needs the result of another, stay single. On `s390x` an instruction has 8 bytes, and only copies elements or fills them with one value. On `riscv` there are none.
- `System.arraycopy` between primitive arrays, after `machine.intrinsic("java.lang.System.arraycopy", steps="vector")`. The copy loads 32 bytes, stores them, and continues with the next 32; the remainder is copied one element at a time. HotSpot does this in interpreted code too. The default, `steps="element"`, copies one element at a time in order.

On a 32-bit JVM neither creates vector instructions. The [Vector API](jvm.md#the-vector-api) runs lane by lane, as in the interpreter.
