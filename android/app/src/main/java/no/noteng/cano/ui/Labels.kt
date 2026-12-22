package no.noteng.cano.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import no.noteng.cano.R
import no.noteng.cano.data.ItemStatus

@Composable
fun categoryLabel(category: String): String = stringResource(
    when (category) {
        "nature" -> R.string.cat_nature
        "hike" -> R.string.cat_hike
        "beach" -> R.string.cat_beach
        "swim" -> R.string.cat_swim
        "water-activity" -> R.string.cat_water_activity
        "viewpoint" -> R.string.cat_viewpoint
        "town" -> R.string.cat_town
        "culture" -> R.string.cat_culture
        "museum" -> R.string.cat_museum
        "food" -> R.string.cat_food
        "drink" -> R.string.cat_drink
        "market" -> R.string.cat_market
        "shopping" -> R.string.cat_shopping
        "nightlife" -> R.string.cat_nightlife
        "family" -> R.string.cat_family
        "tour" -> R.string.cat_tour
        "day-trip" -> R.string.cat_day_trip
        "event" -> R.string.cat_event
        else -> R.string.cat_other
    }
)

fun categoryIcon(category: String): ImageVector = when (category) {
    "nature" -> Icons.Outlined.Park
    "hike" -> Icons.Outlined.Hiking
    "beach" -> Icons.Outlined.BeachAccess
    "swim" -> Icons.Outlined.Pool
    "water-activity" -> Icons.Outlined.Kayaking
    "viewpoint" -> Icons.Outlined.Landscape
    "town" -> Icons.Outlined.LocationCity
    "culture" -> Icons.Outlined.AccountBalance
    "museum" -> Icons.Outlined.Museum
    "food" -> Icons.Outlined.Restaurant
    "drink" -> Icons.Outlined.LocalBar
    "market" -> Icons.Outlined.Storefront
    "shopping" -> Icons.Outlined.ShoppingBag
    "nightlife" -> Icons.Outlined.Nightlife
    "family" -> Icons.Outlined.FamilyRestroom
    "tour" -> Icons.Outlined.DirectionsBoat
    "day-trip" -> Icons.Outlined.Commute
    "event" -> Icons.Outlined.Event
    else -> Icons.Outlined.Place
}

@Composable
fun statusLabel(status: ItemStatus): String = stringResource(
    when (status) {
        ItemStatus.NONE -> R.string.status_none
        ItemStatus.WANT -> R.string.status_want
        ItemStatus.MAYBE -> R.string.status_maybe
        ItemStatus.NO -> R.string.status_no
        ItemStatus.DONE -> R.string.status_done
        ItemStatus.AGAIN -> R.string.status_again
    }
)

fun statusIcon(status: ItemStatus): ImageVector = when (status) {
    ItemStatus.NONE -> Icons.Outlined.RadioButtonUnchecked
    ItemStatus.WANT -> Icons.Outlined.FavoriteBorder
    ItemStatus.MAYBE -> Icons.Outlined.HelpOutline
    ItemStatus.NO -> Icons.Outlined.Block
    ItemStatus.DONE -> Icons.Outlined.CheckCircle
    ItemStatus.AGAIN -> Icons.Outlined.Replay
}

@Composable
fun confidenceLabel(confidence: String?): String? = when (confidence) {
    "certain" -> stringResource(R.string.conf_certain)
    "probable" -> stringResource(R.string.conf_probable)
    "guess" -> stringResource(R.string.conf_guess)
    else -> null
}
