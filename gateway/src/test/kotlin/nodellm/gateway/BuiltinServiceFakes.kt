package nodellm.gateway

import com.google.gson.JsonObject

/** Fake Android sources for the service bridge checks: each counts its reads, and [denied] makes it refuse like a missing permission. */
internal class FakeCalendar(var events: List<CalendarEvent> = emptyList(), var denied: Boolean = false) : CalendarSource {
    val windows = mutableListOf<Triple<Long, Long, Int>>()
    override fun upcoming(fromMillis: Long, toMillis: Long, maximum: Int): List<CalendarEvent> {
        windows += Triple(fromMillis, toMillis, maximum)
        if (denied) throw ServicePermissionDenied()
        return events
    }
}

internal class FakeContacts(var contacts: List<Contact> = emptyList(), var denied: Boolean = false) : ContactsSource {
    var reads = 0
    override fun search(query: String, maximum: Int): List<Contact> {
        reads++
        if (denied) throw ServicePermissionDenied()
        return contacts.take(maximum)
    }
}

internal class FakeLocation(var fix: LocationFix? = null, var denied: Boolean = false) : LocationSource {
    var reads = 0
    override fun lastKnown(): LocationFix? { reads++; if (denied) throw ServicePermissionDenied(); return fix }
}

internal class FakeNetwork(var state: NetworkState = NetworkState(true, "Wi-Fi", false, true), var denied: Boolean = false) : NetworkSource {
    var reads = 0
    override fun read(): NetworkState { reads++; if (denied) throw ServicePermissionDenied(); return state }
}

/** A microphone that returns [audio] (silence is all zeros) and records each request; [denied] and [unavailable] refuse it. */
internal class FakeMicrophone(var audio: ShortArray = ShortArray(1600) { 1000 }, var denied: Boolean = false, var unavailable: Boolean = false) : MicrophoneSource {
    val recordCalls = mutableListOf<Int>()
    val inputs = mutableListOf<MicrophoneInput>()
    override fun record(maxSeconds: Int, input: MicrophoneInput): CapturedAudio {
        recordCalls += maxSeconds
        inputs += input
        if (denied) throw ServicePermissionDenied()
        if (unavailable) throw ServiceUnavailable("The microphone could not be opened.")
        return CapturedAudio(audio, 16_000)
    }
}

/** Sensors with the readings and the declared inventory a check sets; [declared] null means the platform does not report it. */
internal class FakeSensors(var readings: List<SensorReading> = emptyList(), var denied: Boolean = false,
                           var declared: List<SensorDeclaration>? = null) : SensorsSource {
    var reads = 0
    override fun read(): List<SensorReading> { reads++; if (denied) throw ServicePermissionDenied(); return readings }
    override fun declared(): List<SensorDeclaration>? = declared
}

internal class FakeCamera(var photo: CapturedPhoto = CapturedPhoto(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3), 640, 480),
                          var denied: Boolean = false, var unavailable: Boolean = false) : CameraSource {
    val facings = mutableListOf<Facing>()
    override fun capture(facing: Facing): CapturedPhoto {
        facings += facing
        if (denied) throw ServicePermissionDenied()
        if (unavailable) throw ServiceUnavailable("Open NodeLLM on the phone to use the camera.")
        return photo
    }
}

internal class FakeCalendarWrite(var denied: Boolean = false, var unavailable: Boolean = false) : CalendarWriteSource {
    val added = mutableListOf<NewCalendarEvent>()
    override fun add(event: NewCalendarEvent): CreatedCalendarEvent {
        if (denied) throw ServicePermissionDenied()
        if (unavailable) throw ServiceUnavailable("No calendar on this phone accepts new events. Add a calendar account first.")
        added += event
        return CreatedCalendarEvent(event.title, event.startMillis, event.endMillis, event.allDay, "Work")
    }
}

internal class FakeAlarms(var denied: Boolean = false, var unavailable: Boolean = false) : AlarmSource {
    val alarms = mutableListOf<AlarmRequest>()
    val timers = mutableListOf<Pair<Int, String?>>()
    val dismissals = mutableListOf<DismissTarget>()
    private fun gate() {
        if (denied) throw ServicePermissionDenied()
        if (unavailable) throw ServiceUnavailable("Open NodeLLM on the phone to set alarms.")
    }
    override fun setAlarm(request: AlarmRequest) { gate(); alarms += request }
    override fun setTimer(seconds: Int, label: String?) { gate(); timers += seconds to label }
    override fun dismiss(target: DismissTarget) { gate(); dismissals += target }
}

internal class FakeSms(var denied: Boolean = false, var unavailable: Boolean = false) : SmsSource {
    val drafts = mutableListOf<Pair<String, String>>()
    override fun openDraft(number: String, body: String) {
        if (denied) throw ServicePermissionDenied()
        if (unavailable) throw ServiceUnavailable("Open NodeLLM on the phone to write a message.")
        drafts += number to body
    }
}

/** Permissions that can change during a check, as when the owner revokes one in system settings. */
internal class FakePermissions(vararg granted: BuiltinService) : ServicePermissions {
    val granted: MutableSet<BuiltinService> = granted.toMutableSet()
    override fun granted(service: BuiltinService): Boolean = service in granted
}

/** A registry whose four service sources are the fakes above, with [permissions] shared by the registry and the sources' owner. */
internal class FakeServices(val calendar: FakeCalendar = FakeCalendar(), val contacts: FakeContacts = FakeContacts(),
                            val location: FakeLocation = FakeLocation(), val network: FakeNetwork = FakeNetwork(),
                            val permissions: FakePermissions = FakePermissions(), val microphone: FakeMicrophone = FakeMicrophone(),
                            val sensors: FakeSensors = FakeSensors(), val camera: FakeCamera = FakeCamera(),
                            val calendarWrite: FakeCalendarWrite = FakeCalendarWrite(), val alarms: FakeAlarms = FakeAlarms(), val sms: FakeSms = FakeSms()) {
    /** The speech part of microphone_transcribe; a check replaces it with a queued one over a fake engine. */
    var transcription: MicrophoneTranscription = MicrophoneTranscription.UNIMPLEMENTED
    val sources get() = ServiceSources(calendar, contacts, location, network, permissions, microphone, sensors, camera, calendarWrite, alarms, transcription, sms)
    fun tools(clock: () -> Long = { 1_700_000_000_000L }) = BuiltinTools.standard(clock, sources = sources)
}

internal fun argumentsWith(vararg pairs: Pair<String, Any>): JsonObject = JsonObject().apply {
    pairs.forEach { (key, value) -> when (value) { is Number -> addProperty(key, value); else -> addProperty(key, value.toString()) } }
}
