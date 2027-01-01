# Cut the power

Data a program writes is not safe on disk until an operation persists it. Test what states a power cut can leave on disk and whether a program starts again from them.

## Inspecting disk states after a power cut

This program saves its settings by writing a new file and renaming it over the old one:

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

Give the machine a disk with a file system's rules (`disk="ext4"`), run until the moment of interest while holding pending disk work (`hold=["disk"]`), and call `after_power_cuts` to inspect the possible states:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Settings", disk="ext4")
jvm.write_file("/data/settings", b"colour=red")               # was there before
world.run(until=jvm.outputs("saved"), hold=["disk"])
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

Only the old and new states are valid. The others lose settings even though the program printed `"saved"`. They have two causes:

- The file contents were still pending when the new name was already on disk. Calling `FileChannel.force` before the move fixes this.
- With `REPLACE_EXISTING` alone, the JDK deletes the old file and then renames. For a moment no file exists, and an empty file can be all that remains. Using `ATOMIC_MOVE` fixes this.

Add both fixes and run the check again:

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
jvm.write_file("/data/settings", b"colour=red")
world.run(until=jvm.outputs("saved"), hold=["disk"])
for files in jvm.after_power_cuts("/data"):
    print(files)
```

```text
{'/data/settings': b'colour=red', '/data/settings.new': b'colour=blue'}
{'/data/settings': b'colour=blue'}
```

Two states remain. Even after the program prints `"saved"`, the old colour may still be there: the new name is not safe until its directory is.

`hold=["disk"]` matters. Without it, the disk processes pending work as soon as no thread can proceed, leaving little that can be lost by the end.

To see only what is on the disk at the moment, cut the power of a copy. `list_files` shows the same per file, as numbers of unsaved pages:

```python
after = world.copy()
after.machines[0].fail_power()
print(jvm.read_file("/data/settings"), after.machines[0].read_file("/data/settings"))
```

```text
b'colour=blue' b'colour=red'
```

## Find output that comes too early

A program that says `"saved"` before the file is safe says so too early. `unsynced_outputs` lists any socket or console output emitted by a thread while a power cut could still roll back that thread's preceding file change:

```python
world = determino.World()
world.history = True
jvm = world.java("classes", "SafeSettings", disk="ext4")
jvm.write_file("/data/settings", b"colour=red")
world.run(until=jvm.outputs("saved"), hold=["disk"])
for early in world.unsynced_outputs():
    print(early.output.name, "writes to", early.destination, "at", early.output.location)
    print("not durable:", early.path, "after", early.write.op, "at", early.write.location)
```

```text
main writes to console at SafeSettings.main:13
not durable: /data/settings after rename at SafeSettings.main:12
```

Output is what the program sends over a socket or writes to the console. Whether it says anything about the file is for you to judge: a log message after a write to a cache is listed, too. Only what one thread does itself is compared, not what it leaves to another thread. This check requires `world.history = True` (for replay) and a machine with a file system such as `disk="ext4"`.

## Testing recovery after a power cut

Given one of these states, `fail_power` restarts the machine with it. Run this on a copy (`world.copy()`) for each state to check whether the program exits with status 0:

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

## Cut the power before each file call

The interesting power cut is rarely at the end. `each_power_cut` runs a copy of the world, cuts the power before each system call that changes a file in the directory, and cuts it once more at the end. For each state the disk can have kept, it restarts a copy of the machine and calls `outcome`. This tests the first version, `Settings`:

```python
def outcome(world):
    jvm, = world.machines
    saved = "saved" in jvm.console                     # what the program had said before the power cut
    settings = jvm.read_file("/data/settings")
    assert settings in ([b"colour=blue"] if saved else [b"colour=red", b"colour=blue"]), settings

world = determino.World()
jvm = world.java("classes", "Settings", disk="ext4")
jvm.write_file("/data/settings", b"colour=red")
print(jvm.each_power_cut("/data", outcome))
```

```text
cut the power in 13 states around 4 calls that change files; 8 differ from the baseline None
before call 4, rename /data/settings.new to /data/settings at Settings.main:8, with /data/settings.new b'': 'AssertionError: None'
before call 4, rename /data/settings.new to /data/settings at Settings.main:8, with /data/settings.new b'\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00': 'AssertionError: None'
before call 4, rename /data/settings.new to /data/settings at Settings.main:8, with /data/settings.new b'colour=blue': 'AssertionError: None'
at the end, with /data/settings b'colour=red': "AssertionError: b'colour=red'"
at the end, with /data/settings b'colour=red', /data/settings.new b'': "AssertionError: b'colour=red'"
at the end, with /data/settings.new b'': 'AssertionError: None'
at the end, with /data/settings b'': "AssertionError: b''"
at the end, with /data/settings b'\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00': "AssertionError: b'\\x00\\x00\\x00\\x00\\x00\\x00\\x00\\x00\\x00\\x00\\x00'"
```

The console retains what the program printed before the power cut, so `outcome` can check that everything reported as saved is there. Call `world.run()` in `outcome` to test how the program restarts. `until` and `seconds` end a program that does not exit on its own, and `only` selects the calls.

Writing many pages at once doubles the number of possible disk states with each page that is not yet safe. `each_power_cut` and `after_power_cuts` raise an error when there are more than `max_states` of them. With `representative=True`, they use a subset whose size grows with the number of pages and not with their combinations: the disk wrote nothing further, wrote everything in order up to some step, wrote every pending page except one, or wrote only that one. This finds bugs such as a log with a partially written last record or a file without its contents, but not a bug that needs a specific combination of pages. In Java, use `jvm.afterRepresentativePowerCuts("/data")`.

Additional options for recovery checks:

- **Test clock skew:** The machine's clock keeps running across a power cut. Call `machine.shift_wall_clock(-60)` to test how the program behaves with an inaccurate clock afterwards.
- **Cut power without specifying files:** Without `files`, `jvm.fail_power()` uses the state where the disk did nothing more.

## Disk options

| Option | Behaviour |
|---|---|
| none given | all writes are safe immediately |
| `disk="ext4"` | ext4 as Linux mounts it by default |
| `disk="btrfs"` | btrfs with its defaults |
| `disk="apfs"` | macOS; only `FileChannel.force` reaches the drive itself, and `FileDescriptor.sync` does not |

See [files and disks](../reference/emulated/files.md) for their rules and simplifications.
