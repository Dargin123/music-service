from django.contrib import admin
from django.urls import path, register_converter
from django.contrib.auth.views import LogoutView

from core import views
from core import playback
from core import recommendations
from core import disk
from core import mobile
from accounts import views as accounts
from library import views as library
from catalog import views as catalog
from catalog import artists
from catalog import interactions
from catalog import subscriptions
from catalog import listening
from catalog import albums
from catalog.converters import ArtistNameConverter

register_converter(ArtistNameConverter, 'artist_name')

admin.site.site_header = "Музыкальный сервис — управление"
admin.site.site_title = "Музыкальный сервис"
urlpatterns = [
    path("api/v1/mobile/artists/", mobile.artists),
    path("api/v1/mobile/artist/", mobile.artist),
    path("api/v1/mobile/artist/tracks/", mobile.artist_songs),
    path("api/v1/mobile/albums/<int:pk>/", mobile.album),
    path("api/v1/mobile/subscriptions/", mobile.subscriptions),
    path("api/v1/mobile/collection/<slug:kind>/", mobile.collection),
    path("api/v1/mobile/recommendations/", mobile.recommendations),
    path("api/v1/mobile/profile/", mobile.profile),
    path("api/v1/mobile/playlists/<int:pk>/", mobile.playlist_settings),
    path("api/v1/mobile/staff/tracks/", mobile.staff_tracks),
    path("api/v1/mobile/staff/tracks/new/", mobile.staff_upload),
    path("api/v1/mobile/staff/tracks/<int:pk>/", mobile.staff_track),
    path("api/v1/mobile/staff/users/", mobile.staff_users),
    path("", views.index, name="home"),
    path("recommendations/preferences/", recommendations.preferences, name="recommendation_preferences"),
    path("api/v1/recommendations/listen/", recommendations.listen, name="recommendation_listen"),
    path("api/v1/recommendations/wave/", recommendations.wave, name="recommendation_wave"),
    path("tracks/<int:pk>/cover/", interactions.cover, name="track_cover"),
    path("tracks/<int:pk>/like/", interactions.like, name="track_like"),
    path("tracks/<int:pk>/edit/", catalog.edit, name="track_edit"),
    path("tracks/<int:pk>/played/", listening.played, name="track_played"),
    path("collection/history/", listening.history, name="history"),
    path("collection/releases/", listening.releases, name="releases"),
    path("collection/liked/", interactions.favorites, name="favorites"),
    path("subscriptions/artist/", subscriptions.subscribe, name="artist_subscribe"),
    path("catalog/", catalog.catalog, name="catalog"),
    path("albums/<int:pk>/", albums.detail, name="album_detail"),
    path("api/v1/albums/<int:pk>/tracks/", albums.play, name="album_play"),
    path("artists/", artists.index, name="artists"),
    path("artist-images/<int:pk>/", artists.avatar, name="artist_avatar"),
    path("artists/<artist_name:name>/", artists.detail, name="artist_detail"),
    path("catalog/upload/", catalog.upload, name="track_upload"),
    path("api/v1/tracks/", catalog.api_tracks),
    path("api/v1/playback/resolve/", playback.resolve, name="playback_resolve"),
    path("api/v1/tracks/<int:pk>/stream/", catalog.stream, name="track_stream"),
    path("admin/", admin.site.urls),
    path("api/v1/health/", views.health),
    path("server-status/", disk.dashboard, name="server_status"),
    path("api/v1/server/disk/", disk.api, name="disk_status_api"),
    path("api/v1/me/", views.me),
    path("register/", accounts.register, name="register"),
    path("login/", accounts.UserLoginView.as_view(), name="login"),
    path("logout/", LogoutView.as_view(), name="logout"),
    path("profile/", accounts.profile, name="profile"),
    path("library/", library.library, name="library"),
    path("library/add-track/", library.playlist_add, name="library_add_track"),
    path("playlists/new/", library.playlist_edit, name="playlist_create"),
    path("playlists/<int:pk>/", library.playlist_detail, name="playlist_detail"),
    path("playlists/<int:pk>/cover/", library.playlist_cover, name="playlist_cover"),
    path("playlists/<int:pk>/edit/", library.playlist_edit, name="playlist_edit"),
    path("playlists/<int:pk>/delete/", library.playlist_delete, name="playlist_delete"),
    path("playlists/<int:pk>/tracks/", library.playlist_add, name="playlist_add"),
    path("playlists/<int:pk>/manage/", library.playlist_manage, name="playlist_manage"),
    path("playlists/<int:pk>/tracks/<int:track_pk>/remove/", library.playlist_remove, name="playlist_remove"),
    path("api/v1/playlists/<int:pk>/tracks/", library.api_playlist_tracks),
    path("api/v1/playlists/<int:pk>/tracks/<int:track_pk>/", library.api_playlist_track),
    path("api/v1/auth/csrf/", accounts.csrf),
    path("api/v1/auth/register/", accounts.api_register),
    path("api/v1/auth/login/", accounts.api_login),
    path("api/v1/auth/logout/", accounts.api_logout),
    path("api/v1/profile/", accounts.api_profile),
    path("api/v1/playlists/", library.api_playlists),
    path("api/v1/playlists/<int:pk>/", library.api_playlist),
]
