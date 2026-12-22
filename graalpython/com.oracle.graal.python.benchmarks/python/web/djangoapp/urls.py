from django.urls import path

from djangoapp import views

urlpatterns = [
    path("plain", views.plain),
    path("json", views.json_document),
    path("echo", views.echo),
    path("template", views.template),
    path("db", views.db),
]
