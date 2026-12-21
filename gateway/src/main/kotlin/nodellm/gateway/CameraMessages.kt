package nodellm.gateway

/** The fixed texts the master and the model read when Android refuses the camera; shared by both failure paths of the phone camera source. */
object CameraMessages {
    /** CAMERA_DISABLED is reported for the system camera privacy switch as well as for a device policy, so both are named. */
    const val DISABLED = "The camera is turned off by the camera privacy switch (Quick settings > Camera access) or a device policy."
    const val IN_USE = "The camera is in use by another app."
}
