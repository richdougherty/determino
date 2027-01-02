# Play a server from the script

Test a client against a server that your script plays. Answer each request from Python, hold an answer back, split an answer, or replay what a real server sent.

The program under test connects to a port on another machine in the world. No program runs there. A [scripted process](started-programs.md) accepts the connections and reads what arrives. Your handlers decide what goes back and when. The server's state is ordinary Python state in your script, and every byte that crossed each connection is recorded.

## Answer requests

`AsksLater` connects, sleeps five seconds, sends `request`, and waits at most one second for a line:

```java
import java.io.*;
import java.net.*;

public class AsksLater {
    public static void main(String[] args) throws Exception {
        try (Socket socket = new Socket(args[0], Integer.parseInt(args[1]))) {
            socket.setSoTimeout(1000);
            Thread.sleep(5000);
            socket.getOutputStream().write("ask\n".getBytes());
            try {
                System.out.println("answer: " + new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine());
            } catch (SocketTimeoutException e) {
                System.out.println("no answer within a second");
            }
        }
    }
}
```

Create a `determino.Server` on a port, set `on_data`, and pass the server's address to the program:

```python
import determino

world = determino.World()
server = determino.Server(world, 7000)
server.on_data = lambda connection, data: connection.send(b"here\n")
program = world.java("classes", "AsksLater", arguments=[server.machine.address, "7000"])
world.run()
print(program.console)
print(server.transcript())
```

```text
answer: here

0 <- b'ask\n'
0 -> b'here\n'
```

The handlers are `on_connect(connection)`, `on_data(connection, data)`, and `on_close(connection)`. `connection.unread` collects what arrived, for a handler that waits for a whole message. `server.connections` lists the connections in the order they were accepted. `connection.log` has what each connection carried.

## Hold an answer back

When you set `connection.holding = True`, `send` keeps answers in `connection.held` until you call `connection.release()`. This lets one script test both orders of a race between an answer and a timeout.

```python
world = determino.World()
server = determino.Server(world, 7000)
server.on_connect = lambda connection: setattr(connection, "holding", True)
server.on_data = lambda connection, data: connection.send(b"here\n")
program = world.java("classes", "AsksLater", arguments=[server.machine.address, "7000"])

world.advance_time(5)                      # the program sleeps, then asks
print(server.connections[0].held)
for line in world.where().splitlines()[:2]:
    print(line)
```

```text
[b'here\n']
server: scripted, waits
main: runnable; in AsksLater.main:11
```

The request has arrived, the answer is held, and `main` is in its read. Copy the world and take each branch:

```python
late = world.copy()
late.run()                              # nobody releases the answer: the second passes
print(late.machines[1].console)

server.connections[0].release()
world.run()                             # the answer arrives first
print(program.console)
```

```text
no answer within a second

answer: here
```

`connection.release(1)` sends only the first held answer. This lets a script deliver answers one at a time, or put a step of the program between two of them.

To simulate a slow server, pass a delay in seconds to `send`: `connection.send(b"here\n", delay=0.5)`. The reply is sent once the server machine's clock advances by that amount; the server continues handling other requests in the meantime.

## Drop each reply in turn

A server can carry out a request and lose the connection before its reply arrives. The program cannot tell this apart from a request that never arrived. If it tries again, the server may do the work twice.

`Pays` asks for a price, pays, and asks for the price again. It tries each request up to three times:

```java
import java.io.*;
import java.net.*;

public class Pays {
    static String ask(String[] server, String words) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try (Socket socket = new Socket(server[0], Integer.parseInt(server[1]))) {
                socket.setSoTimeout(1000);
                socket.getOutputStream().write((words + "\n").getBytes());
                String answer = new BufferedReader(new InputStreamReader(socket.getInputStream())).readLine();
                if (answer == null) throw new EOFException("no answer");
                return answer;
            } catch (IOException e) {
                if (attempt == 3) throw e;
            }
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("price: " + ask(args, "price"));
        System.out.println("pay: " + ask(args, "pay 100"));
        System.out.println("price: " + ask(args, "price"));
    }
}
```

`server.each_dropped_reply(outcome)` tests every place where a reply can be lost. It runs the world once with every reply delivered. Then, for each reply of that run, it runs a copy of the world with only that reply dropped and compares the outcomes. `outcome` runs the world it is given and returns what a user would notice, here the payments that the server recorded:

