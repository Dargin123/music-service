from django.contrib.auth.decorators import login_required
from django.core.paginator import Paginator
from django.db import transaction
from django.db.models import F, Q
from django.http import JsonResponse
from django.shortcuts import get_object_or_404, render
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET, require_POST

from core.api import authenticated
from .models import ListeningHistory, Track


def count_play(user, track, started):
    history = ListeningHistory.objects.filter(user=user, track=track)
    last_start = history.values_list('last_counted_start', flat=True).first()
    if last_start is not None and last_start >= started:
        return
    eligible = history.filter(Q(last_counted_start__isnull=True) | Q(last_counted_start__lt=started))
    with transaction.atomic():
        ListeningHistory.objects.bulk_create([ListeningHistory(user=user, track=track)], ignore_conflicts=True)
        if eligible.update(last_counted_start=started):
            Track.objects.filter(pk=track.pk, is_published=True).update(play_count=F('play_count') + 1)


def recent_tracks(user):
    return Track.objects.filter(is_published=True, listening_history__user=user).order_by("-listening_history__last_played", "-pk")


def subscription_tracks(user):
    keys = user.artist_subscriptions.values('artist_key')
    return Track.objects.filter(is_published=True, credits__name_key__in=keys).distinct().order_by('-created_at', '-pk')


@never_cache
@require_POST
@authenticated
def played(request, pk):
    track = get_object_or_404(Track, pk=pk, is_published=True)
    ListeningHistory.objects.update_or_create(user=request.user, track=track)
    return JsonResponse({"status":"recorded"})


@never_cache
@login_required
@require_GET
def history(request):
    return render(request, "catalog/listening.html", {"title":"История прослушивания", "page":Paginator(recent_tracks(request.user), 30).get_page(request.GET.get("page")), "playlists":request.user.playlists.all()})


@never_cache
@login_required
@require_GET
def releases(request):
    return render(request, "catalog/listening.html", {"title":"Новинки подписок", "page":Paginator(subscription_tracks(request.user), 30).get_page(request.GET.get("page")), "playlists":request.user.playlists.all()})
