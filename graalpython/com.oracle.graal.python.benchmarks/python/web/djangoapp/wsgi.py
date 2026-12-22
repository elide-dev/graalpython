# The WSGI application of the Django project of the suite "web", for a WSGI server (web-bench
# --wsgi-server waitress):
#   DJANGO_SETTINGS_MODULE=djangoapp.settings waitress-serve djangoapp.wsgi:application
import os

os.environ.setdefault("DJANGO_SETTINGS_MODULE", "djangoapp.settings")

from django.core.wsgi import get_wsgi_application  # noqa: E402

application = get_wsgi_application()

from djangoapp import startup  # noqa: E402

startup.prepare()
