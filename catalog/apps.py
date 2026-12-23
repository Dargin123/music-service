from django.apps import AppConfig
from django.db.backends.signals import connection_created


class CatalogConfig(AppConfig):
    default_auto_field = 'django.db.models.BigAutoField'
    name = 'catalog'

    def ready(self):
        from . import file_cleanup  # noqa: F401
        from .search_schema import register_functions

        connection_created.connect(register_functions, dispatch_uid='catalog.search_functions')
        from django.db import connections
        for connection in connections.all(initialized_only=True):
            if connection.connection is not None:
                register_functions(connection=connection)
