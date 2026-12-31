package com.example.carwithin

/** A name suggests a family only. The rider chooses the preset and confirms the full peer. */
internal enum class InstrumentFamily(val label: String) {
    NINEBOT("九号"), TAILING("台铃"), ZEEHO("极核 / 钱江");

    fun includes(model: InstrumentModel) = when (this) {
        NINEBOT -> model.supportsVehicleBle
        TAILING -> model == InstrumentModel.TAILING || model == InstrumentModel.TAILING_SEVEN
        ZEEHO -> model.name.startsWith("ZEEHO") || model == InstrumentModel.QJ_SAISA_450 ||
            model == InstrumentModel.QJ_SAISA_550_ES
    }
}

internal fun instrumentFamily(name: String?): InstrumentFamily? = when {
    DeviceCatalog.ninebotFiveCandidate(name) -> InstrumentFamily.NINEBOT
    DeviceCatalog.tailingCandidate(name) -> InstrumentFamily.TAILING
    DeviceCatalog.zeehoCandidate(name) -> InstrumentFamily.ZEEHO
    else -> null
}

internal val InstrumentModel.quickPeer get() = (InstrumentFamily.entries.any { it.includes(this) } ||
    this == InstrumentModel.LIKEMOTO) && this != InstrumentModel.TIANYING_TA150 && this != InstrumentModel.YADEA

internal val InstrumentModel.quickAp get() = supportsAp && this != InstrumentModel.IMPORTED &&
    this != InstrumentModel.TIANYING_TA150 && this != InstrumentModel.YADEA && !usesThinkerRide && !usesEasyConnBle

internal fun InstrumentModel.acceptsPeer(target: Target): Boolean =
    quickPeer && (instrumentFamily(target.name())?.includes(this) ?: matches(target.name()))

internal fun ProjectionState.discoveredTargets() = peers.mapNotNull {
    runCatching { Target(it.deviceName, it.deviceAddress) }.getOrNull()
}.distinct().sortedWith(compareBy({ it.name() }, { it.mac() }))

internal fun InstrumentModel.quickAddress(ap: Hotspot): String? {
    if (ap.validatedInternet && !usesNamedAp) return null
    if (!quickAp || ap.identity == null || !acceptsHotspot(ap.ssid, ap.gateway, ap.gateway)) return null
    // A fixed gateway still applies to presets with an editable advanced override.
    if (apGateway != null && apGateway != ap.gateway) return null
    return ap.gateway
}

internal fun exactPeer(saved: Target?, existing: Target?, discovered: List<Target>): Target? =
    saved?.takeIf { if (existing != null) existing == it else it in discovered }

internal fun encodePeerHistory(peers: List<Target>) = peers.take(10)
    .mapIndexed { index, target -> "$index|${target.mac()}|${target.name()}" }.toSet()

internal fun decodePeerHistory(entries: Set<String>) = entries.sorted().mapNotNull {
    val fields = it.split('|', limit = 3)
    if (fields.size != 3 || fields[0].toIntOrNull() !in 0..9) null
    else runCatching { Target(fields[2], fields[1]) }.getOrNull()
}.distinct().take(10)

internal fun rememberTarget(previous: List<Target>, selected: Target) =
    (listOf(selected) + previous).distinct().take(10)

/** Only the explicit confirmation dialog may allow an unfamiliar device name. */
internal fun ProjectionState.canManuallySelect(peer: Target): Boolean =
    !connecting && !connected && !outputRunning && !pendingCarLifeStart && !wakingVehicle &&
        model.matchesP2p(peer.name(), true) &&
        (!model.quickPeer || instrumentFamily(peer.name())?.includes(model) != false) &&
        (if (existingPeer != null) peer == existingPeer else peer in discoveredTargets())

internal fun InstrumentModel.discoveryHint() = when {
    !isInstrument -> "先查看附近设备，再按品牌、型号和尺寸选择仪表。"
    p2pOnly -> "当前预设仅支持直连。热点仅供核对，不能用来投屏。"
    apOnly -> "当前预设仅支持热点。加入自己的仪表热点后返回确认。"
    quickPeer -> "优先使用直连。也能看到热点时，请按仪表提示选择。"
    preferGateway -> "优先使用仪表热点，连接后返回确认。"
    else -> "先按仪表提示连接。两种方式都出现时，只需选一种。"
}

internal fun InstrumentModel.canRememberPeer(target: Target) =
    if (quickPeer) acceptsPeer(target) else matchesP2p(target.name(), false)

internal fun suggestedApModels(ssid: String) = InstrumentModel.entries.filter {
    it.quickAp && it.usesNamedAp && it.matches(ssid)
}

internal fun nearbyHotspots(items: List<PanelAp>, model: InstrumentModel): List<PanelAp> =
    items.filter { it.ssid.isNotBlank() }.distinct()
        .sortedByDescending { model.supportsAp && model.usesNamedAp && model.matches(it.ssid) }

internal fun ProjectionState.waitForInstrumentSelection() =
    (model.quickPeer || model.quickAp) && !connected && !connecting && !pendingCarLifeStart

internal enum class PeerRecoveryStep { WAIT, RECONNECT, EXPIRED }

internal fun peerRecoveryStep(started: Long, now: Long, enabledSince: Long, wifiOn: Boolean) = when {
    now - started >= 30_000L -> PeerRecoveryStep.EXPIRED
    !wifiOn || enabledSince < 0 || now - maxOf(started, enabledSince) < 1800L -> PeerRecoveryStep.WAIT
    else -> PeerRecoveryStep.RECONNECT
}

internal fun prioritizedPeers(model: InstrumentModel, peers: List<Target>) = peers.sortedBy {
    when {
        model.acceptsPeer(it) || (model.usesNamedAp && model.matchesP2p(it.name(), false)) -> 0
        instrumentFamily(it.name()) != null -> 1
        else -> 2
    }
}
