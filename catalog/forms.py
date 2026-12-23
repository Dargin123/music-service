import hashlib
import math
from pathlib import Path

import mutagen
from mutagen.flac import FLAC
from mutagen.mp3 import MP3
from mutagen.oggopus import OggOpus
from mutagen.oggvorbis import OggVorbis
from mutagen.wave import WAVE
from django import forms

from core.images import normalize_cover
from .models import Track
from .credits import artist_key

FORMATS = {MP3: ("audio/mpeg", {".mp3"}), FLAC: ("audio/flac", {".flac"}),
           WAVE: ("audio/wav", {".wav"}), OggVorbis: ("audio/ogg", {".ogg"}),
           OggOpus: ("audio/ogg", {".opus", ".ogg"})}


class SuggestionInput(forms.TextInput):
    template_name = "catalog/suggestion_input.html"

    def get_context(self, name, value, attrs):
        context = super().get_context(name, value, attrs)
        context["suggestions"] = self.suggestions
        return context


class TrackUploadForm(forms.ModelForm):
    class Meta:
        model = Track
        fields = ("audio", "cover", "title", "artist", "album", "genre", "is_published")

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        for name in ("title", "artist"):
            self.fields[name].required = False
            self.fields[name].help_text = "Можно оставить пустым: прочитаем из тегов файла."
        if "audio" in self.fields:
            self.fields["audio"].help_text = "MP3, WAV, FLAC, OGG или Opus. До 100 МБ."
        if "is_published" in self.fields:
            self.fields["is_published"].label = "Показывать трек в общей библиотеке"
            self.fields["is_published"].help_text = "Если выключено, трек скрыт от пользователей."

        for name in ("artist", "album", "genre"):
            values = list(Track.objects.exclude(**{name: ""}).order_by(name).values_list(name, flat=True).distinct())
            if name == "genre":
                values += ["Хип-хоп", "Рэп", "Рок", "Поп", "Электроника", "Джаз", "Классика", "R&B", "Фонк", "Эмбиент"]
            widget = SuggestionInput(attrs={"list": f"suggest-{name}", "autocomplete": "off"})
            widget.suggestions = sorted(set(values), key=str.casefold)
            self.fields[name].widget = widget

    def clean_cover(self):
        return normalize_cover(self.cleaned_data.get('cover'))

    def clean(self):
        data = super().clean()
        audio = data.get("audio")
        if not audio:
            return data
        if audio.size > 100 * 1024 * 1024:
            self.add_error("audio", "Размер файла не должен превышать 100 МБ.")
            return data
        try:
            audio.seek(0)
            info = mutagen.File(audio, easy=True)
            format_info = next((value for kind, value in FORMATS.items() if isinstance(info, kind)), None)
            if not format_info or Path(audio.name).suffix.lower() not in format_info[1]:
                raise ValueError
            duration = float(info.info.length)
            if not math.isfinite(duration) or duration <= 0:
                raise ValueError
            def tag(name):
                values = info.get(name, [])
                return str(values[0]).strip() if isinstance(values, (list, tuple)) and values else ""
            for name, maximum in (("title", 200), ("artist", 200), ("album", 200), ("genre", 100)):
                if not data.get(name):
                    data[name] = tag(name)[:maximum]
            data["title"] = data.get("title") or Path(audio.name).stem[:200]
            data["artist"] = data.get("artist") or "Неизвестный исполнитель"
            for name in ("artist", "album", "genre"):
                data[name] = " ".join(data.get(name, "").split())
                existing = Track.objects.exclude(**{name: ''}).filter(
                    **{f'search_index__{name}': artist_key(data[name])}).values_list(name, flat=True).first()
                if existing is not None:
                    data[name] = existing
            audio.seek(0)
            digest = hashlib.file_digest(audio, "sha256").hexdigest()
            if Track.objects.filter(sha256=digest).exclude(pk=self.instance.pk).exists():
                self.add_error("audio", "Этот аудиофайл уже есть в библиотеке.")
            self.instance.duration = duration
            self.instance.content_type = format_info[0]
            self.instance.sha256 = digest
        except (mutagen.MutagenError, ValueError, TypeError, OSError, EOFError):
            self.add_error("audio", "Не удалось прочитать аудио. Проверь формат и целостность файла.")
        finally:
            audio.seek(0)
            if getattr(audio, "_committed", False):
                audio.close()
        return data


class NewTrackUploadForm(TrackUploadForm):
    """The regular upload page always publishes; visibility is managed in admin."""
    class Meta(TrackUploadForm.Meta):
        fields = ("audio", "cover", "title", "artist", "album", "genre")


class TrackMetadataForm(TrackUploadForm):
    class Meta(TrackUploadForm.Meta):
        fields = ("title", "artist", "album", "genre", "cover")

    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        for name in ("title", "artist"):
            self.fields[name].required = True
            self.fields[name].help_text = ""

    def clean(self):
        data = super().clean()
        for name in ("artist", "album", "genre"):
            if name in data:
                data[name] = " ".join(data[name].split())
                existing = Track.objects.exclude(pk=self.instance.pk).exclude(**{name: ''}).filter(
                    **{f'search_index__{name}': artist_key(data[name])}).values_list(name, flat=True).first()
                if existing is not None:
                    data[name] = existing
        return data
