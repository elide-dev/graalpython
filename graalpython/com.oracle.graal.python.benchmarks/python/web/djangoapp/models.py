from django.db import models


class Product(models.Model):
    name = models.CharField(max_length=100)
    category = models.CharField(max_length=20, db_index=True)
    price = models.FloatField()
    stock = models.IntegerField()

    class Meta:
        db_table = "product"
