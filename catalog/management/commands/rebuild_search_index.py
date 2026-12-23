from django.core.management.base import BaseCommand
from django.db import connection, transaction

from catalog.models import Track
from catalog.search_schema import rebuild


class Command(BaseCommand):
    help = 'Atomically rebuild derived search metadata, artist credits and the FTS5 index.'

    def handle(self, **options):
        with transaction.atomic():
            rebuild(connection)
            count = Track.objects.count()
        self.stdout.write(self.style.SUCCESS(f'Indexed {count} tracks.'))
