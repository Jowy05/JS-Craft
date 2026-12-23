package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerRuntimeState

/** La dirección que hay que dar para entrar en un servidor. [text] vacío: aún no se sabe. [note]: lo que conviene saber antes de darla. */
data class FriendAddress(val text: String, val note: String = "") {
    companion object {
        private const val LATER = "Se sabrá al encender el servidor."

        /**
         * [lastIp]: la última IP de casa con la que se llegó desde fuera. [keyName]: de qué dirección es la clave del túnel que tiene; la que se
         * ha escrito puede no ser suya todavía, y no se invita a nadie a la de otra persona.
         */
        fun of(cfg: ServerConfig, state: ServerRuntimeState, localIp: String, lastIp: () -> String, keyName: () -> String): FriendAddress {
            val direct = state.direct
            return when (cfg.outside) {
                OutsideAccess.HOME -> FriendAddress("$localIp:${cfg.javaPort}", "Solo vale en la misma Wi-Fi.")
                OutsideAccess.DIRECT -> when {
                    direct != null && direct.address.isNotEmpty() -> FriendAddress(direct.address, if (direct.reachable == true) "" else direct.note)
                    else -> lastIp().let {
                        if (it.isEmpty()) FriendAddress("", LATER) else FriendAddress(DirectAccess.address(cfg.directName, it, cfg.javaPort), "Es la de la última vez que se llegó desde fuera.")
                    }
                }
                OutsideAccess.TUNNEL -> when {
                    state.tunnelAddress.isNotEmpty() -> FriendAddress(state.tunnelAddress)
                    cfg.tunnelName.isNotEmpty() && state.tunnelProblem == null && cfg.tunnelName == keyName() -> FriendAddress(TunnelNames.address(cfg.tunnelName))
                    else -> FriendAddress("", LATER)
                }
            }
        }
    }
}
