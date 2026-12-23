import json
from functools import wraps

from django.http import JsonResponse


def authenticated(view):
    @wraps(view)
    def wrapped(request, *args, **kwargs):
        if not request.user.is_authenticated:
            return JsonResponse({"error": "authentication_required"}, status=401)
        return view(request, *args, **kwargs)
    return wrapped


def json_payload(request):
    if request.content_type != "application/json":
        raise ValueError("Expected application/json")
    try:
        payload = json.loads(request.body)
    except (ValueError, UnicodeDecodeError):
        raise ValueError("Invalid JSON") from None
    if not isinstance(payload, dict):
        raise ValueError("Expected a JSON object")
    # Forms expect strings, never nested structures or arrays.
    if any(not isinstance(value, str) for value in payload.values()):
        raise ValueError("Field values must be strings")
    return payload


def invalid_form(form):
    return JsonResponse({"error": "validation_error", "fields": form.errors.get_json_data()}, status=400)


def user_data(user):
    return {
        "id": user.pk, "username": user.username,
        "is_staff": user.is_staff,
        "display_name": user.display_name, "bio": user.bio,
    }
