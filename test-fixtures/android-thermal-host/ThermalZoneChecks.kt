package nodellm.android

/**
 * Regression: the Status CPU reading was "not available" because thermal zones were matched by id, never by role.
 * Real kernel zone types (vendor-specific names) must classify by name, and an unreadable CPU must say why.
 */
fun main() {
    val cpuTypes = listOf("cpu-0-0-usr", "cpuss-0", "mtktscpu", "soc_thermal", "big_cluster", "little_core", "cpu-skin-0")
    for (type in cpuTypes) check(ThermalZones.classify(type) == if (type == "cpu-skin-0") ThermalKind.SKIN else ThermalKind.CPU) { "$type is classified as ${ThermalZones.classify(type)}" }
    check(ThermalZones.classify("gpuss-0") == ThermalKind.GPU && ThermalZones.classify("gpu-0-step") == ThermalKind.GPU)
    check(ThermalZones.classify("battery") == ThermalKind.BATTERY && ThermalZones.classify("batt_therm") == ThermalKind.BATTERY)
    check(ThermalZones.classify("skin-therm") == ThermalKind.SKIN && ThermalZones.classify("xo_therm") == ThermalKind.OTHER)
    check(ThermalZones.classify("tsens_tz_sensor3") == ThermalKind.OTHER) { "a generic tsens name is not claimed as CPU" }
    check(ThermalZones.classify("") == ThermalKind.OTHER)

    check(ThermalZones.celsius("45000\n") == 45.0 && ThermalZones.celsius("-5000") == -5.0)
    check(ThermalZones.celsius("abc") == null && ThermalZones.celsius(null) == null)
    check(ThermalZones.celsius("200000") == null && ThermalZones.celsius("-50000") == null) { "out-of-range values are rejected" }

    val mixed = listOf(
        ThermalZoneSample("thermal_zone0", "cpu-0-0-usr", "51000"),
        ThermalZoneSample("thermal_zone1", "gpu-0-step", "47000"),
        ThermalZoneSample("thermal_zone2", null, "39000"),
        ThermalZoneSample("thermal_zone3", "cpu-1-0-usr", null),
    )
    val readings = ThermalZones.readings(mixed)
    check(readings.size == 3) { "zones whose temperature cannot be read are omitted: $readings" }
    check(readings[0]["category"] == "CPU" && readings[0]["name"] == "cpu-0-0-usr" && readings[0]["celsius"] == 51.0)
    check(readings[1]["category"] == "GPU")
    check(readings[2]["name"] == "thermal_zone2" && readings[2]["category"] == "OTHER") { "an unnamed zone keeps its id" }
    check(readings.all { it["source"] == "Linux thermal" && it["available"] == true })

    val cpuReading = ThermalZones.readings(mixed).first { it["category"] == "CPU" }
    check(cpuReading["id"] == "thermal_zone0")

    check(ThermalZones.cpuUnavailable(false, mixed)["reason"] == "Android denies the app access to the thermal zone directory")
    check(ThermalZones.cpuUnavailable(true, emptyList())["reason"] == "The kernel exposes no thermal zones to the app")
    val denied = listOf(ThermalZoneSample("thermal_zone0", null, null), ThermalZoneSample("thermal_zone1", null, null))
    check(ThermalZones.cpuUnavailable(true, denied)["reason"] == "Android denies the app read access to the thermal zone files")
    val gpuOnly = listOf(ThermalZoneSample("thermal_zone1", "gpu-0-step", "47000"))
    val gpuReason = ThermalZones.cpuUnavailable(true, gpuOnly)
    check(gpuReason["reason"] == "No readable thermal zone is recognised as CPU on this device" && gpuReason["available"] == false)
    check(gpuReason["category"] == "CPU" && gpuReason["celsius"] == null)
    println("Thermal zone checks passed: vendor zone names classify by role and unavailable CPU readings name the reason")
}
