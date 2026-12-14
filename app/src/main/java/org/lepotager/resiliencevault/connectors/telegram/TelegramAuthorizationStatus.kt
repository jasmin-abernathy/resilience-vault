package org.lepotager.resiliencevault.connectors.telegram

/** Public, content-free interpretation of the TDLib authorization state discriminator.
 * Unknown future states are unsupported instead of implicitly opening history access.
 * This model never contains a phone number, code, password, QR link or API hash.
 */
internal enum class TelegramAuthorizationStatus {
    WAIT_PARAMETERS, WAIT_PHONE, WAIT_EMAIL, WAIT_EMAIL_CODE, WAIT_CODE,
    WAIT_OTHER_DEVICE, WAIT_REGISTRATION, WAIT_PASSWORD, READY, LOGGING_OUT, CLOSING, CLOSED, UNSUPPORTED;

    val historyAllowed get() = this == READY

    companion object {
        fun fromTdlibType(type: String?) = when (type) {
            "authorizationStateWaitTdlibParameters" -> WAIT_PARAMETERS
            "authorizationStateWaitPhoneNumber" -> WAIT_PHONE
            "authorizationStateWaitEmailAddress" -> WAIT_EMAIL
            "authorizationStateWaitEmailCode" -> WAIT_EMAIL_CODE
            "authorizationStateWaitCode" -> WAIT_CODE
            "authorizationStateWaitOtherDeviceConfirmation" -> WAIT_OTHER_DEVICE
            "authorizationStateWaitRegistration" -> WAIT_REGISTRATION
            "authorizationStateWaitPassword" -> WAIT_PASSWORD
            "authorizationStateReady" -> READY
            "authorizationStateLoggingOut" -> LOGGING_OUT
            "authorizationStateClosing" -> CLOSING
            "authorizationStateClosed" -> CLOSED
            else -> UNSUPPORTED
        }
    }
}
