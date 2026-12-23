from django.contrib.auth import get_user_model
from django.db import IntegrityError, transaction
from django.test import Client, TestCase

from .models import AuthRateLimit

User = get_user_model()
PASSWORD = "Aurora!River-9842"


class AccountTests(TestCase):
    def registration(self, **overrides):
        return {"username": "listener", "display_name": "Слушатель",
                "password1": PASSWORD, "password2": PASSWORD, **overrides}

    def test_web_registration_logs_in_without_admin_permissions(self):
        response = self.client.post("/register/", self.registration(is_staff="true", is_superuser="true"))
        self.assertRedirects(response, "/catalog/")
        user = User.objects.get(username="listener")
        self.assertTrue(user.check_password(PASSWORD))
        self.assertFalse(user.is_staff)
        self.assertFalse(user.is_superuser)
        self.assertEqual(self.client.get("/api/v1/me/").json()["id"], user.pk)
        self.assertEqual(self.client.get("/admin/").status_code, 302)

    def test_invalid_password_duplicate_and_case_variant_rejected(self):
        for payload in [self.registration(password2="different"),
                        self.registration(password1="123", password2="123")]:
            self.assertEqual(self.client.post("/api/v1/auth/register/", payload,
                                             content_type="application/json").status_code, 400)
        self.assertEqual(User.objects.count(), 0)
        User.objects.create_user("Listener", password=PASSWORD)
        response = self.client.post("/api/v1/auth/register/", self.registration(), content_type="application/json")
        self.assertEqual(response.status_code, 400)
        self.assertIn("username", response.json()["fields"])
        with self.assertRaises(IntegrityError), transaction.atomic():
            User.objects.create_user("LISTENER", password=PASSWORD)

    def test_csrf_registration_login_logout_and_session_rotation(self):
        client = Client(enforce_csrf_checks=True)
        self.assertEqual(client.post("/api/v1/auth/register/", self.registration(),
                                     content_type="application/json").status_code, 403)
        token = client.get("/api/v1/auth/csrf/").json()["csrfToken"]
        response = client.post("/api/v1/auth/register/", self.registration(),
                               content_type="application/json", HTTP_X_CSRFTOKEN=token)
        self.assertEqual(response.status_code, 201)
        self.assertEqual(client.get("/api/v1/profile/").json()["display_name"], "Слушатель")
        self.assertEqual(client.get("/api/v1/auth/logout/").status_code, 405)
        self.assertEqual(client.post("/api/v1/auth/logout/").status_code, 403)
        token = client.get("/api/v1/auth/csrf/").json()["csrfToken"]
        self.assertEqual(client.post("/api/v1/auth/logout/", HTTP_X_CSRFTOKEN=token).status_code, 200)
        self.assertEqual(client.get("/api/v1/me/").status_code, 401)
        token = client.get("/api/v1/auth/csrf/").json()["csrfToken"]
        response = client.post("/api/v1/auth/login/", {"username": "listener", "password": PASSWORD},
                               content_type="application/json", HTTP_X_CSRFTOKEN=token)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(client.get("/library/").status_code, 200)

    def test_login_rejects_wrong_password_and_inactive_account(self):
        user = User.objects.create_user("listener", password=PASSWORD)
        for username, password in [("listener", "wrong"), ("missing", PASSWORD)]:
            response = self.client.post("/api/v1/auth/login/", {"username": username, "password": password},
                                        content_type="application/json")
            self.assertEqual(response.status_code, 401)
            self.assertEqual(response.json()["error"], "invalid_credentials")
        user.is_active = False
        user.save()
        self.assertEqual(self.client.post("/api/v1/auth/login/", {"username": "listener", "password": PASSWORD},
                                          content_type="application/json").status_code, 401)

    def test_profile_updates_only_current_account_and_safe_fields(self):
        user = User.objects.create_user("listener", password=PASSWORD)
        other = User.objects.create_user("other", password=PASSWORD)
        self.client.force_login(user)
        response = self.client.patch("/api/v1/profile/", {
            "display_name": "Новое имя", "bio": "Люблю музыку", "id": str(other.pk),
            "username": "changed", "is_staff": "true",
        }, content_type="application/json")
        self.assertEqual(response.status_code, 200)
        user.refresh_from_db()
        other.refresh_from_db()
        self.assertEqual(user.display_name, "Новое имя")
        self.assertEqual(user.username, "listener")
        self.assertFalse(user.is_staff)
        self.assertEqual(other.display_name, "")
        self.assertEqual(self.client.patch("/api/v1/profile/", {"bio": "x" * 501},
                                          content_type="application/json").status_code, 400)

    def test_rate_limit_is_shared_between_web_and_api(self):
        for _ in range(10):
            self.client.post("/api/v1/auth/register/", {}, content_type="application/json")
        response = self.client.post("/register/", self.registration())
        self.assertEqual(response.status_code, 429)
        self.assertEqual(response.headers["Retry-After"], "600")
        self.assertEqual(User.objects.count(), 0)
        self.assertEqual(AuthRateLimit.objects.count(), 1)
        # Another client address gets its own budget.
        response = self.client.post("/api/v1/auth/register/", self.registration(),
                                    content_type="application/json", REMOTE_ADDR="192.0.2.10")
        self.assertEqual(response.status_code, 201)

    def test_json_validation_and_external_next_redirect(self):
        for body in ['[]', 'null', '{', '{"username": []}']:
            self.assertEqual(self.client.post("/api/v1/auth/register/", body,
                                              content_type="application/json").status_code, 400)
        self.assertEqual(self.client.post("/api/v1/auth/register/", {}).status_code, 400)
        User.objects.create_user("listener", password=PASSWORD)
        response = self.client.post("/login/?next=https://example.com/", {"username": "listener", "password": PASSWORD})
        self.assertRedirects(response, "/catalog/")

    def test_pages_render_and_web_logout_is_post_only(self):
        self.assertContains(self.client.get("/register/"), "Создай аккаунт")
        self.assertContains(self.client.get("/login/"), "Твоя библиотека ждёт")
        for url in ("/login/", "/register/"):
            response = self.client.get(url)
            self.assertContains(response, 'class="auth-layout"')
            self.assertNotContains(response, 'class="sidebar"')
            self.assertNotContains(response, 'class="topbar"')
            self.assertNotContains(response, 'id="audio"')
            self.assertNotContains(response, '<script')
        self.assertEqual(self.client.get("/logout/").status_code, 405)
        self.assertEqual(self.client.get("/profile/").status_code, 302)
