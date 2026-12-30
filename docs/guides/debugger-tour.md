# A tour of the debugger

This page walks through a full-screen session of the [debugger](debugger.md), key by key. The program is `shop.Till`, a test program in this repository: two threads pay into one till without locking it. A second, short session uses a program that deadlocks. The tour takes about ten minutes.

The debugger prints the screens on this page at 100 columns by 24 lines. On a terminal, the current line, headings, and changed lines appear in colour or bold. In print, `▶` marks the current line, `●` a breakpoint, `>` the cursor, and `*` a line that the last move changed. Addresses such as `@449696` and step counts depend on the JDK, so yours can differ.

## Start

The class files for the test programs are in `tests/guests/debugged/files`, with the sources beside them. From the repository root, specify the program as you do for `java`:

```sh
python3 -m determino --source tests/guests/debugged -cp tests/guests/debugged/files shop.Till
```

The program stops at the first line of `main`:

<!-- screen till:  -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 58 steps
    21         try {                                              │THREADS
    22             if (amount < 0) throw new IllegalArgumentExcep…│▶ main
    23         } catch (IllegalArgumentException e) {             │STACK
    24             System.out.println(e.getMessage());            │▶ shop.Till.main:29
    25         }                                                  │VARIABLES
    26     }                                                      │  args = java.lang.String[0]
    27                                                            │  opened = 0
    28     public static void main(String[] args) throws Interrup…│MEMORY
 ▶  29         opened++;                                          │  same value in all threads
    30         Till till = new Till();                            │
    31         for (int i = 0; i < 3; i++) {                      │
    32             till.pay("main", i);                           │
    33         }                                                  │
    34         Thread other = new Thread(() -> till.pay("other", …│
    35         other.start();                                     │
    36         till.pay("main", 100);                             │
    37         other.join();                                      │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────


 entry  |  main at shop.Till.main:29
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

- The top line lists the pages. Keys `1` to `9` and `0` open a page, and `Tab` moves to the next one.
- The left side shows the source. The right side shows the threads, the call stack of the current thread, its variables, and the fields that threads see differently.
- Below the frame is the console, showing what the program prints and what commands output.
- Above the keys is the status line, showing why the program stopped and where the current thread is.
- The bottom line lists the keys for the page. `?` shows every key on one page.

## Step

`n` moves to the next line and steps over calls. Pressing `n` five times completes the first iteration of the loop and enters the second:

<!-- screen till: n n n n n -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 214 steps
    24             System.out.println(e.getMessage());            │THREADS
    25         }                                                  │▶ main
    26     }                                                      │STACK
    27                                                            │▶ shop.Till.main:32
    28     public static void main(String[] args) throws Interrup…│VARIABLES
    29         opened++;                                          │  args = java.lang.String[0]
    30         Till till = new Till();                            │  till = shop.Till@449536
    31         for (int i = 0; i < 3; i++) {                      │* i = 1
 ▶  32             till.pay("main", i);                           │  opened = 1
    33         }                                                  │MEMORY
    34         Thread other = new Thread(() -> till.pay("other", …│  same value in all threads
    35         other.start();                                     │
    36         till.pay("main", 100);                             │
    37         other.join();                                      │
    38         refuses(-1);                                       │
    39         System.out.println(till.balance);                  │
    40         throw new IllegalStateException("closed");         │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────


 step  |  main at shop.Till.main:32
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

`i` has the value 1, and `*` indicates that the last move changed it.

`s` steps into the call to `pay`. Two more `n` presses execute the two lines that read and store the balance:

<!-- screen till: s n n -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 227 steps
     9     private final List<String> names = new ArrayList<>();  │THREADS
    10     private long balance;                                  │▶ main
    11     private int[] coins = {1, 2, 5};                       │STACK
    12                                                            │▶ shop.Till.pay:17
    13     void pay(String who, int amount) {                     │  shop.Till.main:32
    14         long before = balance;                             │VARIABLES
    15         balance = before + amount;                         │  this = shop.Till@449536
    16                                                            │  who = "main"
 ▶  17         names.add(who);                                    │  amount = 1
    18     }                                                      │  before = 0
    19                                                            │  opened = 1
    20     static void refuses(int amount) {                      │MEMORY
    21         try {                                              │  same value in all threads
    22             if (amount < 0) throw new IllegalArgumentExcep…│
    23         } catch (IllegalArgumentException e) {             │
    24             System.out.println(e.getMessage());            │
    25         }                                                  │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────


 step  |  main at shop.Till.pay:17
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

The stack has two calls. `u` shows the caller with its variables, and `d` moves back down. `o` runs to the end of `pay` and stops in `main`. `i` executes one instruction or one memory access at a time.

## See what changed, and who stored a value

`D` opens CHANGES, which lists what the last move changed:

<!-- screen till: D -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 CHANGES  since the last command, 6 steps  line 1 of 4            │ after 227 steps
>MEMORY
   shop.Till@449536.balance = 1 (was 0)  by 0/0/0 "main" at shop.Till.pay:15, step 227
 THREADS
   0/0/0 main: shop.Till.pay:15 -> shop.Till.pay:17













────────────────────────────────────────────────────────────────────────────────────────────────────


 step  |  main at shop.Till.pay:17
 enter show cause  J JDK classes  D, esc close  n,s,o,c,i go  N,I,C back  bksp undo  ? keys  q quit
```

The move stored 1 into `balance`. The entry names the thread that stored it, the source line, and the step. Pressing `Enter` on a value prints in the console which thread stored it. On a new object, `Enter` prints where the object was created. `Esc` closes the list.

Values and objects of the JDK's own classes are omitted and counted on one line. `J` lists them too.

## Look at the pages

`5` opens HEAP, showing one line per class with its object and byte counts. `/` followed by text keeps only the lines containing that text. Pressing `Enter` on a class lists its objects and where each was created. Pressing `Enter` on an object opens its fields:

<!-- screen till: escape 5 /shop.Till enter down enter enter -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 HEAP  machine 0 m0  line 2 of 5                                  │ after 227 steps
 OBJECTS  of shop.Till: 1
>- shop.Till@449536  made by 0/0/0 "main" at shop.Till.main:30, step 66
     names = <java.util.ArrayList@449792>
     balance = 1
     coins = <int[]@449816>












────────────────────────────────────────────────────────────────────────────────────────────────────


 step  |  main at shop.Till.pay:17
 enter objects, fields  esc back  n,s,o,c,i go  N,I,C back  bksp undo  t thread  ? keys  q quit
```

`Esc` returns to the class list. The other pages work the same way:

| Key | Page | Shows |
|---|---|---|
| `2` | THREADS | Each thread with its state, what it waits on, and which thread holds that |
| `3` | STEPS | Every step that can happen next. `Enter` executes the step under the cursor |
| `4` | MEMORY | The program's static fields, and the objects that the locals and static fields lead to |
| `7`, `8`, `9` | OS, DISK, NETWORK | Processes and open files; files and what is not safe on disk yet; links, packets, and sockets |
| `0` | STATE | Every part of the machine as a tree. `Enter` opens and closes a line |

## Go back

You can undo every move and run the program backwards. `1` returns to the source, and `N` steps back one line:

<!-- screen till: 1 N -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 221 steps
     7 public class Till {                                        │THREADS
     8     static int opened;                                     │▶ main
     9     private final List<String> names = new ArrayList<>();  │STACK
    10     private long balance;                                  │▶ shop.Till.pay:15
    11     private int[] coins = {1, 2, 5};                       │  shop.Till.main:32
    12                                                            │VARIABLES
    13     void pay(String who, int amount) {                     │  this = shop.Till@449536
    14         long before = balance;                             │  who = "main"
 ▶  15         balance = before + amount;                         │  amount = 1
    16                                                            │  before = 0
    17         names.add(who);                                    │  opened = 1
    18     }                                                      │MEMORY
    19                                                            │  same value in all threads
    20     static void refuses(int amount) {                      │
    21         try {                                              │
    22             if (amount < 0) throw new IllegalArgumentExcep…│
    23         } catch (IllegalArgumentException e) {             │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────


 step  |  main at shop.Till.pay:15
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

The program is back before the store, with `balance` at 0 in memory. `I` goes back one step. `C` runs back to the last breakpoint, or to the start of `main` if none is set.

`Backspace` undoes the last move, whichever it was. Here it undoes the `N`:

<!-- screen till: backspace -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 227 steps
     9     private final List<String> names = new ArrayList<>();  │THREADS
    10     private long balance;                                  │▶ main
    11     private int[] coins = {1, 2, 5};                       │STACK
    12                                                            │▶ shop.Till.pay:17
    13     void pay(String who, int amount) {                     │  shop.Till.main:32
    14         long before = balance;                             │VARIABLES
    15         balance = before + amount;                         │  this = shop.Till@449536
    16                                                            │  who = "main"
 ▶  17         names.add(who);                                    │  amount = 1
    18     }                                                      │  before = 0
    19                                                            │  opened = 1
    20     static void refuses(int amount) {                      │MEMORY
    21         try {                                              │  same value in all threads
    22             if (amount < 0) throw new IllegalArgumentExcep…│
    23         } catch (IllegalArgumentException e) {             │
    24             System.out.println(e.getMessage());            │
    25         }                                                  │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 > undo
 main at shop.Till.pay:17: own Local(0)
 step  |  main at shop.Till.pay:17
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

## Set a breakpoint, and keep a moment

`b` sets a breakpoint on the cursor's line. `:` starts a command, and `:break Till.pay` sets a breakpoint on a method. `c` continues to it:

<!-- screen till: :break Till.pay enter c -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 271 steps
     7 public class Till {                                        │THREADS
     8     static int opened;                                     │▶ main
     9     private final List<String> names = new ArrayList<>();  │STACK
    10     private long balance;                                  │▶ shop.Till.pay:14
    11     private int[] coins = {1, 2, 5};                       │  shop.Till.main:32
    12                                                            │VARIABLES
    13     void pay(String who, int amount) {                     │  this = shop.Till@449536
●▶  14         long before = balance;                             │  who = "main"
    15         balance = before + amount;                         │* amount = 2
    16                                                            │  opened = 1
    17         names.add(who);                                    │MEMORY
    18     }                                                      │  same value in all threads
    19                                                            │
    20     static void refuses(int amount) {                      │
    21         try {                                              │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 > undo
 main at shop.Till.pay:17: own Local(0)
 > break Till.pay
 0 Till.pay
 breakpoint: Till.pay  |  main at shop.Till.pay:14
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

`●` marks the breakpoint. The program is in the third iteration of the loop.

`K` keeps this moment so you can return to it later. Then `c` continues to the next call to `pay`, which is the payment of 100, and `n` reads the balance:

<!-- screen till: K c n -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 1015 steps
     9     private final List<String> names = new ArrayList<>();  │THREADS
    10     private long balance;                                  │▶ main
    11     private int[] coins = {1, 2, 5};                       │  other
    12                                                            │STACK
    13     void pay(String who, int amount) {                     │▶ shop.Till.pay:15
●   14         long before = balance;                             │  shop.Till.main:36
 ▶  15         balance = before + amount;                         │VARIABLES
    16                                                            │  this = shop.Till@449536
    17         names.add(who);                                    │  who = "main"
    18     }                                                      │  amount = 100
    19                                                            │* before = 3
    20     static void refuses(int amount) {                      │  opened = 1
    21         try {                                              │MEMORY
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 > undo
 main at shop.Till.pay:17: own Local(0)
 > break Till.pay
 0 Till.pay
 > snapshot 1

 step  |  main at shop.Till.pay:15
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

The main thread has read 3 into `before`. The thread `other` has started and has not run yet.

## Choose which thread runs

The debugger decides which thread runs, so you can force a race. `t` makes the next thread the current one. `a` lets the current thread run alone. Pressing `n` three times takes `other` to the same line:

<!-- screen till: t a n n n -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 1061 steps
     9     private final List<String> names = new ArrayList<>();  │THREADS
    10     private long balance;                                  │  main
    11     private int[] coins = {1, 2, 5};                       │▶ other
    12                                                            │STACK
    13     void pay(String who, int amount) {                     │▶ shop.Till.pay:15
●   14         long before = balance;                             │  shop.Till.lambda$main$0:34
 ▶  15         balance = before + amount;                         │VARIABLES
    16                                                            │  this = shop.Till@449536
    17         names.add(who);                                    │  who = "other"
    18     }                                                      │  amount = 10
    19                                                            │* before = 3
    20     static void refuses(int amount) {                      │  opened = 1
    21         try {                                              │MEMORY
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 > undo
 main at shop.Till.pay:17: own Local(0)
 > break Till.pay
 0 Till.pay
 > snapshot 1

 step  |  other at shop.Till.pay:15
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

Both threads have read 3, and neither has stored yet. `a` lets all threads run again, and `t` switches back to `main`. `2` shows the threads together:

<!-- screen till 100x18: a t 2 -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 THREADS  machine 0 m0  line 2 of 12                              │ after 1061 steps
    ID     NAME   STATE     WAITS ON  HELD BY  STORES  AT
>▶  0/0/0  main   RUNNABLE                     0       shop.Till.pay:15
*   0/0/1  other  RUNNABLE                     0       shop.Till.pay:15
 STACK of 0/0/0 main  next: own Local(0)
   shop.Till.pay:15
   shop.Till.main:36
 LOCKS
   process 0/0
   none
────────────────────────────────────────────────────────────────────────────────────────────────────
 > break Till.pay
 0 Till.pay
 > snapshot 1

 current thread selected  |  main at shop.Till.pay:15
 enter select  n,s,o,c,i go  N,I,C back  bksp undo  t thread  M machine  / find  ? keys  q quit
```

Pressing `Enter` on a row makes that thread the current one. The STEPS page (`3`) lists the next step of each thread, and `Enter` there executes one step of the thread under the cursor.

`1` returns to the source. `n` lets `main` store its sum. `:delete 0` removes the breakpoint, and `c` runs the program to its end:

<!-- screen till: 1 n :delete 0 enter c -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 8309 steps
    30         Till till = new Till();                            │THREADS
    31         for (int i = 0; i < 3; i++) {                      │▶ main
    32             till.pay("main", i);                           │STACK
    33         }                                                  │▶ shop.Till.main:40
    34         Thread other = new Thread(() -> till.pay("other", …│VARIABLES
    35         other.start();                                     │  args = java.lang.String[0]
    36         till.pay("main", 100);                             │  till = shop.Till@449536
    37         other.join();                                      │  other = java.lang.Thread@450016
    38         refuses(-1);                                       │  opened = 1
    39         System.out.println(till.balance);                  │MEMORY
 ▶  40         throw new IllegalStateException("closed");         │  same value in all threads
    41     }                                                      │
    42 }                                                          │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 > snapshot 1

 > delete 0

 negative: -1
 13
 exception: java.lang.IllegalStateException@453128  |  main at shop.Till.main:40
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

The program prints 13. The payments were 0, 1, 2, 100, and 10, so it should print 113: the payment of 100 is lost. `:last-write` identifies the thread that stored the value currently in the field:

<!-- screen till: :last-write till.balance enter -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 8309 steps
    30         Till till = new Till();                            │THREADS
    31         for (int i = 0; i < 3; i++) {                      │▶ main
    32             till.pay("main", i);                           │STACK
    33         }                                                  │▶ shop.Till.main:40
    34         Thread other = new Thread(() -> till.pay("other", …│VARIABLES
    35         other.start();                                     │  args = java.lang.String[0]
    36         till.pay("main", 100);                             │  till = shop.Till@449536
    37         other.join();                                      │  other = java.lang.Thread@450016
    38         refuses(-1);                                       │  opened = 1
    39         System.out.println(till.balance);                  │MEMORY
 ▶  40         throw new IllegalStateException("closed");         │  same value in all threads
    41     }                                                      │
    42 }                                                          │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 > delete 0

 negative: -1
 13
 > last-write till.balance
 till.balance = 13: stored by 0/0/1 "other" at shop.Till.pay:15, step 1229
 exception: java.lang.IllegalStateException@453128  |  main at shop.Till.main:40
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

The thread `other` stored 3 + 10 after `main` had stored 3 + 100.

## Go back to a kept moment, and watch a field

`k` lists the kept moments:

<!-- screen till: k -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 SNAPSHOTS  line 2 of 2                                           │ after 8309 steps
 SNAPSHOTS  now at step 8309
>1  after 271 steps











────────────────────────────────────────────────────────────────────────────────────────────────────
 > delete 0

 negative: -1
 13
 > last-write till.balance
 till.balance = 13: stored by 0/0/1 "other" at shop.Till.pay:15, step 1229
 exception: java.lang.IllegalStateException@453128  |  main at shop.Till.main:40
 enter restore  K save snapshot  k, esc close  ? keys  q quit
```

`Enter` returns to the moment under the cursor and closes the list. `:watch Till.balance` stops the program before each write to the field. `c` continues to the next write:

<!-- screen till: enter :watch Till.balance enter c -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 279 steps
     9     private final List<String> names = new ArrayList<>();  │THREADS
    10     private long balance;                                  │▶ main
    11     private int[] coins = {1, 2, 5};                       │STACK
    12                                                            │▶ shop.Till.pay:15
    13     void pay(String who, int amount) {                     │  shop.Till.main:32
    14         long before = balance;                             │VARIABLES
 ▶  15         balance = before + amount;                         │  this = shop.Till@449536
    16                                                            │  who = "main"
    17         names.add(who);                                    │  amount = 2
    18     }                                                      │* before = 1
    19                                                            │  opened = 1
    20     static void refuses(int amount) {                      │MEMORY
    21         try {                                              │  same value in all threads
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 till.balance = 13: stored by 0/0/1 "other" at shop.Till.pay:15, step 1229
 > restore 1
 main at shop.Till.pay:14: own Local(0)
 > watch Till.balance
 0 store Till.balance
 1 swap Till.balance
 breakpoint: store Till.balance  |  main at shop.Till.pay:15  |  next: store shop.Till@449536.balan…
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

The status line names the watch and the store that the thread is about to execute. `:catch` stops before an exception is thrown, and `:delete N` removes a breakpoint or watch by number.

## Do a fault

`F` lists the faults available at this moment. Because this program uses no files and no network, the list is short: a signal to the process, killing it, and a power failure. A program with sockets or files also includes lost packets, cut links, and failed calls.

<!-- screen till: F -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 FAULTS  available now  line 2 of 5                               │ after 279 steps
 PROCESS  signal or kill
>  signal 0/0/15  the process receives the signal
   kill 0/0       the process is killed (SIGKILL)
 MACHINE  power failure
   power 0        power failure








────────────────────────────────────────────────────────────────────────────────────────────────────
 till.balance = 13: stored by 0/0/1 "other" at shop.Till.pay:15, step 1229
 > restore 1
 main at shop.Till.pay:14: own Local(0)
 > watch Till.balance
 0 store Till.balance
 1 swap Till.balance
 breakpoint: store Till.balance  |  main at shop.Till.pay:15  |  next: store shop.Till@449536.balan…
 enter inject fault  F, esc close  n,s,o,c,i go  N,I,C back  bksp undo  t thread  ? keys  q quit
```

`Enter` triggers the fault under the cursor. `End` moves the cursor to the last line, and `Enter` cuts the power:

<!-- screen till: end enter -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 FAULTS  available now  line 5 of 5                               │ after 280 steps
 PROCESS  signal or kill
   signal 0/0/15  the process receives the signal
   kill 0/0       the process is killed (SIGKILL)
 MACHINE  power failure
>  power 0        power failure








────────────────────────────────────────────────────────────────────────────────────────────────────
 main at shop.Till.pay:14: own Local(0)
 > watch Till.balance
 0 store Till.balance
 1 swap Till.balance
 > faults power 0
 did: power 0 power failure
 step  |  0/0/0 not begun yet  |  did: power 0 power failure  |  next: begins
 enter inject fault  F, esc close  n,s,o,c,i go  N,I,C back  bksp undo  t thread  ? keys  q quit
```

The power fails and the machine restarts. The program starts again, and its first thread has not begun. `Backspace` undoes the fault like any other move, and `Esc` closes the list:

<!-- screen till: backspace escape -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Till.java                                                        │ after 279 steps
     9     private final List<String> names = new ArrayList<>();  │THREADS
    10     private long balance;                                  │▶ main
    11     private int[] coins = {1, 2, 5};                       │STACK
    12                                                            │▶ shop.Till.pay:15
    13     void pay(String who, int amount) {                     │  shop.Till.main:32
    14         long before = balance;                             │VARIABLES
 ▶  15         balance = before + amount;                         │  this = shop.Till@449536
    16                                                            │  who = "main"
    17         names.add(who);                                    │  amount = 2
    18     }                                                      │* before = 1
    19                                                            │  opened = 1
    20     static void refuses(int amount) {                      │MEMORY
    21         try {                                              │  same value in all threads
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 0 store Till.balance
 1 swap Till.balance
 > faults power 0
 did: power 0 power failure
 > undo
 main at shop.Till.pay:15: store shop.Till@449536.balance = 3
 step  |  main at shop.Till.pay:15  |  next: store shop.Till@449536.balance = 3
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

`q` quits the debugger. `:save FILE` writes the session to a file first, and `--load FILE` reopens it.

## A deadlock

`Embrace` starts two threads. Each acquires one lock and then tries to acquire the other's:

```sh
python3 -m determino --source tests/guests/debugged -cp tests/guests/debugged/files Embrace
```

`c` runs the program until no thread can proceed. `:stop-reason` explains why:

<!-- screen embrace: c :stop-reason enter -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 Embrace.java                                                     │ after 15579 steps
     6                                                            │THREADS
     7     static void takes(Object own, Object other) {          │  DestroyJavaVM
     8         synchronized (own) {                               │▶ one
     9             both.countDown();                              │  two
    10             while (both.getCount() > 0) {                  │STACK
    11                 Thread.yield();                            │▶ Embrace.takes:13
    12             }                                              │  Embrace.lambda$main$0:22
 ▶  13             synchronized (other) {                         │VARIABLES
    14                 System.out.println("never");               │  own = java.lang.Object@449752
    15             }                                              │  other = java.lang.Object@449768
    16         }                                                  │  both = java.util.concurrent.Co…
    17     }                                                      │MEMORY
    18                                                            │  same value in all threads
    19     public static void main(String[] args) {               │
──────────────────────────────────────────────────────────────────┴─────────────────────────────────
 begins with
 > stop-reason
 deadlock: 0/0/1 "one", 0/0/2 "two" are waiting for each other
   0/0/1 "one" BLOCKED on java.lang.Object@449768, held by 0/0/2 "two"
   0/0/2 "two" BLOCKED on java.lang.Object@449752, held by 0/0/1 "one"
 deadlock: 0/0/1 "one", 0/0/2 "two" are waiting for each other  |  one at Embrace.takes:13  |  next…
 n next  s into  o out  c continue  i step  r to cursor  b break  N,I,C back  ? keys  q quit
```

The status line reports the deadlock, and the source shows where thread `one` is waiting. `2` shows what each thread waits on and which thread holds it:

<!-- screen embrace 100x14: 2 -->
```console
 1 SOURCE 2 THREADS 3 STEPS 4 MEMORY 5 HEAP 6 COMPILER 7 OS 8 DISK 9 NETWORK 0 STATE tab: more
 THREADS  machine 0 m0  line 3 of 17                              │ after 15579 steps
    ID     NAME           STATE     WAITS ON                 HELD BY    STORES  AT
*   0/0/0  DestroyJavaVM  RUNNABLE                                      0       the JVM's end
>▶  0/0/1  one            BLOCKED   java.lang.Object@449768  0/0/2 two  0       Embrace.takes:13
*   0/0/2  two            BLOCKED   java.lang.Object@449752  0/0/1 one  0       Embrace.takes:13
 STACK of 0/0/1 one  next: lock java.lang.Object@449768
────────────────────────────────────────────────────────────────────────────────────────────────────
 > stop-reason
 deadlock: 0/0/1 "one", 0/0/2 "two" are waiting for each other
   0/0/1 "one" BLOCKED on java.lang.Object@449768, held by 0/0/2 "two"
   0/0/2 "two" BLOCKED on java.lang.Object@449752, held by 0/0/1 "one"
 deadlock: 0/0/1 "one", 0/0/2 "two" are waiting for each other  |  one at Embrace.takes:13  |  next…
 enter select  n,s,o,c,i go  N,I,C back  bksp undo  t thread  M machine  / find  ? keys  q quit
```

`C` goes back to the start, where you can set a breakpoint to catch the threads before they acquire their locks.

## Print a screen without a terminal

`--print` prints the screen as text after processing `--keys`, then exits. For example, this prints the second screen on this page:

```sh
python3 -m determino --source tests/guests/debugged -cp tests/guests/debugged/files \
    --print --size 100x24 --keys "n n n n n" shop.Till
```

- Separate keys with spaces. Named keys are `enter`, `esc`, `tab`, `backspace`, `up`, `down`, `pgup`, `pgdn`, `home`, and `end`.
- A word starting with `:` is a command, and a word starting with `/` is text to find. Both continue to the next `enter`: `--keys ":break Till.pay enter c 5 /shop.Till enter"`.
- `--frames` prints the screen at the start and after each key.

A script or test can read the output. `scripts/debugger_tour.py` generates the screens on this page by sending the named keys, and `scripts/debugger_tour.py --check` checks whether the page is up to date.

The [debugger guide](debugger.md) lists every key and command.
