# The ASGI application of the Django project of the suite "web", served by uvicorn as Django's
# documentation describes:
#   DJANGO_SETTINGS_MODULE=djangoapp.settings uvicorn djangoapp.asgi:application
# The views and middleware are synchronous; Django's ASGI handler runs them through asgiref in threads
# it starts for every request (two thread starts per request with Django 5.2 and asgiref 3.13), so the
# rows of Django include starting and ending threads.
import os

os.environ.setdefault("DJANGO_SETTINGS_MODULE", "djangoapp.settings")

from django.core.asgi import get_asgi_application  # noqa: E402

application = get_asgi_application()

from djangoapp import startup  # noqa: E402

startup.prepare()
