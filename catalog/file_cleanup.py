"""Remove replaced/deleted track files only after the database commit succeeds."""
import logging
from pathlib import Path

from django.apps import apps
from django.db import models, transaction
from django.db.models.signals import post_delete, post_save, pre_save
from django.dispatch import receiver

from .models import Track

logger = logging.getLogger(__name__)
TRACK_FILES = ('audio', 'cover')


def file_references():
    for model in apps.get_models():
        for field in model._meta.fields:
            if isinstance(field, models.FileField):
                yield model, field


def delete_unreferenced(storage, name, using='default'):
    if not name:
        return
    # A reused file must survive until its last reference disappears. Check all
    # FileFields, including playlist artwork and artist avatars.
    for model, field in file_references():
        if field.storage == storage and model.objects.using(using).filter(**{field.name: name}).exists():
            return
    if hasattr(storage, 'location'):
        root = Path(storage.location).resolve()
        path = Path(storage.path(name))
        unsafe_link = path.is_symlink() or any(parent.is_symlink() for parent in path.parents if parent != root and root in parent.parents)
        if not path.resolve().is_relative_to(root) or unsafe_link:
            logger.error('Refusing media cleanup outside storage or through a symlink: %s', name)
            return
    storage.delete(name)


def schedule(storage, name, using):
    transaction.on_commit(lambda: delete_unreferenced(storage, name, using), using=using, robust=True)


@receiver(pre_save, sender=Track, dispatch_uid='catalog.capture_old_files')
def capture_old_files(sender, instance, using, raw=False, update_fields=None, **kwargs):
    instance._old_track_files = {}
    if raw or not instance.pk:
        return
    fields = [name for name in TRACK_FILES if update_fields is None or name in update_fields]
    if fields:
        instance._old_track_files = sender.objects.using(using).filter(pk=instance.pk).values(*fields).first() or {}


@receiver(post_save, sender=Track, dispatch_uid='catalog.remove_replaced_files')
def remove_replaced_files(sender, instance, using, raw=False, **kwargs):
    if raw:
        return
    for field, old_name in getattr(instance, '_old_track_files', {}).items():
        current = getattr(instance, field)
        if old_name and old_name != current.name:
            schedule(current.storage, old_name, using)
    instance._old_track_files = {}


@receiver(post_delete, sender=Track, dispatch_uid='catalog.remove_deleted_files')
def remove_deleted_files(sender, instance, using, **kwargs):
    for field in TRACK_FILES:
        value = getattr(instance, field)
        if value.name:
            schedule(value.storage, value.name, using)
