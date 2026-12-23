import re
from collections import Counter
from itertools import chain, product

from django.db.models import BigIntegerField
from django.db.models.expressions import RawSQL

from .credits import artist_key
from .models import Track, TrackSearch

FIELDS = frozenset(('title', 'artist', 'album', 'genre'))
_EN_KEYS = "qwertyuiop[]asdfghjkl;'zxcvbnm,."
_RU_KEYS = 'йцукенгшщзхъфывапролджэячсмитьбю'
_LAYOUTS = (str.maketrans(_EN_KEYS, _RU_KEYS), str.maketrans(_RU_KEYS, _EN_KEYS))
_MAX_VARIANTS = 8
_WORD = re.compile(r'[^\W\d_]+')
_TRANSLIT = dict(zip('абвгдеёжзийклмнопрстуфхцчшщъыьэюя',
                     'a b v g d e yo zh z i y k l m n o p r s t u f kh ts ch sh shch _ y _ e yu ya'.split()))


def _translit(word):
    return ''.join(_TRANSLIT.get(letter, letter) for letter in word).replace('_', '')


def _transliterations(words, vocabulary):
    tokens = Counter(token for value in vocabulary for token in _WORD.findall(value))
    aliases = {token: _translit(token) for token in tokens}
    options = []
    for word in words:
        alias = _translit(word)
        matches = sorted((value != alias, -tokens[token], token) for token, value in aliases.items()
                         if token != word and len(alias) >= 3 and value.startswith(alias))
        options.append([word, *(token for _, _, token in matches[:2])])
    combinations = sorted(product(*options), key=lambda values: sum(a != b for a, b in zip(values, words)))
    return (' '.join(values) for values in combinations[1:_MAX_VARIANTS + 1])


def search_tracks(query, *, tracks=None, fields=('title', 'artist')):
    if not fields or not set(fields) <= FIELDS:
        raise ValueError('Unsupported search fields')
    tracks = Track.objects.filter(is_published=True) if tracks is None else tracks
    words = list(dict.fromkeys(artist_key(query[:200]).split()))
    if not words:
        return tracks
    columns = ' '.join(fields)
    terms = []
    for word in words:
        # Longer words use trigrams; short terms have their own indexed postings.
        length = min(3, len(word))
        for start in range(len(word) - length + 1):
            gram = 'g' + word[start:start + length].encode('utf-8').hex()
            terms.append('{' + columns + '}:' + gram)
    match = ' AND '.join(dict.fromkeys(terms))
    text = " || ' ' || ".join(f'doc.{field}' for field in fields)
    verify = ' AND '.join(f'instr({text}, %s) > 0' for word in words)
    ids = RawSQL(f'''SELECT f.rowid FROM catalog_track_fts AS f
        JOIN catalog_tracksearch AS doc ON doc.track_id = f.rowid
        WHERE catalog_track_fts MATCH %s AND {verify}''', [match, *words], output_field=BigIntegerField())
    return tracks.filter(pk__in=ids)



def _edit_distance(word, candidate, limit):
    """Optimal string alignment with adjacent swaps and a bounded band."""
    width = len(candidate)
    outside = limit + 1
    older, previous = None, list(range(width + 1))
    for i, letter in enumerate(word, 1):
        row = [i] + [outside] * width
        for j in range(max(1, i - limit), min(width, i + limit) + 1):
            cost = int(letter != candidate[j - 1])
            row[j] = min(previous[j] + 1, row[j - 1] + 1, previous[j - 1] + cost)
            if older is not None and j > 1 and letter == candidate[j - 2] and word[i - 2] == candidate[j - 1]:
                row[j] = min(row[j], older[j - 2] + 1)
        older, previous = previous, row
    return previous[width]


def _corrections(words, vocabulary):
    frequency = Counter(token for value in vocabulary for token in _WORD.findall(value))
    by_length = {}
    for token in frequency:
        by_length.setdefault(len(token), []).append(token)
    variants = [(0, 0, ())]
    for word in words:
        limit = 1 if len(word) < 7 else 2
        options = [(0, 0, word)]
        if word.isalpha() and 3 <= len(word) <= 32:
            candidates = chain.from_iterable(by_length.get(size, ()) for size in range(len(word) - limit, len(word) + limit + 1))
            close = []
            letters = set(word)
            for token in candidates:
                if token == word or letters.isdisjoint(token):
                    continue
                distance = _edit_distance(word, token, limit)
                if distance <= limit:
                    close.append((distance, -frequency[token], token))
            options.extend(sorted(close)[:3])
            if close and not any(word in token for token in frequency):
                options.pop(0)
        variants = sorted((cost + extra, popularity + weight, prefix + (token,))
                          for cost, popularity, prefix in variants for extra, weight, token in options)[:_MAX_VARIANTS]
    return (' '.join(tokens) for cost, _, tokens in variants if cost)


def resolve_search(query, exact, vocabulary):
    original = exact(query)
    normalized = artist_key(query[:200])
    words = normalized.split()
    # Short inputs keep indexed autocomplete behavior, and long phrases cannot expand unboundedly.
    if not words or len(words) > 6 or not any(word.isalpha() and len(word) >= 3 for word in words):
        return original, ''
    if original.exists():
        return original, ''
    for layout in _LAYOUTS:
        alternative = artist_key(query[:200].lower().translate(layout))
        if alternative != normalized:
            result = exact(alternative)
            if result.exists():
                return result, alternative
    terms = tuple(vocabulary())
    for alternatives in (_transliterations, _corrections):
        for alternative in alternatives(words, terms):
            result = exact(alternative)
            if result.exists():
                return result, alternative
    return original, ''


def smart_tracks(query, *, tracks=None, fields=('title', 'artist')):
    scope = Track.objects.filter(is_published=True) if tracks is None else tracks

    def vocabulary():
        rows = TrackSearch.objects.filter(track__in=scope).order_by().values_list(*fields).distinct()
        return chain.from_iterable(rows.iterator())

    return resolve_search(query, lambda text: search_tracks(text, tracks=scope, fields=fields), vocabulary)
