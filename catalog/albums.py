from django.core.paginator import Paginator
from django.db.models import Count, Max, Min, Sum, Value
from django.db.models.functions import Coalesce
from django.http import Http404, JsonResponse
from django.shortcuts import get_object_or_404, render
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET

from core.api import authenticated
from core.playback import playback_tracks
from .credits import artist_key, artist_names
from .models import Track


def album_tracks(pk):
    anchor = get_object_or_404(Track, pk=pk, is_published=True)
    if not anchor.album:
        raise Http404
    tracks = Track.objects.filter(is_published=True, search_index__album=artist_key(anchor.album))
    if anchor.metadata_source:
        tracks = tracks.filter(metadata_source=anchor.metadata_source)
    else:
        names = artist_names(anchor.artist)
        if not names:
            raise Http404
        tracks = tracks.filter(credits__name_key=artist_key(names[0]))
    return anchor, tracks.order_by(Coalesce('disc_number', Value(1)), Coalesce('track_number', Value(2147483647)), 'pk')


@never_cache
@require_GET
def detail(request, pk):
    anchor, tracks = album_tracks(pk)
    stats = tracks.aggregate(count=Count('pk'), year=Min('release_year'), discs=Max('disc_number'), seconds=Sum('duration'))
    seconds = int(stats['seconds'] or 0)
    stats['duration'] = f'{seconds // 3600}:{seconds // 60 % 60:02d}:{seconds % 60:02d}' if seconds >= 3600 else f'{seconds // 60}:{seconds % 60:02d}'
    return render(request, 'catalog/album.html', {
        'album': anchor, 'album_artists': artist_names(anchor.artist), 'stats': stats,
        'artwork_track': tracks.exclude(cover='').first() or anchor,
        'page': Paginator(tracks, 50).get_page(request.GET.get('page')),
        'playlists': request.user.playlists.all() if request.user.is_authenticated else [],
    })


@never_cache
@require_GET
@authenticated
def play(request, pk):
    _, tracks = album_tracks(pk)
    return JsonResponse({'account': str(request.user.pk), 'tracks': playback_tracks(tracks, request.user)})
