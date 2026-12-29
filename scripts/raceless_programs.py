#!/usr/bin/env python3
"""Writes tests/guests/Raceless.java: small programs for two threads that have no data race. Whatever a compiler or a
processor does with one of them, it prints what some order of the two threads' statements prints.

  python3 scripts/raceless_programs.py [COUNT [SEED [NAME [racy]]]] > tests/guests/Raceless.java

With `racy` the programs do have races: plain fields outside the lock, and the weaker modes of the VarHandle. Java
promises little of those, so they are for holding the model against what real JVMs were seen to print.

Each field is used in one way only: `v` and `w` are volatile; `y` and the arrays `all` and `more` are read and written
under the object's lock; `x` either so, or only through its VarHandle in the volatile mode. In some programs one thread
hands `z` and the array `given` over: it stores to them, plainly, and then sets the volatile `flag`; the other touches them
only where it has seen the flag."""
import random
import sys


class Program:
    def __init__(self, r, racy=False):
        self.r = r
        self.racy = racy
        self.x_by_handle = r.random() < 0.5
        # Whether one thread hands plain data to the other by a volatile flag, and which one gives.
        self.handed = r.choice([0, 1, 2])
        self.locals = 0

    def value(self, names):
        r = self.r
        way = r.random()
        if way < 0.45 or not names:
            return str(r.randint(1, 3))
        if way < 0.75:
            return r.choice(names)
        return f"{r.choice(names)} + 1"

    def local(self, names):
        """A local to load into: a new one, or one that there is."""
        if names and self.r.random() < 0.3:
            return self.r.choice([n for n in names if n != "i"] or ["l0"])
        return "l" + str(self.r.randrange(3))

    def locked(self, names):
        r = self.r
        places = ["y", "all[0]", "all[1]"] + ([] if self.x_by_handle else ["x", "x"])
        place = r.choice(places)
        way = r.random()
        if way < 0.3:
            to = self.local(names)
            return r.choice([
                # A loop over an array, which a compiler may do several elements at a time.
                f"for (int j = 0; j < {r.choice([4, 8])}; j++) {{ more[j] = {self.value(names + ['j'])}; }}",
                f"for (int j = 0; j < {r.choice([4, 8])}; j++) {{ {to} += more[j]; }}",
                f"for (int j = 0; j < 4; j++) {{ more[j + 4] = more[j] + 1; }}",
                # An object that is made and handed over, and one whose field is final.
                f"box = new Shapes.Box({self.value(names)});",
                f"{{ Shapes.Box t = box; if (t != null) {{ {to} = t.in; }} }}",
                f"{{ Shapes.Box t = box; if (t != null) {{ t.in = {self.value(names)}; }} }}",
                f"kept = new Shapes.Kept({self.value(names)});",
                f"{{ Shapes.Kept t = kept; if (t != null) {{ {to} = t.in; }} }}",
                # Through a small method.
                f"{to} = y();",
                f"y({self.value(names)});",
            ])
        way = r.random()
        if way < 0.45:
            return f"{place} = {self.value(names)};"
        if way < 0.9:
            return f"{self.local(names)} = {place};"
        return f"{place} = {r.choice(places)} + 1;"

    def free(self, names):
        r = self.r
        way = r.random()
        f = r.choice("vw")
        if way < 0.3:
            return f"{f} = {self.value(names)};"
        if way < 0.6:
            return f"{self.local(names)} = {f};"
        if self.racy and way < 0.8:
            return self.plain(names)
        if 0.65 <= way < 0.72:
            return r.choice([
                f"{self.local(names)} = v();",
                f"w({self.value(names)});",
                f"{self.local(names)} = lockedY();",
                f"lockedY({self.value(names)});",
            ])
        if way < 0.65:
            return r.choice(["VarHandle.fullFence();", "VarHandle.storeStoreFence();", "VarHandle.loadLoadFence();"])
        if self.x_by_handle:
            return r.choice([
                f"X.setVolatile(this, {self.value(names)});",
                f"{self.local(names)} = (int) X.getVolatile(this);",
                f"{self.local(names)} = X.compareAndSet(this, {r.randint(0, 1)}, {r.randint(1, 3)}) ? 1 : 0;",
                f"{self.local(names)} = (int) X.getAndAdd(this, 1);",
                f"{self.local(names)} = (int) X.getAndSet(this, {r.randint(1, 3)});",
            ])
        return f"{f} = {self.value(names)};"

    def plain(self, names):
        """An access that races."""
        r = self.r
        if r.random() < 0.6 or not self.x_by_handle:
            return self.locked(names)
        return r.choice([
            f"X.setOpaque(this, {self.value(names)});",
            f"X.setRelease(this, {self.value(names)});",
            f"X.set(this, {self.value(names)});",
            f"{self.local(names)} = (int) X.getOpaque(this);",
            f"{self.local(names)} = (int) X.getAcquire(this);",
            f"{self.local(names)} = (int) X.get(this);",
            f"{self.local(names)} = X.weakCompareAndSetPlain(this, {r.randint(0, 1)}, {r.randint(1, 3)}) ? 1 : 0;",
            f"x = {self.value(names)};",
            f"{self.local(names)} = x;",
        ])

    def hands_over(self, names):
        """The first thread's part: plain stores to what is handed over, and then the flag, which is never taken back."""
        r = self.r
        stores = [f"z = {self.value(names)};" for _ in range(r.randint(1, 2))]
        if r.random() < 0.5:
            stores.append(f"given[{r.randint(0, 1)}] = {self.value(names)};")
        if r.random() < 0.3:
            stores.append(f"{self.local(names)} = z;")
        if r.random() < 0.4:
            stores.insert(r.randrange(len(stores) + 1), self.free(names))
        return " ".join(stores) + " flag = 1;"

    def takes_over(self, names):
        """The other's: only once it has seen the flag."""
        r = self.r
        inner = []
        for _ in range(r.randint(1, 3)):
            inner.append(r.choice([
                f"{self.local(names)} = z;",
                f"{self.local(names)} = z;",
                f"z = {self.value(names)};",
                f"{self.local(names)} = given[{r.randint(0, 1)}];",
                f"given[{r.randint(0, 1)}] = {self.value(names)};",
            ]))
        if r.random() < 0.3:
            inner.insert(r.randrange(len(inner) + 1), self.free(names))
        return f"if (flag == 1) {{ {' '.join(inner)} }}"

    def block(self, depth, names, size):
        r = self.r
        out = []
        for _ in range(size):
            way = r.random()
            if depth < 2 and way < 0.14:
                inner = self.block(depth + 1, names, r.randint(1, 2))
                out.append(f"if ({r.choice(names) if names else 'l0'} == {r.randint(0, 1)}) {{ {' '.join(inner)} }}")
                if r.random() < 0.4:
                    out[-1] += f" else {{ {' '.join(self.block(depth + 1, names, 1))} }}"
            elif depth < 2 and way < 0.24 and "i" not in names:
                inner = self.block(depth + 1, names + ["i"], r.randint(1, 2))
                out.append(f"for (int i = 0; i < {r.randint(2, 3)}; i++) {{ {' '.join(inner)} }}")
            elif depth < 2 and way < 0.5:
                inner = [self.locked(names) for _ in range(r.randint(1, 3))]
                if r.random() < 0.3:
                    inner.insert(r.randrange(len(inner) + 1), self.free(names))
                out.append(f"synchronized (this) {{ {' '.join(inner)} }}")
            else:
                out.append(self.free(names))
        return out

    def method(self, name):
        names = ["l0", "l1", "l2"]
        body = self.block(0, names, self.r.randint(2, 4))
        if self.handed and not self.racy:
            # At the top level only: the giver gives once, the taker may look more than once.
            if (name == "a") == (self.handed == 1):
                body.insert(self.r.randrange(len(body) + 1), self.hands_over(names))
            else:
                for _ in range(self.r.randint(1, 2)):
                    body.insert(self.r.randrange(len(body) + 1), self.takes_over(names))
        return f"        int {name}() {{ int l0 = 0, l1 = 0, l2 = 0; {' '.join(body)} return l0 + 10 * l1 + 100 * l2; }}"


