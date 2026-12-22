package no.noteng.cano.data

import no.noteng.cano.format.ConnectionDto
import no.noteng.cano.format.LegDto
import no.noteng.cano.format.TransportDto
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** What a connection after arrival looks like: can it still be caught, and with how much time to spare. */
data class OnwardPlan(
    val connection: ConnectionDto,
    val lastDeparture: OffsetDateTime?,
    /** Null when the last departure is unknown. */
    val reachable: Boolean?,
    val marginMinutes: Long?,
)

enum class TransportWarning { MISSED_LAST_CONNECTION, TIGHT_CONNECTION, LATE_HOME }

data class LegPlan(
    val leg: LegDto,
    val departs: OffsetDateTime?,
    val boarding: OffsetDateTime?,
    val arrives: OffsetDateTime?,
    /** Be at the departure point by (ideal, and at the latest). */
    val beThereBy: OffsetDateTime?,
    val beThereLatest: OffsetDateTime?,
    /** Leave for the departure point by (ideal, and at the latest); null without a travel time. */
    val leaveBy: OffsetDateTime?,
    val leaveLatest: OffsetDateTime?,
    /** Through passport and baggage, ready to go on. */
    val readyAt: OffsetDateTime?,
    val onward: List<OnwardPlan>,
    /** Arrival at the end of the first connection that can be caught (waiting not included). */
    val endsAt: OffsetDateTime?,
    val warnings: List<TransportWarning>,
)

object Transport {
    /** Margins when the AI gave none: minutes early (ideal, latest) and minutes to get out. */
    fun defaults(mode: String?): Triple<Int, Int, Int> = when (mode) {
        "flight" -> Triple(120, 90, 30)
        "ferry" -> Triple(45, 20, 10)
        "train", "bus" -> Triple(15, 5, 5)
        else -> Triple(0, 0, 0)
    }

    const val TIGHT_MINUTES = 20L

    /** Reads "2027-02-10T07:15+01:00"; without an offset the time is taken as the phone's zone. */
    fun time(s: String?, zone: ZoneId = ZoneId.systemDefault()): OffsetDateTime? {
        if (s.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(s.trim()) }.getOrNull()
            ?: runCatching { LocalDateTime.parse(s.trim()).atZone(zone).toOffsetDateTime() }.getOrNull()
    }

    fun plan(leg: LegDto, zone: ZoneId = ZoneId.systemDefault()): LegPlan {
        val (earlyDefault, minimumDefault, exitDefault) = defaults(leg.mode)
        val departs = time(leg.departs, zone)
        val arrives = time(leg.arrives, zone)
        val early = (leg.arriveEarlyMinutes ?: earlyDefault).toLong()
        val minimum = (leg.minimumMinutes ?: minimumDefault).toLong().coerceAtMost(early)
        val beThereBy = departs?.minusMinutes(early)
        val beThereLatest = departs?.minusMinutes(minimum)
        val travel = leg.getThere?.minutes?.toLong()
        val readyAt = arrives?.plusMinutes((leg.exitMinutes ?: exitDefault).toLong())

        val onward = leg.onward.map { c ->
            val last = time(c.lastDeparture, zone)
            val margin = if (last != null && readyAt != null) ChronoUnit.MINUTES.between(readyAt, last) else null
            OnwardPlan(c, last, margin?.let { it >= 0 }, margin)
        }
        val first = onward.firstOrNull { it.reachable != false }
        val endsAt = if (first != null && readyAt != null) first.connection.minutes?.let { readyAt.plusMinutes(it.toLong()) } else null

        val warnings = buildList {
            if (onward.isNotEmpty() && onward.all { it.reachable == false }) add(TransportWarning.MISSED_LAST_CONNECTION)
            else if (first?.marginMinutes != null && first.marginMinutes < TIGHT_MINUTES) add(TransportWarning.TIGHT_CONNECTION)
            val end = endsAt ?: readyAt
            if (leg.direction == "return" && end != null && arrives != null &&
                (end.hour < 5 || end.toLocalDate().isAfter(arrives.toLocalDate()))
            ) add(TransportWarning.LATE_HOME)
        }
        return LegPlan(
            leg = leg, departs = departs, boarding = time(leg.boarding, zone), arrives = arrives,
            beThereBy = beThereBy, beThereLatest = beThereLatest,
            leaveBy = travel?.let { beThereBy?.minusMinutes(it) },
            leaveLatest = travel?.let { beThereLatest?.minusMinutes(it) },
            readyAt = readyAt, onward = onward, endsAt = endsAt, warnings = warnings,
        )
    }

    /** Legs in time order. */
    fun plans(t: TransportDto, zone: ZoneId = ZoneId.systemDefault()): List<LegPlan> =
        t.legs.map { plan(it, zone) }.sortedBy { it.departs?.toInstant() }
}
