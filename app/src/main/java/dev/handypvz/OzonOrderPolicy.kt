package dev.handypvz

/** A status observation must not overwrite a pickup code saved for the current Moscow day. */
internal fun preserveFreshOzonCode(hasOrder: Boolean, code: String?, epochDay: Long?, today: Long): Boolean =
    hasOrder && !code.isNullOrEmpty() && epochDay == today
