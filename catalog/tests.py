import io
import tempfile
import wave

from django.contrib.auth import get_user_model
from django.core.files.uploadedfile import SimpleUploadedFile
from django.test import Client, TestCase, override_settings

from library.models import Playlist, PlaylistTrack
from .forms import TrackUploadForm
from .models import Track


def wav_upload(name="Тест.wav", frames=800):
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as audio:
        audio.setnchannels(1)
        audio.setsampwidth(2)
        audio.setframerate(8000)
        audio.writeframes(b"\x00\x00" * frames)
    return SimpleUploadedFile(name, buffer.getvalue(), content_type="audio/wav")


class MusicTests(TestCase):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.media = tempfile.TemporaryDirectory()
        cls.settings_override = override_settings(MEDIA_ROOT=cls.media.name)
        cls.settings_override.enable()

    @classmethod
    def tearDownClass(cls):
        cls.settings_override.disable()
        cls.media.cleanup()
        super().tearDownClass()

    def setUp(self):
        self.owner = get_user_model().objects.create_user("owner", password="Aurora!River-9842", is_staff=True)
        self.listener = get_user_model().objects.create_user("listener", password="Aurora!River-9842")

    def create_track(self, **overrides):
        data = {"title": "Ночной город", "artist": "Тестовый исполнитель", "album": "Первый альбом",
                "genre": "Электроника", "is_published": True, **overrides}
        form = TrackUploadForm(data, {"audio": wav_upload()})
        self.assertTrue(form.is_valid(), form.errors.as_json())
        track = form.save(commit=False)
        track.uploaded_by = self.owner
        track.save()
        return track

    def test_catalog_empty_state_and_search_cyrillic_title_and_artist(self):
        self.assertContains(self.client.get("/catalog/"), "В библиотеке пока нет музыки")
        track = self.create_track()
        for query in ["ночной", "НОЧНОЙ ГОРОД", "тестовый", "город исполнитель"]:
            response = self.client.get("/api/v1/tracks/", {"q": query})
            self.assertEqual([item["id"] for item in response.json()["results"]], [track.pk])
        self.assertEqual(self.client.get("/api/v1/tracks/", {"q": "nothing"}).json()["count"], 0)
        self.assertContains(self.client.get("/catalog/", {"q": "nothing"}), "Ничего не нашлось")
        self.assertNotContains(self.client.get("/catalog/"), "В библиотеке пока нет музыки")
        track.is_published = False
        track.save()
        self.assertEqual(self.client.get("/api/v1/tracks/").json()["count"], 0)

    def test_upload_validates_content_size_and_duplicates(self):
        track = self.create_track()
        self.assertAlmostEqual(track.duration, 0.1)
        self.assertEqual(track.content_type, "audio/wav")
        self.assertNotIn("Тест", track.audio.name)
        duplicate = TrackUploadForm({"is_published": True}, {"audio": wav_upload("different.wav")})
        self.assertFalse(duplicate.is_valid())
        self.assertIn("уже есть", str(duplicate.errors))
        for upload in [SimpleUploadedFile("fake.mp3", b"<script>bad</script>"), wav_upload("wrong.mp3")]:
            form = TrackUploadForm({}, {"audio": upload})
            self.assertFalse(form.is_valid())
            self.assertIn("audio", form.errors)
        upload = wav_upload()
        upload.size = 101 * 1024 * 1024
        form = TrackUploadForm({}, {"audio": upload})
        self.assertFalse(form.is_valid())
        self.assertIn("100 МБ", str(form.errors))

    def test_upload_page_admin_only_and_missing_tags_fallback(self):
        self.assertEqual(self.client.get("/catalog/upload/").status_code, 302)
        self.client.force_login(self.listener)
        self.assertEqual(self.client.post("/catalog/upload/", {"audio": wav_upload()}).status_code, 302)
        self.assertEqual(Track.objects.count(), 0)
        self.client.force_login(self.owner)
        self.assertContains(self.client.get("/catalog/upload/"), "Добавить трек")
        response = self.client.post("/catalog/upload/", {"audio": wav_upload("My Song.wav"), "is_published": "on"})
        self.assertRedirects(response, "/catalog/")
        track = Track.objects.get()
        self.assertEqual(track.title, "My Song")
        self.assertEqual(track.artist, "Неизвестный исполнитель")
        self.assertEqual(track.uploaded_by, self.owner)
        # Existing files remain editable in the Django admin form as well.
        response = self.client.get(f"/admin/catalog/track/{track.pk}/change/")
        # Staff needs model permissions to use Django admin, but our upload page is available to staff.
        self.assertEqual(response.status_code, 403)
        form = TrackUploadForm({"title": "Updated", "artist": "Artist", "is_published": True}, instance=track)
        self.assertTrue(form.is_valid(), form.errors.as_json())
        form.save()

    def test_stream_full_ranges_head_and_invalid_range(self):
        track = self.create_track()
        url = f"/api/v1/tracks/{track.pk}/stream/"
        self.assertEqual(self.client.get(url).status_code, 401)
        self.client.force_login(self.listener)
        expected = wav_upload().read()
        response = self.client.get(url)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(b"".join(response.streaming_content), expected)
        response.close()
        for value, start, end in [("bytes=0-9", 0, 9), ("bytes=10-", 10, len(expected) - 1),
                                  ("bytes=-20", len(expected) - 20, len(expected) - 1),
                                  ("bytes=4-99999", 4, len(expected) - 1)]:
            response = self.client.get(url, HTTP_RANGE=value)
            self.assertEqual(response.status_code, 206)
            self.assertEqual(response.headers["Content-Range"], f"bytes {start}-{end}/{len(expected)}")
            self.assertEqual(int(response.headers["Content-Length"]), end - start + 1)
            self.assertEqual(b"".join(response.streaming_content), expected[start:end + 1])
            response.close()
        for value in ["bytes=999999-", "bytes=10-2", "bytes=-0", "bytes=", "bytes=0-1,4-5"]:
            response = self.client.get(url, HTTP_RANGE=value)
            self.assertEqual(response.status_code, 416)
            self.assertEqual(response.headers["Content-Range"], f"bytes */{len(expected)}")
        response = self.client.head(url)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.content, b"")
        self.assertEqual(int(response.headers["Content-Length"]), len(expected))
        response = self.client.get(url, HTTP_RANGE="bytes=0-1", HTTP_IF_RANGE='"outdated"')
        self.assertEqual(response.status_code, 200)
        response.close()
        track.is_published = False
        track.save()
        self.assertEqual(self.client.get(url).status_code, 404)

    def test_missing_file_is_404_and_media_not_public(self):
        track = self.create_track()
        self.client.force_login(self.listener)
        self.assertEqual(self.client.get("/media/" + track.audio.name).status_code, 404)
        track.audio.storage.delete(track.audio.name)
        self.assertEqual(self.client.get(f"/api/v1/tracks/{track.pk}/stream/").status_code, 404)

    @override_settings(MUSIC_X_ACCEL_REDIRECT=True)
    def test_audio_offload_requires_login_and_publication(self):
        track = self.create_track()
        url = f"/api/v1/tracks/{track.pk}/stream/"
        self.assertEqual(self.client.get(url).status_code, 401)
        self.client.force_login(self.listener)
        for method in (self.client.get, self.client.head):
            response = method(url, HTTP_RANGE="bytes=0-9")
            self.assertEqual(response.status_code, 200)  # Nginx applies Range/HEAD.
            self.assertEqual(response.content, b"")
            self.assertEqual(response["X-Accel-Redirect"],
                             "/_protected_audio/" + track.audio.name.removeprefix("tracks/"))
            self.assertIn("no-store", response["Cache-Control"])
        track.is_published = False
        track.save()
        self.assertEqual(self.client.get(url).status_code, 404)

    @override_settings(MUSIC_X_ACCEL_REDIRECT=True)
    def test_audio_offload_rejects_missing_files_and_paths_outside_tracks(self):
        track = self.create_track()
        url = f"/api/v1/tracks/{track.pk}/stream/"
        self.client.force_login(self.listener)
        track.audio.storage.delete(track.audio.name)
        self.assertEqual(self.client.get(url).status_code, 404)
        # Even a corrupted database must not expose a real file outside tracks.
        from pathlib import Path
        secret = Path(self.media.name) / "private.txt"
        secret.write_text("private", encoding="utf-8")
        Track.objects.filter(pk=track.pk).update(audio="private.txt")
        self.assertEqual(self.client.get(url).status_code, 404)

    def test_playlist_tracks_isolation_deduplication_and_removal(self):
        track = self.create_track()
        playlist = Playlist.objects.create(owner=self.listener, title="Вечер")
        url = f"/api/v1/playlists/{playlist.pk}/tracks/"
        self.assertEqual(self.client.get(url).status_code, 401)
        self.client.force_login(self.owner)
        self.assertEqual(self.client.post(url, {"track_id": str(track.pk)}, content_type="application/json").status_code, 404)
        self.assertEqual(self.client.post(f"/playlists/{playlist.pk}/tracks/", {"track_id": track.pk}).status_code, 404)
        self.client.force_login(self.listener)
        for expected in [201, 200]:
            self.assertEqual(self.client.post(url, {"track_id": str(track.pk)}, content_type="application/json").status_code, expected)
        self.assertEqual(PlaylistTrack.objects.count(), 1)
        self.assertEqual(self.client.get(url).json()["results"][0]["id"], track.pk)
        self.assertContains(self.client.get(f"/playlists/{playlist.pk}/"), "Ночной город")
        self.assertEqual(self.client.get(f"/api/v1/playlists/{playlist.pk}/").json()["track_count"], 1)
        self.assertEqual(self.client.delete(url + f"{track.pk}/").status_code, 200)
        self.assertEqual(PlaylistTrack.objects.count(), 0)
        response = self.client.post("/library/add-track/", {"track_id": track.pk, "playlist_id": playlist.pk},
                                    HTTP_X_REQUESTED_WITH="XMLHttpRequest")
        self.assertEqual(response.json(), {"status": "added"})
        self.assertRedirects(self.client.post(f"/playlists/{playlist.pk}/tracks/{track.pk}/remove/"),
                             f"/playlists/{playlist.pk}/")

    def test_unpublished_track_not_addable_and_csrf_required(self):
        track = self.create_track(is_published=False)
        playlist = Playlist.objects.create(owner=self.listener, title="Вечер")
        self.client.force_login(self.listener)
        url = f"/api/v1/playlists/{playlist.pk}/tracks/"
        self.assertEqual(self.client.post(url, {"track_id": str(track.pk)}, content_type="application/json").status_code, 404)
        client = Client(enforce_csrf_checks=True)
        client.force_login(self.listener)
        self.assertEqual(client.post(url, {"track_id": str(track.pk)}, content_type="application/json").status_code, 403)
        track.is_published = True
        track.save()
        PlaylistTrack.objects.create(playlist=playlist, track=track)
        track.is_published = False
        track.save()
        self.assertEqual(self.client.get(url).json()["results"], [])
        self.assertNotContains(self.client.get(f"/playlists/{playlist.pk}/"), "Ночной город")

    def test_classification_and_listener_landing(self):
        track = self.create_track(artist="Темный Принц", genre="Рэп")
        self.client.force_login(self.listener)
        response = self.client.get("/catalog/")
        self.assertNotContains(response, "data-play-track")
        self.assertContains(response, "Введи название трека или имя исполнителя.")
        for field in ('artist', 'album', 'genre'):
            self.assertNotContains(response, f'<select name="{field}"')
        response = self.client.get("/catalog/", {"q": "темный принц"})
        self.assertContains(response, "data-play-track")
        self.assertEqual(self.client.get("/api/v1/tracks/", {"genre":"РОК"}).json()["count"], 0)
        self.assertEqual(self.client.get("/api/v1/tracks/", {"artist":"ТЕМНЫЙ ПРИНЦ", "genre":"Рэп"}).json()["count"], 1)
        self.client.force_login(self.owner)
        response = self.client.get("/catalog/upload/")
        self.assertContains(response, 'list="suggest-artist"')
        self.assertContains(response, '<option value="Темный Принц">')
        self.assertContains(response, 'id="suggest-genre"')

    def test_custom_player_shell(self):
        self.client.force_login(self.listener)
        response = self.client.get("/catalog/")
        self.assertContains(response, 'id="player-toggle"')
        self.assertContains(response, 'id="seek"')
        self.assertContains(response, 'player.js')
        self.assertNotContains(response, 'controls preload=')

    def test_normal_upload_always_publishes_without_checkbox(self):
        self.client.force_login(self.owner)
        self.assertNotContains(self.client.get("/catalog/upload/"), 'name="is_published"')
        response = self.client.post("/catalog/upload/", {"audio": wav_upload(), "title":"New song", "artist":"New artist", "is_published":""}, follow=True)
        self.assertEqual(response.status_code, 200)
        self.assertContains(response, "опубликован и доступен в поиске")
        track = Track.objects.get()
        self.assertTrue(track.is_published)
        self.client.force_login(self.listener)
        self.assertContains(self.client.get("/catalog/", {"q":"New artist"}), "New song")
        from django.urls import reverse
        self.assertContains(self.client.get(reverse("artist_detail", kwargs={"name":"New artist"})), "New song")

    def test_hidden_tracks_still_only_visible_to_staff(self):
        track = self.create_track(title="Draft song", artist="Draft artist", is_published=False)
        self.client.force_login(self.owner)
        self.assertContains(self.client.get("/catalog/"), "Редактировать и опубликовать")
        self.assertFalse(track.is_published)
        self.client.force_login(self.listener)
        self.assertNotContains(self.client.get("/catalog/"), "Draft song")
        self.assertEqual(self.client.get("/api/v1/tracks/", {"q":"Draft artist"}).json()["count"], 0)

    def test_web_search_ignores_removed_filters(self):
        self.create_track(artist='Pixies')
        response = self.client.get("/catalog/", {"q":"Pixies", "artist":"Другой"}, HTTP_X_LIVE_SEARCH="1")
        self.assertContains(response, 'Ночной город')
        self.assertNotContains(response, "Поиск ограничен:")
        self.assertNotContains(response, "Сбросить фильтры")
