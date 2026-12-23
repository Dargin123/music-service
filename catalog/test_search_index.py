from io import StringIO

from django.core.management import call_command
from django.db import connection, transaction
from django.db.migrations.executor import MigrationExecutor
from django.test import TestCase, TransactionTestCase

from .artists import artist_directory
from .models import ArtistProfile, Track, TrackCredit, TrackSearch
from .search import search_tracks, smart_tracks


class IndexedSearchTests(TestCase):
    def track(self, **kwargs):
        values = dict(title='Ночной город', artist='Тёмный Принц; Other', album='Первый альбом',
                      genre='Рэп', audio='unused.wav', duration=60, sha256=str(Track.objects.count()))
        return Track.objects.create(**(values | kwargs))

    def ids(self, query, **kwargs):
        return set(search_tracks(query, **kwargs).values_list('pk', flat=True))

    def test_literal_substrings_short_terms_unicode_and_field_scope(self):
        track = self.track(title='Ночной город 100%_ "live"', artist='Тёмный Принц; Straße')
        for query in ('ЧНОЙ РОД', 'темный', 'ТЁМНЫЙ', 'но', 'й', '100%_', '"live"', 'STRASSE', 'город принц'):
            self.assertEqual(self.ids(query), {track.pk}, query)
        for query in ('Альбом', 'Рэп', 'OR', '100%X', 'город unknown', '" OR *'):
            self.assertEqual(self.ids(query), set(), query)
        self.assertEqual(self.ids('Альбом', fields=('title', 'album', 'genre')), {track.pk})
        self.assertEqual(self.ids('Рэп', fields=('title', 'album', 'genre')), {track.pk})

    def test_ngram_false_positives_are_verified(self):
        track = self.track(title='abc bcd', artist='Other')
        self.assertEqual(self.ids('abcd'), set())
        self.assertEqual(self.ids('abc'), {track.pk})

    def test_smart_search_recovers_artist_typos_and_keyboard_layout(self):
        track = self.track(title='Первый дождь', artist='Nirvana; Тёмный Принц')
        for typo, correction in [('nirvnaa', 'nirvana'), ('тёмный прниц', 'темный принц'), ('тшкмфтф', 'nirvana')]:
            with self.subTest(typo=typo):
                response = self.client.get('/api/v1/tracks/', {'q': typo}).json()
                self.assertEqual(response['corrected_query'], correction)
                self.assertEqual([item['id'] for item in response['results']], [track.pk])
        directory = self.client.get('/artists/', {'q': 'nirvnaa'}, HTTP_X_LIVE_SEARCH='1')
        self.assertContains(directory, 'Nirvana')
        self.assertContains(directory, 'data-search-correction')
        catalog = self.client.get('/catalog/', {'q': 'первый дожд'}, HTTP_X_LIVE_SEARCH='1')
        self.assertContains(catalog, 'Первый дождь')
        self.assertNotContains(catalog, 'data-search-correction')

    def test_smart_fallback_uses_exact_priority_scope_and_public_metadata(self):
        exact = self.track(title='Nirvnaa', artist='Separate band', genre='Pop')
        rock = self.track(title='Real music', artist='Nirvana', genre='Rock')
        self.track(title='Draft', artist='Oncehidden', is_published=False)
        original, correction = smart_tracks('nirvnaa')
        self.assertEqual(list(original), [exact])
        self.assertEqual(correction, '')
        filtered = self.client.get('/api/v1/tracks/', {'q': 'nirvnaa', 'genre': 'Rock'}).json()
        self.assertEqual([item['id'] for item in filtered['results']], [rock.pk])
        hidden = self.client.get('/api/v1/tracks/', {'q': 'oncehiddne'}).json()
        self.assertEqual((hidden['results'], hidden['corrected_query']), ([], ''))
        self.assertNotContains(self.client.get('/artists/', {'q': 'oncehiddne'}), 'data-search-correction')

    def test_grouped_search_recovers_transliteration_and_lists_only_public_albums(self):
        first = self.track(title='Снег', artist='Дора', album='Зима')
        self.track(title='Утро', artist='Зе Дора', album='Весна')
        self.track(title='Черновик', artist='Дора', album='Скрыто', is_published=False)
        for query in ('dora', 'ljhf'):
            with self.subTest(query=query):
                data = self.client.get('/api/v1/tracks/', {'q': query, 'groups': '1'}).json()
                self.assertEqual(data['corrected_query'], 'дора')
                self.assertEqual(data['artists'][0]['name'], 'Дора')
                self.assertEqual(data['albums'], [{'id': first.pk, 'title': 'Зима', 'artist': 'Дора', 'art': ''}])
                self.assertIn(first.pk, [row['id'] for row in data['results']])
        data = self.client.get('/api/v1/tracks/', {'q': 'zima', 'groups': '1'}).json()
        self.assertEqual(data['albums'][0]['id'], first.pk)
        self.assertEqual(data['corrected_query'], 'зима')
        self.assertEqual(data['results'], [])
        self.assertContains(self.client.get('/catalog/', {'q': 'dora'}), 'Альбомы')

    def test_bulk_insert_update_conflicts_delete_and_rollback_stay_synchronized(self):
        rows = Track.objects.bulk_create([
            Track(title='Первый', artist='Автор', audio='unused.wav', duration=1, sha256='one'),
            Track(title='Второй', artist='Другой', audio='unused.wav', duration=1, sha256='two'),
        ])
        self.assertEqual(self.ids('перв'), {rows[0].pk})
        Track.objects.filter(pk=rows[0].pk).update(title='Изменённый', artist='Новый; Другой')
        self.assertEqual(self.ids('перв'), set())
        self.assertEqual(self.ids('ИЗМЕНЕН'), {rows[0].pk})
        self.assertEqual(set(TrackCredit.objects.filter(track=rows[0]).values_list('name_key', flat=True)), {'новый', 'другой'})
        rows[1].title = 'Обновлённый'
        Track.objects.bulk_update([rows[1]], ['title'])
        self.assertEqual(self.ids('обновлен'), {rows[1].pk})
        with self.assertRaises(ValueError), transaction.atomic():
            Track.objects.filter(pk=rows[0].pk).update(title='Откат')
            raise ValueError('rollback')
        self.assertEqual(self.ids('откат'), set())
        self.assertEqual(self.ids('изменен'), {rows[0].pk})
        Track.objects.filter(pk=rows[0].pk).delete()
        self.assertEqual(self.ids('изменен'), set())
        self.assertFalse(TrackSearch.objects.filter(track_id=rows[0].pk).exists())

    def test_privacy_collaborators_counts_and_profile_names(self):
        track = self.track()
        hidden = self.track(title='Секрет', artist='Скрытый', is_published=False)
        ArtistProfile.objects.create(name='ТЁМНЫЙ ПРИНЦ', name_key='темный принц')
        self.assertEqual(self.ids('секрет'), set())
        self.assertFalse(artist_directory().filter(name_key='скрытый').exists())
        artist = artist_directory('темн').get()
        self.assertEqual(artist['name'], 'ТЁМНЫЙ ПРИНЦ')
        self.assertEqual(artist['count'], 1)
        self.assertFalse(artist_directory('принц other').exists())
        hidden.is_published = True
        hidden.save(update_fields=['is_published'])
        self.assertEqual(self.ids('секрет'), {hidden.pk})
        track.is_published = False
        track.save(update_fields=['is_published'])
        self.assertFalse(artist_directory('темн').exists())

    def test_search_uses_fts_and_exact_filters_use_btree(self):
        self.track()
        plan = search_tracks('город').explain()
        self.assertIn('VIRTUAL TABLE INDEX', plan)
        self.assertIn('catalog_track_fts', str(search_tracks('город').query))
        exact = Track.objects.filter(search_index__album='первый альбом').explain()
        self.assertIn('USING', exact)
        self.assertIn('album', exact)
        with self.assertNumQueries(1):
            self.assertEqual(search_tracks('город').count(), 1)

    def test_rebuild_repairs_missing_derived_rows_and_retains_tracks(self):
        track = self.track()
        with connection.cursor() as cursor:
            cursor.execute("INSERT INTO catalog_track_fts(catalog_track_fts) VALUES ('delete-all')")
            cursor.execute('DELETE FROM catalog_tracksearch')
            cursor.execute('DELETE FROM catalog_trackcredit')
        self.assertEqual(self.ids('город'), set())
        call_command('rebuild_search_index', stdout=StringIO())
        self.assertEqual(self.ids('город'), {track.pk})
        self.assertEqual(TrackCredit.objects.count(), 2)


