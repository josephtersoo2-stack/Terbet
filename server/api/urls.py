from django.urls import path

from api.views.admin_api import (
    AdminAiConfigView,
    AdminAiDecisionLogsView,
    AdminAiLiveModelsView,
    AdminAnalyticsCsvExportView,
    AdminAnalyticsOverviewView,
    AdminAppConfigView,
    AdminDeviceCommandView,
    AdminFleetListView,
    AdminLoginView,
    AdminRealtimeHealthView,
    AdminUserDetailView,
)
from api.views.agent import (
    AgentChatView,
    AgentDecideView,
    AgentModelsView,
    AgentPlanView,
    AgentQuotaView,
    AgentVisionView,
)
from api.views.auth import LoginView, MeView, RefreshView, RegisterView
from api.views.files import (
    UserPrivateFileDownloadDeleteView,
    UserPrivateFileListUploadView,
)
from api.views.health import HealthCheckView
from api.views.ota import AppClientConfigView, AppVersionCheckView, LatestOtaSelectorView
from api.views.realtime import (
    RealtimeEventView,
    RealtimeHeartbeatView,
    RealtimeTokenView,
)
from api.views.sync import SyncBatchView, SyncRestoreView, UserOrchestratorConfigView
from api.views.telemetry import ExceptionIngestView

urlpatterns = [
    path("health/", HealthCheckView.as_view(), name="health"),
    path("auth/register/", RegisterView.as_view(), name="auth-register"),
    path("auth/login/", LoginView.as_view(), name="auth-login"),
    path("auth/refresh/", RefreshView.as_view(), name="auth-refresh"),
    path("auth/me/", MeView.as_view(), name="auth-me"),
    path("sync/batch/", SyncBatchView.as_view(), name="sync-batch"),
    path("sync/restore/", SyncRestoreView.as_view(), name="sync-restore"),
    path(
        "orchestrator/config/",
        UserOrchestratorConfigView.as_view(),
        name="orchestrator-config",
    ),
    path("selectors/latest/", LatestOtaSelectorView.as_view(), name="selectors-latest"),
    path("app/version/", AppVersionCheckView.as_view(), name="app-version"),
    path("app/config/", AppClientConfigView.as_view(), name="app-config"),
    path("logs/exception/", ExceptionIngestView.as_view(), name="logs-exception"),
    path("files/", UserPrivateFileListUploadView.as_view(), name="files-list-upload"),
    path(
        "files/<uuid:file_id>/download/",
        UserPrivateFileDownloadDeleteView.as_view(),
        name="files-download-delete",
    ),
    # Phase 6B: Real-time relay endpoints
    path("realtime/token/", RealtimeTokenView.as_view(), name="realtime-token"),
    path(
        "realtime/heartbeat/",
        RealtimeHeartbeatView.as_view(),
        name="realtime-heartbeat",
    ),
    path("realtime/event/", RealtimeEventView.as_view(), name="realtime-event"),
    # Phase 6B: Staff-only Admin Dashboard APIs
    path("admin-api/auth/login/", AdminLoginView.as_view(), name="admin-auth-login"),
    path(
        "admin-api/realtime/health/",
        AdminRealtimeHealthView.as_view(),
        name="admin-realtime-health",
    ),
    path("admin-api/fleet/", AdminFleetListView.as_view(), name="admin-fleet"),
    path(
        "admin-api/users/<int:user_id>/detail/",
        AdminUserDetailView.as_view(),
        name="admin-user-detail",
    ),
    path(
        "admin-api/devices/<str:device_uuid>/command/",
        AdminDeviceCommandView.as_view(),
        name="admin-device-command",
    ),
    path(
        "admin-api/analytics/overview/",
        AdminAnalyticsOverviewView.as_view(),
        name="admin-analytics-overview",
    ),
    path(
        "admin-api/analytics/export.csv",
        AdminAnalyticsCsvExportView.as_view(),
        name="admin-analytics-export-csv",
    ),
    # Phase 6C: Staff-only AI Settings & Live Provider Model Discovery APIs
    path(
        "admin-api/ai/config/",
        AdminAiConfigView.as_view(),
        name="admin-ai-config",
    ),
    path(
        "admin-api/ai/models/live/",
        AdminAiLiveModelsView.as_view(),
        name="admin-ai-models-live",
    ),
    path(
        "admin-api/ai/logs/",
        AdminAiDecisionLogsView.as_view(),
        name="admin-ai-logs",
    ),
    path(
        "admin-api/app/config/",
        AdminAppConfigView.as_view(),
        name="admin-app-config",
    ),
    # Phase 6C: Autonomous Backend AI Agent Harness
    path("agent/plan/", AgentPlanView.as_view(), name="agent-plan"),
    path("agent/decide/", AgentDecideView.as_view(), name="agent-decide"),
    path("agent/vision/", AgentVisionView.as_view(), name="agent-vision"),
    path("agent/chat/", AgentChatView.as_view(), name="agent-chat"),
    path("agent/quota/", AgentQuotaView.as_view(), name="agent-quota"),
    path("agent/models/", AgentModelsView.as_view(), name="agent-models"),
]
