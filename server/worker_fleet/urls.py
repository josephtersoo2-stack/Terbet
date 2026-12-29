from django.urls import path

from worker_fleet.views import (
    DashboardFleetPolicyView,
    DashboardParseProxyView,
    DashboardProviderLoginSessionCloseView,
    DashboardProviderLoginSessionView,
    DashboardProviderPoliciesView,
    DashboardRealtimeTokenView,
    DashboardWorkerCommandView,
    DashboardWorkerFeedsExportView,
    DashboardWorkerFeedsView,
    DashboardWorkerOverviewView,
    WorkerCommandAckView,
    WorkerConfigView,
    WorkerHealthView,
    WorkerHeartbeatView,
    WorkerLoginSessionClaimView,
    WorkerLoginSessionStatusView,
    WorkerOutboxBatchView,
    WorkerPendingCommandsView,
    WorkerSnapshotImageView,
    WorkerSnapshotUploadView,
)

urlpatterns = [
    path("config/", WorkerConfigView.as_view(), name="worker-config"),
    path("heartbeat/", WorkerHeartbeatView.as_view(), name="worker-heartbeat"),
    path("health/<str:worker_id>/", WorkerHealthView.as_view(), name="worker-health"),
    path("outbox/batch/", WorkerOutboxBatchView.as_view(), name="worker-outbox-batch"),
    path("commands/pending/", WorkerPendingCommandsView.as_view(), name="worker-commands-pending"),
    path("commands/ack/", WorkerCommandAckView.as_view(), name="worker-commands-ack"),
    path(
        "login-sessions/<uuid:session_id>/claim/",
        WorkerLoginSessionClaimView.as_view(),
        name="worker-login-session-claim",
    ),
    path(
        "login-sessions/<uuid:session_id>/status/",
        WorkerLoginSessionStatusView.as_view(),
        name="worker-login-session-status",
    ),
    path("snapshots/", WorkerSnapshotUploadView.as_view(), name="worker-snapshots-upload"),
    path(
        "snapshots/<int:snapshot_id>/image/",
        WorkerSnapshotImageView.as_view(),
        name="worker-snapshot-image",
    ),
    # Dashboard-facing staff-authenticated endpoints for web/ (never uses worker bearer token)
    path("dashboard/overview/", DashboardWorkerOverviewView.as_view(), name="worker-dashboard-overview"),
    path("dashboard/policy/", DashboardFleetPolicyView.as_view(), name="worker-dashboard-policy"),
    path("dashboard/providers/", DashboardProviderPoliciesView.as_view(), name="worker-dashboard-providers"),
    path("dashboard/providers/parse-proxy/", DashboardParseProxyView.as_view(), name="worker-dashboard-parse-proxy"),
    path(
        "dashboard/providers/<str:provider>/login-session/",
        DashboardProviderLoginSessionView.as_view(),
        name="worker-dashboard-login-session",
    ),
    path(
        "dashboard/providers/<str:provider>/login-session/close/",
        DashboardProviderLoginSessionCloseView.as_view(),
        name="worker-dashboard-login-session-close",
    ),
    path("dashboard/commands/", DashboardWorkerCommandView.as_view(), name="worker-dashboard-commands"),
    path("dashboard/feeds/", DashboardWorkerFeedsView.as_view(), name="worker-dashboard-feeds"),
    path("dashboard/feeds/export/", DashboardWorkerFeedsExportView.as_view(), name="worker-dashboard-feeds-export"),
    path(
        "dashboard/snapshots/<int:snapshot_id>/image/",
        WorkerSnapshotImageView.as_view(),
        name="worker-dashboard-snapshot-image",
    ),
    path(
        "dashboard/realtime-token/",
        DashboardRealtimeTokenView.as_view(),
        name="worker-dashboard-realtime-token",
    ),
]
