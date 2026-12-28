# Cut the power

Data a program writes is not safe on disk until an operation persists it. This program saves its settings by writing a new file and renaming it over the old one:

```java
import java.io.IOException;
import java.nio.file.*;

public class Settings {
    public static void main(String[] args) throws IOException {
        Path now = Path.of("/data/settings"), next = Path.of("/data/settings.new");
        Files.writeString(next, "colour=blue");
        Files.move(next, now, StandardCopyOption.REPLACE_EXISTING);
        System.out.println("saved");
    }
}
```

## All that a cut could leave

Give the machine a disk with a file system's rules, stop at the moment of interest, and inspect the possible states:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Settings", disk="ext4")
jvm.put("/data/settings", b"colour=red")               # was there before
world.run(until=jvm.says("saved"), hold=["disk"])
for files in jvm.after_power_cuts("/data"):
    print(files)
```

```text
{'/data/settings': b'colour=red'}
{'/data/settings': b'colour=red', '/data/settings.new': b''}
{'/data/settings.new': b''}
{'/data/settings': b''}
{'/data/settings': b'\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00'}
{'/data/settings': b'colour=blue'}
```

Only the old and new states are valid. The others lose settings even though the program printed "saved". They have two causes:

- The file contents were still pending when the new name was already on disk. Calling `FileChannel.force` before the move fixes this.
- With `REPLACE_EXISTING` alone, the JDK deletes the old file and then renames. For a moment no file exists, and an empty file can be all that remains. Using `ATOMIC_MOVE` fixes this.

With both fixes, two states remain:

```java
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;

public class SafeSettings {
    public static void main(String[] args) throws IOException {
        Path now = Path.of("/data/settings"), next = Path.of("/data/settings.new");
        Files.writeString(next, "colour=blue");
        try (FileChannel file = FileChannel.open(next, StandardOpenOption.WRITE)) {
            file.force(true);
        }
        Files.move(next, now, StandardCopyOption.ATOMIC_MOVE);
        System.out.println("saved");
    }
}
```

```python
world = determino.World()
jvm = world.java("classes", "SafeSettings", disk="ext4")
jvm.put("/data/settings", b"colour=red")
world.run(until=jvm.says("saved"), hold=["disk"])
for files in jvm.after_power_cuts("/data"):
    print(files)
```

```text
{'/data/settings': b'colour=red', '/data/settings.new': b'colour=blue'}
{'/data/settings': b'colour=blue'}
```

Even after the program prints "saved", the old colour may still be there: the new name is not safe until its directory is.

`hold=["disk"]` matters. Without it, the disk processes pending work as soon as no thread can proceed, leaving little that can be lost by the end.

## Does it start again?

Given one of these states, `fail_power` restarts the machine with it. Run this on a copy for each state:

```python
def starts_again(files):
    after = world.copy()
    machine, = after.machines
    machine.fail_power("/data", files)
    after.run()
    return machine.status == 0

print(all(starts_again(files) for files in jvm.after_power_cuts("/data")))
```

```text
True
```

The machine's clock continues across the power cut. To see how the program handles an incorrect clock afterwards, call `machine.shift_clock(-60)`.

The interesting power cut is rarely at the end. Advance from change to change with `world.run(until=...)`, and check at each.

Without files, `jvm.fail_power()` uses the state where the disk did nothing more.

## Which disk

| | |
|---|---|
| none given | all writes are safe immediately |
| `disk="ext4"` | ext4 as Linux mounts it by default |
| `disk="btrfs"` | btrfs with its defaults |
| `disk="apfs"` | macOS; only `FileChannel.force` reaches the drive itself, and `FileDescriptor.sync` does not |

See [files and disks](../reference/emulated/files.md) for their rules and simplifications.
