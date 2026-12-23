import io
import warnings

from django import forms
from django.core.files.base import ContentFile
from PIL import Image, ImageOps, UnidentifiedImageError


def normalize_cover(cover):
    if not cover or getattr(cover, '_committed', False):
        return cover
    if cover.size > 5 * 1024 * 1024:
        raise forms.ValidationError('Обложка должна быть не больше 5 МБ.')
    try:
        with warnings.catch_warnings():
            warnings.simplefilter('error', Image.DecompressionBombWarning)
            cover.seek(0)
            with Image.open(cover, formats=('JPEG', 'PNG', 'WEBP')) as source:
                if source.format not in ('JPEG', 'PNG', 'WEBP') or max(source.size) > 4096:
                    raise ValueError
                image = ImageOps.fit(ImageOps.exif_transpose(source).convert('RGB'), (512, 512))
                output = io.BytesIO()
                image.save(output, format='PNG')
        return ContentFile(output.getvalue(), name='cover.png')
    except (OSError, ValueError, UnidentifiedImageError, Image.DecompressionBombError, Image.DecompressionBombWarning):
        raise forms.ValidationError('Нужна картинка JPEG, PNG или WebP до 4096×4096.') from None
