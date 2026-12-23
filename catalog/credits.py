import unicodedata


def artist_key(name):
    return ' '.join(unicodedata.normalize('NFKC', name).casefold().replace('ё', 'е').split())


def artist_names(credit):
    result = {}
    for name in credit.split(';'):
        name = ' '.join(name.split())
        if name:
            result.setdefault(artist_key(name), name)
    return list(result.values())


def artist_links(credit):
    from django.urls import reverse
    return [{'name': name, 'url': reverse('artist_detail', kwargs={'name': name})}
            for name in artist_names(credit)]
