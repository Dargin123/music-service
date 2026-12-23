import json
from datetime import datetime, timedelta, timezone as utc
from math import isfinite
from uuid import UUID

from django.contrib.auth.decorators import login_required
from django.db import transaction
from django.http import HttpResponse, HttpResponseBadRequest, JsonResponse
from django.shortcuts import get_object_or_404, redirect
from django.utils import timezone
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_POST, require_GET

from catalog.credits import artist_key, artist_names
from catalog.listening import count_play
from catalog.models import ListeningAttempt, RecommendationExclusion, RecommendationSettings, Track
from catalog.recommendations import wave_track_ids
from .api import authenticated
from .playback import playback_tracks


@never_cache
@require_GET
@authenticated
def wave(request):
    raw = request.GET.get('exclude', '')
    try:
        if len(raw) > 2200:
            raise ValueError
        recent = list(dict.fromkeys(int(value) for value in raw.split(','))) if raw else []
        if len(recent) > 100 or any(not 0 < value < 2**63 for value in recent):
            raise ValueError
    except ValueError:
        return HttpResponseBadRequest()
    ids = wave_track_ids(request.user, recent)
    tracks = {int(track['id']): track for track in playback_tracks(
        Track.objects.filter(pk__in=ids, is_published=True), request.user)}
    return JsonResponse({'account': str(request.user.pk), 'tracks': [tracks[pk] for pk in ids if pk in tracks]})


@never_cache
@require_POST
@authenticated
def listen(request):
    if request.content_type != 'application/json' or len(request.body) > 2048:
        return HttpResponseBadRequest()
    now = timezone.now()
    try:
        data = json.loads(request.body)
        if data['account'] != str(request.user.pk):
            return HttpResponse(status=409)
        attempt = UUID(data['id'])
        started = datetime.fromtimestamp(data['started'] / 1000, utc.utc)
        track_id, sequence = data['track'], data['sequence']
        seconds, heard = data['seconds'], data['heard']
        source, outcome = data['source'], data['outcome']
        if not (type(track_id) is int and 0 < track_id < 2**63 and type(sequence) is int and 0 < sequence < 100000):
            raise ValueError
        if not all(type(value) in (int, float) and isfinite(value) and 0 <= value <= 86400 for value in (seconds, heard)):
            raise ValueError
        age = (now - started).total_seconds()
        if not -60 <= age <= 86400 or seconds > 4 * max(0, age) + 65 or heard > seconds + .01:
            raise ValueError
        if source not in ('manual', 'recommendation', 'automatic', 'restored') or outcome not in ('progress', 'skip', 'ended'):
            raise ValueError
    except (AttributeError, KeyError, TypeError, ValueError, OverflowError, OSError):
        return HttpResponseBadRequest()
    track = get_object_or_404(Track.objects.only('duration'), pk=track_id, is_published=True)
    if track.duration > 0 and heard >= min(30, track.duration / 2):
        count_play(request.user, track, started)
    settings = RecommendationSettings.objects.filter(user=request.user).first()
    if settings and (not settings.enabled or (settings.reset_at and started <= settings.reset_at)):
        return HttpResponse(status=204)
    values = {'sequence': sequence, 'seconds': seconds, 'heard': min(heard, max(track.duration, 0)), 'outcome': outcome}
    row, created = ListeningAttempt.objects.get_or_create(user=request.user, attempt_id=attempt, defaults={
        'track_id': track_id, 'started_at': started, 'source': source, **values,
    })
    if not created:
        ListeningAttempt.objects.filter(pk=row.pk, track_id=track_id, started_at=started,
                                        sequence__lt=sequence, outcome='progress').update(**values)
    return HttpResponse(status=204)


@never_cache
@login_required
@require_POST
def preferences(request):
    action = request.POST.get('action')
    if action in ('disable', 'enable', 'reset'):
        fields = {'enabled': action == 'enable'} if action != 'reset' else {}
        with transaction.atomic():
            if action == 'reset':
                fields['reset_at'] = timezone.now()
            RecommendationSettings.objects.update_or_create(user=request.user, defaults=fields)
            if action == 'reset':
                ListeningAttempt.objects.filter(user=request.user).delete()
    elif action in ('hide-track', 'hide-artist', 'restore'):
        try:
            pk = int(request.POST.get('id', ''))
            if not 0 < pk < 2**63:
                raise ValueError
        except ValueError:
            return HttpResponseBadRequest()
        if action == 'restore':
            RecommendationExclusion.objects.filter(user=request.user, pk=pk).delete()
        else:
            track = get_object_or_404(Track, pk=pk, is_published=True)
            if action == 'hide-track':
                RecommendationExclusion.objects.get_or_create(user=request.user, track=track)
            else:
                name = request.POST.get('artist')
                if name not in artist_names(track.artist):
                    return HttpResponseBadRequest()
                RecommendationExclusion.objects.get_or_create(user=request.user, track=None, artist_key=artist_key(name),
                                                               defaults={'artist_name': name})
    else:
        return HttpResponseBadRequest()
    if request.headers.get('X-Requested-With') == 'XMLHttpRequest':
        return HttpResponse(status=204)
    return redirect('home')
