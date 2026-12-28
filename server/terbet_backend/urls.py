from django.contrib import admin
from django.urls import include, path
from drf_spectacular.views import SpectacularAPIView
from rest_framework.permissions import IsAdminUser

urlpatterns = [
    path("admin/", admin.site.urls),
    path("terbet-api/v1/", include("api.urls")),
    path("terbet-api/v1/worker/", include("worker_fleet.urls")),
    path(
        "terbet-api/schema/",
        SpectacularAPIView.as_view(permission_classes=[IsAdminUser]),
        name="schema",
    ),
]
