import io
import tempfile

from PIL import Image
from django.contrib.auth import get_user_model
from django.core.files.uploadedfile import SimpleUploadedFile
from django.db import IntegrityError, transaction
from django.test import Client, TestCase, override_settings

from .forms import TrackUploadForm
from .models import Track, TrackLike


class CollectionTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.user = get_user_model().objects.create_user("listener")
        cls.other = get_user_model().objects.create_user("other")
        cls.track = Track.objects.create(title="Первый", artist="Автор", audio="unused.wav", duration=60,
                                        content_type="audio/wav", sha256="first")
        cls.second = Track.objects.create(title="Второй", artist="Другой", audio="unused.wav", duration=60,
                                         content_type="audio/wav", sha256="second")

    def test_unique_like_and_private_favorites(self):
        url = f"/tracks/{self.track.pk}/like/"
        self.assertEqual(self.client.post(url, {"action": "like"}).status_code, 401)
        self.client.force_login(self.user)
        for _ in range(2):
            self.assertEqual(self.client.post(url, {"action": "like"}, HTTP_X_REQUESTED_WITH="XMLHttpRequest").json()["liked"], True)
        self.assertEqual(TrackLike.objects.count(), 1)
        with self.assertRaises(IntegrityError), transaction.atomic():
            TrackLike.objects.create(user=self.user, track=self.track)
        self.client.post(f"/tracks/{self.second.pk}/like/", {"action": "like"})
        self.assertEqual(TrackLike.objects.count(), 2)
        self.assertContains(self.client.get("/collection/liked/"), "Первый")
        self.client.force_login(self.other)
        self.assertNotContains(self.client.get("/collection/liked/"), "Первый")
        self.client.post(url, {"action": "unlike"})
        self.assertEqual(TrackLike.objects.count(), 2)
        self.client.force_login(self.user)
        self.client.post(url, {"action": "unlike"})
        self.assertNotContains(self.client.get("/collection/liked/"), "Первый")

    def test_hidden_track_csrf_and_invalid_action(self):
        self.client.force_login(self.user)
        url = f"/tracks/{self.track.pk}/like/"
        self.assertEqual(self.client.get(url).status_code, 405)
        self.assertEqual(self.client.post(url, {"action": "bad"}).status_code, 400)
        client = Client(enforce_csrf_checks=True)
        client.force_login(self.user)
        self.assertEqual(client.post(url, {"action": "like"}).status_code, 403)
        TrackLike.objects.create(user=self.user, track=self.track)
        self.track.is_published = False
        self.track.save()
        self.assertEqual(self.client.post(url, {"action": "like"}).status_code, 404)
        self.assertNotContains(self.client.get("/collection/liked/"), "Первый")

    def test_cover_validation_normalization_and_serving(self):
        with tempfile.TemporaryDirectory() as directory, override_settings(MEDIA_ROOT=directory):
            buffer = io.BytesIO()
            Image.new("RGB", (800, 400), "red").save(buffer, "JPEG")
            upload = SimpleUploadedFile("test.jpg", buffer.getvalue(), content_type="image/jpeg")
            form = TrackUploadForm(instance=self.track)
            form.cleaned_data = {"cover": upload}
            normalized = form.clean_cover()
            with Image.open(normalized) as image:
                self.assertEqual(image.size, (512, 512))
                self.assertEqual(image.format, "PNG")
            normalized.seek(0)
            self.track.cover.save("cover.png", normalized)
            response = self.client.get(f"/tracks/{self.track.pk}/cover/")
            self.assertEqual(response.status_code, 200)
            self.assertEqual(response["Content-Type"], "image/png")
            b"".join(response.streaming_content)
            response.close()
            self.track.is_published = False
            self.track.save()
            self.assertEqual(self.client.get(f"/tracks/{self.track.pk}/cover/").status_code, 404)
            form.cleaned_data = {"cover": SimpleUploadedFile("bad.svg", b"<svg></svg>")}
            from django.core.exceptions import ValidationError
            with self.assertRaises(ValidationError):
                form.clean_cover()

    def test_navigation_placeholder_and_collection(self):
        self.client.force_login(self.user)
        response = self.client.get("/catalog/", {"q": "Первый"})
        self.assertContains(response, 'class="sidebar"')
        self.assertContains(response, 'class="profile-menu"')
        self.assertContains(response, "cover-placeholder.svg")
        self.assertContains(response, "data-like-form")
        self.assertContains(self.client.get("/library/"), 'href="/collection/liked/"')
        self.assertContains(self.client.get("/"), 'href="/collection/history/"')

    def test_like_fallback_returns_to_original_page_but_not_external_urls(self):
        self.client.force_login(self.user)
        url = f"/tracks/{self.track.pk}/like/"
        target = "/catalog/?q=music&page=2"
        response = self.client.post(url, {"action":"like", "return_to":target})
        self.assertEqual(response.status_code, 302)
        self.assertEqual(response["Location"], target)
        for target in ("https://example.com/", "//example.com/", "/\\example.com/"):
            response = self.client.post(url, {"action":"unlike", "return_to":target})
            self.assertEqual(response["Location"], "/catalog/")
