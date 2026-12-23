import hashlib
import io
import json
import tempfile
import wave
from pathlib import Path

from django.contrib.auth import get_user_model
from django.core.management import call_command
from django.core.management.base import CommandError
from django.test import TestCase, override_settings
from django.urls import reverse
from PIL import Image

from .artists import artist_directory
from .models import ArtistProfile, Track, TrackLike


class MusicImportTests(TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)/'source'
        self.root.mkdir()
        settings = override_settings(MEDIA_ROOT=Path(self.temp.name)/'media')
        settings.enable()
        self.addCleanup(settings.disable)
        output = io.BytesIO()
        with wave.open(output,'wb') as audio:
            audio.setnchannels(1); audio.setsampwidth(2); audio.setframerate(8000)
            audio.writeframes(b'\0\0'*800)
        data = output.getvalue()
        (self.root/'test.wav').write_bytes(data)
        Image.new('RGB',(40,60),'purple').save(self.root/'image.png')
        self.manifest = {'version':1,'artists':[{'name':'Artist A','avatar':'image.png','source_url':'https://example.org/artist'}],
            'tracks':[{'source':'test.wav','group':'test','size':len(data),'sha256':hashlib.sha256(data).hexdigest(),
                'title':'Song','artist':'Artist A','album':'Album','genre':'Rock','release_year':2024,'track_number':1,'disc_number':1,
                'metadata_source':'https://example.org/album','cover':'image.png','duration':.1}]}

    def run_import(self, apply=False):
        target = self.root/'manifest.json'
        target.write_text(json.dumps(self.manifest),encoding='utf-8')
        return call_command('import_music',root=str(self.root),manifest=str(target),apply=apply,stdout=io.StringIO())

    def test_dry_run_idempotence_and_independent_avatar_visibility(self):
        self.run_import()
        self.assertFalse(Track.objects.exists())
        self.assertFalse(ArtistProfile.objects.exists())
        self.run_import(True)
        track=Track.objects.get()
        profile=ArtistProfile.objects.get()
        self.assertEqual(track.track_number,1)
        self.assertEqual(track.release_year,2024)
        self.assertEqual(artist_directory()[0]['avatar_id'],profile.pk)
        self.run_import(True)
        self.assertEqual(Track.objects.count(),1)
        self.assertEqual(ArtistProfile.objects.count(),1)
        self.assertEqual(len(list((Path(self.temp.name)/'media'/'artists').iterdir())),1)
        response=self.client.get(f'/artist-images/{profile.pk}/')
        self.assertEqual(response.status_code,200); response.close()
        track.is_published=False;track.save()
        self.assertEqual(self.client.get(f'/artist-images/{profile.pk}/').status_code,404)

    def test_checksum_or_path_escape_stops_before_writing(self):
        self.manifest['tracks'][0]['sha256']='0'*64
        with self.assertRaises(CommandError):self.run_import(True)
        self.assertFalse(Track.objects.exists())
        self.assertFalse(ArtistProfile.objects.exists())
        outside=Path(self.temp.name)/'outside.wav'
        outside.write_bytes((self.root/'test.wav').read_bytes())
        self.manifest['tracks'][0]['source']='../outside.wav'
        with self.assertRaises(CommandError):self.run_import(True)
        self.assertFalse(Track.objects.exists())

    def test_metadata_update_keeps_audio_likes_and_track_identity(self):
        self.run_import(True)
        track=Track.objects.get();audio=track.audio.name
        user=get_user_model().objects.create_user('listener')
        TrackLike.objects.create(user=user,track=track)
        row=self.manifest['tracks'][0]
        row.update(metadata_only=True,target_id=track.pk,title='Song?',genre='Alternative Rock')
        self.run_import(True)
        track.refresh_from_db()
        self.assertEqual(track.title,'Song?')
        self.assertEqual(track.audio.name,audio)
        self.assertEqual(Track.objects.count(),1)
        self.assertEqual(track.likes.count(),1)
        row.update(metadata_only=False, genre='Updated genre')
        self.run_import(True)
        track.refresh_from_db()
        self.assertEqual(track.genre,'Updated genre')
        self.assertEqual(track.audio.name,audio)

    def test_collaboration_has_individual_pages_and_search_cards(self):
        self.run_import(True)
        track=Track.objects.get();track.artist='Artist A; Artist B';track.save()
        self.assertEqual({a['name'] for a in artist_directory()},{'Artist A','Artist B'})
        for name in ['Artist A','Artist B']:
            self.assertContains(self.client.get(reverse('artist_detail', kwargs={'name':name})),'Song')
        response=self.client.get('/catalog/',{'q':'Artist B'})
        self.assertContains(response,'artist-card')
        self.assertContains(response,'Song')
