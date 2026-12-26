"""python3 -m determino: a debugger for a world. See `debugger.py`."""
import sys

from .debugger import main

sys.exit(main(sys.argv[1:]))
