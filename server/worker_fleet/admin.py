"""django-unfold admin registration and actions for TerBet VPS Worker Fleet."""

from __future__ import annotations

import csv
from datetime import timedelta

from django.contrib import admin, messages
from django.http import HttpResponse
from django.urls import reverse
from django.utils import timezone
from django.utils.html import format_html
from unfold.admin import ModelAdmin

from terbet_risk_core import build_schedule, max_ladder_exposure
from worker_fleet.models import (
    ProviderRoundHistory,
    WorkerAccountState,
    WorkerCommand,
    WorkerEventSync,
    WorkerFleetPolicy,
    WorkerInstance,
    WorkerLoginSession,
    WorkerPolicyAuditLog,
    WorkerProviderPolicy,
    WorkerSnapshot,
    publish_fleet_event,
)


@admin.register(WorkerFleetPolicy)
class WorkerFleetPolicyAdmin(ModelAdmin):
    list_display = (
        "name",
        "is_active",
        "config_version",
        "base_stake",
        "progression_multiplier",
        "max_steps",
        "fleet_daily_profit_target",
        "fleet_daily_stop_loss",
        "updated_at",
    )
    list_filter = ("is_active",)
    readonly_fields = (
        "config_version",
        "updated_by",
        "updated_at",
        "live_schedule_preview",
        "max_ladder_exposure_preview",
    )
    fieldsets = (
        (
            "Policy Status",
            {
                "fields": (
                    "name",
                    "is_active",
                    "config_version",
                    "updated_by",
                    "updated_at",
                    "live_schedule_preview",
                    "max_ladder_exposure_preview",
                )
            },
        ),
        (
            "Progression & Stakes",
            {
                "fields": (
                    "base_stake",
                    "progression_multiplier",
                    "max_steps",
                    "timezone_name",
                )
            },
        ),
        (
            "Hard Risk Ceilings",
            {
                "fields": (
                    "max_base_stake",
                    "max_steps_ceiling",
                    "max_single_bet_cap",
                    "max_account_daily_stop_loss",
                    "max_fleet_daily_stop_loss",
                    "max_concurrent_ladders_ceiling",
                    "max_deep_ladders_ceiling",
                )
            },
        ),
        (
            "Targets & Concurrency",
            {
                "fields": (
                    "per_provider_profit_lock",
                    "fleet_daily_profit_target",
                    "account_daily_stop_loss",
                    "fleet_daily_stop_loss",
                    "max_concurrent_ladders",
                    "max_deep_ladders_step4_plus",
                    "deep_ladder_start_step",
                )
            },
        ),
        (
            "Entry & Cold-Wave Rules",
            {
                "fields": (
                    "trigger_threshold_multiplier",
                    "auto_cashout_multiplier",
                    "trigger_consecutive_rounds",
                    "snapshot_auto_step_threshold",
                    "cold_wave_enabled",
                    "cold_wave_trigger_step",
                    "cold_wave_observation_window",
                    "cold_wave_threshold",
                    "cold_wave_min_cold_count",
                    "cold_wave_pause_sec",
                    "cold_wave_discard_triggers",
                    "cold_wave_require_manual_resume",
                )
            },
        ),
        (
            "Watchdog & Telemetry Timers",
            {
                "fields": (
                    "heartbeat_interval_sec",
                    "worker_offline_threshold_sec",
                    "ws_stale_threshold_sec",
                    "connection_overlay_threshold_sec",
                    "max_tab_reload_attempts",
                    "reload_cooldown_sec",
                )
            },
        ),
    )

    def save_model(self, request, obj: WorkerFleetPolicy, form, change) -> None:
        obj.updated_by = getattr(request.user, "username", "admin") or "admin"
        obj.save(changed_by=obj.updated_by)

    @admin.display(description="Live Resolved Schedule (NGN)")
    def live_schedule_preview(self, obj: WorkerFleetPolicy) -> str:
        try:
            eff = obj.resolve_effective()
            steps = build_schedule(eff, enforce_single_bet_cap=True)
            return " → ".join(f"Step {i}: ₦{s}" for i, s in enumerate(steps, start=1))
        except Exception as exc:
            return f"Invalid config: {exc}"

    @admin.display(description="Max Single-Ladder Exposure (NGN)")
    def max_ladder_exposure_preview(self, obj: WorkerFleetPolicy) -> str:
        try:
            eff = obj.resolve_effective()
            return f"₦{max_ladder_exposure(eff, enforce_single_bet_cap=True)}"
        except Exception as exc:
            return f"Invalid config: {exc}"


