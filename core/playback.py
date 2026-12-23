"""Resolve saved browser queue IDs against current, published catalog records."""
import json

from django.db.models import Exists, OuterRef
from django.http import JsonResponse
from django.templatetags.static import static
from django.urls import reverse
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_POST

from catalog.models import Track, TrackLike
from catalog.credits import artist_links
from .api import authenticated


def playback_tracks(tracks, user):
    likes = TrackLike.objects.filter(user=user, track_id=OuterRef('pk'))
    return [{
        'id': str(track.pk), 'audioVersion': track.sha256,
        'src': reverse('track_stream', args=[track.pk]),
        'historyUrl': reverse('track_played', args=[track.pk]),
        'likeUrl': reverse('track_like', args=[track.pk]), 'liked': track.liked,
        'cover': reverse('track_cover', args=[track.pk]) if track.cover else static('cover-placeholder.svg'),
        'title': track.title, 'artist': track.artist, 'genre': track.genre,
        'artistLinks': artist_links(track.artist),
    } for track in tracks.annotate(liked=Exists(likes))]


@never_cache
@require_POST
@authenticated
def resolve(request):
    try:
        if request.content_type != 'application/json' or len(request.body) > 16384:
            raise ValueError
        payload = json.loads(request.body)
        ids = payload['ids']
        if not isinstance(ids, list) or not 1 <= len(ids) <= 100:
            raise ValueError
        if any(type(pk) is not int or not 0 < pk <= 2**63 - 1 for pk in ids):
            raise ValueError
    except (ValueError, TypeError, KeyError, UnicodeDecodeError):
        return JsonResponse({'error': 'invalid_queue'}, status=400)
    tracks = Track.objects.filter(pk__in=ids, is_published=True)
    found = {int(track['id']): track for track in playback_tracks(tracks, request.user)}
    return JsonResponse({'account': str(request.user.pk),
                         'tracks': [found[pk] for pk in dict.fromkeys(ids) if pk in found]})
