package no.noteng.cano.sync

const val RELAY_URL = "https://cano.noteng.no"

enum class ShareRole { WRITE, READ }

/**
 * Keys for one shared trip, all derived from the secret in the link (DESIGN.md).
 * Write link: #writeSecret (32 bytes). Read link: #readSecret + writePublicKey (64 bytes),
 * so read members can check that content was signed by someone holding the write link.
 */
class ShareKeys private constructor(
    val shareId: String,
    val readSecret: ByteArray,
    val writePublicKey: ByteArray,
    val writeSecret: ByteArray?,
) {
    val role get() = if (writeSecret != null) ShareRole.WRITE else ShareRole.READ
    val encKey: ByteArray = Crypto.hkdf(readSecret, "cano enc")
    val readAuth: String = Crypto.b64url(Crypto.hkdf(readSecret, "cano read auth"))
    val writeAuth: String? = writeSecret?.let { Crypto.b64url(Crypto.hkdf(it, "cano write auth")) }
    val writeSignSeed: ByteArray? = writeSecret?.let { Crypto.hkdf(it, "cano sign") }
    /** The token to send to the relay: write if we have it, else read. */
    val auth: String get() = writeAuth ?: readAuth

    val readFragment: String get() = Crypto.b64url(readSecret + writePublicKey)
    val writeFragment: String? get() = writeSecret?.let { Crypto.b64url(it) }
    /** What is stored on the trip row: enough to rebuild these keys. */
    val stored: String get() = writeFragment ?: readFragment

    val readLink: String get() = "$RELAY_URL/j/$shareId#$readFragment"
    val writeLink: String? get() = writeFragment?.let { "$RELAY_URL/j/$shareId#$it" }

    companion object {
        fun create(): ShareKeys = fromFragment(Crypto.b64url(Crypto.random(16)), Crypto.b64url(Crypto.random(32)))!!

        fun fromFragment(shareId: String, fragment: String): ShareKeys? {
            val raw = runCatching { Crypto.unb64url(fragment) }.getOrNull() ?: return null
            return when (raw.size) {
                32 -> {
                    val signSeed = Crypto.hkdf(raw, "cano sign")
                    ShareKeys(shareId, Crypto.hkdf(raw, "cano read"), Crypto.publicKey(signSeed), raw)
                }
                64 -> ShareKeys(shareId, raw.copyOfRange(0, 32), raw.copyOfRange(32, 64), null)
                else -> null
            }
        }

        private val LINK = Regex("""(?:https://cano\.noteng\.no/j/|cano://j/)([A-Za-z0-9_-]{16,64})#([A-Za-z0-9_-]+)""")

        /** Finds a share link anywhere in [text] (a pasted message, a QR code, an intent). */
        fun parseLink(text: String): ShareKeys? =
            LINK.find(text)?.let { fromFragment(it.groupValues[1], it.groupValues[2]) }
    }
}
