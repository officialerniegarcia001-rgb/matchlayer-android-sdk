package com.matchlayer.sdk

interface MatchLayerCallback<T> {
    fun onSuccess(result: T)
    fun onError(error: MatchLayerException)
}

interface MatchResultListener {
    fun onMatchResult(result: MatchResult)
}

class MatchLayerException(message: String) : Exception(message)
