from django.urls import path

from worker_fleet.views import (
    WorkerCommandAckView,
    WorkerConfigView,
    WorkerHeartbeatView,
    WorkerOutboxBatchView,
    WorkerSnapshotImageView,
    WorkerSnapshotUploadView,
)

urlpatterns = [
    path("config/", WorkerConfigView.as_view(), name="worker-config"),
    path("heartbeat/", WorkerHeartbeatView.as_view(), name="worker-heartbeat"),
    path("outbox/batch/", WorkerOutboxBatchView.as_view(), name="worker-outbox-batch"),
    path("commands/ack/", WorkerCommandAckView.as_view(), name="worker-commands-ack"),
    path("snapshots/", WorkerSnapshotUploadView.as_view(), name="worker-snapshots-upload"),
    path(
        "snapshots/<int:snapshot_id>/image/",
        WorkerSnapshotImageView.as_view(),
        name="worker-snapshot-image",
    ),
]