def main():
    count = int(sys.argv[1]) if len(sys.argv) > 1 else 40
    seed = int(sys.argv[2]) if len(sys.argv) > 2 else 1
    name = sys.argv[3] if len(sys.argv) > 3 else "Raceless"
    racy = len(sys.argv) > 4
    r = random.Random(seed)
    print("import java.lang.invoke.VarHandle;")
    print()
    what = "with data races" if racy else "and no data race"
    print(f"/** Written by scripts/raceless_programs.py {' '.join(sys.argv[1:]) or '40 1'}: two threads each, {what}. */")
    print(f"public class {name} {{")
    print("    abstract static class Whole extends Shapes.Shape {")
    print("        final int[] more = new int[8];")
    print("        final int[] given = new int[2];")
    print("        int z;")
    print("        volatile int flag;")
    print()
    print("        int v() { return v; }")
    print()
    print("        void w(int i) { w = i; }")
    print()
    print("        int y() { return y; }")
    print()
    print("        void y(int i) { y = i; }")
    print()
    print("        synchronized int lockedY() { return y; }")
    print()
    print("        synchronized void lockedY(int i) { y = i; }")
    print()
    print("        @Override")
    print("        String end() {")
    print('            String all = r + "," + s + " " + x + y + v + w + this.all[0] + this.all[1] + z + given[0] + given[1] + " ";')
    print("            for (int i : more) { all += i; }")
    print('            return all + (box == null ? "" : " " + box.in) + (kept == null ? "" : " " + kept.in);')
    print("        }")
    print("    }")
    for i in range(count):
        p = Program(r, racy)
        print()
        print(f"    static final class P{i} extends Whole {{")
        print(p.method("a"))
        print(p.method("b"))
        print(f"        public static void main(String[] args) throws Exception {{ new P{i}().run(new P{i}()); }}")
        print("    }")
    print("}")


main()
