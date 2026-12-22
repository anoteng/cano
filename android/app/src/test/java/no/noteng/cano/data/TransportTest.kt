package no.noteng.cano.data

import no.noteng.cano.format.ConnectionDto
import no.noteng.cano.format.LegDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class TransportTest {
    private val zone = ZoneOffset.ofHours(1)

    @Test
    fun leaveByUsesMarginsAndTravelTime() {
        val p = Transport.plan(
            LegDto(
                mode = "flight", departs = "2027-02-10T07:15+01:00",
                getThere = ConnectionDto(by = "car", minutes = 50),
            ),
            zone,
        )
        assertEquals("2027-02-10T05:15+01:00", p.beThereBy.toString())
        assertEquals("2027-02-10T04:25+01:00", p.leaveBy.toString())
        assertEquals("2027-02-10T04:55+01:00", p.leaveLatest.toString())
    }

    @Test
    fun withoutTravelTimeThereIsNoLeaveBy() {
        val p = Transport.plan(LegDto(mode = "train", departs = "2027-02-10T10:00+01:00", arriveEarlyMinutes = 10), zone)
        assertNull(p.leaveBy)
        assertEquals("2027-02-10T09:50+01:00", p.beThereBy.toString())
    }

    @Test
    fun warnsWhenLandingAfterTheLastTrainAndHomeLate() {
        val p = Transport.plan(
            LegDto(
                direction = "return", mode = "flight", arrives = "2027-02-17T23:40+01:00",
                onward = listOf(
                    ConnectionDto(by = "train", minutes = 70, lastDeparture = "2027-02-17T23:55+01:00"),
                    ConnectionDto(by = "taxi", minutes = 45),
                ),
            ),
            zone,
        )
        // Out at 00:10: the train is gone, the taxi is not.
        assertEquals(false, p.onward[0].reachable)
        assertNull(p.onward[1].reachable)
        assertEquals("2027-02-18T00:55+01:00", p.endsAt.toString())
        assertTrue(TransportWarning.LATE_HOME in p.warnings)
        assertTrue(TransportWarning.MISSED_LAST_CONNECTION !in p.warnings)
    }

    @Test
    fun allConnectionsMissedIsAWarning() {
        val p = Transport.plan(
            LegDto(
                mode = "flight", arrives = "2027-02-17T23:40+01:00",
                onward = listOf(ConnectionDto(by = "train", minutes = 70, lastDeparture = "2027-02-17T23:55+01:00")),
            ),
            zone,
        )
        assertEquals(listOf(TransportWarning.MISSED_LAST_CONNECTION), p.warnings)
    }

    @Test
    fun tightConnection() {
        val p = Transport.plan(
            LegDto(
                mode = "flight", arrives = "2027-02-17T21:00+01:00",
                onward = listOf(ConnectionDto(by = "train", minutes = 30, lastDeparture = "2027-02-17T21:40+01:00")),
            ),
            zone,
        )
        assertEquals(10L, p.onward[0].marginMinutes)
        assertEquals(listOf(TransportWarning.TIGHT_CONNECTION), p.warnings)
    }

    @Test
    fun timeWithoutOffsetUsesTheZone() {
        assertEquals("2027-02-10T07:15+01:00", Transport.time("2027-02-10T07:15", zone).toString())
        assertNull(Transport.time("tomorrow", zone))
    }
}
