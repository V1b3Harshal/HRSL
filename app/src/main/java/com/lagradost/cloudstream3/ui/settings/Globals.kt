package com.lagradost.cloudstream3.ui.settings

object Globals {
    const val PHONE: Int = 0b001
    const val TV: Int = 0b010
    const val EMULATOR: Int = 0b100

    fun isLayout(flags: Int): Boolean {
        return (PHONE and flags) != 0
    }
}
