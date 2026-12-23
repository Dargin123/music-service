from io import StringIO
import os
from pathlib import Path
import tempfile
import time

from django.contrib.auth import get_user_model
from django.core.files.base import ContentFile
from django.core.files.storage import default_storage
from django.core.management import call_command
from django.db import transaction
from django.test import TestCase, TransactionTestCase, override_settings

from library.models import Playlist
from .models import Track, TrackLike


class TrackFileCleanupTests(TestCase):
    def setUp(self):
        self.media = tempfile.TemporaryDirectory()
        self.addCleanup(self.media.cleanup)
        settings = override_settings(MEDIA_ROOT=self.media.name)
        settings.enable()
        self.addCleanup(settings.disable)

    def track(self, **kwargs):
        return Track.objects.create(**(dict(title='Track', artist='Artist', duration=1,
                                          sha256=str(Track.objects.count()),
                                          audio=ContentFile(b'audio', name='song.mp3'),
                                          cover=ContentFile(b'cover', name='cover.png')) | kwargs))

    def test_instance_and_bulk_delete_remove_audio_cover_and_related_rows_after_commit(self):
        for bulk in (False, True):
            track = self.track()
            paths = [Path(track.audio.path), Path(track.cover.path)]
            user = get_user_model().objects.create_user(f'user-{bulk}')
            TrackLike.objects.create(track=track, user=user)
            with self.captureOnCommitCallbacks(execute=True):
                if bulk:
                    Track.objects.filter(pk=track.pk).delete()
                else:
                    track.delete()
                self.assertTrue(all(path.exists() for path in paths))
            self.assertTrue(all(not path.exists() for path in paths))
            self.assertFalse(TrackLike.objects.filter(user=user).exists())

    def test_replacement_keeps_identity_and_new_files(self):
        track = self.track()
        old = [Path(track.audio.path), Path(track.cover.path)]
        pk = track.pk
        with self.captureOnCommitCallbacks(execute=True):
            track.audio = ContentFile(b'new audio', name='new.mp3')
            track.cover = ContentFile(b'new cover', name='new.png')
            track.save()
        self.assertEqual(track.pk, pk)
        self.assertTrue(all(not path.exists() for path in old))
        self.assertEqual(track.audio.read(), b'new audio')
        self.assertEqual(track.cover.read(), b'new cover')
        track.audio.close()
        track.cover.close()

    def test_rollback_retains_original_files_and_database_reference(self):
        track = self.track()
        pk, old_name = track.pk, track.audio.name
        path = Path(track.audio.path)
        with self.captureOnCommitCallbacks(execute=True):
            with self.assertRaises(ValueError), transaction.atomic():
                track.delete()
                raise ValueError('rollback')
        self.assertTrue(path.exists())
        self.assertEqual(Track.objects.get(pk=pk).audio.name, old_name)
        track = Track.objects.get(pk=pk)
        with self.captureOnCommitCallbacks(execute=True):
            with self.assertRaises(ValueError), transaction.atomic():
                track.audio = ContentFile(b'replacement', name='replacement.mp3')
                track.save()
                raise ValueError('rollback')
        self.assertTrue(path.exists())
        self.assertEqual(Track.objects.get(pk=pk).audio.name, old_name)

    def test_shared_files_and_metadata_only_updates_are_preserved(self):
        first = self.track()
        second = self.track(audio=first.audio.name, cover=first.cover.name)
        audio, cover = Path(first.audio.path), Path(first.cover.path)
        with self.captureOnCommitCallbacks(execute=True):
            first.delete()
        self.assertTrue(audio.exists())
        self.assertTrue(cover.exists())
        user = get_user_model().objects.create_user('playlist-owner')
        Playlist.objects.create(owner=user, title='Shared image', cover=second.cover.name)
        with self.captureOnCommitCallbacks(execute=True):
            second.title = 'Updated'
            second.save(update_fields=['title'])
        self.assertTrue(audio.exists())
        with self.captureOnCommitCallbacks(execute=True):
            second.delete()
        self.assertFalse(audio.exists())
        self.assertTrue(cover.exists())

    def test_dry_run_cleanup_protects_referenced_recent_files_and_archives(self):
        track = self.track()
        orphan = default_storage.save('tracks/orphan.mp3', ContentFile(b'orphan'))
        recent = default_storage.save('tracks/recent.mp3', ContentFile(b'recent'))
        ignored = default_storage.save('server-files/archive.mp3', ContentFile(b'archive'))
        playlist = default_storage.save('covers/playlists/unused.png', ContentFile(b'playlist'))
        old = time.time() - 7200
        os.utime(default_storage.path(orphan), (old, old))
        output = StringIO()
        call_command('cleanup_media', stdout=output)
        self.assertIn('Candidates=1', output.getvalue())
        self.assertTrue(default_storage.exists(orphan))
        call_command('cleanup_media', apply=True, stdout=StringIO())
        self.assertFalse(default_storage.exists(orphan))
        for name in (track.audio.name, track.cover.name, recent, ignored, playlist):
            self.assertTrue(default_storage.exists(name), name)


class CommittedCleanupTests(TransactionTestCase):
    def test_actual_commit_deletes_file_and_actual_rollback_keeps_it(self):
        with tempfile.TemporaryDirectory() as directory, override_settings(MEDIA_ROOT=directory):
            track = Track.objects.create(title='Track', artist='Artist', duration=1, sha256='commit',
                                         audio=ContentFile(b'audio', name='song.mp3'))
            path = Path(track.audio.path)
            with self.assertRaises(ValueError), transaction.atomic():
                Track.objects.filter(pk=track.pk).delete()
                raise ValueError('rollback')
            self.assertTrue(path.exists())
            with transaction.atomic():
                Track.objects.filter(pk=track.pk).delete()
                self.assertTrue(path.exists())
            self.assertFalse(path.exists())
