from django.contrib.auth import get_user_model
from django.db import connection
from django.db.migrations.executor import MigrationExecutor
from django.test import Client, TestCase, TransactionTestCase

from catalog.models import Track
from .models import Playlist, PlaylistTrack
from .operations import append


class PlaylistManagementTests(TestCase):
    def setUp(self):
        self.user = get_user_model().objects.create_user('playlist-owner')
        self.other = get_user_model().objects.create_user('other-owner')
        self.source = Playlist.objects.create(owner=self.user, title='Source')
        self.target = Playlist.objects.create(owner=self.user, title='Target')
        self.foreign = Playlist.objects.create(owner=self.other, title='Foreign')
        self.tracks = [Track.objects.create(title=title, artist=artist, album='Album', genre='Rock',
                                           audio='never-created.mp3', duration=60+i, sha256=str(i))
                       for i, (title, artist) in enumerate([('Бета', 'Zed'), ('Альфа', 'Other'), ('Гамма', 'First')])]
        for track in self.tracks:
            append(self.source, track)
        self.client.force_login(self.user)

    def ids(self, playlist=None):
        return list((playlist or self.source).entries.values_list('track_id', flat=True))

    def change(self, action, ids, **extra):
        self.source.refresh_from_db()
        payload = {'action':action, 'track_ids':ids, 'revision':self.source.revision} | extra
        return self.client.post(f'/playlists/{self.source.pk}/manage/', payload, content_type='application/json')

    def test_reorder_persists_and_new_additions_append(self):
        a,b,c = self.tracks
        self.assertEqual(self.change('reorder', [c.pk], before_id=a.pk).status_code, 200)
        self.assertEqual(self.ids(), [c.pk, a.pk, b.pk])
        response = self.client.get(f'/api/v1/playlists/{self.source.pk}/tracks/')
        self.assertEqual([item['id'] for item in response.json()['results']], self.ids())
        new = Track.objects.create(title='New', artist='Artist', audio='unused.mp3', duration=1, sha256='new')
        self.client.post('/library/add-track/', {'playlist_id':self.source.pk, 'track_id':new.pk})
        self.assertEqual(self.ids(), [c.pk, a.pk, b.pk, new.pk])

    def test_search_and_sort_do_not_change_manual_order(self):
        url = f'/playlists/{self.source.pk}/'
        response = self.client.get(url, {'q':'АЛЬФ', 'sort':'title'})
        self.assertEqual([entry.track_id for entry in response.context['entries']], [self.tracks[1].pk])
        self.assertNotContains(response, 'data-drag-handle')
        response = self.client.get(url, {'sort':'title'})
        self.assertEqual([entry.track_id for entry in response.context['entries']], [self.tracks[1].pk,self.tracks[0].pk,self.tracks[2].pk])
        self.assertEqual(self.ids(), [track.pk for track in self.tracks])

    def test_bulk_copy_deduplicates_and_move_keeps_source_order(self):
        a,b,c = self.tracks
        append(self.target, b)
        self.assertEqual(self.change('copy', [c.pk,b.pk], target_id=self.target.pk).status_code, 200)
        self.assertEqual(self.ids(self.target), [b.pk,c.pk])
        self.assertEqual(self.ids(), [a.pk,b.pk,c.pk])
        self.assertEqual(self.change('move', [b.pk,a.pk], target_id=self.target.pk).status_code, 200)
        self.assertEqual(self.ids(), [c.pk])
        self.assertEqual(self.ids(self.target), [b.pk,c.pk,a.pk])
        self.assertEqual(Track.objects.count(), 3)

    def test_removal_only_deletes_memberships(self):
        self.assertEqual(self.change('remove', [track.pk for track in self.tracks[:2]]).status_code, 200)
        self.assertEqual(self.ids(), [self.tracks[2].pk])
        self.assertEqual(Track.objects.count(), 3)

    def test_foreign_playlist_and_hidden_or_unrelated_tracks_cannot_be_changed(self):
        self.assertEqual(self.change('move', [self.tracks[0].pk], target_id=self.foreign.pk).status_code, 404)
        self.client.force_login(self.other)
        self.assertEqual(self.change('remove', [self.tracks[0].pk]).status_code, 404)
        self.client.force_login(self.user)
        self.tracks[0].is_published=False
        self.tracks[0].save(update_fields=['is_published'])
        self.source.refresh_from_db()
        revision = self.source.revision
        self.assertEqual(self.change('remove', [self.tracks[0].pk]).status_code, 400)
        self.assertEqual(self.change('remove', [99999]).status_code, 400)
        self.source.refresh_from_db()
        self.assertEqual(self.source.revision, revision)
        self.assertEqual(len(self.ids()), 3)

    def test_stale_revision_is_rejected_and_no_partial_operation_occurs(self):
        self.source.refresh_from_db()
        old_revision = self.source.revision
        self.change('reorder', [self.tracks[2].pk], before_id=self.tracks[0].pk)
        response = self.change('remove', [self.tracks[0].pk], revision=old_revision)
        self.assertEqual(response.status_code, 409)
        self.assertEqual(len(self.ids()), 3)
        self.assertEqual(self.change('reorder', [self.tracks[0].pk], before_id=99999).status_code, 400)

    def test_validation_and_csrf(self):
        for ids in ([], [True], ['1'], [self.tracks[0].pk]*2, [1]*1001):
            self.assertEqual(self.change('remove', ids).status_code, 400)
        self.assertEqual(self.change('move', [self.tracks[0].pk], target_id=self.source.pk).status_code, 400)
        csrf = Client(enforce_csrf_checks=True)
        csrf.force_login(self.user)
        self.assertEqual(csrf.post(f'/playlists/{self.source.pk}/manage/', {}, content_type='application/json').status_code, 403)


class PlaylistOrderMigrationTests(TransactionTestCase):
    def test_existing_membership_order_is_preserved(self):
        before=[('library','0003_playlist_cover'),('catalog','0006_tracksearch_trackcredit')]
        after=[('library','0004_alter_playlisttrack_options_playlist_revision_and_more')]
        executor=MigrationExecutor(connection)
        executor.migrate(before)
        try:
            apps=executor.loader.project_state(before).apps
            user=get_user_model().objects.create_user('migration-owner')
            playlist=apps.get_model('library','Playlist').objects.create(owner_id=user.pk,title='Original')
            old_track=apps.get_model('catalog','Track')
            Entry=apps.get_model('library','PlaylistTrack')
            track_ids=[]
            for index in range(3):
                track=old_track.objects.create(title=str(index),artist='Artist',audio='unused',duration=1,sha256=str(index))
                track_ids.append(track.pk)
                Entry.objects.create(playlist_id=playlist.pk,track_id=track.pk)
            MigrationExecutor(connection).migrate(after)
            entries=PlaylistTrack.objects.filter(playlist_id=playlist.pk)
            self.assertEqual(list(entries.values_list('track_id',flat=True)),track_ids)
            self.assertEqual(list(entries.values_list('position',flat=True)),[0,1,2])
        finally:
            MigrationExecutor(connection).migrate(after)
