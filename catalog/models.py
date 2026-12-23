from pathlib import Path
from uuid import uuid4

from django.conf import settings
from django.db import models


def audio_path(instance, filename):
    return f"tracks/{uuid4().hex}{Path(filename).suffix.lower()}"


def cover_path(instance, filename):
    return f"covers/{uuid4().hex}.png"


def avatar_path(instance, filename):
    return f'artists/{uuid4().hex}.png'


class ArtistProfile(models.Model):
    name = models.CharField('Исполнитель', max_length=200)
    name_key = models.CharField(max_length=600, unique=True)
    avatar = models.FileField('Аватарка', upload_to=avatar_path, blank=True)
    source_url = models.URLField('Источник', max_length=1000, blank=True)

    def __str__(self):
        return self.name


class Track(models.Model):
    title = models.CharField("Название", max_length=200)
    artist = models.CharField("Исполнитель", max_length=200)
    album = models.CharField("Альбом", max_length=200, blank=True)
    genre = models.CharField("Жанр", max_length=100, blank=True)
    release_year = models.PositiveSmallIntegerField('Год релиза', null=True, blank=True)
    track_number = models.PositiveSmallIntegerField('Номер трека', null=True, blank=True)
    disc_number = models.PositiveSmallIntegerField('Номер диска', null=True, blank=True)
    metadata_source = models.URLField('Источник метаданных', max_length=1000, blank=True)
    audio = models.FileField("Аудиофайл", upload_to=audio_path)
    cover = models.FileField("Обложка", upload_to=cover_path, blank=True)
    duration = models.FloatField("Длительность, секунд", editable=False)
    play_count = models.PositiveBigIntegerField(db_default=0, editable=False)
    content_type = models.CharField(max_length=50, editable=False)
    sha256 = models.CharField(max_length=64, unique=True, editable=False)
    uploaded_by = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.SET_NULL,
                                    null=True, editable=False)
    is_published = models.BooleanField("Опубликован", default=True)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        ordering = ["-created_at", "-pk"]
        verbose_name = "трек"
        verbose_name_plural = "треки"

    @property
    def duration_label(self):
        seconds = int(self.duration)
        return f"{seconds // 60}:{seconds % 60:02d}"

    def __str__(self):
        return f"{self.artist} — {self.title}"


class TrackSearch(models.Model):
    """Normalized metadata maintained by SQLite triggers, including bulk writes."""
    track = models.OneToOneField(Track, primary_key=True, on_delete=models.CASCADE, related_name='search_index')
    title = models.TextField()
    artist = models.TextField(db_index=True)
    album = models.TextField(db_index=True)
    genre = models.TextField(db_index=True)


class TrackCredit(models.Model):
    track = models.ForeignKey(Track, on_delete=models.CASCADE, related_name='credits')
    name = models.CharField(max_length=200)
    name_key = models.CharField(max_length=600, db_index=True)

    class Meta:
        constraints = [models.UniqueConstraint(fields=('track', 'name_key'), name='unique_track_credit')]


class TrackLike(models.Model):
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="track_likes")
    track = models.ForeignKey(Track, on_delete=models.CASCADE, related_name="likes")
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        constraints = [models.UniqueConstraint(fields=("user", "track"), name="unique_user_track_like")]
        ordering = ["-created_at", "-pk"]


class ArtistSubscription(models.Model):
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="artist_subscriptions")
    artist_name = models.CharField(max_length=200)
    artist_key = models.CharField(max_length=600)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        constraints = [models.UniqueConstraint(fields=("user", "artist_key"), name="unique_user_artist_subscription")]
        ordering = ["-created_at", "-pk"]


class ListeningHistory(models.Model):
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="listening_history")
    track = models.ForeignKey(Track, on_delete=models.CASCADE, related_name="listening_history")
    last_played = models.DateTimeField(auto_now=True, db_index=True)
    last_counted_start = models.DateTimeField(null=True, editable=False)

    class Meta:
        ordering = ["-last_played", "-pk"]
        constraints = [models.UniqueConstraint(fields=("user", "track"), name="unique_user_history_track")]


class RecommendationSettings(models.Model):
    user = models.OneToOneField(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    enabled = models.BooleanField(default=True)
    reset_at = models.DateTimeField(null=True)


class ListeningAttempt(models.Model):
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    track = models.ForeignKey(Track, on_delete=models.CASCADE)
    attempt_id = models.UUIDField()
    started_at = models.DateTimeField(db_index=True)
    source = models.CharField(max_length=16)
    sequence = models.PositiveIntegerField()
    seconds = models.FloatField()
    heard = models.FloatField()
    outcome = models.CharField(max_length=12)

    class Meta:
        constraints = [models.UniqueConstraint(fields=('user', 'attempt_id'), name='unique_listening_attempt')]
        indexes = [models.Index(fields=('user', '-started_at'), name='listener_attempt_recent')]


class RecommendationExclusion(models.Model):
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)
    track = models.ForeignKey(Track, on_delete=models.CASCADE, null=True)
    artist_key = models.CharField(max_length=600, blank=True)
    artist_name = models.CharField(max_length=200, blank=True)

    class Meta:
        constraints = [
            models.UniqueConstraint(fields=('user', 'track'), condition=models.Q(track__isnull=False), name='unique_hidden_recommendation_track'),
            models.UniqueConstraint(fields=('user', 'artist_key'), condition=models.Q(track__isnull=True), name='unique_hidden_recommendation_artist'),
        ]
