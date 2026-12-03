package com.snowballs.game

import kotlin.math.roundToInt

/*
 * Правила и константы. Игра идёт в реальном времени, без ходов.
 *
 * Координаты "мира": поле 1000 x 1600. Команда HOST (красные) внизу,
 * GUEST (синие) вверху. Гостю поле рисуется перевёрнутым, так что
 * каждый игрок видит свою команду снизу.
 * Вид сверху: большой круг — тело (плечи), маленький круг в центре — голова.
 *
 * Управление: зажал своего человечка — тащишь его по своей половине
 * и одновременно копится сила; отпустил — снежок летит вперёд.
 * Чем больше сила, тем дальше летит и больнее бьёт.
 */

object Field {
    const val W = 1000.0
    const val H = 1600.0
}

const val BODY_R = 58.0
const val HEAD_R = 26.0
const val BALL_R = 14.0
const val MAX_HP = 100
const val HEADSHOT_MULT = 2
const val HALF_MARGIN = 20.0     // отступ от центральной линии
const val CHARGE_TIME = 1.0      // секунд от нуля до полной силы
const val MIN_POWER = 0.15       // слабее — бросок не получается
const val THROW_COOLDOWN = 0.55  // перезарядка человечка, секунд
const val BALL_SPEED = 1900.0    // единиц поля в секунду
const val MOVE_SPEED = 1100.0

enum class Team {
    HOST, GUEST;

    fun other() = if (this == HOST) GUEST else HOST

    /** Куда летят снежки этой команды по оси Y. */
    val forward: Double get() = if (this == HOST) -1.0 else 1.0
}

data class Pt(val x: Double, val y: Double)

data class Fighter(val id: Int, val team: Team, val startX: Double, val startY: Double)

data class SnowPile(val x: Double, val y: Double, val r: Double)

val FIGHTERS: List<Fighter> = listOf(
    Fighter(0, Team.HOST, 200.0, 1320.0),
    Fighter(1, Team.HOST, 500.0, 1410.0),
    Fighter(2, Team.HOST, 800.0, 1320.0),
    Fighter(3, Team.GUEST, 800.0, 280.0),
    Fighter(4, Team.GUEST, 500.0, 190.0),
    Fighter(5, Team.GUEST, 200.0, 280.0),
)

/** Сугробы-укрытия посередине поля: снежок в них застревает. */
val PILES: List<SnowPile> = listOf(
    SnowPile(310.0, 800.0, 62.0),
    SnowPile(690.0, 800.0, 62.0),
)

fun rangeFor(power: Double) = 380.0 + 1150.0 * power

/** Какая сила нужна, чтобы снежок долетел на расстояние d. */
fun powerForDistance(d: Double) = ((d - 380.0) / 1150.0).coerceIn(MIN_POWER, 1.0)

fun damageFor(power: Double, headshot: Boolean): Int {
    val base = (12 + 28 * power).roundToInt()          // 12..40
    return if (headshot) base * HEADSHOT_MULT else base // голова: до 80
}

/** Своя половина поля по Y. */
fun halfRange(team: Team): ClosedFloatingPointRange<Double> {
    val half = Field.H / 2
    return if (team == Team.HOST) {
        (half + BODY_R + HALF_MARGIN)..(Field.H - BODY_R)
    } else {
        BODY_R..(half - BODY_R - HALF_MARGIN)
    }
}
