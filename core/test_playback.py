from django.contrib.auth import get_user_model
from django.test import Client, TestCase

from catalog.models import ListeningHistory, Track, TrackLike


class PlaybackResolveTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.user = get_user_model().objects.create_user('resume-listener')
        cls.other = get_user_model().objects.create_user('other-listener')
        cls.track = Track.objects.create(title='Current title', artist='Artist', genre='Rock',
                                         audio='unused.mp3', sha256='current-audio', duration=240)
        cls.hidden = Track.objects.create(title='Hidden', artist='Secret', audio='unused-hidden.mp3',
                                          sha256='hidden', duration=240, is_published=False)
        TrackLike.objects.create(user=cls.user, track=cls.track)

    def resolve(self, ids):
        return self.client.post('/api/v1/playback/resolve/', {'ids': ids}, content_type='application/json')

    def test_login_and_csrf_required_and_history_not_modified(self):
        self.assertEqual(self.resolve([self.track.pk]).status_code, 401)
        csrf = Client(enforce_csrf_checks=True)
        csrf.force_login(self.user)
        self.assertEqual(csrf.post('/api/v1/playback/resolve/', {'ids': [self.track.pk]}, content_type='application/json').status_code, 403)
        self.client.force_login(self.user)
        response = self.resolve([self.track.pk])
        self.assertEqual(response.status_code, 200)
        self.assertIn('no-store', response['Cache-Control'])
        self.assertEqual(ListeningHistory.objects.count(), 0)
        self.assertEqual(self.client.get('/api/v1/playback/resolve/').status_code, 405)

    def test_only_current_published_tracks_and_own_like_state_are_returned(self):
        self.client.force_login(self.user)
        data = self.resolve([self.hidden.pk, self.track.pk, 999999, self.track.pk]).json()
        self.assertEqual(data['account'], str(self.user.pk))
        self.assertEqual(len(data['tracks']), 1)
        track = data['tracks'][0]
        self.assertEqual(track['title'], 'Current title')
        self.assertEqual(track['audioVersion'], 'current-audio')
        self.assertTrue(track['liked'])
        self.assertEqual(track['src'], f'/api/v1/tracks/{self.track.pk}/stream/')
        self.assertEqual(track['artistLinks'], [{'name': 'Artist', 'url': '/artists/Artist/'}])
        self.assertNotIn('audio', track)
        self.client.force_login(self.other)
        self.assertFalse(self.resolve([self.track.pk]).json()['tracks'][0]['liked'])

    def test_invalid_or_oversized_queues_are_rejected(self):
        self.client.force_login(self.user)
        for ids in ([], [True], ['1'], [0], [-1], [1.5], [2**64], [1]*101, None):
            self.assertEqual(self.resolve(ids).status_code, 400, ids)
        for body in ('not json', 'null', '[]', '"text"', '{}'):
            self.assertEqual(self.client.post('/api/v1/playback/resolve/', body, content_type='application/json').status_code, 400)
        self.assertEqual(self.client.post('/api/v1/playback/resolve/', {'ids': [1]}).status_code, 400)
