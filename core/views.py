from django.db import connection
from django.http import JsonResponse
from django.shortcuts import render
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET
from catalog.listening import recent_tracks, subscription_tracks
from catalog.recommendations import preferences_context


@never_cache
@require_GET
def index(request):
    context = {}
    if request.user.is_authenticated:
        context = {"recent":recent_tracks(request.user)[:8], "releases":subscription_tracks(request.user)[:8], "playlists":request.user.playlists.all()}
        context.update(preferences_context(request.user)[0])
    return render(request, "home.html", context)


@never_cache
@require_GET
def health(request):
    try:
        with connection.cursor() as cursor:
            cursor.execute("SELECT 1")
            cursor.fetchone()
    except Exception:
        return JsonResponse({"status": "unavailable"}, status=503)
    return JsonResponse({"status": "ok"})


@never_cache
@require_GET
def me(request):
    if not request.user.is_authenticated:
        return JsonResponse({"error": "authentication_required"}, status=401)
    return JsonResponse({
        "id": request.user.pk,
        "username": request.user.username,
        "is_staff": request.user.is_staff,
    })