```python
def on_data(connection, data):
    if data.startswith(b"pay"):
        connection.server.paid.append(data)
        connection.send(b"thanks\n")
    else:
        connection.send(b"100\n")

def outcome(world):
    world.run()
    return server.on(world).paid

world = determino.World()
server = determino.Server(world, 7000)
server.paid = []
server.on_data = on_data
program = world.java("classes", "Pays", arguments=[server.machine.address, "7000"])
print(server.each_dropped_reply(outcome))
```

```text
dropped 3 of 3 replies, one per run; 1 differs from the baseline [b'pay 100\n']
without reply 2, b'thanks\n' to b'pay 100\n' on connection 1: [b'pay 100\n', b'pay 100\n']
```

Repeating the price request is harmless, so dropping its reply changes nothing. Dropping the reply to the payment makes the program pay twice.

There is one run per reply, always the same ones, so the cost is known in advance and a difference can be reproduced. The result lists every run in `runs` and those that differ in `different`. To save time:

- Run the world up to the part you want to test first. The runs start from where the world stands, and the world itself does not advance.
- Choose the replies to drop with `only=lambda reply: b"pay" in reply.request`.

By default, the connection stays open after a dropped reply and nothing more arrives on it, so the program needs a timeout to continue. With `close=True`, the server closes the connection instead of replying. One call to `connection.send` counts as one reply.

## Play the client of a server

The other way round, the program under test is the server and the script is its client. `Door` asks for a PIN, allows three attempts, and waits at most 30 seconds for each:

```java
import java.io.*;
import java.net.*;

public class Door {
    public static void main(String[] args) throws IOException {
        try (ServerSocket listener = new ServerSocket(7000); Socket socket = listener.accept()) {
            socket.setSoTimeout(30_000);
            PrintStream out = new PrintStream(socket.getOutputStream(), true);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            out.print("PIN?\n");
            for (int attempts = 0; attempts < 3; attempts++) {
                try {
                    out.print("1234".equals(in.readLine()) ? "open\n" : "wrong\n");
                } catch (SocketTimeoutException e) {
                    out.print("too slow\n");
                    return;
                }
            }
        }
    }
}
```

Run the program until it listens, then connect. `client.request(data)` sends the data, runs the world until nothing more can happen, and returns all bytes that have arrived. Without data, it returns what the server sends by itself:

```python
world = determino.World()
world.java("classes", "Door")
world.run()
client = world.connect_client(7000)
print(client.request())
print(client.request(b"1111\n"))
```

```text
b'PIN?\n'
b'wrong\n'
```

Time stands still during `request`, so no timeout of the server expires while the script waits for a reply. Pass `seconds` to let it advance:

```python
slow = client.on(world.copy())
print(slow.request(seconds=31), slow.ended)
```

```text
b'too slow\n' closed
```

`client.on(copy)` is the same connection in a copy of the world. It lets you try several requests from the same moment without starting the server again:

```python
for attempt in b"1234\n", b"0000\n", b"0000\n0000\n", b"12":
    trial = client.on(world.copy())
    print(attempt, trial.request(attempt), trial.ended)
```

```text
b'1234\n' b'open\n' None
b'0000\n' b'wrong\n' None
b'0000\n0000\n' b'wrong\nwrong\n' closed
b'12' b'' None
```

- `client.ended` says how the server ended the connection: `"closed"`, `"reset"`, or None if it is still open.
- If the server is still busy after `max_steps`, or doesn't read what was sent, `request` raises `NotReached`.
- `client.socket` is the connection itself, for what `request` doesn't do: write part of a request, stop a thread of the server halfway through it with `world.run(until=...)`, or close.
- With several machines in the world, pass the server's: `world.connect_client(7000, machine)`.

## Try every sequence of some messages

Some bugs need messages in an order that no real client uses: a command before the login, or between the two halves of one. `client.each_exchange(messages, depth=2)` sends each message, then each message again after each of these, and lists the replies. Every sequence starts from the same moment, in a copy of the world, so the server starts only once.

`Safe` should give its content only after both the name and the PIN:

