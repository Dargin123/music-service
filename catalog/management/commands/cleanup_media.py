import os
import time
from pathlib import Path

from django.core.files.storage import default_storage
from django.core.management.base import BaseCommand, CommandError
from django.db import connection, transaction

from catalog.file_cleanup import delete_unreferenced, file_references


class Command(BaseCommand):
    help = 'Find unreferenced track audio/artwork. Dry-run unless --apply; recent uploads are protected.'

    def add_arguments(self, parser):
        parser.add_argument('--apply', action='store_true')
        parser.add_argument('--min-age', type=int, default=3600, help='Minimum file age in seconds (default: 3600)')

    def handle(self, **options):
        if options['min_age'] < 0:
            raise CommandError('--min-age must be nonnegative')
        if not hasattr(default_storage, 'location'):
            raise CommandError('This maintenance command requires local filesystem storage.')
        root = Path(default_storage.location).resolve()
        references = set()
        for model, field in file_references():
            if field.storage == default_storage:
                references.update(model.objects.exclude(**{field.name: ''}).values_list(field.name, flat=True).iterator())
        cutoff = time.time() - options['min_age']
        candidates = []
        # Deliberately exclude archives, import sources, avatars and playlist covers.
        for directory in ('tracks', 'covers'):
            target = root / directory
            if target.is_symlink() or not target.resolve().is_relative_to(root):
                raise CommandError(f'Unsafe media directory: {directory}')
            for folder, dirs, files in os.walk(target, followlinks=False):
                dirs[:] = [name for name in dirs if not (Path(folder) / name).is_symlink() and name != 'playlists']
                for filename in files:
                    path = Path(folder) / filename
                    if path.is_symlink() or not path.resolve().is_relative_to(root):
                        continue
                    name = path.relative_to(root).as_posix()
                    if name not in references and path.stat().st_mtime <= cutoff:
                        candidates.append((name, path.stat().st_size))
        removed = 0
        removed_bytes = 0
        for name, size in candidates:
            self.stdout.write(f'{name} ({size} bytes)')
            if options['apply']:
                # Serialize the final reference check against database writes.
                with transaction.atomic():
                    with connection.cursor() as cursor:
                        cursor.execute('UPDATE catalog_track SET title = title WHERE 0')
                    delete_unreferenced(default_storage, name)
                    if not default_storage.exists(name):
                        removed += 1
                        removed_bytes += size
        self.stdout.write(f'Candidates={len(candidates)}, bytes={sum(size for _, size in candidates)}; '
                          f'deleted={removed}, freed_bytes={removed_bytes}. '
                          + ('Applied.' if options['apply'] else 'Dry run; use --apply to delete.'))
