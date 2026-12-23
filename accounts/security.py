import hashlib
from datetime import timedelta

from django.db.models import F
from django.utils import timezone

from .models import AuthRateLimit


def auth_rate_limited(request, scope):
    """Shared database counter; never trust client-supplied forwarded IP headers."""
    now = timezone.now()
    window = int(now.timestamp()) // 600
    address = request.META.get("REMOTE_ADDR", "unknown")
    key = hashlib.sha256(f"{scope}:{address}:{window}".encode()).hexdigest()
    AuthRateLimit.objects.filter(expires_at__lt=now).delete()
    counter, _ = AuthRateLimit.objects.get_or_create(
        key=key, defaults={"expires_at": now + timedelta(minutes=20)}
    )
    AuthRateLimit.objects.filter(pk=key).update(attempts=F("attempts") + 1)
    counter.refresh_from_db(fields=["attempts"])
    return counter.attempts > (10 if scope == "register" else 30)
