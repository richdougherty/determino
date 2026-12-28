# Tutorial: reproducing a race condition

In this tutorial you will steer a simple Java program into a race condition, inspect its state, and turn that script into a regression test. It takes about ten minutes and assumes you have determino [installed](../README.md#install) with `JAVA_HOME` set.

## A racy program

Save this as `Till.java`. Two threads withdraw from a shared balance, which should never go negative:

```java
public class Till {
    static int balance = 100;

    static void pay(int amount) {
        if (balance >= amount) {
            balance -= amount;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(() -> pay(80), "Ann");
        Thread bob = new Thread(() -> pay(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("left: " + balance);
    }
}
```

Compile with `-g` so determino can read local variable names, and run it on a normal JVM a few times:

```sh
javac -g -d classes Till.java
java -cp classes Till
```

On a real JVM this will almost always print `left: 20`.

## Running it in determino

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")
world.run()
print(jvm.console)
```

```text
left: 20
```

A `World` holds one or more simulated machines and the processes running on them—in this case, a single machine with a JVM about to start `Till`. Nothing advances until you tell it to; `world.run()` steps all runnable threads in a fixed order until everything finishes.

## Pausing a thread at a race point

To trigger the bug, both threads need to pass the `if (balance >= amount)` check before either updates `balance`. Start by running until the `Ann` thread is created, then step `Ann` alone to the start of line 6:

```python
world = determino.World()
jvm = world.java("classes", "Till")
ann = jvm.begin("Ann")
ann.until("Till.pay:6")
print(ann.calls[0], ann.calls[0].raw_locals)
```

```text
Till.pay:6 {'amount': 80}
```

`jvm.begin("Ann")` runs the world until a thread named `Ann` starts. `ann.until("Till.pay:6")` then steps only `Ann` until it reaches the first instruction of line 6. At this point `Ann` has read `balance == 100` and is about to subtract `80`.

Now run the rest of the program while holding `Ann` in place:

```python
world.run(hold=[ann])
print(jvm.static_field("Till.balance"))
```

```text
20
```

`Bob` ran to completion and updated `balance` to `20`. Before letting `Ann` continue, save a snapshot of the entire simulated world:

```python
moment = world.copy()
world.run()
print(jvm.console)
```

```text
left: -60
```

Re-running this script will reproduce `left: -60` deterministically every time.

## Snapshots and branching

Because a `World` is plain in-memory state, `moment` is still paused right after `Bob` paid and before `Ann` subtracts:

```python
print(moment.machines[0].static_field("Till.balance"))
print([t.name for t in moment.threads])
```

```text
20
['main', 'Ann']
```

You can copy or resume from `moment` as many times as needed to explore different schedules from that point.

## Writing a regression test

Suppose you fix the race by adding `synchronized`:

```java
public class SafeTill {
    static int balance = 100;

    static synchronized void pay(int amount) {
        if (balance >= amount) {
            balance -= amount;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        Thread ann = new Thread(() -> pay(80), "Ann");
        Thread bob = new Thread(() -> pay(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        System.out.println("left: " + balance);
    }
}
```

With the lock in place, `Bob` blocks waiting for `Ann` to exit `pay` instead of sneaking in while `Ann` is paused at line 6:

```python
def left_after_both_pay(program):
    world = determino.World()
    jvm = world.java("classes", program)
    ann = jvm.begin("Ann").until(f"{program}.pay:6")
    world.run(hold=[ann])
    world.run()
    return jvm.console.strip()

assert left_after_both_pay("Till") == "left: -60"
assert left_after_both_pay("SafeTill") == "left: 20"
```

Keeping both assertions is good practice: testing the buggy version shows that the script still reaches the race. Without it, the second assertion would also pass if line 6 became a different line.

## Next steps

- [Write tests](guides/tests.md) in an existing Java project
- [Test weak memory models](guides/memory-order.md) to reproduce reorderings that cannot be explained by source-line interleaving
- [Use the interactive debugger](guides/debugger.md) to step forwards and backwards from the command line
