# Quirks

Real JVMs and systems have faults, and a program can fail by one of them. Those that the emulated machine reproduces have
names here, and each can be switched off or on. If a program fails and with the quirk off it no longer does, the fault
isn't the program's own.

| Name | What it does | Upstream | Which have it |
|---|---|---|---|
| `c1-keeps-own-stores` | After a volatile load C1 still thinks that fields hold what the method itself stored there before. See [the quick compiler](compiler.md#the-quick-compiler-c1). | [JDK-8391181](https://bugs.openjdk.org/browse/JDK-8391181) | JDK 21 and 25; mended for 28 |
| `c2-first-fence` | On x86 and 32-bit ARM C2 leaves out a `fullFence` if another one, a volatile store or an entered monitor follows with only plain accesses and no branch between. A load between the two can then come before a store ahead of the first. | [JDK-8379260](https://bugs.openjdk.org/browse/JDK-8379260) | before JDK 27 |
| `c2-unused-volatile-load` | C2 leaves out a volatile load whose value nobody uses. On 64-bit ARM a later load can then come before an earlier volatile store. | [JDK-8394913](https://bugs.openjdk.org/browse/JDK-8394913) | JDK 21 and 25 |
| `c2-unused-add` | On 64-bit ARM with atomic instructions an atomic addition in C2's code doesn't acquire if nobody uses what it gives, as in `count.incrementAndGet();`. A later load can then see an older value than it should. | [JDK-8398834](https://bugs.openjdk.org/browse/JDK-8398834) | JDK 25 |
| `interrupt-takes-notify` | A `notify` can be lost to a thread that is interrupted at the same moment. Only the step `overlook` does it. | [JDK-8369944](https://bugs.openjdk.org/browse/JDK-8369944) | JDK 21; 25 by its source, but not here |
| `platform-thread-stranded` | A platform thread stays blocked at a free monitor, behind a virtual thread that gets no carrier. | [JDK-8369019](https://bugs.openjdk.org/browse/JDK-8369019) | JDK 25 before 25.0.6 |
| `arm32-final-fields` | On 32-bit ARM the interpreter has no barrier after a constructor that sets `final` fields. | [JDK-8333957](https://bugs.openjdk.org/browse/JDK-8333957) | JDK 25 |
| `windows-park-until` | `LockSupport.parkUntil` with a time that is over leaves the thread's permit. | none known | JDK 21 and 25 on Windows |
| `macos-sync` | Only `FileChannel.force` makes a file safe. After `FileDescriptor.sync`, a write to a file opened `"rwd"` or `"rws"`, or a mapped file's `force`, a power failure can lose what was added. See [the disk](files.md#apfs). | none known | JDK 21 and 25 on macOS |
| `linux-listener-end` | A client that connects while the listener closes can read a plain end before the reset. Only the step `shut` does it. | none known | Linux |
| `openj9-remove-null` | `ReferenceQueue.remove()` can give `null`: it waits only once, and all threads that wait are woken for each reference. | none known | [OpenJ9](openj9.md) |

A machine has the quirks that its JDK's exact release has, such as 25.0.5.1, and those of its system. To choose otherwise:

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

In Java it is `.quirk("c1-keeps-own-stores", false)`, in the debugger `--quirk c1-keeps-own-stores:off` and in the
Rust program `quirk:c1-keeps-own-stores:off`; `quirks` alone makes the Rust program list them. One that the machine
cannot do with that JDK or system can't be switched on.

Other faults are reproduced without a switch, such as POWER's volatile accesses ([memory](memory.md)). Those in the JDK's
Java code are there by themselves, as that code runs unmodified. A quirk is removed when the releases that have it are no
longer used.
