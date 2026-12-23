import re
from pathlib import Path
from urllib.parse import quote

from django.conf import settings
from django.contrib import messages
from django.contrib.auth.decorators import login_required, user_passes_test
from django.core.paginator import Paginator
from django.db import IntegrityError, transaction
from django.db.models import Case, IntegerField, Q, Value, When
from django.db.models.functions import Coalesce
from django.http import FileResponse, Http404, HttpResponse, JsonResponse, StreamingHttpResponse
from django.shortcuts import get_object_or_404, redirect, render
from django.urls import reverse
from django.core.exceptions import PermissionDenied
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET, require_http_methods

from core.api import authenticated
from .forms import NewTrackUploadForm, TrackMetadataForm
from .models import Track
from .artists import smart_artist_directory
from .credits import artist_key, artist_names
from .search import smart_tracks


def catalog_scope(request):
    tracks = Track.objects.filter(is_published=True)
    for field in ("artist", "album", "genre"):
        value = request.GET.get(field, "").strip()[:200]
        if value:
            tracks = tracks.filter(**{f'search_index__{field}': artist_key(value)})
    return tracks


def filtered_tracks(request):
    return smart_tracks(request.GET.get("q", "").strip()[:200], tracks=catalog_scope(request))


def search_groups(query, scope, corrected):
    artists, artist_correction = smart_artist_directory(query, tracks=scope)
    best = artist_key(artist_correction or corrected or query)
    matches = list(artists.order_by(Case(When(name_key=best, then=Value(0)), default=Value(1)), 'name_key')[:8])
    album_tracks, album_correction = smart_tracks(query, tracks=scope.exclude(album=''), fields=('album',))
    exact_artists = [artist['name_key'] for artist in matches if artist['name_key'] == best]
    candidates = scope.exclude(album='').filter(Q(pk__in=album_tracks.values('pk')) |
                                               Q(credits__name_key__in=exact_artists)).distinct()
    albums = {}
    best_album = artist_key(album_correction or query)
    for track in candidates.annotate(rank=Case(When(search_index__album=best_album, then=Value(0)), default=Value(1),
                                                output_field=IntegerField())).order_by(
            'rank', 'search_index__album', Coalesce('track_number', Value(2147483647)), 'pk')[:180]:
        credits = artist_names(track.artist)
        if not credits:
            continue
        key = (artist_key(track.album), track.metadata_source or artist_key(credits[0]))
        albums.setdefault(key, track)
        if len(albums) >= 8:
            break
    return matches, artist_correction, list(albums.values()), album_correction


@never_cache
@require_GET
def catalog(request):
    query = request.GET.get("q", "").strip()[:200]
    scope = Track.objects.filter(is_published=True)
    tracks, corrected = smart_tracks(query, tracks=scope)
    page = Paginator(tracks, 30).get_page(request.GET.get("page"))
    browsing = bool(query or request.user.is_staff)
    if not browsing:
        page = Paginator(Track.objects.none(), 30).get_page(1)
    playlists = request.user.playlists.all() if request.user.is_authenticated else []
    artist_matches, artist_correction, album_matches, album_correction = (
        search_groups(query, scope, corrected) if query else ([], '', [], ''))
    context = {"query": query, "page": page, "corrected_query": corrected or album_correction, "artist_correction": artist_correction,
        "draft_tracks": Track.objects.filter(is_published=False)[:10] if request.user.is_staff else [],
        "draft_count": Track.objects.filter(is_published=False).count() if request.user.is_staff else 0,
        "artist_matches": artist_matches, "album_matches": album_matches,
        "artist_matches_count": len(artist_matches),
        "browsing": browsing,
        "playlists": playlists, "has_tracks": Track.objects.filter(is_published=True).exists()}
    template = "catalog/search_results.html" if request.headers.get("X-Live-Search") == "1" else "catalog/index.html"
    return render(request, template, context)


@never_cache
@login_required
@user_passes_test(lambda user: user.is_staff)
@require_http_methods(["GET", "POST"])
def upload(request):
    form = NewTrackUploadForm(request.POST if request.method == "POST" else None,
                             request.FILES if request.method == "POST" else None)
    if request.method == "POST" and form.is_valid():
        track = form.save(commit=False)
        track.is_published = True
        track.uploaded_by = request.user
        try:
            with transaction.atomic():
                track.save()
        except IntegrityError:
            if track.audio and track.audio._committed:
                track.audio.delete(save=False)
            form.add_error("audio", "Этот файл уже загружен. Обнови каталог.")
        else:
            messages.success(request, f"Трек «{track.title}» опубликован и доступен в поиске.")
            return redirect("catalog")
    return render(request, "catalog/upload.html", {"form": form})


