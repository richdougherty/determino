# Reports

`world.report(name)` returns what a debugger shows of a whole run as plain data, the same in Python, Java and JavaScript. Use it to write another view, or to keep the result of a run as JSON.

For this program:

```java
public class Till {
    static int balance;

    public static void main(String[] args) throws InterruptedException {
        Thread other = new Thread(() -> balance += 1);
        other.start();
        balance += 2;
        other.join();
    }
}
```

the findings of a run can be read like this:

```python
import determino

world = determino.World()
world.history = True
world.java("classes", "Till")
world.run()
for finding in world.report("findings", kinds=["data-race"])["findings"]:
    print(finding["subject"], [f'{a["operation"]} {a["location"]}' for a in finding["accesses"]])
```

```text
Till.balance ['store Till.main:7', 'load Till.lambda$main$0:5']
Till.balance ['store Till.main:7', 'store Till.lambda$main$0:5']
```

In JavaScript, `world.report("findings", { kinds: ["data-race"] })`. In Java, options and result are JSON text: `world.report("findings", "{\"kinds\": [\"data-race\"]}")`.

Every report except `snapshot` requires a world with history, which is replayed once without modifying the world. To display progress during a long run, [replay it in parts](../guides/tests.md#show-the-progress-of-a-long-analysis) and read `findings` from the analysis's world.

Threads are named by machine, process and number, as `0/0/1`. An unknown option is an error.

## `findings`

| Option | Meaning |
|---|---|
| `kinds` | Which kinds to look for. By default all but `unpaired-call`, or what the analysis has recorded |
| `calls` | Pairs of methods for `unpaired-call`: `[["shop.Pool.acquire", "shop.Pool.release"]]` |

The result is `{"findings": [...]}`, with those in the program's own code first, and then by step. Each has:

| Field | Meaning |
|---|---|
| `kind` | See below |
| `subject` | What it is about: `shop.Till@4096.balance`, a file, or the locks |
| `count` | How often it was found at the same places in the code |
| `is_jdk` | Whether all of its accesses are in the JDK's own code |
| `accesses` | What the threads did, in the order of the steps unless the table below says otherwise |

| Kind | Accesses |
|---|---|
| `data-race`, `potential-race`, `concurrent-calls` | The two that nothing orders. `potential-race` is for those that only a lock put in order in this run, and `concurrent-calls` for classes [marked as not thread-safe](../guides/tests.md) |
| `lost-update` | A thread's load, its store, and the store of another thread that can come between them |
| `stale-load` | The store, and the load that returned an older value |
| `leaked-file` | The call that opened it |
| `lock-order-inversion` | For each thread, the lock it held and the lock it then acquired |
| `missed-notification` | The notification, and the wait that began too late |
| `unsynced-output` | The change to the file, and the output |
| `unpaired-call` | The call. For a second release, first the one before it |

Each access has `thread`, `thread_name`, `operation` (`load`, `store`, `swap`, `call`, `open`, `lock`, `notify`, `signal`, `wait`, `write`, `acquire`, `release`, ...), `location` (`shop.Till.pay:12`, or `java.util.ArrayList.add:483 from shop.Till.pay:12`), and `step`, which is null for a wait that goes on. Where they apply, it also has `object` (the lock, the destination of the output, or for a leaked file its kind: `file`, `socket`, `selector` or `pipe`), `value`, and `stack`, the innermost call first, for a lock or an opened file.

## `timeline`

When each thread ran: `{"steps": 7726, "threads": [{"thread": "0/0/1", "name": "Ann", "spans": [{"start": 120, "end": 380, "state": "RUNNING"}]}]}`. The steps are those of the history. `state` is `RUNNING`, or what `Thread.getState` returns.

## `profile`

Where the steps went: `{"every": 1, "groups": [...]}`. Of every `every` steps one is looked at; the option of the same name sets it. By default it is 1 for a history of fewer than 200,000 steps, and 1009 for longer ones.

The first group is for all threads. If there is more than one thread, a group for each name follows, the most steps first. Each group has:

| Field | Meaning |
|---|---|
| `name` | The name of the thread, or null for all |
| `steps` | How many steps it took. Steps of the network, the disk and the clock belong to no thread and are not counted |
| `kinds` | The steps by kind: `own`, `load`, `store`, `swap`, `fence`, `lock`, or `system` |
| `methods` | At most 200, the program's own before the JDK's if there are more, sorted by `self`. Each has `method`, `self` (its own steps), `total` (with those of the methods it called), and `is_jdk` |

## `snapshot`

Captures the current state of all threads and the values of the requested places. Requires no history.

| Option | Meaning |
|---|---|
| `places` | Fields and array elements (for example `"Till.total"`, `"Till@4096.balance"`, `"int[3]@4096[1]"`). Default: none |

```python
snapshot = world.report("snapshot", places=["Till.balance"])
for thread in snapshot["threads"]:
    print(thread["name"], thread["state"], thread["next_step"])
```

| Field | Meaning |
|---|---|
| `step` | Number of steps executed by the world |
| `threads` | All threads across all processes, including terminated ones |
| `places` | For each place, one entry per process containing it |
| `output` | Console output so far, as one string per machine |

Each thread entry contains `thread`, `name`, `state` (matching `Thread.getState`), `can_go` (whether it can execute its next step now), `next_step` (null if terminated), and `stack`. Threads waiting on a lock or object also include `waits_on`, plus `owner` when another thread holds it. `stack` lists frames innermost first, each with `location`, `is_jdk`, `instruction`, and `variables` (a list of `name` and `value` pairs).

Each place entry contains `name`, `process`, `is_volatile`, `value` (the value in memory), and `threads`. `threads` lists only threads whose view differs from memory: `may_load` holds the values that thread's next load can return, and `pending_stores` holds its own stores not yet visible to other threads (oldest first; null if the value is not yet known). If no process has the place yet, `process` and `value` are null.

Values are formatted as in a debugger: `3`, `"text"`, `null`, `shop.Till@4096`.

## `interleaving`

Lists thread interactions in step order. Use it to trace how a run reached its result: it records all lock, wait, park, and thread operations, plus loads and stores to the places you specify.

| Option | Meaning |
|---|---|
| `places` | Fields and array elements, using the same syntax as [`world.access_log`](python.md): `"Till.balance"`, `"HashMap.table"`. Defaults to none |
| `from`, `to` | Include only events within this step range |

```python
report = world.report("interleaving", places=["Till.balance"])
for e in report["events"]:
    print(e["step"], e["name"], e["operation"], e["subject"], e.get("loaded", e.get("stored", "")))
```

Returns `{"events": [...]}`. Each event has:

| Field | Meaning |
|---|---|
| `step` | Step number |
| `thread`, `name` | Thread ID and name. Null for a script change, which occurred after that step |
| `location` | Where the thread was executing, including the caller in the program if inside the JDK |
| `operation` | See below |
| `subject` | The place, monitor object, or target thread. Null for `park` and `exit` |
| `loaded`, `stored` | Values read or written for an access or change |
| `is_stale` | Present and `true` if the load returned an older value than the latest store |

| Operation | Meaning |
|---|---|
| `load`, `store`, `swap` | Access to one of the `places`. `swap` is an atomic update; if `stored` is absent, it did not write |
| `lock`, `unlock` | Acquired or released a monitor |
| `try-lock` | Attempted to acquire a monitor held by another thread |
| `wait`, `wake`, `relock` | The three phases of `Object.wait`: releasing the monitor, waking from the wait, and reacquiring the monitor |
| `notify`, `notify-all` | |
| `park` | A `LockSupport.park` call returned |
| `unpark`, `interrupt`, `start` | The `subject` is the target thread |
| `exit` | The thread terminated |
| `change` | The script modified a field or array element |

Locks in `java.util.concurrent` are built from atomic updates and parks. To see which thread acquired one, add `"AbstractQueuedSynchronizer.state"` to `places`.
