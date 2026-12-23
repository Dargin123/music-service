from django.contrib.auth import get_user_model
from django.test import TestCase
from django.urls import reverse
from django.utils.html import escape

from .models import Track


class ArtistPagesTests(TestCase):
    @classmethod
    def setUpTestData(cls):
        cls.listener = get_user_model().objects.create_user("listener")
        rows = [Track(title=f"Песня {i}", artist="Темный Принц" if i % 2 else "темный принц",
                      album="Первый" if i < 20 else "Второй", genre="Рэп", audio="unused.wav",
                      duration=120, content_type="audio/wav", sha256=str(i)) for i in range(32)]
        rows += [Track(title="Скрытая песня", artist="Темный Принц", album="Скрытый альбом",
                       genre="Скрытый жанр", audio="unused.wav", duration=120, content_type="audio/wav",
                       sha256="hidden", is_published=False),
                 Track(title="Чужая песня", artist="Другой", audio="unused.wav", duration=120,
                       content_type="audio/wav", sha256="other"),
                 Track(title="Скрытый автор", artist="Секретный", audio="unused.wav", duration=120,
                       content_type="audio/wav", sha256="secret", is_published=False)]
        Track.objects.bulk_create(rows)

    def test_artist_tracks_are_scoped_paginated_and_case_insensitive(self):
        url = reverse("artist_detail", kwargs={"name": "ТЕМНЫЙ ПРИНЦ"})
        response = self.client.get(url)
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.context["artist"]["count"], 32)
        self.assertEqual(len(response.context["page"]), 30)
        self.assertEqual(len(self.client.get(url, {"page": 2}).context["page"]), 2)
        for text in ("Скрытая песня", "Скрытый альбом", "Скрытый жанр", "Чужая песня"):
            self.assertNotContains(response, text)
        self.assertContains(response, "Войти, чтобы слушать")
        self.client.force_login(self.listener)
        self.assertContains(self.client.get(url), "data-play-track")

    def test_directory_search_counts_and_hidden_artists(self):
        response = self.client.get("/artists/", {"q": "ТЕМНЫЙ"})
        self.assertEqual(len(response.context["page"]), 1)
        self.assertEqual(response.context["page"][0]["count"], 32)
        self.assertNotContains(response, "Секретный")
        self.assertEqual(self.client.get(reverse("artist_detail", kwargs={"name": "Секретный"})).status_code, 404)
        self.assertEqual(self.client.get(reverse("artist_detail", kwargs={"name": "Нет такого"})).status_code, 404)

    def test_readable_urls_replace_spaces_and_old_links_are_not_served(self):
        self.assertEqual(reverse('artist_detail', kwargs={'name':'Cigarettes After Sex'}), '/artists/Cigarettes_After_Sex/')
        self.assertEqual(self.client.get('/artists/Темный%20Принц/').status_code, 404)
        self.assertEqual(self.client.get('/artists/Темный_Принц/').status_code, 200)
        response = self.client.get('/artists/')
        self.assertNotContains(response, '%20')

    def test_literal_underscores_and_tildes_do_not_collide_with_spaces(self):
        base = dict(audio='unused.wav', duration=60, content_type='audio/wav')
        names = ('A B', 'A_B', 'A_ B', 'A _B', 'A~B')
        paths = []
        for index, name in enumerate(names):
            Track.objects.create(title='Unique '+str(index), artist=name, sha256='url-'+str(index), **base)
            url = reverse('artist_detail', kwargs={'name':name})
            paths.append(url)
            self.assertContains(self.client.get(url), 'Unique '+str(index))
        self.assertEqual(len(set(paths)),len(names))

    def test_album_genre_and_track_search_stay_within_artist(self):
        url = reverse("artist_detail", kwargs={"name": "Темный Принц"})
        self.assertEqual(self.client.get(url, {"album": "ВТОРОЙ"}).context["page"].paginator.count, 12)
        self.assertEqual(self.client.get(url, {"q": "Песня 31", "genre": "РЭП"}).context["page"].paginator.count, 1)
        self.assertEqual(self.client.get(url, {"genre": "Рок"}).context["page"].paginator.count, 0)

    def test_special_names_are_linkable_and_escaped(self):
        track = Track.objects.get(sha256="other")
        track.artist = 'AC/DC <b> & #?'
        track.save()
        url = reverse("artist_detail", kwargs={"name": track.artist})
        response = self.client.get(url)
        self.assertEqual(response.status_code, 200)
        self.assertContains(response, "AC/DC &lt;b&gt; &amp; #?")
        self.assertNotContains(response, "<b>")
        self.assertContains(self.client.get("/artists/"), escape(url))

    def test_search_artist_cards_respect_query_filters_and_publication(self):
        hidden = Track.objects.get(sha256="hidden")
        hidden.cover = "covers/hidden.png"
        hidden.save()
        response = self.client.get("/catalog/", {"q": "ТЕМНЫЙ"})
        self.assertEqual(len(response.context["artist_matches"]), 1)
        artist = response.context["artist_matches"][0]
        self.assertEqual(artist["count"], 32)
        self.assertIsNone(artist["cover_track_id"])
        self.assertContains(response, 'class="artist-card"')
        self.assertContains(response, "artist-placeholder.svg")
        self.assertEqual(self.client.get("/catalog/", {"q": "Секретный"}).context["artist_matches"], [])
        self.assertEqual(len(self.client.get("/catalog/", {"q": "Темный", "genre": "Рок"}).context["artist_matches"]), 1)
        published = Track.objects.get(sha256="0")
        published.cover = "covers/public.png"
        published.save()
        response = self.client.get("/catalog/", {"q": "Темный"})
        self.assertEqual(response.context["artist_matches"][0]["cover_track_id"], published.pk)
