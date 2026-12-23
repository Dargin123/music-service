from django.contrib.auth.decorators import login_required
from django.core.paginator import Paginator
from django.http import FileResponse, Http404, JsonResponse
from django.shortcuts import get_object_or_404, redirect, render
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_http_methods, require_POST
from django.utils.http import url_has_allowed_host_and_scheme
from core.api import authenticated
from .models import Track, TrackLike


@require_http_methods(["GET", "HEAD"])
def cover(request, pk):
    track = get_object_or_404(Track, pk=pk, is_published=True)
    if not track.cover:
        raise Http404
    try:
        response = FileResponse(track.cover.open("rb"), content_type="image/png")
    except OSError:
        raise Http404 from None
    response["X-Content-Type-Options"] = "nosniff"
    response["Cache-Control"] = "private, max-age=60"
    return response


@never_cache
@require_POST
@authenticated
def like(request, pk):
    track = get_object_or_404(Track, pk=pk, is_published=True)
    action = request.POST.get("action")
    if action == "like":
        TrackLike.objects.get_or_create(user=request.user, track=track)
    elif action == "unlike":
        TrackLike.objects.filter(user=request.user, track=track).delete()
    else:
        return JsonResponse({"error": "invalid_action"}, status=400)
    if request.headers.get("X-Requested-With") == "XMLHttpRequest":
        return JsonResponse({"liked": action == "like", "track_id": pk})
    return_to = request.POST.get("return_to", "")
    if return_to.startswith("/") and not return_to.startswith("//") and url_has_allowed_host_and_scheme(return_to, allowed_hosts={request.get_host()}, require_https=request.is_secure()):
        return redirect(return_to)
    return redirect("favorites" if request.POST.get("from_favorites") else "catalog")


@never_cache
@login_required
def favorites(request):
    tracks = Track.objects.filter(is_published=True, likes__user=request.user).order_by("-likes__created_at", "-likes__pk")
    return render(request, "library/favorites.html", {"page": Paginator(tracks, 30).get_page(request.GET.get("page")),
                  "playlists": request.user.playlists.all(), "is_favorites": True})
