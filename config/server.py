"""Server configuration. Initially reachable only through an SSH tunnel."""
import os
from pathlib import Path

os.environ["MUSIC_DEBUG"] = "0"
os.environ["MUSIC_SECRET_KEY"] = (Path(__file__).resolve().parent.parent / ".server-secret").read_text().strip()
from .settings import *  # noqa: E402,F403

MIDDLEWARE.insert(1, "whitenoise.middleware.WhiteNoiseMiddleware")
if os.environ.get("MUSIC_PUBLIC_HTTPS") == "1":
    SECURE_PROXY_SSL_HEADER = ("HTTP_X_FORWARDED_PROTO", "https")
    MIDDLEWARE.insert(0, "config.proxy.LocalProxyMiddleware")
STORAGES = {
    "default": {"BACKEND": "django.core.files.storage.FileSystemStorage"},
    "staticfiles": {"BACKEND": "whitenoise.storage.CompressedManifestStaticFilesStorage"},
}
# Only for loopback + encrypted SSH forwarding. Public deployment needs HTTPS.
if os.environ.get("MUSIC_TUNNEL_ONLY") == "1":
    SECURE_SSL_REDIRECT = False
    SESSION_COOKIE_SECURE = False
    CSRF_COOKIE_SECURE = False
