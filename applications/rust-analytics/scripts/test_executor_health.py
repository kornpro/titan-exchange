import subprocess
import tempfile
from pathlib import Path
import unittest
from executor_health import check
from unittest.mock import patch
import keep_awake


class HealthTest(unittest.TestCase):
    def rows(self, age=5):
        return [{'host': h, 'last_seen': (1000-age)*1000} for h in ('executor-1', 'executor-2')]

    def test_expected_hosts_and_freshness(self):
        self.assertTrue(check(self.rows(), 1000)[0])
        self.assertFalse(check(self.rows(180), 1000)[0])
        self.assertFalse(check(self.rows(-10), 1000)[0])
        self.assertFalse(check(self.rows()[:1]*2, 1000)[0])
        self.assertFalse(check([{'host':'unknown','last_seen':1000000}]*2, 1000)[0])
        self.assertFalse(check([{'host':'executor-1','last_seen':'bad'}], 1000)[0])
        self.assertTrue(check({'executors': self.rows()+self.rows(500)}, 1000)[0])

    def test_stale_control_path_does_not_kill_pid(self):
        with patch.object(keep_awake, 'SOCKET', '/tmp/titan-nonexistent-test.sock'):
            self.assertIsNone(keep_awake.request('stop'))

    def test_non_mac_rejected(self):
        with patch('sys.argv',['guard','start']), patch('platform.system',return_value='Linux'):
            with self.assertRaises(SystemExit):
                keep_awake.main()

    def test_duplicate_start_does_not_spawn(self):
        with patch('sys.argv',['guard','start']), patch('platform.system',return_value='Darwin'), patch.object(keep_awake,'request',return_value='active'), patch('subprocess.Popen') as spawn:
            keep_awake.main()
            spawn.assert_not_called()


class LauncherTest(unittest.TestCase):
    def test_invalid_restart_option_does_not_stop_services(self):
        launcher = Path(__file__).resolve().parents[1] / 'dev.sh'
        result = subprocess.run(['bash', str(launcher), 'restart', '--wrong'], capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)
        self.assertIn('Expected up/restart', result.stdout)

    def test_failed_start_releases_guard(self):
        launcher = Path(__file__).resolve().parents[1] / 'dev.sh'
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'scripts').mkdir()
            (root / 'dev.sh').write_text(launcher.read_text())
            (root / 'scripts/bootstrap.sh').write_text('exit 9\n')
            (root / 'scripts/keep_awake.py').write_text(
                "from pathlib import Path; import sys; Path('cleanup.txt').write_text(sys.argv[1])")
            result = subprocess.run(['bash', str(root / 'dev.sh'), 'up'], capture_output=True, text=True)
            self.assertEqual(result.returncode, 9)
            self.assertEqual((root / 'cleanup.txt').read_text(), 'stop')


if __name__ == '__main__':
    unittest.main()
