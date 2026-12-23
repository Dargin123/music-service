from django.contrib.auth.decorators import login_required
from django.http import JsonResponse
from django.http import Http404, FileResponse
from django.urls import reverse
from django.contrib import messages
import json
from django.shortcuts import get_object_or_404, redirect, render
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET, require_POST, require_http_methods

from core.api import authenticated, invalid_form, json_payload
from .forms import PlaylistForm
from .models import Playlist, PlaylistTrack
from catalog.models import Track
from catalog.views import track_data
from catalog.subscriptions import user_subscriptions
from catalog.search import smart_tracks
from . import operations


@never_cache
@login_required
@require_GET
def library(request):
    return render(request, "library/index.html", {"playlists": request.user.playlists.all(),
                                                 "subscriptions": user_subscriptions(request.user)})


@never_cache
@login_required
@require_GET
def playlist_detail(request, pk):
    playlist = get_object_or_404(Playlist, pk=pk, owner=request.user)
    query = request.GET.get('q', '').strip()[:200]
    sort = request.GET.get('sort', 'manual')
    entries, corrected, sort = playlist_entries(playlist, query, sort)
    template = 'library/search_results.html' if request.headers.get('X-Live-Search') == '1' else 'library/detail.html'
    return render(request, template, {'playlist':playlist, 'entries':entries,
        'playlists':request.user.playlists.all(), 'targets':request.user.playlists.exclude(pk=pk),
        'query':query, 'corrected_query':corrected, 'sort':sort, 'manual_order':not query and sort == 'manual',
        'total_count':playlist.entries.filter(track__is_published=True).count()})


def playlist_entries(playlist, query='', sort='manual'):
    entries = playlist.entries.filter(track__is_published=True).select_related('track')
    orders = {'manual': ('position', 'pk'), 'title': ('track__search_index__title', 'pk'),
              'artist': ('track__search_index__artist', 'track__search_index__title', 'pk'),
              'newest': ('-added_at', '-pk'), 'oldest': ('added_at', 'pk'),
              'duration': ('track__duration', 'pk')}
    if sort not in orders:
        sort = 'manual'
    corrected = ''
    if query:
        allowed = Track.objects.filter(is_published=True, pk__in=entries.order_by().values('track_id'))
        matching, corrected = smart_tracks(query, tracks=allowed, fields=('title', 'artist', 'album'))
        entries = entries.filter(track__in=matching)
    return entries.order_by(*orders[sort]), corrected, sort


@never_cache
@login_required
@require_http_methods(["GET", "POST"])
def playlist_edit(request, pk=None):
    playlist = get_object_or_404(Playlist, pk=pk, owner=request.user) if pk else None
    form = PlaylistForm(request.POST if request.method == "POST" else None,
                        request.FILES if request.method == "POST" else None, instance=playlist)
    if request.method == "POST" and form.is_valid():
        instance = form.save(commit=False)
        instance.owner = request.user
        instance.save()
        return redirect('playlist_detail', pk=instance.pk)
    return render(request, "library/edit.html", {"form": form, "playlist": playlist})


@never_cache
@login_required
@require_http_methods(['GET', 'HEAD'])
def playlist_cover(request, pk):
    playlist = get_object_or_404(Playlist, pk=pk, owner=request.user)
    if not playlist.cover:
        raise Http404
    try:
        response = FileResponse(playlist.cover.open('rb'), content_type='image/png')
    except OSError:
        raise Http404 from None
    response['X-Content-Type-Options'] = 'nosniff'
    return response


@never_cache
@login_required
@require_POST
def playlist_delete(request, pk):
    get_object_or_404(Playlist, pk=pk, owner=request.user).delete()
    return redirect("library")


def playlist_data(playlist):
    return {"id": playlist.pk, "title": playlist.title, "description": playlist.description,
            "revision": playlist.revision,
            "cover_url": reverse('playlist_cover', args=[playlist.pk]) if playlist.cover else None,
            "track_count": playlist.entries.filter(track__is_published=True).count(),
            "created_at": playlist.created_at.isoformat(), "updated_at": playlist.updated_at.isoformat()}


@never_cache
@require_http_methods(["GET", "POST"])
@authenticated
def api_playlists(request):
    if request.method == "GET":
        # Bounded pagination, even when a user has many playlists.
        try:
            page = max(1, int(request.GET.get("page", "1")))
        except ValueError:
            return JsonResponse({"error": "invalid_page"}, status=400)
        playlists = request.user.playlists.all()
        start = (page - 1) * 50
        return JsonResponse({"count": playlists.count(), "page": page,
                             "results": [playlist_data(item) for item in playlists[start:start + 50]]})
    try:
        payload = json_payload(request)
    except ValueError as error:
        return JsonResponse({"error": str(error)}, status=400)
    form = PlaylistForm(payload)
    if not form.is_valid():
        return invalid_form(form)
    playlist = form.save(commit=False)
    playlist.owner = request.user
    playlist.save()
    return JsonResponse(playlist_data(playlist), status=201)


