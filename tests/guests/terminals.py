"""Runs the guest `Terminals`, or `TerminalCalls` if that is said, at a pseudoterminal of this computer, and types what its
test types. Prints the screen's bytes."""
import fcntl, os, pty, signal, struct, sys, termios, time

CALLS = sys.argv[1:] == ["TerminalCalls"]
TYPED = [("keys? ", "abc")] if CALLS else [("name? ", "Adb\x7fa Lovel\x17Byron\r"), ("password? ", "se\x15cret\r"), ("keys? ", None), ("interrupt? ", "\x03"),
         ("resize? ", (100, 30)), ("end? ", "one\x08\x08\x08tw\x04o\x04\x04")]


def sized(fd, columns, rows):
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", rows, columns, 0, 0))


child, screen = pty.fork()
if not child:
    time.sleep(0.2)
    env = {"PATH": "/usr/bin:/bin", "TERM": "xterm"}
    java = os.path.join(os.environ["JAVA_HOME"], "bin/java")
    os.execve(java, [java, "-Dstdout.encoding=UTF-8", "--enable-native-access=ALL-UNNAMED",
                     "-cp", "on25/classes" if CALLS else "classes", "TerminalCalls" if CALLS else "Terminals"], env)
sized(screen, 80, 24)
modes = termios.tcgetattr(screen)
modes[0] |= 0x4000
termios.tcsetattr(screen, termios.TCSANOW, modes)
seen, left = b"", list(TYPED)
while True:
    try:
        seen += os.read(screen, 4096)
    except OSError:
        break
    if left and seen.endswith(left[0][0].encode()):
        time.sleep(0.3)
        what = left.pop(0)[1]
        if what is None:
            for key in ("a", "\x1b[A", "\r", "\x7f", "q"):
                os.write(screen, key.encode())
                time.sleep(0.2)
        elif isinstance(what, tuple):
            sized(screen, *what)
        else:
            os.write(screen, what.encode())
os.waitpid(child, 0)
sys.stdout.write(seen.decode().replace("\r\n", "\n"))
