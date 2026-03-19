package com.matchlayer.sdk

enum class Outcome {
    WIN, LOSS, DRAW
}

data class MatchResult(
    val matchId: String,
    val outcome: Outcome,
    val stakeAmount: Double,
    val payout: Double,
    val winnerId: String?
) {
    val isWin: Boolean get() = outcome == Outcome.WIN
    val isLoss: Boolean get() = outcome == Outcome.LOSS
    val isDraw: Boolean get() = outcome == Outcome.DRAW
}
