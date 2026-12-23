from django import forms

from .models import Playlist
from core.images import normalize_cover


class PlaylistForm(forms.ModelForm):
    # Validate size/format before Pillow sees the file; ImageField would first
    # run Django's unrestricted image decoder, before clean_cover is called.
    cover = forms.FileField(label='Обложка', required=False, widget=forms.ClearableFileInput)
    class Meta:
        model = Playlist
        fields = ("title", "description", "cover")
        widgets = {"description": forms.Textarea(attrs={"rows": 3})}

    def clean_cover(self):
        return normalize_cover(self.cleaned_data.get('cover'))

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.fields['cover'].help_text = 'JPEG, PNG или WebP до 5 МБ. Обложка будет квадратной.'
        self.fields['cover'].widget.attrs['accept'] = 'image/jpeg,image/png,image/webp'