```java
import java.io.*;
import java.net.*;

public class Safe {
    public static void main(String[] args) throws IOException {
        try (ServerSocket listener = new ServerSocket(7000); Socket socket = listener.accept()) {
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            String user = null;
            for (String line; (line = in.readLine()) != null; ) {
                String reply = switch (line) {
                    case "NAME anna" -> { user = "anna"; yield "PIN?"; }
                    case "PIN 1234" -> user != null ? "welcome" : "NAME?";
                    case "OPEN" -> user != null ? "gold" : "NAME?";
                    default -> { user = null; yield "wrong"; }
                };
                socket.getOutputStream().write((reply + "\n").getBytes());
            }
        }
    }
}
```

```python
world = determino.World()
world.java("classes", "Safe")
world.run()
client = world.connect_client(7000)
tree = client.each_exchange({"name": b"NAME anna\n", "pin": b"PIN 1234\n", "open": b"OPEN\n"}, depth=2)
print(tree)
```

```text
name: b'PIN?\n'
  name: b'PIN?\n'
  pin: b'welcome\n'
  open: b'gold\n'
pin: b'NAME?\n'
  name: b'PIN?\n'
  pin: b'NAME?\n'
  open: b'NAME?\n'
open: b'NAME?\n'
  name: b'PIN?\n'
  pin: b'NAME?\n'
  open: b'NAME?\n'
```

The fourth line shows the bug: `open` works after the name alone. In a larger tree, let the script look for it. This lists each path on which `open` worked without the PIN:

```python
print([e.path for e in tree if e.reply == b"gold\n" and "pin" not in e.path])
```

```text
[('name', 'open')]
```

- `tree["name", "open"]` is one `Exchange`, and `tree.client_after("name", "open")` is the connection after it, to go on from there.
- A sequence stops where the server ends the connection. If the server does not come to rest, `unreached` says why.
- A message can also be a function that is given the client there and returns the bytes. If the messages depend on a reply, for example because they repeat a token, pass a function in place of the dictionary: it is given the last `Exchange` and returns the messages that follow it.
- `tree.extra_replies(rb"HTTP/1.1 [2-5]")` lists the messages that got more replies than one. The server then read a part of the message as further messages, for example the data of a command that it refused, or the rest of a request's body. The pattern is one that occurs once in each reply.
- The number of sequences grows quickly: 10 messages with a depth of 3 make 1,110. `most` is the limit, 1,000 by default.

## Split a request at every byte

TCP delivers a stream of bytes, not messages. A program usually reads a short request in one piece, but it may also read it in two, divided anywhere. A parser that looks ahead in its buffer works until the bytes it looks for arrive in the next read.

`Commands` ends a command at CR, LF, or both:

```java
import java.io.*;
import java.net.*;

public class Commands {
    public static void main(String[] args) throws IOException {
        try (ServerSocket listener = new ServerSocket(7000); Socket socket = listener.accept()) {
            byte[] buffer = new byte[256];
            StringBuilder command = new StringBuilder();
            for (int n; (n = socket.getInputStream().read(buffer)) > 0; ) {
                for (int i = 0; i < n; i++) {
                    if (buffer[i] != '\r' && buffer[i] != '\n') {
                        command.append((char) buffer[i]);
                        continue;
                    }
                    if (buffer[i] == '\r' && i + 1 < n && buffer[i + 1] == '\n') i++;
                    socket.getOutputStream().write(("<" + command + ">").getBytes());
                    command.setLength(0);
                }
            }
        }
    }
}
```

