"""Structured catalog and editing endpoints for the Android client."""
from django.contrib.auth import get_user_model
from django.core.paginator import Paginator
from django.db import IntegrityError, transaction
from django.db.models import Count, Min, Sum
from django.http import JsonResponse
from django.shortcuts import get_object_or_404
from django.urls import reverse
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET, require_http_methods, require_POST

from accounts.forms import ProfileForm
from catalog.albums import album_tracks
from catalog.artists import artist_albums, artist_directory, smart_artist_directory
from catalog.credits import artist_key
from catalog.forms import NewTrackUploadForm, TrackMetadataForm
from catalog.listening import recent_tracks, subscription_tracks
from catalog.models import Track
from catalog.recommendations import preferences_context
from catalog.search import smart_tracks
from catalog.subscriptions import user_subscriptions
from catalog.views import track_data
from library.forms import PlaylistForm
from library.views import owned_playlist, playlist_data, playlist_entries

from .api import authenticated, invalid_form, user_data


def _cover(track_id):
    return reverse('track_cover', args=[track_id]) if track_id else ''


def _artist(item):
    avatar, cover = item.get('avatar_id'), item.get('cover_track_id')
    return {'name': item['name'], 'count': item['count'], 'available': item.get('available', True),
            'art': reverse('artist_avatar', args=[avatar]) if avatar else _cover(cover)}


def _page(request, records, serialize, *, corrected='', size=30):
    page = Paginator(records, size).get_page(request.GET.get('page'))
    return {'results': [serialize(item) for item in page], 'pages': page.paginator.num_pages,
            'page': page.number, 'corrected_query': corrected, 'count': page.paginator.count}


@never_cache
@require_GET
def artists(request):
    directory, corrected = smart_artist_directory(request.GET.get('q', '')[:200])
    return JsonResponse(_page(request, directory, _artist, corrected=corrected))


def _artist_scope(name):
    key = artist_key(name)
    return key, Track.objects.filter(is_published=True, credits__name_key=key)


@never_cache
@require_GET
def artist(request):
    key, tracks = _artist_scope(request.GET.get('name', '')[:200])
    record = artist_directory().filter(name_key=key).first()
    if record is None:
        return JsonResponse({'error': 'not_found'}, status=404)
    albums = [{'id': row['anchor_id'], 'title': row['name'], 'year': row['year'],
               'count': row['count'], 'art': _cover(row['cover_track_id'])} for row in artist_albums(tracks)]
    return JsonResponse({**_artist(record), 'albums': albums,
                         'following': request.user.is_authenticated and
                         request.user.artist_subscriptions.filter(artist_key=key).exists()})


@never_cache
@require_GET
def artist_songs(request):
    _, tracks = _artist_scope(request.GET.get('name', '')[:200])
    matches, corrected = smart_tracks(request.GET.get('q', '')[:200], tracks=tracks,
                                     fields=('title', 'album', 'genre'))
    return JsonResponse(_page(request, matches.order_by('album', 'disc_number', 'track_number', 'pk'),
                              track_data, corrected=corrected))


@never_cache
@require_GET
def album(request, pk):
    anchor, tracks = album_tracks(pk)
    stats = tracks.aggregate(count=Count('pk'), year=Min('release_year'), seconds=Sum('duration'))
    cover = tracks.exclude(cover='').values_list('pk', flat=True).first()
    return JsonResponse({'id': anchor.pk, 'title': anchor.album, 'artist': anchor.artist, 'art': _cover(cover),
                         **stats, 'tracks': [track_data(track) for track in tracks]})


@never_cache
@require_GET
@authenticated
def subscriptions(request):
    return JsonResponse({'results': [_artist(item) for item in user_subscriptions(request.user)]})


@never_cache
@require_GET
@authenticated
def collection(request, kind):
    if kind == 'releases':
        tracks = subscription_tracks(request.user)
    elif kind == 'history':
        tracks = recent_tracks(request.user)
    elif kind == 'liked':
        tracks = Track.objects.filter(is_published=True, likes__user=request.user).order_by('-likes__created_at')
    else:
        return JsonResponse({'error': 'not_found'}, status=404)
    return JsonResponse(_page(request, tracks, track_data))


