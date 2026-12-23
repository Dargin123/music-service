import hashlib
import json
from pathlib import Path

import mutagen
from django.contrib.auth import get_user_model
from django.core.files import File
from django.core.files.base import ContentFile
from django.core.management.base import BaseCommand, CommandError
from django.db import transaction

from catalog.credits import artist_key, artist_names
from catalog.forms import FORMATS
from catalog.models import ArtistProfile, Track
from core.images import normalize_cover


class Command(BaseCommand):
    help = 'Validate/import local audio and curated metadata. No network requests; dry-run unless --apply.'

    def add_arguments(self, parser):
        parser.add_argument('--root', required=True)
        parser.add_argument('--manifest', required=True)
        parser.add_argument('--group', action='append', help='Only named import groups')
        parser.add_argument('--apply', action='store_true')
        parser.add_argument('--artists-only', action='store_true')

    def handle(self, *args, **options):
        root = Path(options['root']).resolve(strict=True)
        manifest = json.loads(Path(options['manifest']).read_text(encoding='utf-8'))
        if manifest.get('version') != 1:
            raise CommandError('Unsupported manifest version')

        def path(relative):
            candidate = (root / relative).resolve(strict=True)
            if not candidate.is_relative_to(root) or not candidate.is_file():
                raise CommandError('Source must be a regular file inside the import root')
            return candidate

        rows = [row for row in manifest['tracks'] if not options['group'] or row['group'] in options['group']]
        if options['artists_only']:
            rows = []
        checked = []
        # Validate the whole selected batch before writing records or media.
        for number, row in enumerate(rows, 1):
            cover = path(row['cover'])
            normalize_cover(ContentFile(cover.read_bytes(), name='cover.png'))
            info = None
            source = None
            if not row.get('metadata_only'):
                source = path(row['source'])
                if source.stat().st_size != row['size']:
                    raise CommandError(f'Incomplete transfer: {source.name}')
                with source.open('rb') as stream:
                    digest = hashlib.file_digest(stream, 'sha256').hexdigest()
                if digest != row['sha256']:
                    raise CommandError(f'Checksum mismatch: {source.name}')
                audio = mutagen.File(source, easy=True)
                info = next((value for kind, value in FORMATS.items() if isinstance(audio, kind)), None)
                if not info or source.suffix.lower() not in info[1] or abs(audio.info.length-row['duration']) > 1:
                    raise CommandError(f'Invalid audio: {source.name}')
                info = (info[0], float(audio.info.length))
            if row.get('target_id'):
                target = Track.objects.get(pk=row['target_id'], is_published=True)
                if artist_key(target.title).rstrip('?') != artist_key(row['title']).rstrip('?') or not ({artist_key(x) for x in artist_names(target.artist)} & {artist_key(x) for x in artist_names(row['artist'])}):
                    raise CommandError('Target identity mismatch; existing data was not changed')
            checked.append((row, source, cover, info))
            if number % 25 == 0:
                self.stdout.write(f'Validated {number}/{len(rows)}')
        for artist in manifest['artists']:
            if artist.get('avatar'):
                normalize_cover(ContentFile(path(artist['avatar']).read_bytes(), name='avatar.png'))
        if not options['apply']:
            self.stdout.write(f'Dry run: {len(checked)} tracks, {len(manifest["artists"])} artist profiles. Use --apply.')
            return

        owner = get_user_model().objects.filter(is_staff=True, is_active=True).order_by('pk').first()
        created, updated, skipped = 0, 0, 0

        def save_image(instance, field_name, image_path, files):
            data = normalize_cover(ContentFile(image_path.read_bytes(), name='image.png'))
            field = getattr(instance, field_name)
            if field:
                try:
                    with field.open('rb') as old:
                        if old.read() == data.read():
                            return
                except OSError:
                    pass
                data.seek(0)
            field.save('image.png', data, save=False)
            files.append((field.storage,field.name))

        def cleanup(files):
            for storage, name in files:
                storage.delete(name)

        for artist in manifest['artists']:
            files = []
            try:
                with transaction.atomic():
                    profile, _ = ArtistProfile.objects.get_or_create(name_key=artist_key(artist['name']), defaults={'name':artist['name']})
                    profile.name = artist['name']
                    profile.source_url = artist['source_url']
                    if artist.get('avatar'):
                        save_image(profile,'avatar',path(artist['avatar']),files)
                    profile.full_clean()
                    profile.save()
            except Exception:
                cleanup(files)
                raise
        for row, source, cover, info in checked:
            duplicate = Track.objects.filter(sha256=row['sha256']).first() if source else None
            if duplicate:
                if row.get('target_id') == duplicate.pk:
                    # Keep the already stored identical audio, but still fix the
                    # explicitly reviewed record's metadata and artwork.
                    source = None
                else:
                    skipped += 1
                    continue
            files = []
            try:
                with transaction.atomic():
                    item = Track.objects.get(pk=row['target_id']) if row.get('target_id') else Track(uploaded_by=owner)
                    was_new = item.pk is None
                    for field in ('title','artist','album','genre','release_year','track_number','disc_number','metadata_source'):
                        setattr(item,field,row.get(field))
                    if source:
                        with source.open('rb') as stream:
                            item.audio.save(source.name, File(stream), save=False)
                        files.append((item.audio.storage,item.audio.name))
                        item.sha256 = row['sha256']
                        item.content_type, item.duration = info
                    save_image(item,'cover',cover,files)
                    item.full_clean(exclude=['audio','cover'])
                    item.save()
                    created += was_new
                    updated += not was_new
            except Exception:
                cleanup(files)
                raise
            if (created+updated) % 25 == 0:
                self.stdout.write(f'Saved {created+updated} tracks')
        self.stdout.write(self.style.SUCCESS(f'Created={created}, updated={updated}, duplicates={skipped}, artists={len(manifest["artists"])}'))
