# Creates the table in the in-memory database and inserts the rows, before the server starts serving
# (djangoapp/asgi.py, djangoapp/wsgi.py).
from django.core.management import call_command

import webdata
from djangoapp.models import Product


def prepare():
    # The app has no migrations: syncdb creates its table.
    call_command("migrate", run_syncdb=True, verbosity=0)
    Product.objects.bulk_create(
        Product(id=i, name=name, category=category, price=price, stock=stock)
        for i, name, category, price, stock in webdata.PRODUCTS
    )
