"""macOS-only lifecycle check with a fake service flag, no Docker or real app changes."""
import os
from pathlib import Path
import platform
import socket
import subprocess
import sys
import tempfile
import time
import unittest


@unittest.skipUnless(platform.system() == 'Darwin', 'macOS caffeinate required')
class GuardLifecycleTest(unittest.TestCase):
    def test_detached_duplicate_and_service_shutdown(self):
        with tempfile.TemporaryDirectory(prefix='titan-guard-', dir='/tmp') as folder:
            root = Path(folder)
            flag = root / 'running'
            flag.touch()
            control = root / 'control.sock'
            code = '''import sys
from pathlib import Path
import keep_awake as g
g.RUNTIME=Path(sys.argv[1]); g.SOCKET=g.RUNTIME/'control.sock'
g.running=lambda: (g.RUNTIME/'running').exists()
g.serve()
'''
            env = dict(os.environ, PYTHONPATH=str(Path(__file__).resolve().parent))
            command = [sys.executable, '-c', code, str(root)]
            process = subprocess.Popen(command, env=env, start_new_session=True)
            try:
                deadline = time.monotonic() + 5
                while not control.exists() and time.monotonic() < deadline:
                    time.sleep(.1)
                with socket.socket(socket.AF_UNIX) as client:
                    client.settimeout(2)
                    client.connect(str(control))
                    client.sendall(b'status')
                    self.assertEqual(client.recv(20), b'active')
                # A second daemon exits, leaving the original lock owner alive.
                subprocess.run(command, env=env, check=True, timeout=5)
                self.assertIsNone(process.poll())
                flag.unlink()
                self.assertEqual(process.wait(timeout=15), 0)
                self.assertFalse(control.exists())
            finally:
                if process.poll() is None:
                    process.terminate()
                    process.wait(timeout=5)


if __name__ == '__main__':
    unittest.main()
