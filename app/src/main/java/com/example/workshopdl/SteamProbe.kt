package com.example.workshopdl

import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Test de faisabilité : l'app peut-elle parler directement aux serveurs Steam depuis Android ?
 * Se connecte, tente un login anonyme, renvoie le résultat sous forme de texte, puis se déconnecte.
 * À appeler hors du thread principal (bloque jusqu'à 20 s maximum).
 */
object SteamProbe {

    fun anonymousLogin(log: (String) -> Unit): String {
        val client = SteamClient()
        val manager = CallbackManager(client)
        val user = client.getHandler(SteamUser::class.java)
            ?: return "Erreur : gestionnaire SteamUser introuvable"

        val running = AtomicBoolean(true)
        val outcome = AtomicReference("Aucune réponse de Steam (timeout)")

        manager.subscribe(ConnectedCallback::class.java) {
            log("Connecté aux serveurs Steam, login anonyme…")
            user.logOnAnonymous()
        }

        manager.subscribe(LoggedOnCallback::class.java) { callback ->
            outcome.set(
                if (callback.result == EResult.OK) {
                    "Login anonyme réussi"
                } else {
                    "Login anonyme refusé : ${callback.result}"
                }
            )
            running.set(false)
            client.disconnect()
        }

        manager.subscribe(DisconnectedCallback::class.java) {
            running.set(false)
        }

        log("Connexion à Steam…")
        client.connect()

        val deadline = System.currentTimeMillis() + 20_000
        while (running.get() && System.currentTimeMillis() < deadline) {
            manager.runWaitCallbacks(500L)
        }
        if (running.get()) client.disconnect()
        return outcome.get()
    }
}
