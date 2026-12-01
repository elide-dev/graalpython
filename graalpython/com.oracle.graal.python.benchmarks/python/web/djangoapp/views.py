import json

from django import forms
from django.http import HttpResponse, HttpResponseBadRequest, JsonResponse
from django.shortcuts import render
from django.views.decorators.csrf import csrf_exempt
from django.views.decorators.http import require_GET, require_POST

import webdata
from djangoapp.models import Product


class AddressForm(forms.Form):
    street = forms.CharField(min_length=1, max_length=200)
    city = forms.CharField(min_length=1, max_length=100)
    zip = forms.RegexField(regex=r"^\d{5}$")


class ItemForm(forms.Form):
    name = forms.CharField(min_length=1, max_length=100)
    price = forms.FloatField()
    quantity = forms.IntegerField(min_value=1, max_value=1000)
    tags = forms.JSONField()

    def clean_price(self):
        price = self.cleaned_data["price"]
        if price <= 0:
            raise forms.ValidationError("must be greater than 0")
        return price

    def clean_tags(self):
        tags = self.cleaned_data["tags"]
        if not isinstance(tags, list) or len(tags) > 10 or not all(isinstance(t, str) for t in tags):
            raise forms.ValidationError("a list of at most 10 strings")
        return tags


@require_GET
def plain(request):
    return HttpResponse(webdata.PLAIN_TEXT, content_type="text/plain; charset=utf-8")


@require_GET
def json_document(request):
    return JsonResponse(webdata.catalogue_document())


@csrf_exempt
@require_POST
def echo(request):
    try:
        data = json.loads(request.body)
    except ValueError:
        return HttpResponseBadRequest("invalid JSON")
    if not isinstance(data, dict):
        return JsonResponse({"detail": "an object expected"}, status=422)
    # JSONField takes its input as JSON text.
    item = ItemForm(dict(data, tags=json.dumps(data.get("tags"))))
    address = AddressForm(data.get("address") if isinstance(data.get("address"), dict) else {})
    item_valid = item.is_valid()
    address_valid = address.is_valid()
    if not (item_valid and address_valid):
        return JsonResponse({"detail": {**item.errors, "address": address.errors}}, status=422)
    result = dict(item.cleaned_data, address=address.cleaned_data)
    result["total"] = round(result["price"] * result["quantity"], 2)
    return JsonResponse(result)


@require_GET
def template(request):
    return render(request, "items.html", {"title": "Catalogue", "items": webdata.catalogue_items()})


@require_GET
def db(request):
    category = request.GET["category"]
    products = list(
        Product.objects.filter(category=category).order_by("id").values("id", "name", "price", "stock")[: webdata.DB_LIMIT]
    )
    return JsonResponse({"products": products})
