package com.secretshopcat

import kotlin.random.Random
import org.opencv.core.Mat

/** What the bot needs from the phone. All points are in game-frame (1769x995) coordinates. */
interface GameIO {
    fun capture(): Mat
    fun click(x: Int, y: Int)
    fun drag(x: Int, y1: Int, y2: Int, slowness: Int = 0)
    fun wait(seconds: Double)
}

private fun now() = System.nanoTime() / 1e9

class Bot(
    private val io: GameIO,
    private val models: Map<Item, Mat>,
    private val screens: Map<String, Mat>,
    private val items: List<Item>,
    private val log: (String) -> Unit,
) {
    var limits = Limits()
    @Volatile var refreshes = 0
    val purchases = HashMap<Item, Int>()
    var end: Any? = null           // "stones", "gold", "refreshes" or the Item whose goal was reached
    private var freeGreen = 0.0
    private var newList = false
    private var unseen: MutableList<Item> = ArrayList()
    private val listsWithoutSeeing = HashMap<Item, Int>()

    // Rest escalation after 1,000 skystones, capped at 150.s
    private val restMinSkystones = 1000
    private val restStepRefreshes = 50
    private val restBaseSeconds = 30.0
    private val restIncrementSeconds = 30.0
    private val restMaxSeconds = 150.0
    private var breakCount = 0
    private var lastRestRefresh = 0

    fun bought(item: Item): Int = purchases[item] ?: 0

    fun goldSpent(): Int = items.sumOf { it.price * bought(it) }

    // ---------- humanization helpers ----------

    private fun jitter(value: Int, delta: Int, min: Int, max: Int): Int {
        if (delta <= 0) return value.coerceIn(min, max)
        return (value + Random.nextInt(-delta, delta + 1)).coerceIn(min, max)
    }

    private fun humanClick(x: Int, y: Int, deltaX: Int = 4, deltaY: Int = 3) {
        io.click(
            jitter(x, deltaX, 0, 1768),
            jitter(y, deltaY, 0, 994)
        )
    }

    private fun humanDrag(x: Int, y1: Int, y2: Int, slowness: Int = 0, deltaX: Int = 6, deltaY: Int = 5) {
        io.drag(
            jitter(x, deltaX, 0, 1768),
            jitter(y1, deltaY, 0, 994),
            jitter(y2, deltaY, 0, 994),
            slowness
        )
    }

    private fun humanPause(minSec: Double = 0.08, maxSec: Double = 0.28) {
        val low = minSec.coerceAtLeast(0.0)
        val high = maxSec.coerceAtLeast(low)
        val spanMs = ((high - low) * 1000.0).toInt()
        if (spanMs <= 0) {
            if (low > 0.0) io.wait(low)
            return
        }
        io.wait(low + Random.nextInt(spanMs + 1) / 1000.0)
    }

    private fun resetRestState() {
        breakCount = 0
        lastRestRefresh = 0
    }

    private fun restBetweenCycles() {
        val spentStones = refreshes * REFRESH_COST
        if (spentStones < restMinSkystones) return
        if (refreshes - lastRestRefresh < restStepRefreshes) return

        breakCount++
        lastRestRefresh = refreshes

        val rawTarget = restBaseSeconds + (breakCount - 1) * restIncrementSeconds
        val cappedTarget = rawTarget.coerceAtMost(restMaxSeconds)
        val jitterSec = Random.nextDouble(0.0, 2.5)
        val totalSec = cappedTarget + jitterSec

        log("spent $spentStones skystones; resting for ${"%.1f".format(totalSec)}s (interval #$breakCount, cap ${restMaxSeconds.toInt()}s).")
        io.wait(totalSec)
    }

    // ---------- what is on screen ----------

    private fun findItem(frame: Mat, item: Item): Int? {
        Vision.findItem(frame, models.getValue(item), item.threshold)?.let { return it.y }
        val pt = item.priceThreshold ?: return null
        return Vision.findByPrice(frame, screens.getValue("top"), screens.getValue("price_${item.key}"), pt)
    }

    private fun dialogShows(frame: Mat, item: Item): Boolean {
        if (Vision.bestMatch(frame, DIALOG_ICON_REGION, models.getValue(item), SCALES).score >= item.threshold) return true
        if (item.priceThreshold == null) return false
        return Vision.bestMatch(frame, DIALOG_PRICE_REGION, screens.getValue("dialog_price_${item.key}")).score >= DIALOG_PRICE_THRESHOLD
    }

    private fun shopMatchScore(frame: Mat): Double {
        val shopModel = screens.getValue("shop")
        val direct = Vision.bestMatch(frame, SHOP_REGION, shopModel).score
        if (direct >= SHOP_THRESHOLD) return direct
        val scaled = Vision.bestMatch(frame, SHOP_REGION, shopModel, SCALES).score
        return maxOf(direct, scaled)
    }

    private fun inShop(frame: Mat): Boolean {
        val score = shopMatchScore(frame)
        val green = Vision.greenFraction(frame, REFRESH_STRIP)
        return score >= SHOP_THRESHOLD && green >= REFRESH_ACTIVE_THRESHOLD
    }

    private fun isFree(frame: Mat): Boolean =
        inShop(frame) && Vision.greenFraction(frame, REFRESH_STRIP) >= CLEAR_SCREEN_FRACTION * freeGreen

    private fun hasCoin(frame: Mat, region: IntArray) =
        Vision.bestMatch(frame, region, screens.getValue("top"), SCALES).score >= TOP_THRESHOLD

    private fun atTop(frame: Mat) = hasCoin(frame, COIN_TOP_REGION)
    private fun atEnd(frame: Mat) = hasCoin(frame, COIN_END_REGION)
    private fun newListReady(frame: Mat) = atTop(frame) && hasCoin(frame, COIN_ROW4_REGION)

    private fun buyButtonActive(frame: Mat, yIcon: Int): Boolean {
        val y = yIcon + DY_BUY
        return Vision.greenFraction(frame, intArrayOf(1475, y - 30, 1720, y + 30)) >= BUTTON_ACTIVE_THRESHOLD
    }

    /** Waits for the list to stop moving. Returns the frame and whether it reached what it should. */
    private fun stableFrame(ready: ((Mat) -> Boolean)? = null, tries: Int = 60): Pair<Mat, Boolean> {
        val pairs = if (ready != null) 1 else 2
        var previous = io.capture()
        var same = 0
        for (i in 0 until tries) {
            io.wait(0.02)
            val current = io.capture()
            same = if (Vision.listDiff(previous, current) < LIST_STILL_THRESHOLD) same + 1 else 0
            if (same >= pairs && (ready == null || ready(current))) return Pair(current, true)
            previous = current
        }
        return Pair(previous, false)
    }

    private fun firmFrame(): Mat {
        var frame = io.capture()
        val start = now()
        var stillSince = start
        while (true) {
            io.wait(0.02)
            val fresh = io.capture()
            val t = now()
            if (Vision.listDiff(frame, fresh) >= LIST_STILL_THRESHOLD) stillSince = t
            frame = fresh
            if (t - stillSince >= SECONDS_FIRM || t - start >= SECONDS_UNTIL_STOPPED) return frame
        }
    }

    private fun requireShop(frame: Mat) {
        if (Vision.isBlank(frame)) throw Stop("cant see the game (black screen). make sure the game is in front.")
        if (!inShop(frame)) {
            val score = "%.2f".format(shopMatchScore(frame))
            val green = "%.2f".format(Vision.greenFraction(frame, REFRESH_STRIP))
            throw Stop("the secret shop is not open. (shop=$score/$SHOP_THRESHOLD, green=$green/$REFRESH_ACTIVE_THRESHOLD)")
        }
        freeGreen = Vision.greenFraction(frame, REFRESH_STRIP)
    }

    // ---------- limits ----------

    private fun goalReached(): Item? {
        for ((item, units) in limits.units) if (bought(item) * item.quantity >= units) return item
        return null
    }

    private fun limitReached(): Any? {
        goalReached()?.let { return it }
        val maxRefreshes = limits.refreshes
        if (maxRefreshes != null && refreshes >= maxRefreshes) return "refreshes"
        val gold = limits.gold
        if (gold != null && gold - goldSpent() < items.minOf { it.price }) return "gold"
        val stones = limits.stones
        if (stones != null && (refreshes + 1) * REFRESH_COST > stones) return "stones"
        return null
    }

    // ---------- confirmation windows ----------

    private fun openDialog(point: IntArray, model: Mat, dx: Int, action: String): Pair<IntArray, Mat> {
        for (attempt in 0 until 3) {
            if (attempt > 0) {
                log("the game ignored the tap for $action, tapping again.")
                humanPause(0.10, 0.25)
            }
            humanClick(point[0], point[1])
            for (i in 0 until 30) {
                io.wait(0.01)
                if (Vision.bestMatch(io.capture(), DIALOG_REGION, model, SCALES).score >= OPEN_BUTTON_THRESHOLD) {
                    io.wait(BUTTON_WAIT)
                    humanPause(0.05, 0.16)
                    val frame = io.capture()
                    val m = Vision.bestMatch(frame, DIALOG_REGION, model, SCALES)
                    if (m.score >= DIALOG_BUTTON_THRESHOLD) return Pair(intArrayOf(m.x + dx, m.y), frame)
                }
            }
        }
        throw Stop("the popup for $action never showed up.")
    }

    private fun confirm(button: IntArray, model: Mat, action: String) {
        humanPause(0.07, 0.20)
        humanClick(button[0], button[1])
        var clicks = 1
        var neutral = 0
        val start = now()
        var last = start
        var stuck = false
        while (now() - start < SERVER_SECONDS) {
            io.wait(0.01)
            val frame = io.capture()
            if (isFree(frame)) return
            if (now() - last < SECONDS_PER_CLICK) continue
            if (Vision.bestMatch(frame, DIALOG_REGION, model, SCALES).score >= DIALOG_BUTTON_THRESHOLD) {
                if (clicks == 3) { stuck = true; break }
                clicks++
                log("the game ignored the tap for $action, tapping again.")
                humanPause(0.08, 0.22)
                humanClick(button[0], button[1])
            } else if (neutral < 2) {
                neutral++
                humanPause(0.08, 0.22)
                humanClick(NEUTRAL_POINT[0], NEUTRAL_POINT[1], deltaX = 8, deltaY = 8)
            }
            last = now()
        }
        if (!stuck) throw Stop("the game didnt respond for 40 s (loading or internet). check the game.")
        throw Stop("the popup for $action didnt close after the tap.")
    }

    private fun buy(item: Item, yIcon: Int) {
        val action = "buying ${item.name}"
        val (button, frame) = openDialog(intArrayOf(BUY_X, yIcon + DY_BUY), screens.getValue("buy"), DX_BUY, action)
        if (!dialogShows(frame, item)) throw Stop("the buy window doesnt show ${item.name}, so i didnt confirm. check it and buy by hand if needed.")
        confirm(button, screens.getValue("buy"), action)
        val start = now()
        var attempt = 0
        while (now() - start < SERVER_SECONDS) {
            attempt++
            io.wait(0.02)
            val f = io.capture()
            if (isFree(f)) {
                if (!buyButtonActive(f, yIcon)) {
                    purchases[item] = bought(item) + 1
                    log("bought ${item.name}, total ${bought(item)}")
                    humanPause(0.10, 0.26)
                    return
                }
            } else if (attempt == 40 || attempt == 80) {
                humanClick(NEUTRAL_POINT[0], NEUTRAL_POINT[1], deltaX = 8, deltaY = 8)
            }
        }
        throw Stop("couldnt confirm that ${item.name} was bought.")
    }

    // ---------- list ----------

    private fun goToTop(first: Mat): Mat {
        var frame = first
        for (i in 0 until 3) {
            if (atTop(frame)) break
            humanDrag(DRAG_X, DRAG_HIGH, DRAG_LOW)
            frame = stableFrame({ atTop(it) }, LIST_TRIES).first
        }
        return frame
    }

    private fun scrollDown(): Mat {
        var after: Mat = io.capture()
        for (attempt in 0 until 3) {
            if (attempt > 0) {
                log("list didnt reach the end, scrolling again.")
                humanPause(0.10, 0.25)
            }
            humanDrag(DRAG_X, DRAG_LOW, DRAG_HIGH, attempt)
            val (f, arrived) = stableFrame({ atEnd(it) }, LIST_TRIES)
            after = f
            if (arrived) return f
        }
        return after
    }

    private fun sweepList(first: Mat): Mat {
        var frame = first
        val missing = ArrayList(items)
        unseen = missing
        for ((view, seconds) in listOf(SECONDS_LOOKING_TOP, SECONDS_LOOKING_END).withIndex()) {
            requireShop(frame)
            frame = buyWhatShowsUp(frame, missing, seconds)
            if (end != null || missing.isEmpty() || view == 1) return frame
            humanPause(0.10, 0.28)
            frame = scrollDown()
        }
        return frame
    }

    private fun buyWhatShowsUp(first: Mat, missing: MutableList<Item>, seconds: Double): Mat {
        var frame = first
        val start = now()
        var deadline = start + seconds
        while (true) {
            for (item in ArrayList(missing)) {
                var y = findItem(frame, item)
                if (y == null || y + DY_BUY > BUTTON_Y_LIMIT) continue
                frame = firmFrame()
                y = findItem(frame, item) ?: y
                missing.remove(item)
                if (!newList && !buyButtonActive(frame, y)) continue
                val gold = limits.gold
                if (gold != null && goldSpent() + item.price > gold) { end = "gold"; return frame }
                buy(item, y)
                end = goalReached()
                if (end != null) return frame
                frame = firmFrame()
            }
            val t = now()
            if (missing.isEmpty() || t >= deadline || t - start >= SECONDS_UNTIL_STOPPED) return frame
            io.wait(0.02)
            val fresh = io.capture()
            if (Vision.listDiff(frame, fresh) >= LIST_STILL_THRESHOLD) deadline = now() + seconds
            frame = fresh
        }
    }

    private fun checkSeenItems() {
        for (item in items) {
            val n = if (item in unseen) (listsWithoutSeeing[item] ?: 0) + 1 else 0
            listsWithoutSeeing[item] = n
            val max = item.maxUnseen
            if (max != null && n >= max) throw Stop("$n lists in a row without ${item.name}. thats rare, check the game.")
        }
    }

    private fun refresh(before: Mat): Mat {
        requireShop(before)
        humanPause(0.14, 0.36)
        val action = "refreshing"
        val (button, _) = openDialog(REFRESH_BUTTON, screens.getValue("confirm"), DX_CONFIRM, action)
        confirm(button, screens.getValue("confirm"), action)
        val start = now()
        while (now() - start < SERVER_SECONDS) {
            io.wait(0.01)
            val frame = io.capture()
            if (isFree(frame) && Vision.listSimilarity(before, frame) < LIST_OTHER_THRESHOLD) {
                refreshes++
                newList = true
                val settled = stableFrame({ newListReady(it) }, NEW_LIST_TRIES).first
                humanPause(0.15, 0.38)
                restBetweenCycles()
                return settled
            }
        }
        throw Stop("list didnt change for 40 s after refreshing. check your internet and if the game took the skystones.")
    }

    fun run(limits: Limits) {
        this.limits = limits
        resetRestState()
        humanPause(0.25, 0.55)
        var frame = stableFrame().first
        requireShop(frame)
        frame = sweepList(goToTop(frame))
        while (end == null) {
            end = limitReached()
            if (end != null) break
            checkSeenItems()
            frame = refresh(frame)
            val total = limits.refreshes
            log(if (total == null) "refresh $refreshes" else "refresh $refreshes of $total")
            frame = sweepList(frame)
        }
    }

    fun summary(): String {
        val gold = "%,d".format(goldSpent())
        val sb = StringBuilder("refreshes: $refreshes (${refreshes * REFRESH_COST} skystones)")
        for (item in items) sb.append("\n${item.name}: ${bought(item)}")
        sb.append("\ngold spent: $gold")
        return sb.toString()
    }

    // ---------- dry run ----------

    /** Look only: describes what the bot sees, without tapping anything. */
    fun look(frame: Mat): Pair<String, List<IntArray>> {
        val shopModel = screens.getValue("shop")
        val rawShopScore = shopMatchScore(frame)
        val greenVal = Vision.greenFraction(frame, REFRESH_STRIP)
        val isOpen = inShop(frame)

        // Fallback diagnostic if SHOP_REGION or strict threshold misses a visible shop
        val fullScreenShop = if (rawShopScore < SHOP_THRESHOLD) {
            Vision.bestMatch(frame, intArrayOf(0, 0, frame.cols(), frame.rows()), shopModel, SCALES)
        } else null
        val topCoinScore = screens["top"]?.let {
            Vision.bestMatch(frame, COIN_TOP_REGION, it, SCALES).score
        } ?: 0.0

        val shopScore = "%.2f".format(rawShopScore)
        val greenScore = "%.2f".format(greenVal)
        val openText = when {
            isOpen -> "yes"
            rawShopScore >= 0.25 || (fullScreenShop != null && fullScreenShop.score >= 0.45) || greenVal >= REFRESH_ACTIVE_THRESHOLD ->
                "possible (check template/region)"
            else -> "no"
        }

        val sb = StringBuilder("shop open: $openText (shop=$shopScore/$SHOP_THRESHOLD, green=$greenScore/$REFRESH_ACTIVE_THRESHOLD)")
        if (!isOpen && fullScreenShop != null) {
            sb.append("\nshop hint: full=${"%.2f".format(fullScreenShop.score)} @(${fullScreenShop.x},${fullScreenShop.y}), topCoin=${"%.2f".format(topCoinScore)}")
        }

        val marks = ArrayList<IntArray>()
        for ((item, model) in models) {
            val m = Vision.bestMatch(frame, COLUMN_ICONS, model, SCALES)
            val score = "%.2f".format(m.score)
            if (m.score < item.threshold) {
                sb.append("\n${item.name}: not visible (best $score @y=${m.y})")
                if (m.score >= 0.45 && m.y > 0) {
                    marks.add(intArrayOf(BUY_X, m.y + DY_BUY))
                }
                continue
            }
            val state = if (buyButtonActive(frame, m.y)) "active" else "inactive"
            sb.append("\n${item.name}: row y=${m.y}, $score, button $state")
            marks.add(intArrayOf(BUY_X, m.y + DY_BUY))
        }
        return Pair(sb.toString(), marks)
    }
}