@never_cache
@require_http_methods(["GET", "PATCH", "DELETE"])
@authenticated
def api_playlist(request, pk):
    # Ownership is checked for every operation, including reads.
    playlist = Playlist.objects.filter(pk=pk, owner=request.user).first()
    if playlist is None:
        return JsonResponse({"error": "not_found"}, status=404)
    if request.method == "DELETE":
        playlist.delete()
        return JsonResponse({"status": "deleted"})
    if request.method == "PATCH":
        try:
            payload = json_payload(request)
        except ValueError as error:
            return JsonResponse({"error": str(error)}, status=400)
        data = {field: payload.get(field, getattr(playlist, field)) for field in ("title", "description")}
        form = PlaylistForm(data, instance=playlist)
        if not form.is_valid():
            return invalid_form(form)
        playlist = form.save()
    result = playlist_data(playlist)
    result["tracks"] = [track_data(entry.track) for entry in playlist.entries.filter(track__is_published=True).select_related("track")]
    return JsonResponse(result)


def owned_playlist(request, pk):
    try:
        pk = int(pk)
    except (ValueError, TypeError):
        raise Http404 from None
    return get_object_or_404(Playlist, pk=pk, owner=request.user)


def published_track(pk):
    try:
        pk = int(pk)
    except (ValueError, TypeError):
        raise Http404 from None
    return get_object_or_404(Track, pk=pk, is_published=True)


@never_cache
@login_required
@require_POST
def playlist_add(request, pk=None):
    playlist = owned_playlist(request, pk if pk is not None else request.POST.get("playlist_id"))
    track = published_track(request.POST.get("track_id"))
    created = operations.append(playlist, track)
    if request.headers.get("X-Requested-With") == "XMLHttpRequest":
        return JsonResponse({"status": "added" if created else "already_added"})
    messages.success(request, "Трек добавлен в плейлист." if created else "Трек уже есть в этом плейлисте.")
    return redirect("playlist_detail", pk=playlist.pk)


@never_cache
@login_required
@require_POST
def playlist_remove(request, pk, track_pk):
    playlist = owned_playlist(request, pk)
    if not operations.remove(playlist, track_pk):
        raise Http404
    return redirect("playlist_detail", pk=playlist.pk)


@never_cache
@require_http_methods(["GET", "POST"])
@authenticated
def api_playlist_tracks(request, pk):
    playlist = Playlist.objects.filter(pk=pk, owner=request.user).first()
    if playlist is None:
        return JsonResponse({"error": "not_found"}, status=404)
    if request.method == "GET":
        entries = playlist.entries.filter(track__is_published=True).select_related("track")
        return JsonResponse({"results": [track_data(entry.track) for entry in entries]})
    try:
        payload = json_payload(request)
        track_pk = int(payload.get("track_id", ""))
    except ValueError:
        return JsonResponse({"error": "invalid_track_id"}, status=400)
    track = Track.objects.filter(pk=track_pk, is_published=True).first()
    if track is None:
        return JsonResponse({"error": "track_not_found"}, status=404)
    created = operations.append(playlist, track)
    return JsonResponse({"status": "added" if created else "already_added"}, status=201 if created else 200)


@never_cache
@require_http_methods(["DELETE"])
@authenticated
def api_playlist_track(request, pk, track_pk):
    playlist = Playlist.objects.filter(pk=pk, owner=request.user).first()
    if playlist is None:
        return JsonResponse({"error": "not_found"}, status=404)
    if not operations.remove(playlist, track_pk):
        return JsonResponse({"error": "not_found"}, status=404)
    return JsonResponse({"status": "removed"})


@never_cache
@require_POST
@authenticated
def playlist_manage(request, pk):
    playlist = owned_playlist(request, pk)
    try:
        if request.content_type != 'application/json' or len(request.body) > 65536:
            raise ValueError
        data = json.loads(request.body)
        action, ids, revision = data['action'], data['track_ids'], data['revision']
        if action not in ('reorder', 'remove', 'move', 'copy'):
            raise ValueError
        if type(revision) is not int or revision < 0:
            raise ValueError
        if not isinstance(ids, list) or not 1 <= len(ids) <= 1000:
            raise ValueError
        if any(type(value) is not int or not 0 < value <= 2**63 - 1 for value in ids) or len(set(ids)) != len(ids):
            raise ValueError
        before = data.get('before_id')
        if before is not None and (type(before) is not int or not 0 < before <= 2**63 - 1):
            raise ValueError
        target = None
        if action in ('move', 'copy'):
            target_id = data.get('target_id')
            if type(target_id) is not int or not 0 < target_id <= 2**63 - 1:
                raise ValueError
            target = owned_playlist(request, target_id)
        result = operations.manage(playlist, action=action, ids=ids, revision=revision, target=target, before=before)
    except (ValueError, KeyError, TypeError, UnicodeDecodeError):
        return JsonResponse({'error': 'invalid_request'}, status=400)
    except operations.InvalidSelection:
        return JsonResponse({'error': 'invalid_selection'}, status=400)
    except operations.Conflict:
        return JsonResponse({'error': 'playlist_changed'}, status=409)
    return JsonResponse(result)
