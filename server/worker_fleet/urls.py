from django.urls import path

from worker_fleet.views import (
    DashboardFleetPolicyView,
    DashboardParseProxyView,
    DashboardProviderPoliciesView,
    DashboardRealtimeTokenView,
    DashboardWorkerCommandView,
    DashboardWorkerOverviewView,
    WorkerCommandAckView,
    WorkerConfigView,
    WorkerHealthView,
    WorkerHeartbeatView,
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
    path("dashboard/commands/", DashboardWorkerCommandView.as_view(), name="worker-dashboard-commands"),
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