@admin.register(WorkerPolicyAuditLog)
class WorkerPolicyAuditLogAdmin(ModelAdmin):
    list_display = ("policy", "config_version", "changed_by", "created_at")
    list_filter = ("changed_by",)
    readonly_fields = ("policy", "config_version", "diff_json", "changed_by", "created_at")


@admin.register(WorkerProviderPolicy)
class WorkerProviderPolicyAdmin(ModelAdmin):
    list_display = (
        "provider",
        "enabled",
        "mode",
        "game_1",
        "game_2",
        "proxy_enabled",
        "proxy_server",
        "has_proxy_password",
        "override_base_stake",
        "override_max_steps",
        "updated_at",
    )
    list_filter = ("enabled", "mode", "provider", "proxy_enabled")
    exclude = ("proxy_password_encrypted",)
    readonly_fields = ("proxy_configured", "has_proxy_password", "proxy_updated_at", "updated_at")


@admin.register(WorkerInstance)
class WorkerInstanceAdmin(ModelAdmin):
    list_display = (
        "worker_id",
        "status",
        "git_commit",
        "config_version",
        "cpu_pct",
        "ram_used_mb",
        "disk_used_pct",
        "is_emergency_stopped",
        "last_heartbeat_at",
    )
    list_filter = ("status", "is_emergency_stopped")
    search_fields = ("worker_id", "hostname", "git_commit")
    readonly_fields = ("last_heartbeat_at", "last_alert_sent_at", "last_alert_key", "updated_at")
    actions = [
        "action_ping_worker",
        "action_capture_all_snapshots",
        "action_force_fleet_pause",
        "action_emergency_stop",
    ]

    def _issue_command(self, request, queryset, command_type: str, payload: dict | None = None, ttl_sec: int = 120) -> int:
        issued_by = getattr(request.user, "username", "admin") or "admin"
        now = timezone.now()
        count = 0
        for worker in queryset:
            cmd = WorkerCommand.objects.create(
                worker=worker,
                command_type=command_type,
                payload_json=payload or {},
                status="PENDING",
                issued_by=issued_by,
                issued_at=now,
                expires_at=now + timedelta(seconds=ttl_sec),
            )
            publish_fleet_event(
                "WORKER_COMMAND",
                {
                    "command_id": str(cmd.command_id),
                    "worker_id": worker.worker_id,
                    "command_type": command_type,
                    "payload": cmd.payload_json,
                    "issued_at": now.isoformat(),
                    "expires_at": cmd.expires_at.isoformat() if cmd.expires_at else None,
                },
            )
            count += 1
        return count

    @admin.action(description="Ping Worker")
    def action_ping_worker(self, request, queryset):
        count = self._issue_command(request, queryset, "PING_WORKER")
        self.message_user(request, f"Queued PING_WORKER for {count} worker(s).", level=messages.SUCCESS)

    @admin.action(description="Capture All Snapshots")
    def action_capture_all_snapshots(self, request, queryset):
        count = self._issue_command(request, queryset, "CAPTURE_SNAPSHOT", {"all_tabs": True})
        self.message_user(request, f"Queued CAPTURE_SNAPSHOT for {count} worker(s).", level=messages.SUCCESS)

    @admin.action(description="Force Fleet Pause")
    def action_force_fleet_pause(self, request, queryset):
        count = self._issue_command(request, queryset, "FORCE_FLEET_PAUSE")
        self.message_user(request, f"Queued FORCE_FLEET_PAUSE for {count} worker(s).", level=messages.WARNING)

    @admin.action(description="Emergency Stop")
    def action_emergency_stop(self, request, queryset):
        queryset.update(is_emergency_stopped=True)
        count = self._issue_command(request, queryset, "EMERGENCY_STOP", {"reason": "admin_action"})
        self.message_user(request, f"EMERGENCY_STOP issued to {count} worker(s).", level=messages.ERROR)


