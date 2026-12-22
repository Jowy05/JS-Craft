package dev.jowy05.jscraft.ui

import android.app.Activity
import android.view.Menu

/**
 * La app no tiene menú de opciones. Sin decirlo, la tecla MENÚ (algunos móviles la asignan a
 * la pulsación larga de un botón) abre en Android 10 un panel vacío que se queda con el foco y deja la
 * pantalla sin responder.
 */
abstract class BaseActivity : Activity() {
    override fun onCreateOptionsMenu(menu: Menu?): Boolean = false
}
