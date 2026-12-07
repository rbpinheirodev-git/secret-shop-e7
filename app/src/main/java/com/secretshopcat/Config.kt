package com.secretshopcat

// Ported from nixieda's secret-shop-helper (MIT). All coordinates are in a 1769x995 (16:9) game frame;
// the screen capture is cropped to the game area and resized to this size, so the numbers stay the same.

const val BASE_W = 1769
const val BASE_H = 995

val COLUMN_ICONS = intArrayOf(740, 95, 930, 995)
val SHOP_REGION = intArrayOf(90, 870, 270, 960)
val LIST_REGION = intArrayOf(600, 110, 1769, 995)
const val ICON_AND_NAME_X1 = 770
const val ICON_AND_NAME_X2 = 1400
val ROW_BANDS = arrayOf(intArrayOf(334, 484), intArrayOf(534, 684), intArrayOf(735, 885))
val COIN_TOP_REGION = intArrayOf(1465, 118, 1541, 186)
val COIN_ROW4_REGION = intArrayOf(1465, 718, 1541, 786)
val COIN_END_REGION = intArrayOf(1465, 820, 1541, 888)
val DIALOG_REGION = intArrayOf(700, 560, 1000, 770)
val DIALOG_ICON_REGION = intArrayOf(670, 410, 830, 570)
val REFRESH_BUTTON = intArrayOf(305, 915)
val REFRESH_STRIP = intArrayOf(110, 885, 500, 955)
const val BUY_X = 1600
const val DX_CONFIRM = 151
const val DX_BUY = 323
const val DY_BUY = 36
const val BUTTON_Y_LIMIT = 960
const val DRAG_X = 1100
const val DRAG_HIGH = 420
const val DRAG_LOW = 800
val NEUTRAL_POINT = intArrayOf(300, 400)
const val BALANCE_HEIGHT = 90

val SCALES = doubleArrayOf(1.0, 0.985, 1.015, 0.97, 1.03)
const val CERTAIN_SCORE = 0.9
const val DISCARD_SCORE = 0.5
const val ITEM_THRESHOLD = 0.80
const val VALUABLE_ITEM_THRESHOLD = 0.60
val COINS_REGION = intArrayOf(1465, 95, 1541, 995)
const val PRICE_X1 = 1582
const val PRICE_X2 = 1638
const val PRICE_ABOVE = 26
const val PRICE_BELOW = 28
const val DY_ICON_COIN = 38
const val ROW_DISTANCE = 60
val DIALOG_PRICE_REGION = intArrayOf(888, 682, 956, 730)
const val DIALOG_PRICE_THRESHOLD = 0.94
const val SECONDS_LOOKING_TOP = 0.4
const val SECONDS_LOOKING_END = 0.25
const val SECONDS_FIRM = 0.25
const val SECONDS_UNTIL_STOPPED = 8.0
const val LIST_TRIES = 60
const val NEW_LIST_TRIES = 200
const val SERVER_SECONDS = 40.0
const val SECONDS_PER_CLICK = 0.8
const val SHOP_THRESHOLD = 0.75
const val TOP_THRESHOLD = 0.75
const val OPEN_BUTTON_THRESHOLD = 0.9
const val DIALOG_BUTTON_THRESHOLD = 0.85
const val BUTTON_WAIT = 0.12
const val REFRESH_ACTIVE_THRESHOLD = 0.15
const val BUTTON_ACTIVE_THRESHOLD = 0.10
const val LIST_STILL_THRESHOLD = 1.5
const val LIST_OTHER_THRESHOLD = 0.75
const val CLEAR_SCREEN_FRACTION = 0.85
const val REFRESH_COST = 3

data class Item(
    val key: String,
    val file: String,
    val name: String,
    val price: Int,
    val quantity: Int,
    val default: Boolean = true,
    val threshold: Double = ITEM_THRESHOLD,
    val priceThreshold: Double? = null,
    val maxUnseen: Int? = null,
)

val ITEMS = listOf(
    Item("bookmark", "marca_paginas.png", "covenant bookmarks", 184_000, 5,
        threshold = VALUABLE_ITEM_THRESHOLD, priceThreshold = 0.85, maxUnseen = 300),
    Item("medal", "medalha_mistica.png", "mystic medals", 280_000, 50,
        threshold = VALUABLE_ITEM_THRESHOLD, priceThreshold = 0.93, maxUnseen = 600),
    Item("friendship", "pontos_amizade.png", "friendship points", 18_000, 50, default = false),
)

data class Limits(
    val stones: Int? = null,
    val gold: Int? = null,
    val units: Map<Item, Int> = emptyMap(),
) {
    val refreshes: Int? get() = stones?.let { it / REFRESH_COST }
}

open class Stop(message: String) : Exception(message)
class UserStop : Stop("you stopped it.")
