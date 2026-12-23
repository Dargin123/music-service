from datetime import datetime, timezone
import json
from pathlib import Path

from django.conf import settings
from django.contrib.auth.decorators import login_required
from django.http import HttpResponseForbidden, JsonResponse
from django.shortcuts import render
from django.views.decorators.cache import never_cache
from django.views.decorators.http import require_GET

from .api import authenticated


def disk_status():
    result = {'status': 'unknown', 'stale': True, 'checked_at': None,
              'total_gb': None, 'used_gb': None, 'free_gb': None, 'free_percent': None}
    try:
        path = Path(settings.MUSIC_DISK_STATUS_FILE)
        if path.stat().st_size > 16384:
            raise ValueError
        data = json.loads(path.read_text(encoding='utf-8'))
        if data['version'] != 1 or data['status'] not in ('ok', 'warning', 'critical'):
            raise ValueError
        total, used, free = (data[key] for key in ('total_bytes', 'used_bytes', 'free_bytes'))
        if any(type(number) is not int or number < 0 for number in (total, used, free)) or not total or used + free > total:
            raise ValueError
        checked = datetime.fromisoformat(data['checked_at'])
        if checked.tzinfo is None:
            raise ValueError
        age = (datetime.now(timezone.utc) - checked).total_seconds()
        if age < -60:
            raise ValueError
        result.update(status=data['status'], checked_at=checked, stale=age > 900,
                      total_gb=round(total/1e9, 1), used_gb=round(used/1e9, 1),
                      free_gb=round(free/1e9, 1), free_percent=round(free/total*100, 1))
    except (OSError, ValueError, TypeError, KeyError, OverflowError):
        pass
    if result['stale']:
        result['message'] = 'Нет свежей проверки свободного места на сервере.'
        result['label'] = 'Проверка недоступна'
    elif result['status'] == 'critical':
        result['message'] = f'Критически мало места на сервере: доступно {result["free_gb"]} ГБ.'
        result['label'] = 'Критически мало места'
    elif result['status'] == 'warning':
        result['message'] = f'Заканчивается место на сервере: доступно {result["free_gb"]} ГБ.'
        result['label'] = 'Мало свободного места'
    else:
        result['message'] = 'Свободного места достаточно.'
        result['label'] = 'Всё в порядке'
    if not result['stale'] and isinstance(data.get('inodes'), dict):
        percent = data['inodes'].get('free_percent')
        if type(percent) in (int, float) and 0 <= percent < 5:
            result['message'] = 'Заканчиваются доступные файловые записи на диске сервера.'
            result['label'] = 'Мало файловых записей'
    return result


def disk_context(request):
    if request.user.is_authenticated and request.user.is_staff:
        return {'disk_status': disk_status()}
    return {}


@never_cache
@require_GET
@login_required
def dashboard(request):
    if not request.user.is_staff:
        return HttpResponseForbidden()
    return render(request, 'core/disk.html')


@never_cache
@require_GET
@authenticated
def api(request):
    if not request.user.is_staff:
        return JsonResponse({'error': 'forbidden'}, status=403)
    return JsonResponse(disk_status())
