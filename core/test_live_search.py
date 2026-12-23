from django.contrib.auth import get_user_model
from django.test import TestCase
from django.urls import reverse

from catalog.models import Track
from library.models import Playlist, PlaylistTrack


class LiveSearchTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.user = get_user_model().objects.create_user('search-listener')
        cls.other = get_user_model().objects.create_user('other-listener')
        cls.track = Track.objects.create(title='Needle', artist='Alpha Artist', album='Album',
                                         audio='unused.mp3', sha256='needle', duration=120)
        cls.hidden = Track.objects.create(title='Hidden Needle', artist='Secret Artist',
                                          audio='hidden.mp3', sha256='hidden', duration=120, is_published=False)
        cls.unrelated = Track.objects.create(title='Unrelated', artist='Another Artist',
                                             audio='other.mp3', sha256='other', duration=120)
        cls.playlist = Playlist.objects.create(owner=cls.user, title='Private list')
        PlaylistTrack.objects.create(playlist=cls.playlist, track=cls.track, position=0)
        PlaylistTrack.objects.create(playlist=cls.playlist, track=cls.hidden, position=1)

    def fragment(self, url, **params):
        response = self.client.get(url, params, HTTP_X_LIVE_SEARCH='1')
        self.assertEqual(response.status_code, 200)
        self.assertNotContains(response, '<html')
        self.assertIn('no-store', response['Cache-Control'])
        return response

    def test_artist_directory_filters_and_hides_unpublished_artists(self):
        response = self.fragment(reverse('artists'), q='Alpha')
        self.assertContains(response, 'Alpha Artist')
        self.assertNotContains(response, 'Another Artist')
        response = self.fragment(reverse('artists'), q='Secret')
        self.assertEqual(response.context['page'].paginator.count, 0)

    def test_artist_tracks_keep_album_filter_and_return_updated_count(self):
        url = reverse('artist_detail', kwargs={'name': 'Alpha Artist'})
        response = self.fragment(url, q='Needle', album='Album')
        self.assertContains(response, 'data-count="1"')
        self.assertContains(response, '<strong>Needle</strong>')
        self.assertNotContains(response, 'Hidden Needle')
        response = self.fragment(url, q='Needle', album='Different')
        self.assertContains(response, 'data-count="0"')

    def test_playlist_search_preserves_privacy_and_manual_order_state(self):
        url = reverse('playlist_detail', args=[self.playlist.pk])
        self.client.force_login(self.user)
        response = self.fragment(url, q='Needle', sort='artist')
        self.assertContains(response, '<strong>Needle</strong>')
        self.assertContains(response, 'data-manual="false"')
        self.assertNotContains(response, 'data-move-up')
        self.assertNotContains(response, 'Hidden Needle')
        response = self.fragment(url, q='', sort='manual')
        self.assertContains(response, 'data-manual="true"')
        self.assertContains(response, 'data-move-up')
        self.client.force_login(self.other)
        self.assertEqual(self.client.get(url, HTTP_X_LIVE_SEARCH='1').status_code, 404)

    def test_full_pages_keep_search_forms_for_direct_and_internal_navigation(self):
        self.client.force_login(self.user)
        for url in [reverse('artists'), reverse('artist_detail', kwargs={'name': 'Alpha Artist'}),
                    reverse('playlist_detail', args=[self.playlist.pk])]:
            response = self.client.get(url)
            self.assertContains(response, 'data-live-search')
            self.assertContains(response, 'id="search-results"')
            self.assertContains(response, 'id="live-search-status"')