@never_cache
@login_required
@require_http_methods(["GET", "POST"])
def edit(request, pk):
    if not request.user.is_staff:
        raise PermissionDenied
    track = get_object_or_404(Track, pk=pk)
    form = TrackMetadataForm(request.POST if request.method == "POST" else None,
                             request.FILES if request.method == "POST" else None, instance=track)
    if request.method == "POST" and form.is_valid():
        form.save()
        messages.success(request, f"Трек «{track.title}» обновлён.")
        return redirect("catalog")
    return render(request, "catalog/edit.html", {"form":form, "track":track})


def track_data(track):
    return {"id": track.pk, "title": track.title, "artist": track.artist,
            "album": track.album, "genre": track.genre, "duration": track.duration,
            "artists":artist_names(track.artist), "release_year":track.release_year, "play_count":track.play_count,
            "track_number":track.track_number, "disc_number":track.disc_number,
            "stream_url": reverse("track_stream", args=[track.pk])}


@never_cache
@require_GET
def api_tracks(request):
    tracks, corrected = filtered_tracks(request)
    page = Paginator(tracks, 30).get_page(request.GET.get("page"))
    response = {"count": page.paginator.count, "page": page.number,
                         "pages": page.paginator.num_pages, "corrected_query": corrected,
                         "results": [track_data(t) for t in page]}
    query = request.GET.get('q', '').strip()[:200]
    if query and page.number == 1 and request.GET.get('groups') == '1':
        artists, artist_correction, albums, album_correction = search_groups(query, catalog_scope(request), corrected)
        response['artists'] = [
            {'name': row['name'], 'count': row['count'],
             'art': reverse('artist_avatar', args=[row['avatar_id']]) if row['avatar_id'] else
             reverse('track_cover', args=[row['cover_track_id']]) if row['cover_track_id'] else ''}
            for row in artists]
        response['albums'] = [{'id': track.pk, 'title': track.album, 'artist': track.artist,
                               'art': reverse('track_cover', args=[track.pk]) if track.cover else ''}
                              for track in albums]
        response['corrected_query'] = corrected or artist_correction or album_correction
    return JsonResponse(response)


def ranged_chunks(file, remaining):
    try:
        while remaining > 0:
            chunk = file.read(min(65536, remaining))
            if not chunk:
                break
            remaining -= len(chunk)
            yield chunk
    finally:
        file.close()


@never_cache
@require_http_methods(["GET", "HEAD"])
@authenticated
def stream(request, pk):
    track = get_object_or_404(Track, pk=pk, is_published=True)
    if getattr(settings, "MUSIC_X_ACCEL_REDIRECT", False):
        # Only the authenticated, published track selected above can be served.
        # Resolve symlinks as well as '..' before constructing the internal URI.
        root = (Path(settings.MEDIA_ROOT) / "tracks").resolve()
        try:
            path = Path(track.audio.path).resolve(strict=True)
            relative = path.relative_to(root)
            if not path.is_file():
                raise ValueError
        except (OSError, ValueError):
            raise Http404("Аудиофайл недоступен") from None
        response = HttpResponse(content_type=track.content_type)
        response["X-Accel-Redirect"] = "/_protected_audio/" + quote(relative.as_posix(), safe="/")
        response["X-Content-Type-Options"] = "nosniff"
        return response
    file = None
    try:
        file = track.audio.open("rb")
        size = track.audio.size
    except (OSError, ValueError):
        if file is not None:
            file.close()
        raise Http404("Аудиофайл недоступен") from None
    etag = f'"{track.sha256}"'
    range_header = request.headers.get("Range")
    if request.headers.get("If-Range", etag) != etag:
        range_header = None
    start, end, status = 0, size - 1, 200
    if range_header and request.method != "HEAD":
        match = re.fullmatch(r"bytes=(\d*)-(\d*)", range_header)
        try:
            if not match or not any(match.groups()):
                raise ValueError
            first, last = match.groups()
            if first:
                start = int(first)
                end = min(int(last), size - 1) if last else size - 1
            else:
                suffix = int(last)
                if suffix <= 0:
                    raise ValueError
                start = max(0, size - suffix)
            if start > end or start >= size:
                raise ValueError
        except ValueError:
            file.close()
            response = HttpResponse(status=416)
            response["Content-Range"] = f"bytes */{size}"
            return response
        status = 206
    length = end - start + 1
    if request.method == "HEAD":
        file.close()
        response = HttpResponse(content_type=track.content_type)
    elif status == 206:
        file.seek(start)
        response = StreamingHttpResponse(ranged_chunks(file, length), status=206, content_type=track.content_type)
        response._resource_closers.append(file.close)
    else:
        response = FileResponse(file, content_type=track.content_type)
    response["Content-Length"] = str(length)
    response["Accept-Ranges"] = "bytes"
    response["ETag"] = etag
    response["X-Content-Type-Options"] = "nosniff"
    if status == 206:
        response["Content-Range"] = f"bytes {start}-{end}/{size}"
    return response
