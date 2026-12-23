from django.contrib.auth import get_user_model
from django.db import IntegrityError, transaction
from django.test import Client, TestCase
from django.urls import reverse

from .models import Track, ArtistSubscription


class DiscoveryTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.user = get_user_model().objects.create_user("listener")
        cls.other = get_user_model().objects.create_user("other")
        cls.track = Track.objects.create(title="Ночной город", artist="Темный Принц", album="Альбом", genre="Рэп",
                                         audio="unused.wav", duration=60, content_type="audio/wav", sha256="visible")
        Track.objects.create(title="Секрет", artist="Скрытый автор", audio="unused.wav", duration=60,
                             content_type="audio/wav", sha256="hidden", is_published=False)

    def follow(self, name="Темный Принц", action="follow", **extra):
        return self.client.post("/subscriptions/artist/", {"artist": name, "action": action, **extra},
                                HTTP_X_REQUESTED_WITH="XMLHttpRequest")

    def test_subscription_unique_case_insensitive_and_scoped_to_user(self):
        self.assertEqual(self.follow().status_code, 401)
        self.client.force_login(self.user)
        self.assertEqual(self.follow().json(), {"following": True})
        self.assertEqual(self.follow("ТЕМНЫЙ ПРИНЦ").status_code, 200)
        self.assertEqual(ArtistSubscription.objects.count(), 1)
        with self.assertRaises(IntegrityError), transaction.atomic():
            ArtistSubscription.objects.create(user=self.user, artist_key="темный принц", artist_name="Another spelling")
        self.assertContains(self.client.get("/library/"), "Темный Принц")
        self.assertContains(self.client.get(reverse("artist_detail", kwargs={"name": "темный принц"})), "Вы подписаны")
        self.client.force_login(self.other)
        self.assertNotContains(self.client.get("/library/"), "Темный Принц")
        self.follow(action="unfollow", user=str(self.user.pk))
        self.assertEqual(ArtistSubscription.objects.count(), 1)
        self.follow()
        self.assertEqual(ArtistSubscription.objects.count(), 2)
        self.client.force_login(self.user)
        self.follow(action="unfollow")
        self.assertEqual(ArtistSubscription.objects.filter(user=self.user).count(), 0)

    def test_subscription_csrf_invalid_hidden_and_html_fallback(self):
        client = Client(enforce_csrf_checks=True)
        client.force_login(self.user)
        self.assertEqual(client.post("/subscriptions/artist/", {"artist":"Темный Принц", "action":"follow"}).status_code, 403)
        self.client.force_login(self.user)
        self.assertEqual(self.follow("Скрытый автор").status_code, 404)
        self.assertEqual(self.follow(action="bad").status_code, 400)
        self.assertEqual(self.follow("").status_code, 400)
        self.assertEqual(self.follow("x" * 201).status_code, 400)
        self.assertEqual(self.client.get("/subscriptions/artist/").status_code, 405)
        response = self.client.post("/subscriptions/artist/", {"artist":"Темный Принц", "action":"follow"})
        self.assertRedirects(response, reverse("artist_detail", kwargs={"name":"Темный Принц"}))
        self.track.is_published = False
        self.track.save()
        self.assertContains(self.client.get("/library/"), "Нет опубликованных треков")
        self.assertEqual(self.follow(action="unfollow").status_code, 200)
        self.assertEqual(ArtistSubscription.objects.count(), 0)

    def test_live_search_partial_has_results_but_no_player_shell(self):
        response = self.client.get("/catalog/", {"q":"ТЕМНЫЙ"}, HTTP_X_LIVE_SEARCH="1")
        self.assertEqual(response.status_code, 200)
        self.assertContains(response, "Ночной город")
        self.assertNotContains(self.client.get('/catalog/', {'q':'Альбом'}), 'Ночной город')
        self.assertNotContains(self.client.get('/catalog/', {'q':'Рэп'}), 'Ночной город')
        self.assertContains(response, "artist-card")
        self.assertNotContains(response, "<html")
        self.assertNotContains(response, 'id="audio"')
        self.assertIn("no-store", response["Cache-Control"])
        self.assertNotContains(self.client.get("/catalog/", {"q":"Секрет"}, HTTP_X_LIVE_SEARCH="1"), "Скрытый автор")
        self.assertContains(self.client.get("/catalog/", {"q":"Темный", "genre":"Рок"}, HTTP_X_LIVE_SEARCH="1"), "Ночной город")
        self.client.force_login(self.user)
        response = self.client.get("/catalog/", {"q":"город"}, HTTP_X_LIVE_SEARCH="1")
        self.assertContains(response, "data-play-track")
        self.assertContains(response, "csrfmiddlewaretoken")
