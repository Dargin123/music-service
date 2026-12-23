from django.http import JsonResponse
from django.shortcuts import redirect
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_POST

from core.api import authenticated
from .artists import artist_directory
from .models import ArtistSubscription
from .credits import artist_key


def user_subscriptions(user):
    subscriptions = list(user.artist_subscriptions.all())
    keys = [artist_key(item.artist_key) for item in subscriptions]
    available = {item['name_key']: item for item in artist_directory().filter(name_key__in=keys)}
    result = []
    for subscription in subscriptions:
        item = available.get(artist_key(subscription.artist_key))
        result.append({**(item or {"name": subscription.artist_name, "count": 0, "cover_track_id": None}),
                       "available": item is not None, "subscription_name": subscription.artist_name})
    return result


@never_cache
@require_POST
@authenticated
def subscribe(request):
    name = request.POST.get("artist", "").strip()
    if not name or len(name) > 200:
        return JsonResponse({"error": "invalid_artist"}, status=400)
    key = artist_key(name)
    action = request.POST.get("action")
    if action == "follow":
        artist = artist_directory().filter(name_key=key).first()
        if artist is None:
            return JsonResponse({"error": "artist_not_found"}, status=404)
        ArtistSubscription.objects.get_or_create(user=request.user, artist_key=key,
                                                 defaults={"artist_name": artist["name"]})
    elif action == "unfollow":
        ArtistSubscription.objects.filter(user=request.user, artist_key=key).delete()
    else:
        return JsonResponse({"error": "invalid_action"}, status=400)
    if request.headers.get("X-Requested-With") == "XMLHttpRequest":
        return JsonResponse({"following": action == "follow"})
    return redirect("library" if request.POST.get("from_collection") else "artist_detail",
                    **({} if request.POST.get("from_collection") else {"name": name}))
