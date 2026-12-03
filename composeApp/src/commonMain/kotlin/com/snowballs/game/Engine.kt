package com.snowballs.game

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class Ball(
    val id: String,
    val owner: Team,
    val x0: Double,
    val y0: Double,
    val dirX: Double,
    val dirY: Double,
    val power: Double,
    /** Этот клиент решает, попал ли снежок (обычно — тот, кто бросил). */
    val judged: Boolean,
) {
    val range = rangeFor(power)
    var traveled = 0.0
    val x get() = x0 + dirX * traveled
    val y get() = y0 + dirY * traveled
    val progress get() = (traveled / range).coerceIn(0.0, 1.0)
    /** Высота полёта (парабола): чем сильнее бросок, тем выше дуга. */
    val height get() = (40.0 + 90.0 * power) * 4 * progress * (1 - progress)
}

data class Hit(val ballId: String, val target: Int, val damage: Int, val head: Boolean)

class Popup(val x: Double, val y: Double, val text: String, val bad: Boolean) {
    var age = 0.0
}

/** Снежные брызги. z — высота над землёй, падают под действием «гравитации». */
class Particle(
    var x: Double, var y: Double, var z: Double,
    var vx: Double, var vy: Double, var vz: Double,
    var life: Double, val size: Double,
) {
    val maxLife = life
}

/**
 * Состояние боя в реальном времени. Вызывается только с главного потока.
 *
 * myTeam   — кем управляет этот телефон.
 * judgeAll — true против компьютера (всё считаем сами);
 *            false онлайн (попадания своих снежков считаем сами,
 *            а про чужие узнаём из сообщений соперника).
 */
class GameEngine(val myTeam: Team, private val judgeAll: Boolean) {
    val pos = Array(FIGHTERS.size) { Pt(FIGHTERS[it].startX, FIGHTERS[it].startY) }
    val hp = IntArray(FIGHTERS.size) { MAX_HP }
    val cooldown = DoubleArray(FIGHTERS.size)
    val balls = mutableListOf<Ball>()
    val popups = mutableListOf<Popup>()
    val particles = mutableListOf<Particle>()
    var winner: Team? = null
        private set

    // --- для анимации ---
    /** Фаза шага (растёт, пока человечек идёт). */
    val walkPhase = DoubleArray(FIGHTERS.size)
    /** Скорость за последний кадр, единиц/сек. */
    val speed = DoubleArray(FIGHTERS.size)
    /** Сколько ещё секунд показывать «больно». */
    val hurt = DoubleArray(FIGHTERS.size)
    /** Сколько ещё секунд показывать замах после броска. */
    val throwAnim = DoubleArray(FIGHTERS.size)
    /** Отброс от удара: только визуальное смещение по Y, быстро гаснет. */
    val knock = DoubleArray(FIGHTERS.size)
    /** Тряска экрана. */
    var shake = 0.0
        private set
    /** Общее время боя (для снежинок и мигания). */
    var time = 0.0
        private set

    private val prevPos = pos.copyOf()
    private val netTarget = arrayOfNulls<Pt>(FIGHTERS.size)
    private val appliedHits = mutableSetOf<String>()
    private var ballCounter = 0
    private val rnd = Random(42)

    fun alive(id: Int) = hp[id] > 0
    fun canThrow(id: Int) = alive(id) && cooldown[id] <= 0.0 && winner == null
    fun aliveCount(team: Team) = FIGHTERS.count { it.team == team && alive(it.id) }

    /** Двигает человечка к точке (tx, ty) не быстрее speed. true — сдвинулся. */
    fun moveToward(id: Int, tx: Double, ty: Double, dt: Double, speed: Double = MOVE_SPEED): Boolean {
        if (!alive(id) || winner != null) return false
        val p = pos[id]
        val team = FIGHTERS[id].team
        val cx = tx.coerceIn(BODY_R, Field.W - BODY_R)
        val cy = ty.coerceIn(halfRange(team))
        val dx = cx - p.x
        val dy = cy - p.y
        val d = hypot(dx, dy)
        if (d < 0.5) return false
        val step = min(d, speed * dt)
        var nx = p.x + dx / d * step
        var ny = p.y + dy / d * step
        if (blocked(id, nx, ny)) {
            // скользим вдоль препятствия
            when {
                !blocked(id, nx, p.y) -> ny = p.y
                !blocked(id, p.x, ny) -> nx = p.x
                else -> return false
            }
        }
        pos[id] = Pt(nx, ny)
        return true
    }

    /** Нельзя залезать в другого человечка или сугроб (но можно из него выйти). */
    private fun blocked(id: Int, x: Double, y: Double): Boolean {
        val p = pos[id]
        fun bad(cx: Double, cy: Double, r: Double): Boolean {
            val dNew = hypot(x - cx, y - cy)
            return dNew < r && dNew < hypot(p.x - cx, p.y - cy)
        }
        return FIGHTERS.any { it.id != id && alive(it.id) && bad(pos[it.id].x, pos[it.id].y, BODY_R * 2) } ||
            PILES.any { bad(it.x, it.y, it.r + BODY_R) }
    }

    /** Позиция человечка соперника пришла из сети — плавно подтягиваем. */
    fun setRemotePos(id: Int, x: Double, y: Double) {
        netTarget[id] = Pt(x, y)
    }

    fun throwBall(id: Int, power: Double, ballId: String = "b${ballCounter++}"): Ball? {
        if (!canThrow(id) || power < MIN_POWER) return null
        val f = FIGHTERS[id]
        val p = pos[id]
        val dirY = f.team.forward
        val b = Ball(
            id = ballId, owner = f.team,
            x0 = p.x, y0 = p.y + dirY * (BODY_R + BALL_R + 2),
            dirX = 0.0, dirY = dirY, power = power.coerceIn(0.0, 1.0),
            judged = judgeAll || f.team == myTeam,
        )
        balls += b
        cooldown[id] = THROW_COOLDOWN
        throwAnim[id] = 0.25
        return b
    }

