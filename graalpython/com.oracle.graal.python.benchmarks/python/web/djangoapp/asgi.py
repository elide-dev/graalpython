# The ASGI application of the Django project of the suite "web", served by uvicorn as Django's
# documentation describes:
#   DJANGO_SETTINGS_MODULE=djangoapp.settings uvicorn djangoapp.asgi:application
# The views are synchronous; Django runs them in asgiref's thread-sensitive executor (one thread).
import os

os.environ.setdefault("DJANGO_SETTINGS_MODULE", "djangoapp.settings")

from django.core.asgi import get_asgi_application  # noqa: E402

application = get_asgi_application()

from djangoapp import startup  # noqa: E402

startup.prepare()
