package com.matchlayer.sdk

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.functions.FirebaseFunctions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await

object MatchLayer {

    private const val MATCHES_COLLECTION = "matches"
    private const val PROCESS_RESULT_FUNCTION = "processExternalGameResult"

    private var apiKey: String? = null
    private var apiSecret: String? = null

    private val auth: FirebaseAuth by lazy { FirebaseAuth.getInstance() }
    private val firestore: FirebaseFirestore by lazy { FirebaseFirestore.getInstance() }
    private val functions: FirebaseFunctions by lazy { FirebaseFunctions.getInstance() }

    private val sdkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var currentMatchId: String? = null
    private var matchListener: ListenerRegistration? = null
    private var matchResultListener: MatchResultListener? = null

    val currentUserId: String?
        get() = auth.currentUser?.uid

    // -----------------------------------------------------------------------
    // Initialisation
    // -----------------------------------------------------------------------

    @JvmStatic
    fun init(apiKey: String, apiSecret: String) {
        this.apiKey = apiKey
        this.apiSecret = apiSecret
    }

    // -----------------------------------------------------------------------
    // Authentication
    // -----------------------------------------------------------------------

    @JvmStatic
    fun signInAnonymously(callback: MatchLayerCallback<String>) {
        sdkScope.launch {
            try {
                val result = auth.signInAnonymously().await()
                val uid = result.user?.uid
                    ?: throw MatchLayerException("Anonymous sign-in succeeded but UID is null")
                withContext(Dispatchers.Main) { callback.onSuccess(uid) }
            } catch (e: MatchLayerException) {
                withContext(Dispatchers.Main) { callback.onError(e) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    callback.onError(MatchLayerException("Sign-in failed: ${e.message}"))
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Match finding
    // -----------------------------------------------------------------------

    @JvmStatic
    @JvmOverloads
    fun findMatch(
        stakeAmount: Double,
        timeoutMs: Long = 30_000L,
        callback: MatchLayerCallback<MatchInfo>
    ) {
        val uid = currentUserId
            ?: return callback.onError(MatchLayerException("User not signed in. Call signInAnonymously() first."))

        if (apiKey == null) {
            return callback.onError(MatchLayerException("SDK not initialised. Call MatchLayer.init() first."))
        }

        sdkScope.launch {
            try {
                cancelSearchInternal()
                val matchInfo = findOrCreateMatch(uid, stakeAmount, timeoutMs)
                withContext(Dispatchers.Main) { callback.onSuccess(matchInfo) }
            } catch (e: MatchLayerException) {
                withContext(Dispatchers.Main) { callback.onError(e) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    callback.onError(MatchLayerException("Failed to find match: ${e.message}"))
                }
            }
        }
    }

    private suspend fun findOrCreateMatch(uid: String, stakeAmount: Double, timeoutMs: Long): MatchInfo {
        val snapshot = firestore.collection(MATCHES_COLLECTION)
            .whereEqualTo("gameType", "external")
            .whereEqualTo("status", "searching")
            .whereEqualTo("stakeAmount", stakeAmount)
            .whereEqualTo("gamePartnerId", apiKey)
            .limit(5)
            .get()
            .await()

        // Find a match not created by us
        val available = snapshot.documents.firstOrNull { it.getString("player1Id") != uid }

        return if (available != null) {
            val player1Id = available.getString("player1Id") ?: throw MatchLayerException("Missing player1Id")
            joinExistingMatch(available.id, uid, player1Id, stakeAmount)
        } else {
            createNewMatch(uid, stakeAmount, timeoutMs)
        }
    }

    private suspend fun joinExistingMatch(
        matchId: String,
        uid: String,
        player1Id: String,
        stakeAmount: Double
    ): MatchInfo {
        firestore.collection(MATCHES_COLLECTION).document(matchId).update(
            mapOf(
                "player2Id" to uid,
                "status" to "matched",
                "matchedAt" to System.currentTimeMillis()
            )
        ).await()

        currentMatchId = matchId
        startResultListener(matchId)

        return MatchInfo(
            matchId = matchId,
            player1Id = player1Id,
            player2Id = uid,
            currentPlayerId = uid,
            stakeAmount = stakeAmount,
            isPlayer1 = false,
            startedAt = System.currentTimeMillis()
        )
    }

    private suspend fun createNewMatch(uid: String, stakeAmount: Double, timeoutMs: Long): MatchInfo {
        val matchData = hashMapOf(
            "player1Id" to uid,
            "player2Id" to null,
            "gameType" to "external",
            "status" to "searching",
            "stakeAmount" to stakeAmount,
            "stakeMin" to stakeAmount,
            "stakeMax" to stakeAmount,
            "isPractice" to false,
            "gamePartnerId" to (apiKey ?: ""),
            "createdAt" to com.google.firebase.Timestamp.now()
        )

        val docRef = firestore.collection(MATCHES_COLLECTION).add(matchData).await()
        val matchId = docRef.id
        currentMatchId = matchId

        return waitForOpponent(matchId, uid, stakeAmount, timeoutMs)
    }

    private suspend fun waitForOpponent(
        matchId: String,
        uid: String,
        stakeAmount: Double,
        timeoutMs: Long
    ): MatchInfo = withTimeout(timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            var registration: ListenerRegistration? = null

            registration = firestore.collection(MATCHES_COLLECTION)
                .document(matchId)
                .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, error ->
                    if (error != null) {
                        if (continuation.isActive) {
                            continuation.cancel(MatchLayerException("Firestore error: ${error.message}"))
                        }
                        return@addSnapshotListener
                    }

                    if (snapshot == null || !snapshot.exists()) return@addSnapshotListener

                    val status = snapshot.getString("status") ?: return@addSnapshotListener
                    val player2Id = snapshot.getString("player2Id") ?: return@addSnapshotListener

                    if (status == "matched" && player2Id.isNotEmpty()) {
                        registration?.remove()
                        val matchInfo = MatchInfo(
                            matchId = matchId,
                            player1Id = uid,
                            player2Id = player2Id,
                            currentPlayerId = uid,
                            stakeAmount = stakeAmount,
                            isPlayer1 = true,
                            startedAt = System.currentTimeMillis()
                        )
                        if (continuation.isActive) continuation.resume(matchInfo) {}
                    }
                }

            continuation.invokeOnCancellation {
                registration?.remove()
                sdkScope.launch {
                    runCatching {
                        firestore.collection(MATCHES_COLLECTION).document(matchId)
                            .update("status", "cancelled").await()
                    }
                }
            }

            startResultListener(matchId)
        }
    }

    // -----------------------------------------------------------------------
    // Result reporting
    // -----------------------------------------------------------------------

    @JvmStatic
    fun reportWin(callback: MatchLayerCallback<Unit>) = reportResult(true, isDraw = false, callback)

    @JvmStatic
    fun reportLoss(callback: MatchLayerCallback<Unit>) = reportResult(false, isDraw = false, callback)

    @JvmStatic
    fun reportDraw(callback: MatchLayerCallback<Unit>) = reportResult(false, isDraw = true, callback)

    private fun reportResult(isWin: Boolean, isDraw: Boolean, callback: MatchLayerCallback<Unit>) {
        val matchId = currentMatchId
            ?: return callback.onError(MatchLayerException("No active match."))
        val uid = currentUserId
            ?: return callback.onError(MatchLayerException("User not signed in."))

        sdkScope.launch {
            try {
                val winnerId: String? = when {
                    isDraw -> null
                    isWin -> uid
                    else -> null  // server resolves opponent id
                }

                val data = hashMapOf(
                    "matchId" to matchId,
                    "winnerId" to winnerId,
                    "isDraw" to isDraw
                )

                functions.getHttpsCallable(PROCESS_RESULT_FUNCTION).call(data).await()
                withContext(Dispatchers.Main) { callback.onSuccess(Unit) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    callback.onError(MatchLayerException("Failed to report result: ${e.message}"))
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Result listener
    // -----------------------------------------------------------------------

    @JvmStatic
    fun onMatchResult(listener: MatchResultListener) {
        matchResultListener = listener
    }

    private fun startResultListener(matchId: String) {
        matchListener?.remove()
        matchListener = firestore.collection(MATCHES_COLLECTION)
            .document(matchId)
            .addSnapshotListener(MetadataChanges.EXCLUDE) { snapshot, _ ->
                if (snapshot == null || !snapshot.exists()) return@addSnapshotListener

                val status = snapshot.getString("status") ?: return@addSnapshotListener
                val payoutProcessed = snapshot.getBoolean("payoutProcessed") ?: false

                if (status == "completed" && payoutProcessed) {
                    val uid = currentUserId ?: return@addSnapshotListener
                    val winnerId = snapshot.getString("winnerId")
                    val stakeAmount = snapshot.getDouble("stakeAmount") ?: 0.0
                    val winnerPayout = snapshot.getDouble("winnerPayout") ?: 0.0

                    val outcome = when {
                        winnerId == null || snapshot.getString("result") == "draw" -> Outcome.DRAW
                        winnerId == uid -> Outcome.WIN
                        else -> Outcome.LOSS
                    }

                    val result = MatchResult(
                        matchId = matchId,
                        outcome = outcome,
                        stakeAmount = stakeAmount,
                        payout = if (outcome == Outcome.WIN) winnerPayout else 0.0,
                        winnerId = winnerId
                    )

                    sdkScope.launch(Dispatchers.Main) {
                        matchResultListener?.onMatchResult(result)
                    }

                    matchListener?.remove()
                    matchListener = null
                    currentMatchId = null
                }
            }
    }

    // -----------------------------------------------------------------------
    // Cancellation
    // -----------------------------------------------------------------------

    @JvmStatic
    fun cancelSearch() {
        sdkScope.launch { cancelSearchInternal() }
    }

    private suspend fun cancelSearchInternal() {
        matchListener?.remove()
        matchListener = null

        val matchId = currentMatchId ?: return
        currentMatchId = null

        runCatching {
            val snapshot = firestore.collection(MATCHES_COLLECTION).document(matchId).get().await()
            if (snapshot.exists() && snapshot.getString("status") == "searching") {
                firestore.collection(MATCHES_COLLECTION).document(matchId)
                    .update("status", "cancelled").await()
            }
        }
    }
}
