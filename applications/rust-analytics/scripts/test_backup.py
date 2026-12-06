import io
import json
from pathlib import Path
import sqlite3
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import backup
from backup_files import digest, extract, inventory, normalize_database, verify
from backup import new_target


class BackupTest(unittest.TestCase):
    def fixture(self, root):
        for name in ('state', 'snapshots', 'data'):
            (root/name).mkdir()
        schema = Path(__file__).resolve().parents[1]/'crates/job-store/src/schema.sql'
        with sqlite3.connect(root/'state/jobs.db') as db:
            db.executescript(schema.read_text())
            db.execute("INSERT INTO jobs(id,request_id,dataset,format,snapshot,status,result) VALUES('job-1','request-1','demo','csv','/snapshots/job-1','SUCCEEDED','{\"amount\":\"1.00000000\"}')")
        snapshot = root/'snapshots/job-1'
        (snapshot/'data').mkdir(parents=True)
        data = snapshot/'data/input.csv'
        data.write_text('a,b\n1,2\n')
        (snapshot/'manifest.json').write_text(json.dumps({'format':'csv','bytes':data.stat().st_size,'files':[{'name':'input.csv','bytes':data.stat().st_size,'sha256':digest(data)}]}))
        normalize_database(root)
        (root/'backup.json').write_text(json.dumps({'version':1,'complete':True,'jobs':1,'files':inventory(root)}))

    def test_result_and_snapshot_restored_then_corruption_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);self.fixture(root)
            manifest,rows=verify(root)
            self.assertEqual(json.loads(next(rows)['result'])['amount'],'1.00000000')
            (root/'snapshots/job-1/data/input.csv').write_text('damaged')
            with self.assertRaisesRegex(ValueError,'SHA-256'):
                verify(root)

    def test_missing_snapshot_rejected_even_with_updated_inventory(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);self.fixture(root)
            (root/'snapshots/job-1/data/input.csv').unlink()
            m=json.loads((root/'backup.json').read_text());m['files']=inventory(root)
            (root/'backup.json').write_text(json.dumps(m))
            with self.assertRaisesRegex(ValueError,'input missing'):
                verify(root)

    def test_existing_target_not_overwritten(self):
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaisesRegex(ValueError,'already exists'):
                new_target(Path(temp))

    def test_archive_parent_and_symlink_rejected(self):
        for name, kind in [('../escape',tarfile.REGTYPE),('link',tarfile.SYMTYPE)]:
            with self.subTest(name=name), tempfile.TemporaryDirectory() as temp:
                stream=io.BytesIO()
                with tarfile.open(fileobj=stream,mode='w') as archive:
                    entry=tarfile.TarInfo(name);entry.type=kind;entry.linkname='/etc/passwd'
                    archive.addfile(entry)
                stream.seek(0)
                with self.assertRaises(ValueError):
                    extract(stream,Path(temp)/'out')

    def test_valid_archive_extracted(self):
        with tempfile.TemporaryDirectory() as temp:
            stream=io.BytesIO()
            with tarfile.open(fileobj=stream,mode='w') as archive:
                entry=tarfile.TarInfo('./file');entry.size=2
                archive.addfile(entry,io.BytesIO(b'ok'))
            stream.seek(0);extract(stream,Path(temp)/'out')
            self.assertEqual((Path(temp)/'out/file').read_bytes(),b'ok')


class BackupRecoveryTest(unittest.TestCase):
    def test_copy_failure_resumes_original_service_and_sleep_guard(self):
        container = {'Id': 'api-id', 'Image':'image-id', 'Config': {'Labels': {
            'com.docker.compose.service':'api'}}, 'State': {'Running':True, 'Paused':False, 'Restarting':False},
            'Mounts':[{'Name':v,'Destination':'/'+k} for k,v in backup.VOLUMES.items()]}
        stopped = dict(container, State={'Running':False})
        calls=[]
        inspections=0
        def run(args, **kwargs):
            nonlocal inspections
            calls.append(args)
            if args[-3:] == ['ps','-a','-q']:
                return 'api-id'
            if args[:2] == ['docker','inspect']:
                inspections+=1
                return json.dumps([container if inspections==1 else stopped])
            return ''
        with tempfile.TemporaryDirectory() as temp, patch.object(backup,'command',side_effect=run), patch.object(backup.keep_awake,'request',return_value='active'), patch.object(backup,'copy_volume',side_effect=OSError('disk full')):
            with self.assertRaisesRegex(OSError,'disk full'):
                backup.backup(Path(temp)/'bundle')
            self.assertFalse((Path(temp)/'bundle').exists())
            self.assertTrue(any('start' in c and '--wait' in c for c in calls))
            self.assertEqual(calls[-1][-1], 'start')

    def test_restore_compose_keeps_source_separate_and_allows_new_snapshots(self):
        template={'name':'original','volumes':{'state':{}},'services':{
            'api':{'environment':{},'volumes':[{'target':'/state'},{'target':'/snapshots'},{'target':'/data'}]},
            'executor-1':{'volumes':[{'target':'/snapshots'},{'target':'/data'}]},
            'storage-init':{'volumes':[{'target':'/state'}]}}}
        with tempfile.TemporaryDirectory() as temp, patch.object(backup,'command',return_value=json.dumps(template)):
            backup.write_restore_compose(Path(temp))
            config=json.loads((Path(temp)/'compose.json').read_text())
            self.assertNotEqual(config['name'],'original')
            api=config['services']['api']
            mounts={m['target']:m for m in api['volumes']}
            self.assertFalse(mounts['/snapshots']['read_only'])
            self.assertTrue(mounts['/data']['read_only'])
            self.assertEqual(api['environment']['WORKER_ENABLED'],'${WORKER_ENABLED:-false}')
            self.assertIn(':-0}',api['ports'][0])
            self.assertTrue(config['services']['executor-1']['volumes'][0]['read_only'])

    def test_corrupt_backup_does_not_start_docker(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(backup,'command') as docker:
            root=Path(temp); BackupTest().fixture(root)
            (root/'data/extra').write_text('unexpected')
            with self.assertRaises(ValueError):
                backup.restore(root,root/'target')
            docker.assert_not_called()


if __name__=='__main__':
    unittest.main()
