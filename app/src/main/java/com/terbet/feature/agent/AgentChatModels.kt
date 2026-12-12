package com.terbet.feature.agent

import com.terbet.core.network.AutonomousStepDto
import com.terbet.core.network.MidGameActionDto
import com.terbet.core.network.TargetPlanProposalDto

enum class ProposalDecisionStatus {
    PENDING,
    APPROVED,
    REJECTED
}

sealed interface AgentFeedItem {
    val id: String
    val timestampMs: Long

    data class UserMessage(
        override val id: String,
        val text: String,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : AgentFeedItem

    data class AgentMessage(
        override val id: String,
        val text: String,
        val modelUsed: String = "",
        val actionBadge: String? = null,
        val isError: Boolean = false,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : AgentFeedItem

    data class TargetPlanCard(
        override val id: String,
        val proposal: TargetPlanProposalDto,
        val wasAdjustedByRisk: Boolean = false,
        val riskAdjustmentReason: String = "",
        val modelUsed: String = "",
        val status: ProposalDecisionStatus = ProposalDecisionStatus.PENDING,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : AgentFeedItem

    data class CoPilotActionCard(
        override val id: String,
        val action: MidGameActionDto,
        val modelUsed: String = "",
        val gateReason: String = "",
        val status: ProposalDecisionStatus = ProposalDecisionStatus.PENDING,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : AgentFeedItem

    data class AutonomousMissionCard(
        override val id: String,
        val missionId: String,
        val title: String,
        val steps: List<AutonomousStepDto>,
        val modelUsed: String = "",
        val wasAdjustedByRisk: Boolean = false,
        val riskAdjustmentReason: String = "",
        val status: ProposalDecisionStatus = ProposalDecisionStatus.PENDING,
        override val timestampMs: Long = System.currentTimeMillis()
    ) : AgentFeedItem
}
