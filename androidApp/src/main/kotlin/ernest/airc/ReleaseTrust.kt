package ernest.airc

import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** The network cannot replace the release trust root compiled into this APK. */
object ReleaseTrust {
    const val PUBLIC_KEY_DER = RuntimeReleaseSource.PUBLIC_KEY_DER
    fun verifier() = ReleaseSignatureVerifier(KeyFactory.getInstance("RSA").generatePublic(
        X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_KEY_DER))))
}

class ReleaseSignatureVerifier(private val key: PublicKey) {
    init { require(key.algorithm == "RSA") }
    fun verify(manifest: ByteArray, signature: ByteArray) {
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(key)
        verifier.update(manifest)
        val valid = try { verifier.verify(signature) } catch (_: java.security.SignatureException) { false }
        check(valid) { "发布清单签名验证失败" }
    }
}
