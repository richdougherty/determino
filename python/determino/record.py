"""python3 -m determino.record LISTEN_PORT SERVER_PORT FILE: records what real clients and a real server on this
computer say to each other, for `determino.Replayed`."""
import sys

from ._replayed import record

if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    record(int(sys.argv[1]), int(sys.argv[2]), sys.argv[3])
