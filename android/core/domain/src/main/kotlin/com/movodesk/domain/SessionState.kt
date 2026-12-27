package com.movodesk.domain

/**
 * Pure domain session state enum (platform- and transport-agnostic).
 */
enum class SessionState {
    CONNECTING,
    HELLO_EXCHANGED,
    PAIRING_PENDING,
    AUTH_CHALLENGE,
    AUTHENTICATED,
    CLOSING,
    CLOSED
}
