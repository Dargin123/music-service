import json
from datetime import timedelta
from uuid import uuid4

from django.contrib.auth import get_user_model
from django.core.management import call_command
from django.test import Client, TestCase
from django.urls import reverse
from django.utils import timezone

from catalog.models import ListeningAttempt, Track
from catalog.recommendations import wave_track_ids
from library.models import Playlist, PlaylistTrack


class RecommendationTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        users = get_user_model()
        cls.user = users.objects.create_user('listener')
        cls.other = users.objects.create_user('other')
        for name, artist, genre in [('seed', 'Artist A', 'Rock'), ('related', 'Artist A; Guest', 'Rock'),
                                    ('other_track', 'Artist B', 'Jazz'), ('hidden', 'Artist A', 'Rock')]:
            setattr(cls, name, Track.objects.create(title=name, artist=artist, genre=genre, duration=100,
                    audio=name + '.mp3', sha256=name, is_published=name != 'hidden'))

    def setUp(self):
        self.client.force_login(self.user)
        self.url = reverse('recommendation_listen')
        self.preferences = reverse('recommendation_preferences')
        self.payload = {'account': str(self.user.pk), 'track': self.seed.pk, 'id': str(uuid4()),
                        'started': int(timezone.now().timestamp() * 1000) - 100000,
                        'source': 'manual', 'sequence': 1, 'seconds': 2, 'heard': 2, 'outcome': 'progress'}

    def send(self, **changes):
        return self.client.post(self.url, json.dumps(self.payload | changes), content_type='application/json')

    def test_snapshots_are_private_ordered_and_finalize_once(self):
        csrf = Client(enforce_csrf_checks=True)
        csrf.force_login(self.user)
        self.assertEqual(csrf.post(self.url, self.payload, content_type='application/json').status_code, 403)
        self.assertEqual(self.send(account=str(self.other.pk)).status_code, 409)
        self.assertEqual(self.send(track=self.hidden.pk).status_code, 404)
        self.assertEqual(self.send(heard=99).status_code, 400)
        self.assertEqual(self.send().status_code, 204)
        self.assertEqual(self.send(sequence=3, seconds=4, heard=4, outcome='skip').status_code, 204)
        self.assertEqual(self.send(sequence=2, seconds=3, heard=3).status_code, 204)
        row = ListeningAttempt.objects.get()
        self.assertEqual((row.user_id, row.sequence, row.outcome, row.seconds), (self.user.pk, 3, 'skip', 4))

    def test_listening_and_saved_tracks_personalize_home_and_hide_exclusions(self):
        self.send(seconds=95, heard=90, outcome='ended')
        other_list = Playlist.objects.create(owner=self.other, title='Private')
        PlaylistTrack.objects.create(playlist=other_list, track=self.other_track)
        ids = wave_track_ids(self.user, [])
        self.assertEqual(ids[0], self.related.pk)
        self.assertIn(self.seed.pk, ids)
        self.assertNotIn(self.hidden.pk, ids)
        self.assertContains(self.client.get('/'), 'data-play-wave', count=1)
        url = reverse('recommendation_wave')
        response = self.client.get(url, {'exclude': self.related.pk})
        self.assertNotIn(str(self.related.pk), [track['id'] for track in response.json()['tracks']])
        self.assertIn('no-store', response['Cache-Control'])
        self.client.post(self.preferences, {'action': 'hide-artist', 'id': self.related.pk, 'artist': 'Artist A'})
        self.assertEqual(wave_track_ids(self.user, []), [self.other_track.pk])
        self.assertIn(self.related.pk, wave_track_ids(self.other, []))

    def test_early_skips_on_separate_days_and_explicit_reset(self):
        for offset in (1, 2, 3):
            ListeningAttempt.objects.create(user=self.user, track=self.seed, attempt_id=uuid4(),
                started_at=timezone.now() - timedelta(days=offset), source='manual',
                sequence=1, seconds=3, heard=3, outcome='skip')
        self.assertNotIn(self.seed.pk, wave_track_ids(self.user, []))
        self.client.post(self.preferences, {'action': 'reset'})
        self.assertFalse(ListeningAttempt.objects.exists())
        self.send()
        self.assertFalse(ListeningAttempt.objects.exists())
        self.client.post(self.preferences, {'action': 'disable'})
        self.assertEqual(wave_track_ids(self.user, []), [])
        self.send(started=int(timezone.now().timestamp() * 1000))
        self.assertFalse(ListeningAttempt.objects.exists())

    def test_cleanup_retains_recent_attempts(self):
        self.send()
        ListeningAttempt.objects.create(user=self.user, track=self.seed, attempt_id=uuid4(),
            started_at=timezone.now() - timedelta(days=91), source='manual',
            sequence=1, seconds=3, heard=3, outcome='skip')
        call_command('prune_listening_attempts')
        self.assertEqual(ListeningAttempt.objects.count(), 1)

    def test_qualified_play_counts_once_even_without_personalization(self):
        from catalog.artists import artist_directory

        self.client.post(self.preferences, {'action': 'disable'})
        self.send(seconds=29, heard=29)
        self.assertEqual(Track.objects.get(pk=self.seed.pk).play_count, 0)
        self.send(seconds=31, heard=30, sequence=2)
        self.send(seconds=95, heard=92, sequence=3, outcome='ended')
        self.assertEqual(Track.objects.get(pk=self.seed.pk).play_count, 1)
        self.assertFalse(ListeningAttempt.objects.exists())
        self.send(id=str(uuid4()), started=self.payload['started'] + 10000, seconds=33, heard=33)
        self.assertEqual(Track.objects.get(pk=self.seed.pk).play_count, 2)
        Track.objects.filter(pk=self.related.pk).update(play_count=5)
        Track.objects.filter(pk=self.hidden.pk).update(play_count=12)
        totals = {row['name']: row['play_count'] for row in artist_directory()}
        self.assertEqual(totals['Artist A'], 7)
        self.assertEqual(totals['Guest'], 5)
