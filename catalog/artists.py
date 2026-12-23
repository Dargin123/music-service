"""Indexed artist credits; unpublished tracks never enter public artist pages."""
from django.core.paginator import Paginator
from django.db.models import Count, Exists, Min, OuterRef, Subquery, Sum, Value
from django.db.models.functions import Coalesce, StrIndex
from django.http import Http404, FileResponse
from django.shortcuts import get_object_or_404, render
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET

from .models import Track, ArtistProfile, TrackCredit
from .credits import artist_key
from .search import resolve_search, search_tracks, smart_tracks


def artist_directory(query='', *, tracks=None):
    credits = TrackCredit.objects.filter(track__is_published=True)
    if tracks is not None:
        credits = credits.filter(track__in=tracks)
    words = artist_key(query[:200]).split()
    if words:
        credits = credits.filter(track__in=search_tracks(query, fields=('artist',)))
        for index, word in enumerate(words):
            alias = f'match_{index}'
            credits = credits.alias(**{alias: StrIndex('name_key', Value(word))}).filter(**{f'{alias}__gt': 0})
    profiles = ArtistProfile.objects.filter(name_key=OuterRef('name_key'))
    cover = TrackCredit.objects.filter(name_key=OuterRef('name_key'), track__is_published=True).exclude(
        track__cover='').order_by('-track__created_at', '-track_id')
    plays = TrackCredit.objects.filter(name_key=OuterRef('name_key'), track__is_published=True
        ).order_by().values('name_key').annotate(total=Sum('track__play_count')).values('total')
    return credits.values('name_key').annotate(
        name=Coalesce(Subquery(profiles.values('name')[:1]), Min('name')),
        count=Count('track_id'),
        play_count=Coalesce(Subquery(plays), 0),
        cover_track_id=Subquery(cover.values('track_id')[:1]),
        avatar_id=Subquery(profiles.exclude(avatar='').values('pk')[:1]),
        has_profile=Exists(profiles),
    ).order_by('name_key')


def smart_artist_directory(query, *, tracks=None):
    def vocabulary():
        credits = TrackCredit.objects.filter(track__is_published=True)
        if tracks is not None:
            credits = credits.filter(track__in=tracks)
        return credits.order_by().values_list('name_key', flat=True).distinct().iterator()

    return resolve_search(query, lambda text: artist_directory(text, tracks=tracks), vocabulary)


@never_cache
@require_GET
def avatar(request, pk):
    profile = get_object_or_404(ArtistProfile, pk=pk)
    if not profile.avatar or not TrackCredit.objects.filter(name_key=profile.name_key, track__is_published=True).exists():
        raise Http404
    try:
        response = FileResponse(profile.avatar.open('rb'), content_type='image/png')
    except (OSError, ValueError):
        raise Http404 from None
    response['X-Content-Type-Options'] = 'nosniff'
    return response


@never_cache
@require_GET
def index(request):
    query = request.GET.get('q', '').strip()[:200]
    matches, corrected = smart_artist_directory(query)
    page = Paginator(matches, 36).get_page(request.GET.get('page'))
    template = 'catalog/artist_directory_results.html' if request.headers.get('X-Live-Search') == '1' else 'catalog/artists.html'
    return render(request, template, {'page': page, 'query': query, 'corrected_query': corrected})


@never_cache
@require_GET
def detail(request, name):
    key = artist_key(name)
    artist = artist_directory().filter(name_key=key).first()
    if artist is None:
        raise Http404('Исполнитель не найден')
    tracks = Track.objects.filter(is_published=True, credits__name_key=key)
    albums = artist_albums(tracks)
    genres = tracks.exclude(genre='').order_by().values('search_index__genre').annotate(name=Min('genre')).order_by('search_index__genre')
    query = request.GET.get('q', '').strip()[:200]
    album = request.GET.get('album', '').strip()[:200]
    genre = request.GET.get('genre', '').strip()[:100]
    if album:
        tracks = tracks.filter(search_index__album=artist_key(album))
    if genre:
        tracks = tracks.filter(search_index__genre=artist_key(genre))
    filtered, corrected = smart_tracks(query, tracks=tracks, fields=('title', 'album', 'genre'))
    filtered = filtered.order_by('album', 'disc_number', 'track_number', 'pk')
    template = 'catalog/artist_track_results.html' if request.headers.get('X-Live-Search') == '1' else 'catalog/artist.html'
    return render(request, template, {
        'following': request.user.is_authenticated and request.user.artist_subscriptions.filter(artist_key=key).exists(),
        'artist': artist, 'albums': albums, 'genres': [item['name'] for item in genres],
        'query': query, 'corrected_query': corrected, 'selected_album': album, 'selected_genre': genre,
        'page': Paginator(filtered, 30).get_page(request.GET.get('page')),
        'playlists': request.user.playlists.all() if request.user.is_authenticated else [],
    })


def artist_albums(tracks):
    covers = tracks.filter(search_index__album=OuterRef('search_index__album')).exclude(cover='').order_by('pk')
    return tracks.exclude(album='').order_by().values('search_index__album').annotate(
        name=Min('album'), count=Count('pk'), anchor_id=Min('pk'), year=Min('release_year'),
        cover_track_id=Subquery(covers.values('pk')[:1])).order_by('search_index__album')