Here the program is the server, and the script is its [client](#play-the-client-of-a-server). `client.socket.each_split(data, outcome)` writes the data in one piece, then once for each place to divide it, and once with every byte by itself. The program reads each part before the next one is written. `outcome` runs the world it is given and returns what the client would notice, here the replies:

```python
world = determino.World()
program = world.java("classes", "Commands")
world.run()
client = world.connect_client(7000)

def outcome(world):
    return client.on(world).request()

print(client.socket.each_split(b"GET\r\nSET\r\n", outcome))
```

```text
split 10 bytes in 10 ways, one per run; 3 differ from the baseline b'<GET><SET>'
at 4: b'<GET><><SET>'
at 9: b'<GET><SET><>'
at every byte: b'<GET><><SET><>'
first: b'GET\r' | b'\nSET\r\n'
```

When a line end is divided, the program reads the LF as an empty command. The last line shows the data around the first split that made a difference.

- With `cuts=2` there is also a run for each pair of places. That is 36 runs more for 10 bytes and 4,851 for 100, so choose the places with `at=[4, 9]` if the data is long.
- With `truncate=True` the connection is closed after the first part instead, which shows what the program does with half a request.
- `connection.each_split` does the same for what a `Server` sends to the program.

## See what went over a connection

`world.observe()` makes the world record each TCP read and write: which thread, at which line of the program, and which bytes. `world.traffic()` returns the entries in step order. `world.traffic(7000)` returns only entries for connections with that port at either end.

```python
world = determino.World()
server = determino.Server(world, 7000)
server.on_data = lambda connection, data: connection.send(b"here\n")
program = world.java("classes", "AsksLater", arguments=[server.machine.address, "7000"])

world.observe()
world.run()
for entry in world.traffic():
    print("wrote" if entry.sent else "read ", entry.data, "by", entry.shown.split(",")[0])
```

```text
wrote b'ask\n' by 1/0/0 "main" at AsksLater.main:9
read  b'ask\n' by 0/0/0 "server"
wrote b'here\n' by 0/0/0 "server"
read  b'here\n' by 1/0/0 "main" at AsksLater.main:11
```

Each entry is one side's view of one read or write: `0/0/0` is the played server, and `1/0/0` the program's `main`, named with the line of the program that called the read or write. A message appears once where it was written and once where it was read, so a write with no matching read is a message that is still on its way or was never read. `print(entry)` shows the whole entry with both addresses and the step: `10.0.0.2:32768 -> 10.0.0.1:7000 b'ask\n'  1/0/0 "main" at AsksLater.main:9, step 314207`.

A run can also stop at the socket itself. `"writes socket 7000"` and `"reads socket"` are [points](../reference/points-and-steps.md): the run ends before the thread writes or reads.

```python
world = determino.World()
server = determino.Server(world, 7000)
program = world.java("classes", "AsksLater", arguments=[server.machine.address, "7000"])

main = world.run(until="writes socket 7000").thread
print(main.calls[-2])
```

```text
AsksLater.main:9
```

## Play a UDP peer

`determino.DatagramPeer` does the same for datagrams (UDP). This program asks up to three times:

```java
import java.net.*;

public class Ask {
    public static void main(String[] args) throws Exception {
        try (DatagramSocket socket = new DatagramSocket()) {
            InetSocketAddress server = new InetSocketAddress(args[0], 5353);
            socket.setSoTimeout(1000);
            for (int attempt = 1; attempt <= 3; attempt++) {
                socket.send(new DatagramPacket("ask".getBytes(), 3, server));
                DatagramPacket answer = new DatagramPacket(new byte[100], 100);
                try {
                    socket.receive(answer);
                    System.out.println("attempt " + attempt + ": " + new String(answer.getData(), 0, answer.getLength()));
                    return;
                } catch (SocketTimeoutException e) {
                    System.out.println("attempt " + attempt + ": no answer");
                }
            }
        }
    }
}
```

The peer does not reply to the first datagram:

```python
import determino

world = determino.World()
peer = determino.DatagramPeer(world, 5353)
seen = []

def on_datagram(data, sender):
    seen.append(data)
    if len(seen) == 2:
        peer.send(b"the answer", sender)

peer.on_datagram = on_datagram
program = world.java("classes", "Ask", arguments=[peer.machine.address])
world.run()
print(program.console)
```

```text
attempt 1: no answer
attempt 2: the answer
```

A UDP sender address can be spoofed. `world.inject_datagram(data, sender, receiver)` injects a datagram with any sender address. Here a datagram from an unknown sender arrives before the peer's reply, and `Ask` accepts it without checking who sent it:

```python
import determino

world = determino.World()
peer = determino.DatagramPeer(world, 5353)

def on_datagram(data, sender):
    world.inject_datagram(b"from elsewhere", ("203.0.113.9", 53), sender)
    peer.send(b"the answer", sender)

peer.on_datagram = on_datagram
program = world.java("classes", "Ask", arguments=[peer.machine.address])
world.run()
print(program.console)
```

```text
attempt 1: from elsewhere
```

`peer.log` holds the datagrams in both directions. To resend a datagram, inject it from the log again. Both kinds arrive by a network step, so a script can also reorder, lose, damage or duplicate them like any other datagram.

## Copies and the debugger

A copy of the world gets its own server, with the same connections, logs, held answers, and copies of the attributes that your handlers keep on the server. `server.on(copy)` returns it:

```python
print(server.on(late).transcript())
```

```text
0 <- b'ask\n'
```

Keep handler state on the server object (`server.seen = []`) rather than in variables that a lambda closes over, so each copy has its own state.

`determino.debug(world)` opens the [debugger](debugger.md) on a world that a script built, with the played server attached. The thread list names the server as `server (played by the script)`, and the debugger starts on a thread of the program. `back` and `restore` work because the debugger goes back by copies. A world with a played server cannot rewind in itself (`world.undo()`, `world.back_to(...)`), because the script's state would not rewind with it. Keep a copy instead.

## Replay a recorded server

`python3 -m determino.record LISTEN_PORT SERVER_PORT FILE` runs a proxy between a real client and a real server on your computer. It writes what each side sent, in order, to `FILE`:

```sh
python3 -m determino.record 3399 3306 session.json      # then run the real client against port 3399
```

A recording is a list of connections. Each connection is a list of `["c" or "s", hex]` chunks. This one is written by hand to keep the sample complete: the client asks, and the server answers with one line.

```python
import json

with open("session.json", "w") as f:
    json.dump([[["c", b"ask\n".hex()], ["s", b"a recorded answer\n".hex()]]], f)
```

`determino.Replayed` plays the server's side of a recording in a world:

```python
world = determino.World()
recorded = determino.Replayed(world, 7000, "session.json", determino.lines)
program = world.java("classes", "AsksLater", arguments=[recorded.machine.address, "7000"])
world.run()
print(program.console)
```

```text
answer: a recorded answer
```

The server counts the client's requests rather than comparing them, because requests differ between runs (process ids, names, times). What the server sent after the client's n-th message is sent after the n-th again. A function defines where one message of the protocol ends: `determino.mysql_packets` (the default) for the MySQL protocol, `determino.lines` for protocols of lines, or your own.

To hold replies back from some point on, set `hold_from` to the number of an exchange. `exchange_containing` finds it by what the recorded client sent:

```python
world = determino.World()
recorded = determino.Replayed(world, 7000, "session.json", determino.lines)
recorded.hold_from = recorded.exchange_containing("ask")
program = world.java("classes", "AsksLater", arguments=[recorded.machine.address, "7000"])
world.advance_time(5)
print(recorded.connections[0].held)
recorded.connections[0].release(1)      # let one message of the answer go
world.run()
print(program.console)
```

```text
[b'a recorded answer\n']
answer: a recorded answer
```

In Java, `replay` takes the number of the exchange from which replies are held:

```java
Recording session = Recording.read(Path.of("session.json"), Recording::lines);
Server server = world.server(7000).replay(session, session.exchangeContaining("ask"));
// ... run, then let one message of the answer go:
server.connections().get(0).release(1);
```

`java -cp determino.jar nz.rd.determino.world.Recording 3399 3306 session.json` records without Python.

A replayed server knows only the recorded conversation. If the program takes a path that the real client did not take, the server sends nothing more. The run stops with the program waiting, and `world.where()` shows where.

## Scheduling of the scripted server

The server's scripted process waits, as a real server does in `epoll_wait`, until its listener or one of its connections has something to read. It wakes by a step of its own (listed by `world.possible_steps()`), and a run then calls the server's handlers before doing anything else. Time moves only when nothing else can happen, so an answer that is due arrives before a timeout that would give up on it.

Hold the server like any thread to delay everything it does: `world.run(hold=[server.process.main])`.

You can build other played parts on the same two calls. `process.wait_on(watcher)` makes a scripted process wait for the files that a watcher watches. `world.attach(process, act)` makes every run call `act` when the process wakes. See [`ScriptedProcess`](../reference/python.md#scriptedprocess) and [`World.attach`](../reference/python.md#world).

## See also

- [Script the programs that yours starts](started-programs.md): scripted processes
- [Run several machines](several-machines.md): partitions and clocks between the program and the server
- [Write tests](tests.md): points, holds, and how a run ended
