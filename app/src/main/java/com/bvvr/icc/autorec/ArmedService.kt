package com.bvvr.icc.autorec

/** What [AutoRecord] can ask of a running, armed recording service (called in-process on the main thread). */
interface ArmedService {
    /** Starts an automatic recording inside the armed service. False if it could not (a notification explains why). */
    fun startAuto(trigger: AutoTrigger): Boolean

    /** Settings changed: refresh the "next at" text. */
    fun refreshArmed()

    /** Nothing left to arm for: leave the foreground (after the current recording, if any). */
    fun disarm()
}