class SearchMigrationTests(TransactionTestCase):
    def test_existing_tracks_are_backfilled_and_reverse_keeps_original_data(self):
        before = [('catalog', '0005_artistprofile_track_disc_number_and_more')]
        after = [('catalog', '0006_tracksearch_trackcredit')]
        executor = MigrationExecutor(connection)
        latest = executor.loader.graph.leaf_nodes()
        executor.migrate(before)
        try:
            old = executor.loader.project_state(before).apps.get_model('catalog', 'Track')
            track = old.objects.create(title='Существующая песня', artist='Тёмный Принц; Other',
                                       audio='never-created.mp3', duration=1, sha256='migration')
            executor = MigrationExecutor(connection)
            executor.migrate(after)
            self.assertEqual(list(search_tracks('существующая').values_list('pk', flat=True)), [track.pk])
            self.assertEqual(TrackSearch.objects.count(), 1)
            self.assertEqual(TrackCredit.objects.count(), 2)
            executor = MigrationExecutor(connection)
            executor.migrate(before)
            self.assertEqual(old.objects.get(pk=track.pk).audio, 'never-created.mp3')
            with connection.cursor() as cursor:
                cursor.execute("SELECT name FROM sqlite_master WHERE type='trigger' AND name LIKE 'catalog_search_%'")
                self.assertEqual(cursor.fetchall(), [])
        finally:
            MigrationExecutor(connection).migrate(latest)
