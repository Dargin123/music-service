"""A private taste profile built from the current catalog and listener actions."""
from collections import defaultdict
from datetime import timedelta
from hashlib import blake2b
from math import log1p

from django.utils import timezone

from .credits import artist_key, artist_names
from .models import ListeningAttempt, RecommendationExclusion, RecommendationSettings, Track

RETENTION_DAYS = 90


def matches(track):
    names = {artist_key(name): name for name in artist_names(track.artist)}
    return names, artist_key(track.genre)


def preferences_context(user):
    settings = RecommendationSettings.objects.filter(user=user).first()
    hidden = list(RecommendationExclusion.objects.filter(user=user).select_related('track').order_by('pk'))
    return {'recommendations_disabled': bool(settings and not settings.enabled),
            'recommendation_exclusions': hidden}, settings


def wave_track_ids(user, recent):
    context, settings = preferences_context(user)
    if context['recommendations_disabled']:
        return []

    now = timezone.now()
    cutoff = now - timedelta(days=RETENTION_DAYS)
    if settings and settings.reset_at:
        cutoff = max(cutoff, settings.reset_at)
    hidden_tracks = {item.track_id for item in context['recommendation_exclusions'] if item.track_id}
    hidden_artists = {item.artist_key for item in context['recommendation_exclusions'] if not item.track_id}
    following = set(user.artist_subscriptions.values_list('artist_key', flat=True))
    liked = set(user.track_likes.filter(track__is_published=True).values_list('track_id', flat=True))
    saved = set(Track.objects.filter(playlisttrack__playlist__owner=user, is_published=True)
                .values_list('pk', flat=True).distinct())
    history = dict(user.listening_history.filter(track__is_published=True, last_played__gte=cutoff)
                   .values_list('track_id', 'last_played'))
    positives, skips, days = defaultdict(float), defaultdict(set), {}
    attempts = ListeningAttempt.objects.filter(user=user, started_at__gte=cutoff, track__is_published=True)
    for track_id, started, source, seconds, heard, outcome, duration in attempts.values_list(
            'track_id', 'started_at', 'source', 'seconds', 'heard', 'outcome', 'track__duration').iterator():
        day = timezone.localtime(started).date()
        fraction = heard / duration if duration > 0 else 0
        if outcome == 'skip' and 1 <= seconds < min(15, duration * .25) and fraction < .25:
            skips[track_id].add(day)
        if fraction >= .8:
            strength = 1.7 if source in ('manual', 'recommendation') else .85
        elif fraction >= .35 and seconds >= min(30, duration * .35):
            strength = .55
        else:
            continue
        age = max(0, (now - started).total_seconds() / 86400)
        key = (track_id, day)
        days[key] = max(days.get(key, 0), strength * (0.75 * 2 ** (-age / 18) + 0.25 * 2 ** (-age / 70)))
    for (track_id, _), strength in days.items():
        positives[track_id] += strength

    catalog = Track.objects.filter(is_published=True)
    artists, genres = defaultdict(float), defaultdict(float)
    for track in catalog.filter(pk__in=liked | saved | history.keys() | positives.keys()).only('artist', 'genre'):
        names, genre = matches(track)
        if track.pk in hidden_tracks or hidden_artists.intersection(names):
            continue
        strength = (3 * (track.pk in liked) + 2 * (track.pk in saved) +
                    2 * log1p(positives[track.pk]) + .15 * (track.pk in history))
        for key in names:
            artists[key] += strength / len(names)
        if genre:
            genres[genre] += strength

    candidates, familiar = [], []
    seed = f'{user.pk}:{timezone.localdate(now)}:'.encode()
    for track in catalog.only('id', 'artist', 'genre', 'created_at').iterator():
        names, genre = matches(track)
        if track.pk in hidden_tracks or hidden_artists.intersection(names):
            continue
        count_skips = len(skips[track.pk])
        if count_skips >= 3 and track.pk not in liked and track.pk not in saved and positives[track.pk] < 1:
            continue
        related = max(names, key=lambda key: artists[key] + 4 * (key in following), default='')
        artist_score = 2.6 * log1p(artists[related]) + 3 * (related in following)
        genre_score = .8 * log1p(genres[genre]) if genre else 0
        noise = int.from_bytes(blake2b(seed + str(track.pk).encode(), digest_size=4).digest(), 'big') / 2**32
        penalty = min(3, count_skips * .65)
        if track.pk in liked or track.pk in saved or positives[track.pk] > 0:
            is_recent = track.pk in history and now - history[track.pk] < timedelta(hours=8)
            score = 3 * (track.pk in liked) + 2 * (track.pk in saved) + log1p(positives[track.pk])
            if is_recent:
                score -= 4
            familiar.append((score - penalty + noise, track.pk, names, False))
            continue
        recency = .4 * max(0, 1 - (now - track.created_at).days / 30)
        score = artist_score + genre_score + recency + noise - penalty - .85 * (track.pk in history)
        candidates.append((score, track.pk, names, not artist_score and track.pk not in history))

    def diverse(rows, limit, explore=False):
        rows.sort(key=lambda row: (-row[0], row[1]))
        result, counts, previous = [], defaultdict(int), set()
        while rows and len(result) < limit:
            eligible = [row for row in rows if all(counts[key] < 2 for key in row[2])]
            if not eligible:
                break
            pool = [row for row in eligible if not previous.intersection(row[2])] or eligible
            if explore and len(result) == 2:
                row = next((item for item in pool if item[3]), pool[0])
            else:
                row = pool[0]
            rows.remove(row)
            previous = set(row[2])
            for key in previous:
                counts[key] += 1
            result.append(row)
        return result

    def batch(excluded):
        discoveries = diverse([row for row in candidates if row[1] not in excluded], 4, explore=True)
        repeats = diverse([row for row in familiar if row[1] not in excluded], 4)
        ordered = discoveries[:2] + repeats[:1] + discoveries[2:] + repeats[1:]
        return [row[1] for row in ordered[:4]]

    ids = batch(set(recent))
    if not ids and len(recent) > 1:
        # Reuse tracks once the run has exhausted the catalog.
        ids = batch(set(recent[-min(8, len(recent) - 1):])) or batch({recent[-1]})
    return ids
