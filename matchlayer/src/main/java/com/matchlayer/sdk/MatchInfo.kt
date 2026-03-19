package com.matchlayer.sdk

data class MatchInfo(
    val matchId: String,
    val player1Id: String,
    val player2Id: String,
    val currentPlayerId: String,
    val stakeAmount: Double,
    val isPlayer1: Boolean,
    val startedAt: Long
) {
    val opponentId: String
        get() = if (isPlayer1) player2Id else player1Id
}
