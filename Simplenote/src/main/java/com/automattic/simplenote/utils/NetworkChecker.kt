package com.automattic.simplenote.utils

fun interface NetworkChecker {
    fun isNetworkAvailable(): Boolean
}
