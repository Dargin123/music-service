from django.db import transaction
from django.db.models import F, Max
from django.utils import timezone

from .models import Playlist, PlaylistTrack


class Conflict(Exception):
    pass


class InvalidSelection(Exception):
    pass


def lock(playlist):
    # SQLite needs a write operation to serialize readers that will append rows.
    Playlist.objects.filter(pk=playlist.pk).update(revision=F('revision'))


def touch(playlist):
    Playlist.objects.filter(pk=playlist.pk).update(revision=F('revision') + 1, updated_at=timezone.now())


def append(playlist, track):
    with transaction.atomic():
        lock(playlist)
        if playlist.entries.filter(track=track).exists():
            return False
        last = playlist.entries.aggregate(last=Max('position'))['last']
        PlaylistTrack.objects.create(playlist=playlist, track=track, position=0 if last is None else last + 1)
        touch(playlist)
        return True


def remove(playlist, track_id):
    with transaction.atomic():
        lock(playlist)
        count, _ = playlist.entries.filter(track_id=track_id).delete()
        if count:
            touch(playlist)
        return bool(count)


def manage(playlist, *, action, ids, revision, target=None, before=None):
    with transaction.atomic():
        changed = Playlist.objects.filter(pk=playlist.pk, revision=revision).update(
            revision=F('revision') + 1, updated_at=timezone.now())
        if not changed:
            raise Conflict
        entries = list(playlist.entries.select_related('track').all())
        visible = {entry.track_id: entry for entry in entries if entry.track.is_published}
        wanted = set(ids)
        if not wanted <= visible.keys():
            raise InvalidSelection
        if action == 'reorder':
            if len(ids) != 1 or (before is not None and before not in visible) or before == ids[0]:
                raise InvalidSelection
            moving = visible[ids[0]]
            ordered = [entry for entry in entries if entry.pk != moving.pk]
            index = next((i for i, entry in enumerate(ordered) if entry.track_id == before), len(ordered))
            ordered.insert(index, moving)
            for index, entry in enumerate(ordered):
                entry.position = index
            PlaylistTrack.objects.bulk_update(ordered, ['position'], batch_size=200)
        elif action == 'remove':
            playlist.entries.filter(track_id__in=ids).delete()
        else:
            if target is None or target.pk == playlist.pk or target.owner_id != playlist.owner_id:
                raise InvalidSelection
            lock(target)
            existing = set(target.entries.values_list('track_id', flat=True))
            last = target.entries.aggregate(last=Max('position'))['last']
            position = 0 if last is None else last + 1
            added = []
            for entry in entries:
                if entry.track_id in wanted and entry.track_id not in existing:
                    added.append(PlaylistTrack(playlist=target, track_id=entry.track_id, position=position))
                    position += 1
            PlaylistTrack.objects.bulk_create(added)
            if added:
                touch(target)
            if action == 'move':
                playlist.entries.filter(track_id__in=ids).delete()
        result = {'status': 'saved', 'revision': revision + 1, 'affected': len(ids)}
        if action in ('copy', 'move'):
            result.update(added=len(added), skipped=len(ids) - len(added))
        return result
