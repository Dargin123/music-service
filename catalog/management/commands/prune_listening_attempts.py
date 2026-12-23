from datetime import timedelta

from django.core.management.base import BaseCommand
from django.utils import timezone

from catalog.models import ListeningAttempt
from catalog.recommendations import RETENTION_DAYS


class Command(BaseCommand):
    help = 'Delete expired recommendation listening attempts.'

    def handle(self, *args, **options):
        expired = ListeningAttempt.objects.filter(started_at__lt=timezone.now() - timedelta(days=RETENTION_DAYS))
        total = 0
        while ids := list(expired.order_by('pk').values_list('pk', flat=True)[:500]):
            count, _ = expired.filter(pk__in=ids).delete()
            total += count
        self.stdout.write(f'Expired listening attempts removed: {total}.')
