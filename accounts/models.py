from django.contrib.auth.models import AbstractUser
from django.db import models
from django.db.models.functions import Lower


class User(AbstractUser):
    """Account shared by the web, desktop and Android clients."""

    display_name = models.CharField("Имя в профиле", max_length=80, blank=True)
    bio = models.TextField("О себе", max_length=500, blank=True)

    class Meta(AbstractUser.Meta):
        constraints = [models.UniqueConstraint(Lower("username"), name="unique_username_lower")]


class AuthRateLimit(models.Model):
    key = models.CharField(max_length=64, primary_key=True)
    attempts = models.PositiveIntegerField(default=0)
    expires_at = models.DateTimeField(db_index=True)
