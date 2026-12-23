from django.contrib.auth import get_user_model
from django.test import Client, TestCase

from .models import Playlist


class PlaylistTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.owner = get_user_model().objects.create_user("owner", password="Aurora!River-9842")
        cls.other = get_user_model().objects.create_user("other", password="Aurora!River-9842")
        cls.playlist = Playlist.objects.create(owner=cls.owner, title="Личное", description="Не для других")

    def test_anonymous_users_cannot_access_playlist_api(self):
        for method, url in [("get", "/api/v1/playlists/"), ("post", "/api/v1/playlists/"),
                            ("get", f"/api/v1/playlists/{self.playlist.pk}/"),
                            ("patch", f"/api/v1/playlists/{self.playlist.pk}/"),
                            ("delete", f"/api/v1/playlists/{self.playlist.pk}/")]:
            self.assertEqual(getattr(self.client, method)(url).status_code, 401)

    def test_other_user_cannot_read_change_delete_or_list_private_playlist(self):
        self.client.force_login(self.other)
        self.assertEqual(self.client.get("/api/v1/playlists/").json()["results"], [])
        self.assertNotContains(self.client.get("/library/"), "Не для других")
        url = f"/api/v1/playlists/{self.playlist.pk}/"
        for method in ("get", "patch", "delete"):
            response = getattr(self.client, method)(url, {"title": "hacked"}, content_type="application/json")
            self.assertEqual(response.status_code, 404)
        self.assertEqual(self.client.get(f"/playlists/{self.playlist.pk}/edit/").status_code, 404)
        self.assertEqual(self.client.get(f"/playlists/{self.playlist.pk}/").status_code, 404)
        self.assertEqual(self.client.post(f"/playlists/{self.playlist.pk}/edit/", {"title": "hacked"}).status_code, 404)
        self.assertEqual(self.client.post(f"/playlists/{self.playlist.pk}/delete/").status_code, 404)
        self.playlist.refresh_from_db()
        self.assertEqual(self.playlist.title, "Личное")

    def test_crud_and_owner_cannot_be_spoofed(self):
        self.client.force_login(self.owner)
        response = self.client.post("/api/v1/playlists/", {"title": "В дорогу", "owner": str(self.other.pk)},
                                    content_type="application/json")
        self.assertEqual(response.status_code, 201)
        playlist = Playlist.objects.get(pk=response.json()["id"])
        self.assertEqual(playlist.owner, self.owner)
        url = f"/api/v1/playlists/{playlist.pk}/"
        self.assertEqual(self.client.patch(url, {"description": "Новая подборка", "owner": str(self.other.pk)},
                                          content_type="application/json").status_code, 200)
        self.assertEqual(self.client.get(url).json()["title"], "В дорогу")
        self.assertEqual(self.client.get("/api/v1/playlists/").json()["count"], 2)
        self.assertEqual(self.client.delete(url).status_code, 200)
        self.assertFalse(Playlist.objects.filter(pk=playlist.pk).exists())

    def test_validation_csrf_and_xss(self):
        self.client.force_login(self.owner)
        for payload in [{"title": "   "}, {"title": "x" * 121}, {"title": "valid", "description": "x" * 1001}]:
            self.assertEqual(self.client.post("/api/v1/playlists/", payload,
                                              content_type="application/json").status_code, 400)
        self.playlist.title = '<script>alert("x")</script>'
        self.playlist.save()
        self.assertNotContains(self.client.get("/library/"), '<script>alert("x")</script>')
        self.assertContains(self.client.get("/library/"), "&lt;script&gt;")
        client = Client(enforce_csrf_checks=True)
        client.force_login(self.owner)
        self.assertEqual(client.post("/api/v1/playlists/", {"title": "New"},
                                     content_type="application/json").status_code, 403)
        self.assertEqual(client.delete(f"/api/v1/playlists/{self.playlist.pk}/").status_code, 403)
        self.assertEqual(client.patch("/api/v1/profile/", {"bio": "New"},
                                      content_type="application/json").status_code, 403)

    def test_web_playlist_flow_and_logout_hides_library(self):
        self.client.force_login(self.other)
        self.assertContains(self.client.get("/playlists/new/"), "Новая подборка")
        response = self.client.post("/playlists/new/", {"title": "Вечер"})
        playlist = self.other.playlists.get()
        self.assertRedirects(response, f'/playlists/{playlist.pk}/')
        detail = self.client.get(f'/playlists/{playlist.pk}/')
        self.assertContains(detail, '<h1>Вечер</h1>')
        self.assertContains(detail, '>Редактировать</a>')
        self.assertNotContains(detail, 'name="title"')
        self.assertNotContains(detail, 'name="description"')
        self.assertEqual(self.client.get(f"/playlists/{playlist.pk}/edit/").status_code, 200)
        self.assertRedirects(self.client.post(f"/playlists/{playlist.pk}/edit/", {"title": "Утро"}), f"/playlists/{playlist.pk}/")
        self.assertContains(self.client.get("/library/"), "Утро")
        self.assertRedirects(self.client.post(f"/playlists/{playlist.pk}/delete/"), "/library/")
        self.assertRedirects(self.client.post("/logout/"), "/login/")
        self.assertEqual(self.client.get("/library/").status_code, 302)
