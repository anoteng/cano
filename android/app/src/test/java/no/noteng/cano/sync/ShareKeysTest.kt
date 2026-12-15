package no.noteng.cano.sync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareKeysTest {

    @Test
    fun writeLinkDerivesReadLink() {
        val w = ShareKeys.create()
        assertEquals(ShareRole.WRITE, w.role)
        val r = ShareKeys.parseLink("Join us: ${w.readLink} !")!!
        assertEquals(ShareRole.READ, r.role)
        assertEquals(w.shareId, r.shareId)
        assertArrayEquals(w.encKey, r.encKey)
        assertEquals(w.readAuth, r.readAuth)
        assertArrayEquals(w.writePublicKey, r.writePublicKey)
        assertNull(r.writeAuth)
        val w2 = ShareKeys.parseLink(w.writeLink!!)!!
        assertEquals(w.writeAuth, w2.writeAuth)
        assertEquals(w.readLink, w2.readLink)
        // The app's own scheme works too.
        assertNotNull(ShareKeys.parseLink(w.readLink.replace("https://cano.noteng.no/j/", "cano://j/")))
        assertNull(ShareKeys.parseLink("https://cano.noteng.no/j/abc"))
    }

    @Test
    fun encryptSignVerify() {
        val w = ShareKeys.create()
        val data = "hello".toByteArray()
        val box = Crypto.encrypt(w.encKey, data, "aad".toByteArray())
        assertArrayEquals(data, Crypto.decrypt(w.encKey, box, "aad".toByteArray()))
        assertTrue(runCatching { Crypto.decrypt(w.encKey, box, "other".toByteArray()) }.isFailure)

        val sig = Crypto.sign(w.writeSignSeed!!, data)
        assertTrue(Crypto.verify(w.writePublicKey, sig, data))
        assertFalse(Crypto.verify(w.writePublicKey, sig, "hellO".toByteArray()))
        val member = Crypto.random(32)
        assertFalse(Crypto.verify(w.writePublicKey, Crypto.sign(member, data), data))
    }

    @Test
    fun gzipRoundTrip() {
        val text = "abc".repeat(1000).toByteArray()
        val packed = SyncEngine.gzip(text)
        assertTrue(packed.size < text.size / 10)
        assertArrayEquals(text, SyncEngine.gunzip(packed))
    }
}
