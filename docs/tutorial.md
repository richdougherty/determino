# Tutorial: a race, on demand

You will take a small program to its fault, look around there, and turn that into a test. It takes ten minutes. You need determino [installed](../README.md#install), and `JAVA_HOME` set.

## A program with a race

Two people pay from one till, which must never go below zero. Save this as `Till.java`:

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

Compile it with `-g`, so that the script can name local variables, and run it as usual a few times:

```sh
javac -g -d classes Till.java
java -cp classes Till
```

It prints `left: 20`. It will very likely print that all day.

## The same program on an emulated machine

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

A **world** has machines, and this one has a JVM on it that is about to run `Till`. Nothing in a world happens by itself: `world.run()` lets everything go on until nothing more can.

## Stop a thread where it matters

The fault needs both threads past the check before either has paid. So stop Ann there, on line 6:

```python
world = determino.World()
jvm = world.java("classes", "Till")
ann = jvm.begin("Ann")
ann.until("Till.pay:6")
print(ann.calls[0], ann.calls[0].names)
```

```text
Till.pay:6 {'amount': 80}
```

`jvm.begin("Ann")` let the program go on until a thread of that name began. `until` then took Ann, and only Ann, to the first instruction of line 6. She has seen a balance of 100 and hasn't paid yet.

Let everyone else go on for as long as they can, while Ann stands still:

```python
world.run(hold=[ann])
print(jvm.static("Till.balance"))
```

```text
20
```

Bob has paid. Before Ann does, keep this moment:

```python
moment = world.copy()
world.run()
print(jvm.console)
```

```text
left: -60
```

There it is. Run the script again, and it will be there again.

## Go back

A world is plain data. `moment` is still at the point where Bob has paid and Ann hasn't:

```python
print(moment.machines[0].static("Till.balance"))
print([t.name for t in moment.threads])
```

```text
20
['main', 'Ann']
```

You can go on from it as often as you like, each time another way.

## Make it a test

The mended program takes a lock:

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

The same steps now go well, as Bob can't get in while Ann is there:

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

Keep both lines. The first shows that the script really reaches the fault; without it, the second would also pass if line 6 became another line.

## Where next

- [Write a test](guides/tests.md) in a project of your own
- [See memory out of order](guides/memory-order.md), a fault that no order of the source lines explains
- [Debug by hand](guides/debugger.md): the same, typed at a prompt
