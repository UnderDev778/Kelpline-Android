package kelpline

import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

/** What a phone has and a PC doesn't: a key store. This one forgets its keys at the end. */
object Phone {
    private val keys = HashMap<String, Key>()

    fun begin() {
        if (Security.getProvider("AndroidKeyStore") == null) Security.addProvider(Keys())
    }

    private class Keys : Provider("AndroidKeyStore", 1.0, "") {
        init {
            put("KeyStore.AndroidKeyStore", Store::class.java.name)
            put("KeyGenerator.AES", Maker::class.java.name)
        }
    }

    class Maker : KeyGeneratorSpi() {
        private var name = "kelpline"
        private val real = KeyGenerator.getInstance("AES", "SunJCE")
        override fun engineInit(random: SecureRandom?) = real.init(256)
        override fun engineInit(size: Int, random: SecureRandom?) = real.init(size)
        override fun engineInit(how: AlgorithmParameterSpec?, random: SecureRandom?) = real.init(256)
        override fun engineGenerateKey(): SecretKey = real.generateKey().also { keys[name] = it }
    }

    class Store : KeyStoreSpi() {
        override fun engineGetKey(name: String, password: CharArray?): Key? = keys[name]
        override fun engineGetCertificateChain(name: String?): Array<Certificate>? = null
        override fun engineGetCertificate(name: String?): Certificate? = null
        override fun engineGetCreationDate(name: String?) = Date()
        override fun engineSetKeyEntry(name: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) { keys[name] = key }
        override fun engineSetKeyEntry(name: String, key: ByteArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetCertificateEntry(name: String?, what: Certificate?) = Unit
        override fun engineDeleteEntry(name: String) { keys.remove(name) }
        override fun engineAliases(): Enumeration<String> = Collections.enumeration(keys.keys)
        override fun engineContainsAlias(name: String) = name in keys
        override fun engineSize() = keys.size
        override fun engineIsKeyEntry(name: String) = name in keys
        override fun engineIsCertificateEntry(name: String?) = false
        override fun engineGetCertificateAlias(what: Certificate?): String? = null
        override fun engineStore(to: OutputStream?, password: CharArray?) = Unit
        override fun engineLoad(from: InputStream?, password: CharArray?) = Unit
    }
}
