from django.contrib import admin

from .forms import TrackUploadForm
from .models import Track
from .search import search_tracks


@admin.register(Track)
class TrackAdmin(admin.ModelAdmin):
    form = TrackUploadForm
    list_display = ("title", "artist", "album", "genre", "duration_label", "is_published")
    search_fields = ("title", "artist", "album", "genre")
    list_filter = ("is_published",)

    def get_search_results(self, request, queryset, search_term):
        return search_tracks(search_term, tracks=queryset, fields=('title', 'artist', 'album', 'genre')), False

    def save_model(self, request, obj, form, change):
        if not change:
            obj.uploaded_by = request.user
        super().save_model(request, obj, form, change)
