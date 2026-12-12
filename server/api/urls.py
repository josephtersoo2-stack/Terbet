from django.urls import path

from api.views.auth import LoginView, MeView, RefreshView
from api.views.files import (
    UserPrivateFileDownloadDeleteView,
    UserPrivateFileListUploadView,
)
from api.views.health import HealthCheckView
from api.views.ota import AppVersionCheckView, LatestOtaSelectorView
from api.views.sync import SyncBatchView, SyncRestoreView
from api.views.telemetry import ExceptionIngestView

urlpatterns = [
    path("health/", HealthCheckView.as_view(), name="health"),
    path("auth/login/", LoginView.as_view(), name="auth-login"),
    path("auth/refresh/", RefreshView.as_view(), name="auth-refresh"),
    path("auth/me/", MeView.as_view(), name="auth-me"),
    path("sync/batch/", SyncBatchView.as_view(), name="sync-batch"),
    path("sync/restore/", SyncRestoreView.as_view(), name="sync-restore"),
    path("selectors/latest/", LatestOtaSelectorView.as_view(), name="selectors-latest"),
    path("app/version/", AppVersionCheckView.as_view(), name="app-version"),
    path("logs/exception/", ExceptionIngestView.as_view(), name="logs-exception"),
    path("files/", UserPrivateFileListUploadView.as_view(), name="files-list-upload"),
    path(
        "files/<uuid:file_id>/download/",
        UserPrivateFileDownloadDeleteView.as_view(),
        name="files-download-delete",
    ),
]
