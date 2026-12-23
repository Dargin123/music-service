import re


class ArtistNameConverter:
    regex = '.+'

    def to_url(self, value):
        # Escape existing underscores/escape characters so distinct names cannot
        # collide with the new space separator.
        escaped = str(value).replace('~', '~~').replace('_', '~_')
        return '_'.join(escaped.split())

    def to_python(self, value):
        if any(char.isspace() for char in value):
            raise ValueError
        name = re.sub(r'~~|~_|_', lambda match: {'~~': '~', '~_': '_', '_': ' '}[match.group()], value)
        if self.to_url(name) != value:
            raise ValueError
        return name
