from django.contrib.auth import login, logout
from django.contrib.auth.decorators import login_required
from django.contrib.auth.forms import AuthenticationForm
from django.contrib.auth.views import LoginView
from django.db import IntegrityError, transaction
from django.http import HttpResponse, JsonResponse
from django.middleware.csrf import get_token
from django.shortcuts import redirect, render
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET, require_http_methods, require_POST

from core.api import authenticated, invalid_form, json_payload, user_data
from .forms import ProfileForm, RegistrationForm
from .security import auth_rate_limited


def rate_response(api=False):
    response = (JsonResponse({"error": "rate_limited"}, status=429) if api else
                HttpResponse("Слишком много попыток. Попробуй через 10 минут.", status=429))
    response["Retry-After"] = "600"
    return response


def save_registration(form):
    try:
        with transaction.atomic():
            return form.save()
    except IntegrityError:
        form.add_error("username", "Этот логин уже занят.")
        return None


@never_cache
@require_http_methods(["GET", "POST"])
def register(request):
    if request.user.is_authenticated:
        return redirect("catalog")
    if request.method == "POST" and auth_rate_limited(request, "register"):
        return rate_response()
    form = RegistrationForm(request.POST if request.method == "POST" else None)
    if request.method == "POST" and form.is_valid():
        user = save_registration(form)
        if user is not None:
            login(request, user)
            return redirect("catalog")
    return render(request, "accounts/register.html", {"form": form})


class UserLoginView(LoginView):
    template_name = "accounts/login.html"
    redirect_authenticated_user = True

    def dispatch(self, request, *args, **kwargs):
        if request.method == "POST" and auth_rate_limited(request, "login"):
            return rate_response()
        return super().dispatch(request, *args, **kwargs)


@never_cache
@login_required
@require_http_methods(["GET", "POST"])
def profile(request):
    form = ProfileForm(request.POST if request.method == "POST" else None, instance=request.user)
    if request.method == "POST" and form.is_valid():
        form.save()
        return redirect("profile")
    return render(request, "accounts/profile.html", {"form": form})


@never_cache
@require_GET
def csrf(request):
    return JsonResponse({"csrfToken": get_token(request)})


@never_cache
@require_POST
def api_register(request):
    if request.user.is_authenticated:
        return JsonResponse({"error": "already_authenticated"}, status=409)
    if auth_rate_limited(request, "register"):
        return rate_response(api=True)
    try:
        payload = json_payload(request)
    except ValueError as error:
        return JsonResponse({"error": str(error)}, status=400)
    form = RegistrationForm(payload)
    if not form.is_valid():
        return invalid_form(form)
    user = save_registration(form)
    if user is None:
        return invalid_form(form)
    login(request, user)
    return JsonResponse(user_data(user), status=201)


@never_cache
@require_POST
def api_login(request):
    if auth_rate_limited(request, "login"):
        return rate_response(api=True)
    try:
        payload = json_payload(request)
    except ValueError as error:
        return JsonResponse({"error": str(error)}, status=400)
    form = AuthenticationForm(request, data=payload)
    if not form.is_valid():
        return JsonResponse({"error": "invalid_credentials"}, status=401)
    login(request, form.get_user())
    return JsonResponse(user_data(request.user))


@never_cache
@require_POST
def api_logout(request):
    logout(request)
    return JsonResponse({"status": "ok"})


@never_cache
@require_http_methods(["GET", "PATCH"])
@authenticated
def api_profile(request):
    if request.method == "PATCH":
        try:
            payload = json_payload(request)
        except ValueError as error:
            return JsonResponse({"error": str(error)}, status=400)
        data = {field: payload.get(field, getattr(request.user, field)) for field in ("display_name", "bio")}
        form = ProfileForm(data, instance=request.user)
        if not form.is_valid():
            return invalid_form(form)
        form.save()
    return JsonResponse(user_data(request.user))