    fun addRemoteBall(id: String, owner: Team, x: Double, y: Double, dirX: Double, dirY: Double, power: Double) {
        if (id in appliedHits || balls.any { it.id == id }) return
        balls += Ball(id, owner, x, y, dirX, dirY, power, judged = false)
        // замах у ближайшего человечка соперника
        FIGHTERS.filter { it.team == owner && alive(it.id) }
            .minByOrNull { abs(pos[it.id].x - x) }
            ?.let { throwAnim[it.id] = 0.25 }
    }

    /** Применяет попадание (своё или пришедшее от соперника). Повторы игнорируются. */
    fun applyHit(h: Hit) {
        if (!appliedHits.add(h.ballId)) return
        balls.removeAll { it.id == h.ballId }
        if (h.target !in hp.indices) return
        val team = FIGHTERS[h.target].team
        hp[h.target] = max(0, hp[h.target] - h.damage)
        hurt[h.target] = 0.45
        knock[h.target] = -team.forward * (if (h.head) 34.0 else 22.0) // отбрасывает назад
        shake = max(shake, if (h.head) 0.28 else 0.14)

        val p = pos[h.target]
        splash(p.x, p.y, if (h.head) 70.0 else 40.0, if (h.head) 26 else 16, 1.0)
        val text = if (h.head) "В ГОЛОВУ! −${h.damage}" else "−${h.damage}"
        popups += Popup(p.x, p.y, text, bad = team == myTeam)
        if (!alive(h.target)) {
            popups += Popup(p.x, p.y + 60, "Засыпан!", bad = team == myTeam)
            splash(p.x, p.y, 20.0, 30, 1.4)
        }
        if (winner == null) {
            winner = when {
                aliveCount(Team.GUEST) == 0 -> Team.HOST
                aliveCount(Team.HOST) == 0 -> Team.GUEST
                else -> null
            }
        }
    }

    private fun splash(x: Double, y: Double, z: Double, count: Int, force: Double) {
        repeat(count) {
            val a = rnd.nextDouble() * 6.2832
            val v = (80 + rnd.nextDouble() * 260) * force
            particles += Particle(
                x, y, z,
                cos(a) * v, sin(a) * v * 0.6, 150 + rnd.nextDouble() * 350 * force,
                life = 0.4 + rnd.nextDouble() * 0.5, size = 4 + rnd.nextDouble() * 7,
            )
        }
    }

    /** Шаг симуляции. Возвращает попадания, которые решил этот клиент (их надо отправить сопернику). */
    fun update(dt: Double): List<Hit> {
        time += dt
        for (i in cooldown.indices) {
            cooldown[i] = max(0.0, cooldown[i] - dt)
            hurt[i] = max(0.0, hurt[i] - dt)
            throwAnim[i] = max(0.0, throwAnim[i] - dt)
            knock[i] *= max(0.0, 1 - dt * 9) // резко гаснет
        }
        shake = max(0.0, shake - dt)

        val k = min(1.0, dt * 14)
        for (i in netTarget.indices) {
            val t = netTarget[i] ?: continue
            val p = pos[i]
            pos[i] = Pt(p.x + (t.x - p.x) * k, p.y + (t.y - p.y) * k)
        }

        // анимация шага по фактическому перемещению
        for (i in pos.indices) {
            val d = hypot(pos[i].x - prevPos[i].x, pos[i].y - prevPos[i].y)
            speed[i] = if (dt > 0) d / dt else 0.0
            walkPhase[i] += d * 0.06
            prevPos[i] = pos[i]
        }

        popups.forEach { it.age += dt }
        popups.removeAll { it.age > 1.2 }

        // брызги: летят, падают, тают
        val pi = particles.iterator()
        while (pi.hasNext()) {
            val p = pi.next()
            p.life -= dt
            if (p.life <= 0) { pi.remove(); continue }
            p.vz -= 1400 * dt
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.z += p.vz * dt
            if (p.z < 0) { p.z = 0.0; p.vz = 0.0; p.vx *= 0.5; p.vy *= 0.5 }
        }

        val hits = mutableListOf<Hit>()
        val iter = balls.iterator()
        while (iter.hasNext()) {
            val b = iter.next()
            b.traveled += BALL_SPEED * dt
            val x = b.x
            val y = b.y
            val pile = PILES.firstOrNull { pile -> hypot(x - pile.x, y - pile.y) < pile.r + BALL_R }
            if (pile != null) { splash(x, y, 50.0, 14, 0.9); iter.remove(); continue }
            val landed = b.traveled >= b.range || x < 0 || x > Field.W || y < 0 || y > Field.H
            if (landed) { splash(x, y, 0.0, 8, 0.6); iter.remove(); continue }
            if (!b.judged) continue

            val target = FIGHTERS.firstOrNull { f ->
                f.team != b.owner && alive(f.id) && hypot(x - pos[f.id].x, y - pos[f.id].y) < BODY_R + BALL_R
            } ?: continue
            // Насколько близко линия полёта проходит от центра (головы)
            val tp = pos[target.id]
            val lateral = abs((tp.x - b.x0) * b.dirY - (tp.y - b.y0) * b.dirX)
            val head = lateral <= HEAD_R + BALL_R
            hits += Hit(b.id, target.id, damageFor(b.power, head), head)
            iter.remove()
        }
        hits.forEach { h -> applyHit(h) }
        return hits
    }
}
