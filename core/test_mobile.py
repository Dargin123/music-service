from io import BytesIO

from PIL import Image
from django.contrib.auth import get_user_model
from django.core.files.uploadedfile import SimpleUploadedFile
from django.test import TestCase, override_settings

from catalog.models import Track
from library.models import Playlist
from library.operations import append


class MobileApiTests(TestCase):
    url = '/api/v1/mobile/'

    def setUp(self):
        users = get_user_model()
        self.owner = users.objects.create_user('owner')
        self.other = users.objects.create_user('other')
        self.staff = users.objects.create_user('staff', is_staff=True)
        self.track = Track.objects.create(title='First Track', artist='Nirvana; Guest Artist', album='First Album',
                                          audio='unused.wav', duration=20, sha256='track')
        self.hidden = Track.objects.create(title='Secret Draft', artist='Hidden Artist', album='First Album',
                                           audio='unused.wav', duration=20, sha256='draft', is_published=False)
        self.playlist = Playlist.objects.create(title='My playlist', owner=self.owner)
        append(self.playlist, self.track)

    def test_artists_album_and_guests_expose_only_public_tracks(self):
        page = self.client.get(self.url + 'artists/', {'q': 'nirvnaa'}).json()
        self.assertEqual([item['name'] for item in page['results']], ['Nirvana'])
        self.assertEqual(self.client.get(self.url + 'artist/', {'name': 'Hidden Artist'}).status_code, 404)
        profile = self.client.get(self.url + 'artist/', {'name': 'Guest Artist'}).json()
        self.assertEqual(profile['albums'][0]['id'], self.track.pk)
        self.assertFalse(profile['following'])
        self.assertEqual(self.client.get(self.url + 'artist/tracks/', {'name': 'Nirvana', 'q': 'frist'}).json()
                         ['results'][0]['id'], self.track.pk)
        self.assertEqual(self.client.get(self.url + f'albums/{self.hidden.pk}/').status_code, 404)
        album = self.client.get(self.url + f'albums/{self.track.pk}/').json()
        self.assertEqual([item['id'] for item in album['tracks']], [self.track.pk])

    def test_subscription_and_releases_share_website_account(self):
        self.assertEqual(self.client.get(self.url + 'subscriptions/').status_code, 401)
        self.client.force_login(self.owner)
        self.client.post('/subscriptions/artist/', {'artist': 'Nirvana', 'action': 'follow'},
                         HTTP_X_REQUESTED_WITH='XMLHttpRequest')
        self.assertTrue(self.client.get(self.url + 'artist/', {'name': 'Nirvana'}).json()['following'])
        self.assertEqual(self.client.get(self.url + 'subscriptions/').json()['results'][0]['name'], 'Nirvana')
        self.assertEqual(self.client.get(self.url + 'collection/releases/').json()['results'][0]['id'], self.track.pk)
        self.client.force_login(self.other)
        self.assertEqual(self.client.get(self.url + 'collection/releases/').json()['results'], [])

    def test_native_profile_and_playlist_use_existing_validation_and_ownership(self):
        path = self.url + f'playlists/{self.playlist.pk}/'
        self.client.force_login(self.other)
        self.assertEqual(self.client.get(path).status_code, 404)
        self.assertEqual(self.client.post(path, {'title': 'Foreign edit'}).status_code, 404)
        self.client.force_login(self.owner)
        result = self.client.post(self.url + 'profile/', {'display_name': 'Mobile name', 'bio': 'About me'})
        self.assertEqual(result.json()['display_name'], 'Mobile name')
        image = BytesIO()
        Image.new('RGB', (64, 64), 'purple').save(image, format='PNG')
        with override_settings(STORAGES={'default': {'BACKEND': 'django.core.files.storage.InMemoryStorage'}}):
            response = self.client.post(path, {'title': 'Phone playlist', 'description': 'Saved',
                'cover': SimpleUploadedFile('cover.png', image.getvalue(), content_type='image/png')})
            self.assertEqual(response.status_code, 200)
            self.assertTrue(response.json()['cover_url'])
            data = self.client.get(path, {'q': 'frist', 'sort': 'title'}).json()
            self.assertFalse(data['manual'])
            self.assertEqual(data['tracks'][0]['id'], self.track.pk)

    def test_staff_permissions_are_checked_on_the_server(self):
        self.client.force_login(self.owner)
        self.assertEqual(self.client.get(self.url + 'staff/tracks/').status_code, 403)
        self.assertEqual(self.client.get(self.url + 'staff/users/').status_code, 403)
        self.client.force_login(self.staff)
        path = self.url + f'staff/tracks/{self.hidden.pk}/'
        draft = self.client.get(path).json()
        self.assertFalse(draft['published'])
        self.assertFalse(draft['can_publish'])
        self.assertEqual(self.client.post(path, {'title': 'Draft name', 'artist': 'Hidden Artist',
                                                'album': 'First Album', 'published': 'true'}).status_code, 200)
        self.hidden.refresh_from_db()
        self.assertFalse(self.hidden.is_published)
        self.assertEqual(self.client.delete(path).status_code, 403)
