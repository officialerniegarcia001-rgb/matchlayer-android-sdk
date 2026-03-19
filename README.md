# MatchLayer Android SDK

Native Android (Kotlin) SDK for adding real-money 1v1 competitive matchmaking to any Android game.

Players stake real money, play your game, and the winner gets paid automatically. You earn 5% of every match.

---

## Revenue Split

| Recipient       | Share |
|-----------------|-------|
| Winner          | 85%   |
| Platform fee    | 10%   |
| You (developer) | 5%    |

Example: ₦1,000 stake match → Winner gets ₦1,700, you earn ₦100 per match.

---

## Requirements

- Android minSdk 21+
- Kotlin 1.9+
- Firebase project with Auth, Firestore, and Functions enabled
- `google-services.json` in your `app/` folder
- MatchLayer API credentials from the developer dashboard

---

## Installation

### Step 1 — Add JitPack

In your root `settings.gradle` (or `build.gradle`):

```gradle
repositories {
    google()
    mavenCentral()
    maven { url 'https://jitpack.io' }
}
```

### Step 2 — Add dependency

```gradle
dependencies {
    implementation 'com.github.matchlayer:matchlayer-android-sdk:1.0.0'
}
```

### Step 3 — Apply Google Services plugin

```gradle
plugins {
    id 'com.google.gms.google-services'
}
```

---

## Setup

Initialize once in your `Application.onCreate()`:

```kotlin
class MyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FirebaseApp.initializeApp(this)

        MatchLayer.init(
            apiKey    = "YOUR_API_KEY",
            apiSecret = "YOUR_API_SECRET"
        )
    }
}
```

Sign the user in (if your app doesn't manage its own Firebase Auth):

```kotlin
MatchLayer.signInAnonymously(object : MatchLayerCallback<String> {
    override fun onSuccess(result: String) {
        Log.d("MatchLayer", "Signed in as $result")
    }
    override fun onError(error: MatchLayerException) {
        Log.e("MatchLayer", error.message ?: "Sign-in failed")
    }
})
```

---

## Usage

### 1. Listen for match results (set this up before finding a match)

```kotlin
MatchLayer.onMatchResult(object : MatchResultListener {
    override fun onMatchResult(result: MatchResult) {
        when {
            result.isWin  -> showWinScreen(result.payout)
            result.isLoss -> showLossScreen()
            result.isDraw -> showDrawScreen()
        }
    }
})
```

### 2. Find a match

```kotlin
MatchLayer.findMatch(
    stakeAmount = 500.0,
    timeoutMs   = 60_000L,
    callback    = object : MatchLayerCallback<MatchInfo> {
        override fun onSuccess(result: MatchInfo) {
            // Match found — start your game
            Log.d("MatchLayer", "vs ${result.opponentId}")
            startGame(result)
        }
        override fun onError(error: MatchLayerException) {
            showError(error.message)
        }
    }
)
```

### 3. Report result when game ends

```kotlin
// Call exactly ONE of these:
MatchLayer.reportWin(object : MatchLayerCallback<Unit> {
    override fun onSuccess(result: Unit) { /* result sent */ }
    override fun onError(error: MatchLayerException) { /* handle */ }
})

MatchLayer.reportLoss(object : MatchLayerCallback<Unit> {
    override fun onSuccess(result: Unit) { }
    override fun onError(error: MatchLayerException) { }
})

MatchLayer.reportDraw(object : MatchLayerCallback<Unit> {
    override fun onSuccess(result: Unit) { }
    override fun onError(error: MatchLayerException) { }
})
```

### Cancel search

```kotlin
MatchLayer.cancelSearch()
```

---

## MatchInfo fields

| Field           | Type    | Description                        |
|-----------------|---------|------------------------------------|
| `matchId`       | String  | Unique match ID                    |
| `player1Id`     | String  | UID of player 1                    |
| `player2Id`     | String  | UID of player 2                    |
| `opponentId`    | String  | Convenience — the other player     |
| `isPlayer1`     | Boolean | Whether current user is player 1   |
| `stakeAmount`   | Double  | Amount staked by each player       |
| `startedAt`     | Long    | Unix timestamp (ms) match started  |

---

## Support

Contact the MatchLayer admin for API credentials or support.
