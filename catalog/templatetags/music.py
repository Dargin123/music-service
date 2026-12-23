import json

from django import template
from django.urls import reverse
from django.templatetags.static import static

register = template.Library()


@register.simple_tag
def album_url(track):
    return reverse('album_detail', args=[track.pk])


@register.simple_tag
def track_artists(track):
    from catalog.credits import artist_names
    return artist_names(track.artist)


@register.simple_tag
def track_artist_links(track):
    from catalog.credits import artist_links
    return json.dumps(artist_links(track.artist), ensure_ascii=False)


@register.simple_tag
def cover_url(track):
    return reverse("track_cover", args=[track.pk]) if track.cover else static("cover-placeholder.svg")


@register.simple_tag
def track_liked(track, user):
    if not user.is_authenticated:
        return False
    if not hasattr(user, "_music_liked_ids"):
        user._music_liked_ids = set(user.track_likes.values_list("track_id", flat=True))
    return track.pk in user._music_liked_ids
