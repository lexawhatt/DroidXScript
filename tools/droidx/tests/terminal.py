"""Check keyboard exit and PTY hangup on Linux without accessing a real device."""

import fcntl
import os
from pathlib import Path
import pty
import select
import struct
import subprocess
import sys
import tempfile
import termios


def exercise(binary, directory, hangup):
    master, slave = pty.openpty()
    fcntl.ioctl(slave, termios.TIOCSWINSZ, struct.pack("HHHH", 24, 80, 0, 0))
    with subprocess.Popen(
        [binary, "tui"],
        stdin=slave,
        stdout=slave,
        stderr=slave,
        start_new_session=True,
        env=dict(os.environ, PATH=directory + os.pathsep + os.environ["PATH"]),
    ) as child:
        os.close(slave)
        try:
            output = b""
            while b"fixture" not in output:
                if not select.select([master], [], [], 5)[0]:
                    raise TimeoutError("Device list was not displayed")
                output += os.read(master, 4096)
            if hangup:
                os.close(master)
                master = None
            else:
                os.write(master, b"q")
            if child.wait(timeout=3) != 0:
                raise RuntimeError("Terminal exited with an error")
        finally:
            if master is not None:
                os.close(master)
            if child.poll() is None:
                child.kill()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        adb = Path(directory, "adb")
        adb.write_text("#!/bin/sh\necho 'List of devices attached'\necho 'fixture offline'\n")
        adb.chmod(0o700)
        for hangup in (False, True):
            exercise(sys.argv[1], directory, hangup)
        print("Keyboard exit and PTY hangup passed")
