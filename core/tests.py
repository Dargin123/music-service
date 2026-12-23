from unittest.mock import patch

from django.contrib.auth import get_user_model
from django.db import OperationalError
from django.test import TestCase, SimpleTestCase, RequestFactory
from django.core.exceptions import RequestDataTooBig
from core.uploads import BoundedUploadHandler
from config.proxy import LocalProxyMiddleware


class ProxyTests(SimpleTestCase):
    def test_upload_limit_is_cumulative_and_only_staff_gets_audio_budget(self):
        from types import SimpleNamespace
        request = SimpleNamespace(user=SimpleNamespace(is_staff=False))
        handler = BoundedUploadHandler(request)
        handler.limit = 10
        self.assertEqual(handler.receive_data_chunk(b'123456',0), b'123456')
        with self.assertRaises(RequestDataTooBig):
            handler.receive_data_chunk(b'78901',0)
        staff = BoundedUploadHandler(SimpleNamespace(user=SimpleNamespace(is_staff=True)))
        self.assertEqual(staff.limit,105*1024*1024)

    def test_only_loopback_proxy_can_supply_client_address(self):
        middleware = LocalProxyMiddleware(lambda request: request.META["REMOTE_ADDR"])
        factory = RequestFactory()
        self.assertEqual(middleware(factory.get("/", REMOTE_ADDR="127.0.0.1", HTTP_X_REAL_IP="203.0.113.8")), "203.0.113.8")
        self.assertEqual(middleware(factory.get("/", REMOTE_ADDR="192.0.2.8", HTTP_X_REAL_IP="203.0.113.8")), "192.0.2.8")
        self.assertEqual(middleware(factory.get("/", REMOTE_ADDR="127.0.0.1", HTTP_X_REAL_IP="invalid")), "127.0.0.1")


class FoundationTests(TestCase):
    def test_health_checks_database(self):
        self.assertEqual(self.client.get("/api/v1/health/").json(), {"status": "ok"})
        with patch("core.views.connection.cursor", side_effect=OperationalError("private details")):
            response = self.client.get("/api/v1/health/")
        self.assertEqual(response.status_code, 503)
        self.assertNotIn(b"private details", response.content)

    def test_profile_requires_login_and_does_not_leak_email(self):
        self.assertEqual(self.client.get("/api/v1/me/").status_code, 401)
        user = get_user_model().objects.create_user("listener", password="example-test-password")
        self.assertNotEqual(user.password, "example-test-password")
        self.client.force_login(user)
        response = self.client.get("/api/v1/me/")
        self.assertEqual(response.json(), {"id": user.pk, "username": "listener", "is_staff": False})
        self.assertIn("no-store", response.headers["Cache-Control"])

    def test_regular_user_cannot_enter_admin(self):
        user = get_user_model().objects.create_user("listener", password="example-test-password")
        self.client.force_login(user)
        self.assertEqual(self.client.get("/admin/").status_code, 302)

    def test_admin_can_enter_admin(self):
        user = get_user_model().objects.create_superuser("owner", password="example-test-password")
        self.client.force_login(user)
        self.assertEqual(self.client.get("/admin/").status_code, 200)

    def test_api_rejects_mutations(self):
        self.assertEqual(self.client.post("/api/v1/health/").status_code, 405)
        self.assertEqual(self.client.post("/api/v1/me/").status_code, 405)
