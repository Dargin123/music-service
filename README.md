# HeavySwagMusic

Самостоятельно разворачиваемая музыкальная библиотека с веб-плеером и Android-приложением. Django и SQLite хранят каталог, аккаунты и плейлисты. Для музыки используется файловое хранилище экземпляра.

- Веб-плеер поддерживает очередь, эквалайзер, поиск по каталогу и рекомендации.
- Android-клиент поддерживает офлайн-загрузки, очередь и восстановление позиции воспроизведения.
- Администратор добавляет записи через панель управления. Для наполнения библиотеки используй аудиофайлы, которые вправе размещать.

## Запуск локально

Установи Python 3.12 или новее и выполни команды из корня проекта.

```powershell
python -m venv .venv
.venv/Scripts/python -m pip install -r requirements.txt
.venv/Scripts/python manage.py migrate
.venv/Scripts/python manage.py createsuperuser
.venv/Scripts/python manage.py runserver
```

На Linux и macOS используй `.venv/bin/python`. Веб-интерфейс доступен по адресу [http://127.0.0.1:8000](http://127.0.0.1:8000). Войди в [панель администратора](http://127.0.0.1:8000/admin/) и добавь трек в каталог.

## Android

Для сборки нужны JDK 17 или новее, платформа Android SDK 34 и Build Tools с `aapt`, `aapt2`, `d8`, `zipalign` и `apksigner`. Подставь локальные пути к инструментам и адрес своего сервера.

```text
python mobile/build_android.py --java-home PATH_TO_JDK --platform PATH_TO_ANDROID_34 --build-tools PATH_TO_BUILD_TOOLS --server-origin https://music.example.com
```

Для Android Emulator можно опустить `--server-origin`. Приложение обратится к локальному Django на порту 8000 через `10.0.2.2`. APK сохранится в `mobile/build/HeavySwagMusic-test.apk`. Минимальная версия системы Android 8.

## Сервер

Настройки для развёртывания находятся в `config/server.py`. Для публичного доступа укажи свой домен в `MUSIC_ALLOWED_HOSTS`, передавай `X-Forwarded-Proto` от доверенного обратного прокси и включи `MUSIC_PUBLIC_HTTPS=1`. Ключ Django сохрани в локальном файле `.server-secret`. Для пользовательской службы с доступом через SSH есть [сценарий настройки](deploy/setup.sh). Приватные плейлисты доступны через вход в аккаунт.

## Проверка

```text
python manage.py test
```

Код распространяется под [лицензией MIT](LICENSE).
