package com.v1b3.hrsl.ui.navigation

import android.net.Uri

sealed class Screen(val route: String) {
    data object Home : Screen("home")
    data object Search : Screen("search")

    data object Details : Screen("details/{provider}/{id}") {
        fun createRoute(provider: String, id: String): String =
            "details/$provider/$id"
    }

    data object Player : Screen("player/{provider}/{id}/{title}/{season}/{episode}") {
        fun createRoute(
            provider: String,
            id: String,
            title: String,
            season: Int = 0,
            episode: Int = 0
        ): String {
            val encodedTitle = Uri.encode(title)
            return "player/$provider/$id/$encodedTitle/$season/$episode"
        }
    }
}
