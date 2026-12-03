package com.snowballs.net

import com.snowballs.game.Ball
import com.snowballs.game.FIGHTERS
import com.snowballs.game.Hit
import com.snowballs.game.Pt
import com.snowballs.game.Team
import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.database.ChildEvent
import dev.gitlive.firebase.database.DatabaseReference
import dev.gitlive.firebase.database.database
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/*
 * Онлайн в реальном времени через Firebase Realtime Database:
 *
 * rooms/ABCD/
 *   host, guest           — id игроков
 *   pos/<fighterId>       — {x, y}: позиции человечков (пишет их хозяин ~12 раз в секунду)
 *   balls/<ballId>        — брошенный снежок: чей, откуда, куда, с какой силой
 *   hits/<ballId>         — попадание: решает тот, кто бросил
 *
 * Жизни у обоих считаются из списка hits, поэтому совпадают.
 */

@Serializable
data class NetPos(val x: Double = 0.0, val y: Double = 0.0)

@Serializable
data class NetBall(
    val team: String = "",
    val x: Double = 0.0, val y: Double = 0.0,
    val dirX: Double = 0.0, val dirY: Double = 0.0,
    val power: Double = 0.0,
    val by: String = "",
)

@Serializable
data class NetHit(val target: Int = 0, val damage: Int = 0, val head: Boolean = false, val by: String = "")

class FirebaseLobby(private val playerId: String) {

    // Ленивое создание: без настроенного Firebase приложение всё равно запустится,
    // и будет работать игра против компьютера.
    private val db by lazy { Firebase.database }

    private fun roomRef(code: String) = try {
        db.reference("rooms/$code")
    } catch (e: Throwable) {
        error("Firebase ещё не настроен — пока доступна игра против компьютера")
    }

    suspend fun createRoom(): GameSession {
        repeat(10) {
            val code = randomId(4, "ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
            val ref = roomRef(code)
            if (!ref.valueEvents.first().exists) {
                ref.child("host").setValue(playerId)
                return FirebaseSession(code, ref, playerId, Team.HOST)
            }
        }
        error("Не удалось создать комнату, попробуйте ещё раз")
    }

    suspend fun joinRoom(rawCode: String): GameSession {
        val code = rawCode.trim().uppercase()
        val ref = roomRef(code)
        val snap = ref.valueEvents.first()
        if (!snap.exists) error("Комната $code не найдена")
        val host = snap.child("host").value<String?>()
        val guest = snap.child("guest").value<String?>()
        if (host == playerId) return FirebaseSession(code, ref, playerId, Team.HOST)
        if (guest != null && guest != playerId) error("В комнате уже два игрока")
        ref.child("guest").setValue(playerId)
        return FirebaseSession(code, ref, playerId, Team.GUEST)
    }
}

private class FirebaseSession(
    private val code: String,
    private val ref: DatabaseReference,
    private val myId: String,
    override val myTeam: Team,
) : GameSession {

    override val opponentLabel = "соперник"
    override val judgeAll = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pendingPos = arrayOfNulls<Pt>(FIGHTERS.size)

    init {
        // Отправляем позиции не чаще ~12 раз в секунду
        scope.launch {
            while (isActive) {
                delay(80)
                for (i in pendingPos.indices) {
                    val p = pendingPos[i] ?: continue
                    pendingPos[i] = null
                    runCatching { ref.child("pos/$i").setValue(NetPos(p.x, p.y)) }
                }
            }
        }
    }

    override val status: Flow<SessionStatus> = ref.valueEvents.map { snap ->
        when {
            !snap.exists -> SessionStatus.Gone("Соперник вышел, комната закрыта")
            snap.child("guest").value<String?>() == null -> SessionStatus.Waiting(code)
            else -> SessionStatus.Playing
        }
    }

    override val remote: Flow<Remote> = merge(
        ref.child("pos").valueEvents.transform { snap ->
            for (c in snap.children) {
                val id = c.key?.toIntOrNull() ?: continue
                if (id !in FIGHTERS.indices || FIGHTERS[id].team == myTeam) continue
                val p = c.value<NetPos>()
                emit(Remote.Pos(id, p.x, p.y))
            }
        },
        ref.child("balls").childEvents(ChildEvent.Type.ADDED).mapNotNull { ev ->
            val key = ev.snapshot.key ?: return@mapNotNull null
            val b = ev.snapshot.value<NetBall>()
            val team = Team.entries.firstOrNull { it.name == b.team } ?: return@mapNotNull null
            if (b.by == myId) return@mapNotNull null
            Remote.BallThrown(key, team, b.x, b.y, b.dirX, b.dirY, b.power)
        },
        ref.child("hits").childEvents(ChildEvent.Type.ADDED).mapNotNull { ev ->
            val key = ev.snapshot.key ?: return@mapNotNull null
            val h = ev.snapshot.value<NetHit>()
            Remote.HitMsg(Hit(key, h.target, h.damage, h.head))
        },
    )

    override fun sendPos(id: Int, p: Pt) {
        pendingPos[id] = p
    }

    override fun sendBall(b: Ball) {
        scope.launch {
            runCatching {
                ref.child("balls/${b.id}").setValue(
                    NetBall(b.owner.name, b.x0, b.y0, b.dirX, b.dirY, b.power, myId),
                )
            }
        }
    }

    override fun sendHit(h: Hit) {
        scope.launch {
            runCatching { ref.child("hits/${h.ballId}").setValue(NetHit(h.target, h.damage, h.head, myId)) }
        }
    }

    override suspend fun leave() {
        runCatching {
            if (myTeam == Team.HOST) ref.removeValue() else ref.child("guest").removeValue()
        }
        scope.cancel()
    }
}
