from django.test import TestCase
from django.contrib.auth import get_user_model
from .models import Track, ListeningHistory, ArtistSubscription


class HomeFeaturesTests(TestCase):
    def test_track_menus_keep_history_and_hide_editor_from_listeners(self):
        from library.models import Playlist
        user = get_user_model().objects.create_user('menu-listener')
        admin = get_user_model().objects.create_user('menu-admin', is_staff=True)
        track = Track.objects.create(title='Recent song', artist='Artist', audio='song.wav', duration=60, sha256='menu')
        Playlist.objects.create(owner=user, title='My playlist')
        ListeningHistory.objects.create(user=user, track=track)
        self.client.force_login(user)
        response = self.client.get('/')
        self.assertContains(response, 'Recent song')
        self.assertContains(response, 'class="track-menu"')
        self.assertContains(response, 'Добавить в плейлист')
        self.assertContains(response, 'My playlist')
        self.assertNotContains(response, 'Редактор трека')
        self.assertNotContains(response, 'data-queue-next')
        self.client.force_login(admin)
        response = self.client.get('/catalog/')
        self.assertContains(response, 'Редактор трека')
        self.assertContains(response, f'/tracks/{track.pk}/edit/')

    def test_editor_permissions_history_privacy_and_feed(self):
        user=get_user_model().objects.create_user('listener')
        admin=get_user_model().objects.create_user('admin',is_staff=True)
        track=Track.objects.create(title='Song',artist='Artist',audio='unchanged.wav',duration=60,content_type='audio/wav',sha256='test')
        self.client.force_login(user)
        self.assertEqual(self.client.post(f'/tracks/{track.pk}/edit/',{'title':'Bad'}).status_code,403)
        for _ in range(2):self.assertEqual(self.client.post(f'/tracks/{track.pk}/played/').status_code,200)
        self.assertEqual(ListeningHistory.objects.count(),1)
        self.assertContains(self.client.get('/collection/history/'),'Song')
        ArtistSubscription.objects.create(user=user,artist_name='Artist',artist_key='artist')
        self.assertContains(self.client.get('/collection/releases/'),'Song')
        self.client.force_login(admin)
        self.assertNotContains(self.client.get('/collection/history/'),'Song')
        self.assertEqual(self.client.post(f'/tracks/{track.pk}/edit/',{'title':'Updated','artist':'Artist','album':'Album','genre':'Rock'}).status_code,302)
        track.refresh_from_db()
        self.assertEqual(track.title,'Updated')
        self.assertEqual(track.audio.name,'unchanged.wav')
        self.assertTrue(track.is_published)