@admin.register(WorkerAccountState)
class WorkerAccountStateAdmin(ModelAdmin):
    list_display = (
        "worker",
        "provider",
        "mode",
        "state",
        "auth_ok",
        "balance_ngn",
        "daily_pnl_ngn",
        "active_step",
        "tab1_ws_age_sec",
        "tab2_ws_age_sec",
        "updated_at",
    )
    list_filter = ("provider", "mode", "state", "auth_ok")


@admin.register(WorkerCommand)
class WorkerCommandAdmin(ModelAdmin):
    list_display = (
        "command_id",
        "worker",
        "command_type",
        "status",
        "issued_by",
        "round_trip_ms",
        "issued_at",
        "acked_at",
    )
    list_filter = ("command_type", "status")
    readonly_fields = ("command_id", "issued_at", "acked_at", "round_trip_ms")


@admin.register(WorkerSnapshot)
class WorkerSnapshotAdmin(ModelAdmin):
    list_display = ("id", "worker", "provider", "game", "trigger_reason", "captured_at", "thumbnail_preview")
    list_filter = ("provider", "trigger_reason")
    readonly_fields = ("thumbnail_preview", "captured_at")

    @admin.display(description="Preview")
    def thumbnail_preview(self, obj: WorkerSnapshot):
        if not obj.pk or not obj.image:
            return "—"
        url = reverse("worker-snapshot-image", kwargs={"snapshot_id": obj.pk})
        return format_html(
            '<a href="{0}" target="_blank"><img src="{0}" style="max-height:120px;border-radius:6px;" /></a>',
            url,
        )


@admin.register(ProviderRoundHistory)
class ProviderRoundHistoryAdmin(ModelAdmin):
    list_display = ("provider", "game", "round_id", "crash_multiplier", "data_source", "validity_status", "created_at")
    list_filter = ("provider", "game", "validity_status", "data_source")
    search_fields = ("round_id", "provider", "game")
    actions = ["export_as_csv"]

    @admin.action(description="Export Selected Rounds to CSV")
    def export_as_csv(self, request, queryset):
        response = HttpResponse(content_type="text/csv")
        response["Content-Disposition"] = 'attachment; filename="provider_round_history.csv"'
        writer = csv.writer(response)
        writer.writerow(
            ["provider", "game", "round_id", "crash_multiplier", "source_ts", "receive_ts", "data_source", "validity_status", "created_at"]
        )
        for row in queryset.iterator():
            writer.writerow(
                [
                    row.provider,
                    row.game,
                    row.round_id,
                    row.crash_multiplier,
                    row.source_ts,
                    row.receive_ts,
                    row.data_source,
                    row.validity_status,
                    row.created_at.isoformat(),
                ]
            )
        return response


@admin.register(WorkerEventSync)
class WorkerEventSyncAdmin(ModelAdmin):
    list_display = ("event_id", "worker", "event_type", "processed_at")
    list_filter = ("event_type",)
    search_fields = ("event_id", "worker__worker_id")
    readonly_fields = ("event_id", "worker", "event_type", "payload_json", "processed_at")


@admin.register(WorkerLoginSession)
class WorkerLoginSessionAdmin(ModelAdmin):
    list_display = (
        "session_id",
        "provider",
        "status",
        "requested_by",
        "auth_verified",
        "claimed_at",
        "expires_at",
        "created_at",
    )
    list_filter = ("provider", "status", "auth_verified")
    exclude = ("token_encrypted", "token_hash")
    readonly_fields = (
        "session_id",
        "provider",
        "requested_by",
        "status",
        "claimed_at",
        "expires_at",
        "connect_deadline",
        "auth_verified",
        "status_note",
        "created_at",
        "closed_at",
    )

