package nodellm.gateway

/**
 * The Android services the owner can bridge into the built-in tools, read-only. Each one is OFF until the owner switches it on,
 * and its tool is not offered to the model while it is off. [wireName] is the key in builtin.json and in the admin API.
 */
enum class BuiltinService(val wireName: String, val label: String, val description: String, val offText: String) {
    CALENDAR("calendar", "Calendar", "Reads event titles, times and locations from the calendars on this phone.",
        "Calendar access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    CONTACTS("contacts", "Contacts", "Looks up contact names with their phone numbers and email addresses.",
        "Contacts access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    LOCATION("location", "Location", "Reads the last known position, rounded to about 1 km. It never tracks the phone.",
        "Location access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    NETWORK("network", "Network status", "Reports whether the phone is on Wi-Fi or mobile data. It sends no network requests.",
        "Network status access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    MICROPHONE("microphone", "Microphone", "Transcribes speech on the phone and measures sound level. It records only while a tool call runs.",
        "Microphone access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    SENSORS("sensors", "Sensors", "Reads the phone's light, pressure, proximity, motion, temperature and humidity sensors, when present.",
        "Sensor access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    CAMERA("camera", "Camera", "Takes one photo with the phone camera per approved call, only while NodeLLM is open on the phone.",
        "Camera access is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    CALENDAR_WRITE("calendar_write", "Calendar events", "Adds events to a writable calendar on the phone, one per approved call. Turning it on also asks for calendar read access.",
        "Calendar event writing is off. The owner can turn it on in Administration > MCP > Built-in tools."),
    ALARMS("alarms", "Alarms and timers", "Sends alarm, timer and dismiss requests to the phone's Clock app, one per approved call, only while NodeLLM is open.",
        "Alarms and timers are off. The owner can turn them on in Administration > MCP > Built-in tools."),
    SMS("sms", "Text message drafts", "Opens the Messages app with a message ready to send, one per approved call, only while NodeLLM is open. The person presses Send; nothing is sent silently.",
        "Text message drafts are off. The owner can turn them on in Administration > MCP > Built-in tools.");

    companion object {
        fun named(wireName: String): BuiltinService? = entries.find { it.wireName == wireName }
    }
}

/** Raised by a service source when Android does not grant the service's permission at read time. The model is told, not crashed. */
class ServicePermissionDenied : RuntimeException("Android permission not granted.")

/** Answer of a platform source that is not written yet; the Android phase replaces the placeholder sources. */
internal const val NOT_IMPLEMENTED_ON_PLATFORM = "Not implemented on this platform yet"

/** Raised by a service source when this device cannot provide the service at all (no recognizer, no sensor). The model is told, not crashed. */
class ServiceUnavailable(message: String) : RuntimeException(message)

/** Whether Android grants a service's runtime permission now. Read on every page load and before every read. */
interface ServicePermissions {
    fun granted(service: BuiltinService): Boolean

    companion object {
        val NONE: ServicePermissions = object : ServicePermissions { override fun granted(service: BuiltinService) = false }
    }
}

/**
 * The Android side of every service bridge. Each source throws [ServicePermissionDenied] when its permission is missing.
 * Hosts without a phone use [NONE]: every read is denied, so no data can leave.
 */
data class ServiceSources(val calendar: CalendarSource, val contacts: ContactsSource, val location: LocationSource,
                          val network: NetworkSource, val permissions: ServicePermissions,
                          val microphone: MicrophoneSource = MicrophoneSource.UNIMPLEMENTED,
                          val sensors: SensorsSource = SensorsSource.UNIMPLEMENTED,
                          val camera: CameraSource = CameraSource.UNIMPLEMENTED,
                          val calendarWrite: CalendarWriteSource = CalendarWriteSource.UNIMPLEMENTED,
                          val alarms: AlarmSource = AlarmSource.UNIMPLEMENTED,
                          val transcription: MicrophoneTranscription = MicrophoneTranscription.UNIMPLEMENTED,
                          val sms: SmsSource = SmsSource.UNIMPLEMENTED) {
    companion object {
        val NONE = ServiceSources(
            calendar = object : CalendarSource { override fun upcoming(fromMillis: Long, toMillis: Long, maximum: Int): List<CalendarEvent> = throw ServicePermissionDenied() },
            contacts = object : ContactsSource { override fun search(query: String, maximum: Int): List<Contact> = throw ServicePermissionDenied() },
            location = object : LocationSource { override fun lastKnown(): LocationFix? = throw ServicePermissionDenied() },
            network = object : NetworkSource { override fun read(): NetworkState = throw ServicePermissionDenied() },
            permissions = ServicePermissions.NONE,
            microphone = object : MicrophoneSource {
                override fun record(maxSeconds: Int, input: MicrophoneInput): CapturedAudio = throw ServicePermissionDenied()
            },
            sensors = object : SensorsSource { override fun read(): List<SensorReading> = throw ServicePermissionDenied() },
            camera = object : CameraSource { override fun capture(facing: Facing): CapturedPhoto = throw ServicePermissionDenied() },
            calendarWrite = object : CalendarWriteSource { override fun add(event: NewCalendarEvent): CreatedCalendarEvent = throw ServicePermissionDenied() },
            alarms = object : AlarmSource {
                override fun setAlarm(request: AlarmRequest) = throw ServicePermissionDenied()
                override fun setTimer(seconds: Int, label: String?) = throw ServicePermissionDenied()
                override fun dismiss(target: DismissTarget) = throw ServicePermissionDenied()
            },
            transcription = MicrophoneTranscription.DENIED,
            sms = object : SmsSource { override fun openDraft(number: String, body: String) = throw ServicePermissionDenied() })
    }
}