@never_cache
@require_GET
@authenticated
def recommendations(request):
    context, _ = preferences_context(request.user)
    hidden = [{'id': item.pk, 'name': (item.track.title if item.track.is_published else 'Недоступный трек')
               if item.track_id else item.artist_name} for item in context['recommendation_exclusions']]
    return JsonResponse({'enabled': not context['recommendations_disabled'], 'hidden': hidden})


@never_cache
@require_POST
@authenticated
def profile(request):
    form = ProfileForm(request.POST, instance=request.user)
    if not form.is_valid():
        return invalid_form(form)
    return JsonResponse(user_data(form.save()))


@never_cache
@require_http_methods(['GET', 'POST'])
@authenticated
def playlist_settings(request, pk):
    playlist = owned_playlist(request, pk)
    if request.method == 'GET':
        query = request.GET.get('q', '').strip()[:200]
        entries, corrected, sort = playlist_entries(playlist, query, request.GET.get('sort', 'manual'))
        return JsonResponse({**playlist_data(playlist), 'tracks': [track_data(entry.track) for entry in entries],
                             'corrected_query': corrected, 'manual': not query and sort == 'manual'})
    form = PlaylistForm(request.POST, request.FILES, instance=playlist)
    if not form.is_valid():
        return invalid_form(form)
    return JsonResponse(playlist_data(form.save()))


def _staff_track(track):
    return {**track_data(track), 'published': track.is_published}


@never_cache
@require_GET
@authenticated
def staff_tracks(request):
    if not request.user.is_staff:
        return JsonResponse({'error': 'forbidden'}, status=403)
    tracks = Track.objects.all()
    visibility = request.GET.get('visibility')
    if visibility in ('drafts', 'published'):
        tracks = tracks.filter(is_published=visibility == 'published')
    tracks, corrected = smart_tracks(request.GET.get('q', '')[:200], tracks=tracks,
                                     fields=('title', 'artist', 'album', 'genre'))
    return JsonResponse(_page(request, tracks, _staff_track, corrected=corrected))


@never_cache
@require_POST
@authenticated
def staff_upload(request):
    if not request.user.is_staff:
        return JsonResponse({'error': 'forbidden'}, status=403)
    form = NewTrackUploadForm(request.POST, request.FILES)
    if form.is_valid():
        track = form.save(commit=False)
        track.is_published = request.POST.get('published') != 'false'
        track.uploaded_by = request.user
        try:
            with transaction.atomic():
                track.save()
        except IntegrityError:
            if track.audio and track.audio._committed:
                track.audio.delete(save=False)
            form.add_error('audio', 'Этот файл уже загружен.')
        else:
            return JsonResponse(_staff_track(track), status=201)
    return invalid_form(form)


@never_cache
@require_http_methods(['GET', 'POST', 'DELETE'])
@authenticated
def staff_track(request, pk):
    if not request.user.is_staff:
        return JsonResponse({'error': 'forbidden'}, status=403)
    track = get_object_or_404(Track, pk=pk)
    if request.method == 'DELETE':
        if not request.user.has_perm('catalog.delete_track'):
            return JsonResponse({'error': 'forbidden'}, status=403)
        track.delete()
        return JsonResponse({'deleted': True})
    can_publish = request.user.has_perm('catalog.change_track')
    if request.method == 'POST':
        form = TrackMetadataForm(request.POST, request.FILES, instance=track)
        if not form.is_valid():
            return invalid_form(form)
        track = form.save(commit=False)
        if can_publish and 'published' in request.POST:
            track.is_published = request.POST['published'] == 'true'
        track.save()
    return JsonResponse({**_staff_track(track), 'can_publish': can_publish,
                         'can_delete': request.user.has_perm('catalog.delete_track')})


@never_cache
@require_GET
@authenticated
def staff_users(request):
    if not request.user.is_staff or not request.user.has_perm('accounts.view_user'):
        return JsonResponse({'error': 'forbidden'}, status=403)
    users = get_user_model().objects.order_by('username')
    query = request.GET.get('q', '').strip()[:150]
    if query:
        users = users.filter(username__icontains=query)
    return JsonResponse(_page(request, users, lambda user: {**user_data(user), 'active': user.is_active}))
