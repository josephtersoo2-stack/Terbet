package com.terbet.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class StrategyType(val label: String, val shortDescription: String) {
    MARTINGALE("Triggered Martingale", "Waits for N rounds below threshold, then escalates stake by M on loss."),
    RECOVERY_LADDER("Recovery Ladder", "Custom step-by-step stake and target odds ladder for drawdown recovery."),
    PAROLI("Paroli", "Positive progression doubling stake after wins up to a capped streak."),
    D_ALEMBERT("D'Alembert", "Gentle linear progression increasing stake by 1 unit on loss, -1 on win."),
    FIBONACCI("Fibonacci", "Follows Fibonacci sequence stakes on loss and steps back two on win."),
    DUAL_HEDGE("Dual-Panel Hedge", "Covers stake on Panel 1 at low odds while letting Panel 2 ride higher."),
    FLAT("Flat Sniping", "Constant base stake triggered strictly by cold-streak entry conditions."),
    VOLATILITY_PAUSE("Volatility Pause", "Auto-pauses entries whenever rolling average crash drops below floor.")
}

@Serializable
enum class TargetTimeframe(val label: String) {
    DAILY("Daily"),
    WEEKLY("Weekly"),
    MONTHLY("Monthly")
}

@Serializable
enum class TargetStatus {
    ACTIVE,
    COMPLETED,
    FAILED,
    ARCHIVED
}

@Serializable
enum class SplitStatus(val label: String) {
    WAITING("Waiting"),
    RUNNING("Running"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed")
}

@Serializable
enum class PanelAssignment(val label: String) {
    PANEL_1("Panel 1"),
    PANEL_2("Panel 2"),
    DUAL("Dual")
}

@Serializable
enum class ExecutionMode(val label: String) {
    PAPER("PAPER"),
    REAL("REAL")
}

@Serializable
enum class BetResult {
    WIN,
    LOSS,
    REFUNDED
}

@Serializable
enum class InFlightBetStatus {
    PENDING,
    CONFIRMED_WIN,
    CONFIRMED_LOSS,
    UNVERIFIED,
    CANCELLED
}

@Serializable
enum class ThemeMode(val label: String) {
    DARK("Obsidian Dark"),
    LIGHT("Daylight Light"),
    SYSTEM("System Default")
}

@Serializable
enum class OrchestratorMode(val label: String) {
    RULE_BASED("Rule-Based"),
    LLM_AGENT("LLM AI Agent")
}
