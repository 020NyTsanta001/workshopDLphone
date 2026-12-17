package com.example.workshopdl

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

/**
 * Android embarque une version allégée de BouncyCastle sous le nom "BC", sans SHA-1 notamment.
 * Comme le nom existe déjà, JavaSteam n'arrive pas à installer le vrai (insertProviderAt est ignoré).
 * On retire donc celui d'Android et on installe le complet, avant tout usage de JavaSteam.
 */
object CryptoSetup {

    @Volatile
    private var done = false

    @Synchronized
    fun ensure() {
        if (done) return
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        done = true
    }
}
