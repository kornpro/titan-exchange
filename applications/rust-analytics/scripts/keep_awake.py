"""Optional macOS idle-sleep guard. Socket ownership avoids killing stale PIDs."""
import fcntl
import hashlib
import os
import signal
from pathlib import Path
import platform
import socket
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / '.runtime'
# macOS Unix socket paths are short; hash the checkout to avoid path length limits.
SOCKET = Path('/tmp') / ('titan-awake-' + str(os.getuid()) + '-' + hashlib.sha256(str(ROOT).encode()).hexdigest()[:16] + '.sock')


def request(command):
    try:
        with socket.socket(socket.AF_UNIX) as client:
            client.settimeout(2)
            client.connect(str(SOCKET))
            client.sendall(command.encode())
            return client.recv(1024).decode()
    except (OSError, TimeoutError):
        return None


def running():
    result = subprocess.run(
        ['docker', 'ps', '-q', '--filter', 'label=com.docker.compose.project=titan-rust-analytics',
         '--filter', 'label=com.docker.compose.service=api'],
        capture_output=True, text=True, timeout=10, check=True)
    return bool(result.stdout.strip())


def serve():
    # Release the child and socket on normal termination as well as stop requests.
    def terminate(signum, frame):
        raise SystemExit(0)
    signal.signal(signal.SIGTERM, terminate)
    RUNTIME.mkdir(exist_ok=True)
    # Lock remains owned for the lifetime of this process. A stale file is harmless.
    with (RUNTIME / 'keep-awake.lock').open('a') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        if not running():
            raise RuntimeError('Rust API is not running')
        SOCKET.unlink(missing_ok=True)
        with socket.socket(socket.AF_UNIX) as server:
            server.bind(str(SOCKET))
            os.chmod(SOCKET, 0o600)
            server.listen(4)
            server.settimeout(1)
            child = subprocess.Popen(['/usr/bin/caffeinate', '-i', '-w', str(os.getpid())])
            next_check = time.monotonic() + 10
            errors = 0
            try:
                while child.poll() is None:
                    try:
                        client, _ = server.accept()
                        with client:
                            client.settimeout(2)
                            command = client.recv(64).decode()
                            client.sendall(b'active')
                        if command == 'stop':
                            break
                    except (TimeoutError, OSError):
                        pass
                    if time.monotonic() >= next_check:
                        try:
                            if not running():
                                break
                            errors = 0
                        except (OSError, subprocess.SubprocessError):
                            errors += 1
                            if errors >= 3:
                                break
                        next_check = time.monotonic() + 10
            finally:
                child.terminate()
                child.wait(timeout=5)
                SOCKET.unlink(missing_ok=True)


def main():
    action = sys.argv[1]
    if action == 'serve':
        serve()
    elif action == 'start':
        if platform.system() != 'Darwin':
            raise SystemExit('--keep-awake is supported only on macOS')
        if request('status'):
            print('Idle sleep guard already active')
            return
        RUNTIME.mkdir(exist_ok=True)
        with (RUNTIME / 'keep-awake.log').open('a') as log:
            subprocess.Popen([sys.executable, str(Path(__file__).resolve()), 'serve'],
                             stdin=subprocess.DEVNULL, stdout=log, stderr=log,
                             start_new_session=True, close_fds=True)
        for _ in range(50):
            if request('status'):
                print('Idle sleep guard active (display sleep remains allowed)')
                return
            time.sleep(.1)
        raise SystemExit('Sleep guard failed; inspect .runtime/keep-awake.log')
    elif action == 'stop':
        if request('stop'):
            for _ in range(60):
                if request('status') is None:
                    break
                time.sleep(.1)
            else:
                raise SystemExit('Sleep guard has not stopped; inspect its log')
        print('Idle sleep guard off')
    elif action == 'status':
        print('Idle sleep guard: ' + ('active' if request('status') else 'off'))
    else:
        raise SystemExit('Expected start, stop or status')


if __name__ == '__main__':
    main()
