"""Version-one SQLite search schema. Used by migration and explicit rebuilds.

FTS5 indexes encoded character n-grams, including one and two characters.
Candidate matches are checked against normalized text to retain literal substring
semantics without exposing FTS operators from a user's query.
"""
import json

from .credits import artist_key, artist_names


def grams(text):
    text = artist_key(text)
    return ' '.join(sorted({
        'g' + text[start:start + length].encode('utf-8').hex()
        for length in (1, 2, 3) for start in range(len(text) - length + 1)
        if not any(char.isspace() for char in text[start:start + length])
    }))


def register_functions(sender=None, connection=None, **kwargs):
    if connection.vendor != 'sqlite':
        return
    connection.connection.create_function('music_key', 1, artist_key, deterministic=True)
    connection.connection.create_function('music_grams', 1, grams, deterministic=True)
    connection.connection.create_function(
        'music_credits', 1,
        lambda value: json.dumps([{'name': name, 'key': artist_key(name)} for name in artist_names(value)]),
        deterministic=True,
    )


INSERT_DOCUMENT = '''
INSERT INTO catalog_tracksearch (track_id, title, artist, album, genre)
SELECT id, music_key(title), music_key(artist), music_key(album), music_key(genre)
FROM catalog_track {where};
'''
INSERT_FTS = '''
INSERT INTO catalog_track_fts (rowid, title, artist, album, genre)
SELECT id, music_grams(title), music_grams(artist), music_grams(album), music_grams(genre)
FROM catalog_track {where};
'''
INSERT_CREDITS = '''
INSERT INTO catalog_trackcredit (track_id, name, name_key)
SELECT t.id, json_extract(c.value, '$.name'), json_extract(c.value, '$.key')
FROM catalog_track AS t, json_each(music_credits(t.artist)) AS c {where};
'''


def install(connection):
    with connection.cursor() as cursor:
        cursor.execute('''CREATE VIRTUAL TABLE catalog_track_fts USING fts5(
            title, artist, album, genre, content='', detail=column, columnsize=0
        )''')
        cursor.execute('''CREATE TRIGGER catalog_search_insert AFTER INSERT ON catalog_track BEGIN
            ''' + INSERT_DOCUMENT.format(where='WHERE id = new.id')
            + INSERT_FTS.format(where='WHERE id = new.id')
            + INSERT_CREDITS.format(where='WHERE t.id = new.id') + ' END')
        remove_fts = '''INSERT INTO catalog_track_fts (catalog_track_fts, rowid, title, artist, album, genre)
            VALUES ('delete', old.id, music_grams(old.title), music_grams(old.artist),
                    music_grams(old.album), music_grams(old.genre));'''
        remove_rows = '''DELETE FROM catalog_tracksearch WHERE track_id = old.id;
                         DELETE FROM catalog_trackcredit WHERE track_id = old.id;'''
        cursor.execute('''CREATE TRIGGER catalog_search_update AFTER UPDATE OF title, artist, album, genre
            ON catalog_track BEGIN ''' + remove_fts + remove_rows
            + INSERT_DOCUMENT.format(where='WHERE id = new.id')
            + INSERT_FTS.format(where='WHERE id = new.id')
            + INSERT_CREDITS.format(where='WHERE t.id = new.id') + ' END')
        cursor.execute('CREATE TRIGGER catalog_search_delete AFTER DELETE ON catalog_track BEGIN '
                       + remove_fts + remove_rows + ' END')
    rebuild(connection)


def rebuild(connection):
    with connection.cursor() as cursor:
        # Acquire SQLite's write lock before changing any derived rows.
        cursor.execute('UPDATE catalog_track SET title = title WHERE 0')
        cursor.execute("INSERT INTO catalog_track_fts(catalog_track_fts) VALUES ('delete-all')")
        cursor.execute('DELETE FROM catalog_tracksearch')
        cursor.execute('DELETE FROM catalog_trackcredit')
        cursor.execute(INSERT_DOCUMENT.format(where=''))
        cursor.execute(INSERT_FTS.format(where=''))
        cursor.execute(INSERT_CREDITS.format(where=''))


def uninstall(connection):
    with connection.cursor() as cursor:
        for name in ('catalog_search_insert', 'catalog_search_update', 'catalog_search_delete'):
            cursor.execute(f'DROP TRIGGER IF EXISTS {name}')
        cursor.execute('DROP TABLE IF EXISTS catalog_track_fts')
