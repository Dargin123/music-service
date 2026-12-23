from django.conf import settings
from django.db import models
from uuid import uuid4


def playlist_cover_path(instance, filename):
    return f'covers/playlists/{uuid4().hex}.png'


class Playlist(models.Model):
    owner = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="playlists")
    title = models.CharField("Название", max_length=120)
    description = models.TextField("Описание", max_length=1000, blank=True)
    cover = models.ImageField('Обложка', upload_to=playlist_cover_path, blank=True)
    created_at = models.DateTimeField(auto_now_add=True)
    updated_at = models.DateTimeField(auto_now=True)
    revision = models.PositiveBigIntegerField(default=0, editable=False)

    class Meta:
        ordering = ["-updated_at", "-pk"]

    def __str__(self):
        return self.title


class PlaylistTrack(models.Model):
    playlist = models.ForeignKey(Playlist, on_delete=models.CASCADE, related_name="entries")
    track = models.ForeignKey("catalog.Track", on_delete=models.CASCADE)
    added_at = models.DateTimeField(auto_now_add=True)
    position = models.PositiveIntegerField(default=0)

    class Meta:
        ordering = ["position", "pk"]
        indexes = [models.Index(fields=('playlist', 'position', 'id'), name='playlist_track_order')]
        constraints = [models.UniqueConstraint(fields=("playlist", "track"), name="unique_playlist_track")]
