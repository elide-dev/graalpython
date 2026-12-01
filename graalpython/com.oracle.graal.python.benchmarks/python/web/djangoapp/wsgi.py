# The WSGI application of the Django project of the suite "web", served by waitress:
#   DJANGO_SETTINGS_MODULE=djangoapp.settings waitress-serve djangoapp.wsgi:application
# Creates the table in the in-memory database and inserts the rows before serving.
import os

os.environ.setdefault("DJANGO_SETTINGS_MODULE", "djangoapp.settings")

from django.core.management import call_command  # noqa: E402
from django.core.wsgi import get_wsgi_application  # noqa: E402

application = get_wsgi_application()

import webdata  # noqa: E402
from djangoapp.models import Product  # noqa: E402

# The app has no migrations: syncdb creates its table.
call_command("migrate", run_syncdb=True, verbosity=0)
Product.objects.bulk_create(
    Product(id=i, name=name, category=category, price=price, stock=stock)
    for i, name, category, price, stock in webdata.PRODUCTS
)
