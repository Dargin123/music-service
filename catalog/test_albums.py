from django.contrib.auth import get_user_model
from django.test import TestCase

from .models import Track


class AlbumTests(TestCase):
    def track(self, **values):
        return Track.objects.create(**(dict(title='Song', artist='Artist', album='Album', duration=60,
                                           sha256=str(Track.objects.count()), audio='unused.mp3') | values))

    def test_disc_track_order_year_cover_and_links(self):
        second = self.track(title='Second', disc_number=1, track_number=2, release_year=2020, cover='covers/visible.png')
        first = self.track(title='First', disc_number=1, track_number=1, release_year=2020)
        last = self.track(title='Disc two', disc_number=2, track_number=1)
        unknown = self.track(title='Unnumbered', disc_number=2)
        self.track(title='Hidden', is_published=False, cover='covers/secret.png')
        response = self.client.get(f'/albums/{first.pk}/')
        self.assertEqual(response.status_code, 200)
        self.assertEqual([track.pk for track in response.context['page']], [first.pk, second.pk, last.pk, unknown.pk])
        self.assertContains(response, '2020')
        self.assertContains(response, f'/tracks/{second.pk}/cover/')
        self.assertNotContains(response, 'Hidden')
        self.assertContains(self.client.get('/artists/Artist/'), f'/albums/{first.pk}/')
        self.assertNotContains(response, 'data-play-list=')

    def test_same_album_title_from_other_artist_is_not_mixed(self):
        anchor = self.track()
        self.track(artist='Someone else', title='Unrelated')
        response = self.client.get(f'/albums/{anchor.pk}/')
        self.assertEqual(response.context['stats']['count'], 1)
        self.assertNotContains(response, 'Unrelated')

    def test_shared_release_source_includes_all_collaborations(self):
        anchor = self.track(artist='First; Guest', metadata_source='https://example.com/album/1')
        other = self.track(artist='Second; Other', metadata_source='https://example.com/album/1')
        self.track(artist='Other', metadata_source='https://example.com/album/2')
        response = self.client.get(f'/albums/{anchor.pk}/')
        self.assertEqual({track.pk for track in response.context['page']}, {anchor.pk, other.pk})

    def test_play_entire_album_including_later_pages_and_publication_checks(self):
        rows = [self.track(track_number=index, title=f'Song {index}') for index in range(1, 56)]
        self.track(title='Hidden', is_published=False)
        url = f'/api/v1/albums/{rows[0].pk}/tracks/'
        self.assertEqual(self.client.get(url).status_code, 401)
        user = get_user_model().objects.create_user('album-listener')
        self.client.force_login(user)
        response = self.client.get(f'/albums/{rows[0].pk}/?page=2')
        self.assertEqual(len(response.context['page']), 5)
        self.assertContains(response, 'data-play-list=')
        data = self.client.get(url).json()
        self.assertEqual(data['account'], str(user.pk))
        self.assertEqual([int(track['id']) for track in data['tracks']], [row.pk for row in rows])

    def test_empty_and_hidden_anchors_are_not_available(self):
        empty = self.track(album='')
        hidden = self.track(is_published=False)
        for pk in (empty.pk, hidden.pk, 999999):
            self.assertEqual(self.client.get(f'/albums/{pk}/').status_code, 404)
