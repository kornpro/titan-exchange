"""이번 실행에서 만든 컨테이너만 다루는 격리 HA 실습 도구."""
import json
import subprocess
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
OUTPUT = ROOT / 'dev/runtime/ha-infrastructure'


def command(*args, input=None, timeout=60):
    result = subprocess.run(args, input=input, text=True, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f'{args[:3]}: {result.stdout[-3000:]}')
    return result.stdout.strip()


def wait(check, seconds=60):
    deadline = time.monotonic() + seconds
    last = None
    while time.monotonic() < deadline:
        try:
            value = check()
            if value:
                return value
        except (RuntimeError, subprocess.TimeoutExpired) as error:
            last = error
        time.sleep(.5)
    raise TimeoutError(f'조건 확인 시간 초과: {last}')


class Lab:
    def __init__(self, kind):
        self.id = 'titan-ha-' + kind + '-' + uuid.uuid4().hex[:10]
        self.names = []
        self.report = {'kind': kind, 'checks': [], 'scope': 'single-host process failure'}

    def __enter__(self):
        command('docker', 'network', 'create', '--internal', self.id)
        return self

    def create(self, short, image, *args, options=()):
        name = self.id + '-' + short
        command('docker', 'create', '--name', name, '--label', 'titan.ha.lab=' + self.id,
                '--network', self.id, '--network-alias', short, *options, image, *args)
        self.names.append(name)
        return name

    def start(self, name):
        command('docker', 'start', name)

    def exec(self, name, *args, input=None, timeout=60):
        return command('docker', 'exec', '-i', name, *args, input=input, timeout=timeout)

    def ip(self, name):
        data = json.loads(command('docker', 'inspect', name))[0]
        return data['NetworkSettings']['Networks'][self.id]['IPAddress']

    def fence(self, name):
        # 이 실행의 노드인지 확인하고, 종료를 확인하지 못하면 승격하지 않습니다.
        data = json.loads(command('docker', 'inspect', name))[0]
        if data['Config']['Labels'].get('titan.ha.lab') != self.id or name not in self.names:
            raise ValueError('이 실행에서 만든 노드만 차단할 수 있습니다.')
        command('docker', 'rm', '-f', '-v', name)
        # 컨테이너 자체가 없어야 자동 재시작으로 옛 주 DB가 돌아올 수 없습니다.
        remaining = command('docker', 'ps', '-a', '--filter', 'name=^/' + name + '$', '-q')
        if remaining:
            raise RuntimeError('이전 주 서버 차단을 확인하지 못했습니다.')
        self.names.remove(name)

    def checked(self, name, **values):
        self.report['checks'].append({'name': name, **values})
        print(name, values, flush=True)

    def __exit__(self, kind, error, traceback):
        OUTPUT.mkdir(parents=True, exist_ok=True)
        self.report['passed'] = error is None
        if error:
            self.report['error'] = str(error)
            for name in self.names:
                log = subprocess.run(['docker', 'logs', '--tail', '60', name], text=True,
                                     stdout=subprocess.PIPE, stderr=subprocess.STDOUT).stdout
                (OUTPUT / (name + '.log')).write_text(log)
        (OUTPUT / (self.report['kind'] + '.json')).write_text(json.dumps(self.report, indent=2))
        for name in reversed(self.names):
            command('docker', 'rm', '-f', '-v', name)
        command('docker', 'network', 'rm', self.id)
