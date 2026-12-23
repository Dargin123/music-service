from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
from unittest.mock import patch

from django.contrib.auth import get_user_model
from django.test import SimpleTestCase, TestCase

from deploy.check_disk import check, write_snapshot, GIB
from core.disk import disk_status


class DiskCheckTests(SimpleTestCase):
    def snapshot(self, total, free, inodes=1000000):
        with patch('deploy.check_disk.shutil.disk_usage', return_value=SimpleNamespace(
            total=total*GIB, free=free*GIB, used=(total-free)*GIB)), patch(
                'deploy.check_disk.os.statvfs', create=True, return_value=SimpleNamespace(f_files=1000000, f_favail=inodes)):
            return check('.')

    def test_absolute_percentage_and_inode_thresholds(self):
        for total,free,inodes,status in [(500,400,1000000,'ok'),(100,30,1000000,'ok'),
                                         (100,29,1000000,'warning'),(100,9,1000000,'critical'),
                                         (1000,60,1000000,'warning'),(1000,40,1000000,'critical'),
                                         (500,400,20000,'warning'),(500,400,5000,'critical')]:
            self.assertEqual(self.snapshot(total,free,inodes)['status'],status)
        with self.assertRaises(ValueError):
            check('.',warning_gib=5,critical_gib=10)

    def test_atomic_write_failure_keeps_previous_snapshot(self):
        with tempfile.TemporaryDirectory() as folder:
            target=Path(folder)/'disk.json'
            write_snapshot(target,{'status':'ok'})
            self.assertEqual(json.loads(target.read_text())['status'],'ok')
            with patch('deploy.check_disk.os.replace',side_effect=OSError('full disk')):
                with self.assertRaises(OSError):
                    write_snapshot(target,{'status':'critical'})
            self.assertEqual(json.loads(target.read_text())['status'],'ok')
            self.assertEqual(list(Path(folder).iterdir()),[target])


class DiskStatusTests(TestCase):
    def setUp(self):
        self.folder=tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.path=Path(self.folder.name)/'disk.json'
        override=self.settings(MUSIC_DISK_STATUS_FILE=self.path)
        override.enable()
        self.addCleanup(override.disable)
        self.staff=get_user_model().objects.create_user('disk-admin',is_staff=True)
        self.listener=get_user_model().objects.create_user('disk-listener')

    def snapshot(self,status='ok',minutes=0):
        data={'version':1,'status':status,'total_bytes':500*GIB,'used_bytes':65*GIB,'free_bytes':435*GIB,
              'checked_at':(datetime.now(timezone.utc)-timedelta(minutes=minutes)).isoformat()}
        self.path.write_text(json.dumps(data),encoding='utf-8')

    def test_privacy_and_read_only_endpoints(self):
        self.snapshot()
        self.assertEqual(self.client.get('/api/v1/server/disk/').status_code,401)
        self.client.force_login(self.listener)
        self.assertEqual(self.client.get('/api/v1/server/disk/').status_code,403)
        self.assertEqual(self.client.get('/server-status/').status_code,403)
        self.assertNotContains(self.client.get('/'),'id="disk-warning"')
        self.client.force_login(self.staff)
        response=self.client.get('/api/v1/server/disk/')
        self.assertEqual(response.status_code,200)
        self.assertIn('no-store',response['Cache-Control'])
        self.assertEqual(response.json()['status'],'ok')
        self.assertNotIn(str(self.path),response.content.decode())
        self.assertContains(self.client.get('/server-status/'),'Свободно')
        self.assertContains(self.client.get('/'),'id="disk-warning"')
        self.assertEqual(self.client.post('/api/v1/server/disk/').status_code,405)

    def test_missing_corrupt_future_and_stale_snapshots_are_not_healthy(self):
        self.assertTrue(disk_status()['stale'])
        for value in ('not json','{}','[]','null','x'*20000):
            self.path.write_text(value,encoding='utf-8')
            self.assertTrue(disk_status()['stale'])
        self.snapshot(minutes=16)
        self.assertTrue(disk_status()['stale'])
        self.snapshot(minutes=-10)
        self.assertTrue(disk_status()['stale'])

    def test_warning_critical_and_recovery_banner(self):
        self.client.force_login(self.staff)
        for status in ('warning','critical'):
            self.snapshot(status=status)
            self.assertEqual(self.client.get('/api/v1/server/disk/').json()['status'],status)
            self.assertNotContains(self.client.get('/'),'role="status" hidden><span>')
        self.snapshot()
        response=self.client.get('/')
        self.assertContains(response,'role="status" hidden><span>')
        self.assertFalse(disk_status()['stale'])
