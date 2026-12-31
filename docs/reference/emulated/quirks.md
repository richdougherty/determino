# Quirks

Real JVMs and systems have faults that can make a program fail. The emulated machine reproduces some of these faults under the names below, and you can switch each one on or off. If a program fails, and it stops failing when a quirk is off, the fault is not the program's own.

| Name | What it does | Upstream | Which have it |
|---|---|---|---|
| `c1-keeps-own-stores` | After a volatile load, C1 still assumes fields hold what the method stored there before. See [the quick compiler](compiler.md#the-quick-compiler-c1). | [JDK-8391181](https://bugs.openjdk.org/browse/JDK-8391181) | JDK 21 and 25; fixed for 28 |
| `c2-first-fence` | On x86 and 32-bit ARM, C2 omits a `fullFence` if another `fullFence`, a volatile store, or an entered monitor follows with only plain accesses and no branch between. A load between the two can then come before a store ahead of the first. | [JDK-8379260](https://bugs.openjdk.org/browse/JDK-8379260) | before JDK 27 |
| `c2-unused-volatile-load` | C2 omits a volatile load when nothing uses its value. On 64-bit ARM, a later load can then come before an earlier volatile store. | [JDK-8394913](https://bugs.openjdk.org/browse/JDK-8394913) | JDK 21 and 25 |
| `c2-unused-add` | On 64-bit ARM with atomic instructions, an atomic addition in C2's code does not acquire if nothing uses its result, as in `count.incrementAndGet();`. A later load can then see an older value than it should. | [JDK-8398834](https://bugs.openjdk.org/browse/JDK-8398834) | JDK 25 |
| `interrupt-takes-notify` | A `notify` can be lost to a thread that is interrupted at the same moment. Only the step `overlook` does this. | [JDK-8369944](https://bugs.openjdk.org/browse/JDK-8369944) | JDK 21; 25 by its source, but not here |
| `platform-thread-stranded` | A platform thread stays blocked at a free monitor, behind a virtual thread that gets no carrier. | [JDK-8369019](https://bugs.openjdk.org/browse/JDK-8369019) | JDK 25 before 25.0.6 |
| `arm32-final-fields` | On 32-bit ARM, the interpreter has no barrier after a constructor that sets `final` fields. | [JDK-8333957](https://bugs.openjdk.org/browse/JDK-8333957) | JDK 25 |
| `windows-park-until` | `LockSupport.parkUntil` with a time that has passed leaves the thread's permit. | none known | JDK 21 and 25 on Windows |
| `macos-sync` | Only `FileChannel.force` makes a file safe. A power failure can lose added data after `FileDescriptor.sync`, a write to a file opened `"rwd"` or `"rws"`, or a mapped file's `force`. See [the disk](files.md#apfs). | none known | JDK 21 and 25 on macOS |
| `linux-listener-end` | A client that connects while the listener closes can read a plain end before the reset. Only the step `shut` does this. | none known | Linux |
| `openj9-remove-null` | `ReferenceQueue.remove()` can return `null`: it waits only once, and each reference wakes all waiting threads. | none known | [OpenJ9](openj9.md) |
| `openj9-store-over-fence` | OpenJ9's compiler omits a plain store that a later store to the same place writes over, though a `VarHandle` fence stands between the two. No other thread ever sees the first store. This holds for all five fences. | none known | [OpenJ9](openj9.md#its-compiler), in methods compiled at its hot level. Off unless you switch it on: the compiler here has no levels. |
| `large-copy-streams` | On x86 processors with AVX-512, HotSpot copies 2.5 MB or more upwards with non-temporal stores. Such a store does not wait behind the thread's earlier stores, so another thread can see a copied element and, after it, not yet a store that the copying thread made before the copy. The step `older 0/0/1/1` sends the store past the buffer. It acts on copies by vector instructions (`intrinsic 0/0/java.lang.System.arraycopy/vector`), except the first bytes and the last 320. | | JDK 25 on such processors. The processor here has no AVX-512 to choose, so it is off unless switched on |
| `riscv-full-fence` | On [`riscv`](memory.md#riscv), a `fullFence` in C2's code keeps only earlier stores ahead of later loads (`fence w,r`). Two loads or two stores with it between them can change places. | [JDK-8379260](https://bugs.openjdk.org/browse/JDK-8379260) | JDK 21 and 25; fixed for 27. Off unless you switch it on |

A machine has the quirks of its system and its exact JDK release, such as 25.0.5.1, except those that the table says are off unless switched on. To choose otherwise:

```java
public class Main {
    public static void main(String[] args) {
    }
}
```

```python
import determino

world = determino.World()
jvm = world.java("classes", "Main", quirks={"c1-keeps-own-stores": False})
print(jvm.quirks["c1-keeps-own-stores"])   # of all that this JDK and system can have
```

```text
False
```

In Java, use `.quirk("c1-keeps-own-stores", false)`. In the debugger, use `--quirk c1-keeps-own-stores:off`. In the Rust program, use `quirk:c1-keeps-own-stores:off`; `quirks` alone makes the Rust program list them. You cannot switch on a quirk that the machine cannot reproduce with that JDK or system.

The machine reproduces other faults without a switch, such as POWER's volatile accesses ([memory](memory.md)). Faults in the JDK's Java code appear on their own because that code runs unmodified. A quirk is removed when the releases that have it are no longer used.
