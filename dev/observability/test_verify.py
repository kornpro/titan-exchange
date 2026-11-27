import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from verify import assert_same_logs, source_documents, wait_matching_documents


class VerifySourcesTest(unittest.TestCase):
    def test_refreshes_source_when_worker_logs_arrive_during_index_wait(self):
        app = {'uuid': 'root', 'sequence': 1, 'message': 'HTTP_STARTED'}
        worker = {'uuid': 'child', 'sequence': 1, 'message': 'ANALYTICS'}
        complete = [app, worker]
        with patch('verify.source_documents', side_effect=[[app], complete, complete, complete]), \
                patch('verify.documents', return_value=complete), patch('verify.time.sleep'):
            source, indexed = wait_matching_documents('root', attempts=4)
        self.assertEqual(complete, source)
        self.assertEqual(complete, indexed)

    def test_missing_indexed_log_never_becomes_success(self):
        app = {'uuid': 'root', 'sequence': 1, 'message': 'HTTP_STARTED'}
        with patch('verify.source_documents', return_value=[app]), \
                patch('verify.documents', return_value=[]), patch('verify.time.sleep'):
            with self.assertRaises(AssertionError):
                wait_matching_documents('root', attempts=3)

    def test_reads_app_and_worker_trace_without_unrelated_events(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'analytics-logs').mkdir()
            app = {'root_uuid': 'root', 'uuid': 'root', 'sequence': 1, 'message': 'HTTP_STARTED'}
            trace = {'root_uuid': 'root', 'uuid': 'child', 'parent_uuid': 'root', 'sequence': '1'}
            worker = {'mdc': trace, 'message': 'ANALYTICS stage=STREAM_ACCEPTED'}
            unrelated = {'mdc': {**trace, 'root_uuid': 'other'}, 'message': 'unrelated'}
            (root / 'app.log').write_text('Spring banner\n' + json.dumps(app) + '\n')
            (root / 'analytics-logs/streams.json').write_text(
                json.dumps(worker) + '\n' + json.dumps(unrelated) + '\n')
            source = source_documents('root', root)
            indexed = [app, {**trace, 'sequence': 1, 'message': worker['message']}]
            self.assertEqual(2, len(source))
            assert_same_logs(source, indexed)
            self.assertEqual('root', source[1]['parent_uuid'])
            for broken in (indexed[:1], indexed + [indexed[1]],
                           [app, {**indexed[1], 'message': 'changed'}]):
                with self.assertRaises(AssertionError):
                    assert_same_logs(source, broken)

    def test_app_only_environment_does_not_require_analytics_folder(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / 'app.log').write_text('{}\n')
            self.assertEqual([], source_documents('root', root))


if __name__ == '__main__':
    unittest.main()
