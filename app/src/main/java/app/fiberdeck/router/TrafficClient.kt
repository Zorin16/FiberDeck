package app.fiberdeck.router

/**
 * Traffic-counter probing on the panel session (Batch 4).
 *
 * Discovery order: pages the panel's own menu linked to (keyword match)
 * first, then static family candidates — bounded, sequential, on the
 * single session. Once pages that carry counters are known, polling
 * re-reads only those pages (~every 2 s while the Traffic screen is
 * visible; the ViewModel owns that lifecycle and stops on leave /
 * background / error). Polling never re-logs in after session expiry:
 * it stops and reports, instead of kicking a browser session.
 */

private const val MAX_PROBE_PAGES = 16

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
    val candidates: List<String> = if (knownPages != null) {
        knownPages
    } else {
        session.ensureDiscovered()
        session.candidatesFor(
            TrafficCounters.discoveryKeywords,
            TrafficCounters.staticCandidates,
        ).take(MAX_PROBE_PAGES)
    }
    val counters = mutableListOf<TrafficCounter>()
    val checked = mutableListOf<CheckedPage>()
    val counterPages = mutableListOf<String>()
    for (path in candidates) {
        // SessionExpired / Unreachable abort the probe: the caller shows
        // that state rather than a misleading "no counters" verdict.
        val (code, body) = session.fetchRaw(path)
        when {
            code == 404 || body.isBlank() ->
                checked.add(CheckedPage(path, "not present on this firmware"))
            code !in 200..299 ->
                checked.add(CheckedPage(path, "router answered HTTP $code"))
            else -> {
                val found = TrafficCounters.parsePage(path, body)
                if (found.isEmpty()) {
                    checked.add(
                        CheckedPage(path, "loaded, but no byte counters on it"),
                    )
                } else {
                    checked.add(
                        CheckedPage(
                            path,
                            "counters found (${found.joinToString { it.label }})",
                        ),
                    )
                    counterPages.add(path)
                    counters.addAll(found)
                }
            }
        }
    }
    return CounterProbeResult(
        counters = counters.distinctBy { it.id },
        checkedPages = checked,
        counterPages = counterPages,
        fetchedAtMillis = System.currentTimeMillis(),
    )
}
