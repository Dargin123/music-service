import io
import tempfile

from django.contrib.auth import get_user_model
from django.core.files.uploadedfile import SimpleUploadedFile
from django.test import TestCase, override_settings
from PIL import Image

from .models import Playlist


class PlaylistCoverTests(TestCase):
    def test_oversized_upload_stops_before_playlist_creation(self):
        owner = get_user_model().objects.create_user('oversize-owner')
        self.client.force_login(owner)
        response = self.client.post('/playlists/new/', {
            'title':'Too large', 'cover':SimpleUploadedFile('big.png', b'x'*(5*1024*1024+1), 'image/png')})
        self.assertEqual(response.status_code,400)
        self.assertFalse(Playlist.objects.filter(owner=owner).exists())

    def test_cover_upload_normalization_privacy_replacement_and_clear(self):
        owner = get_user_model().objects.create_user('cover-owner')
        other = get_user_model().objects.create_user('cover-other')
        with tempfile.TemporaryDirectory() as folder, override_settings(MEDIA_ROOT=folder):
            image = io.BytesIO()
            Image.new('RGB', (120, 80), 'purple').save(image, 'JPEG')
            self.client.force_login(owner)
            response = self.client.post('/playlists/new/', {
                'title': 'Covered', 'cover': SimpleUploadedFile('cover.jpg', image.getvalue(), 'image/jpeg')})
            self.assertEqual(response.status_code, 302)
            playlist = Playlist.objects.get(owner=owner)
            original = playlist.cover.name
            with Image.open(playlist.cover.path) as cover:
                self.assertEqual(cover.size, (512, 512))
                self.assertEqual(cover.format, 'PNG')
            url = f'/playlists/{playlist.pk}/cover/'
            response = self.client.get(url)
            self.assertEqual(response.status_code, 200)
            self.assertIn('no-store', response['Cache-Control'])
            response.close()
            self.assertEqual(self.client.post(f'/playlists/{playlist.pk}/edit/', {'title':'Renamed'}).status_code, 302)
            playlist.refresh_from_db()
            self.assertEqual(playlist.cover.name, original)
            self.client.force_login(other)
            self.assertEqual(self.client.get(url).status_code, 404)
            self.client.logout()
            self.assertEqual(self.client.get(url).status_code, 302)
            self.client.force_login(owner)
            response = self.client.post(f'/playlists/{playlist.pk}/edit/', {
                'title':'Renamed', 'cover':SimpleUploadedFile('bad.png', b'not an image', 'image/png')})
            self.assertEqual(response.status_code, 200)
            playlist.refresh_from_db()
            self.assertEqual(playlist.cover.name, original)
            self.client.post(f'/playlists/{playlist.pk}/edit/', {'title':'Renamed', 'cover-clear':'on'})
            playlist.refresh_from_db()
            self.assertFalse(playlist.cover)
            self.assertEqual(self.client.get(url).status_code, 404)

    def test_collection_cards_are_links_and_extra_search_block_is_removed(self):
        owner = get_user_model().objects.create_user('cards-owner')
        playlist = Playlist.objects.create(owner=owner, title='My selection')
        self.client.force_login(owner)
        response = self.client.get('/library/')
        self.assertContains(response, f'class="card playlist-card" href="/playlists/{playlist.pk}/"')
        self.assertNotContains(response, '>Открыть<')
        self.assertNotContains(response, 'Найти музыку')
