package app.fiberdeck.router

/**
 * Traffic-counter probing on the panel session (Batch 4, v1.9.0).
 *
 * Discovery tries the confirmed counter pages in fallback order —
 * wlaninfo stPacketInfo, ethinfo LANStats, waninfo PONPackageInfo
 * (packets only) — sequential and paced on the single session, and
 * records a per-source attempt (page, HTTP status, body bytes,
 * constructor names only, counters parsed) for the action log.
 * Polling re-reads only the chosen counter pages (byte-counter
 * pages when any exist, else the packets-only page). One silent
 * re-login on session expiry for discovery reads; polling never
 * re-logs in and never resends anything (reads only).
 */


/**
 * Full counter discovery. Re-logs in once on expiry like other reads
 * (this is a user-visible, one-shot action, not the poll loop).
 */
suspend fun RouterClient.probeTrafficCounters(): CounterProbeResult =
    withPanelSession { session -> probeLocked(session, knownPages = null) }

/**
 * One counter read for the live graph / usage recording. When
 * [knownPages] is non-empty only those pages are fetched; otherwise a
 * full discovery runs. Session expiry propagates as
 * [RouterException.SessionExpired] — no silent re-login while polling.
 */
suspend fun RouterClient.readTrafficCounters(
    knownPages: List<String>,
): CounterProbeResult = withPanelSessionNoRelogin { session ->
    probeLocked(session, knownPages = knownPages.takeIf { it.isNotEmpty() })
}

private fun probeLocked(
    session: RouterClient.PanelSession,
    knownPages: List<String>?,
): CounterProbeResult {
    val discovery = knownPages == null
    val candidates: List<String> = knownPages
        ?: TrafficCounters.staticCandidates
    val counters = mutableListOf<TrafficCounter>()
    val checked = mutableListOf<CheckedPage>()
    val attempts = mutableListOf<CounterAttempt>()
    for (path in candidates) {
        // SessionExpired / Unreachable abort the probe: the caller shows
        // that state rather than a misleading "no counters" verdict.
        val (code, body) = session.fetchRaw(path)
        val constructors = Parsers.jsObjects(body)
            .map { it.constructor }.distinct()
        when {
            code == 404 || body.isBlank() -> {
                checked.add(CheckedPage(path, "not present on this firmware"))
                attempts.add(
                    CounterAttempt(
                        path, code, body.toByteArray(Charsets.UTF_8).size,
                        constructors, 0, "not-present",
                    ),
                )
            }
            code !in 200..299 -> {
                checked.add(CheckedPage(path, "router answered HTTP $code"))
                attempts.add(
                    CounterAttempt(
                        path, code, body.toByteArray(Charsets.UTF_8).size,
                        constructors, 0, "http-error",
                    ),
                )
            }
            else -> {
                val found = TrafficCounters.parsePage(path, body)
                attempts.add(
                    CounterAttempt(
                        path, code, body.toByteArray(Charsets.UTF_8).size,
                        constructors, found.size,
                        if (found.isEmpty()) "no-counters-parsed" else "ok",
                    ),
                )
                if (found.isEmpty()) {
                    checked.add(
                        CheckedPage(path, "loaded, but no counters on it"),
                    )
                } else {
                    checked.add(
                        CheckedPage(
                            path,
                            "counters found (${found.joinToString { it.label }})",
                        ),
                    )
                    counters.addAll(found)
                }
            }
        }
    }
    val distinct = counters.distinctBy { it.id }
    // Poll byte-counter pages when any exist; the packets-only PON
    // page is only polled when it is the sole source, so the old
    // panel is not asked for a third page every 2 s for nothing.
    val bytePages = distinct.filter { it.rxBytes != null }
        .map { it.sourcePage }.distinct()
    val counterPages = bytePages.ifEmpty {
        distinct.map { it.sourcePage }.distinct()
    }
    return CounterProbeResult(
        counters = distinct,
        checkedPages = checked,
        counterPages = counterPages,
        fetchedAtMillis = System.currentTimeMillis(),
        attempts = if (discovery) attempts else emptyList(),
        discovery = discovery,
    )
}
