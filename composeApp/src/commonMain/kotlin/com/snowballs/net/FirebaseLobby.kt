package com.snowballs.net

import com.snowballs.game.Team
import com.snowballs.game.GameEvent
import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.database.DatabaseReference
import dev.gitlive.firebase.database.database
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/*
 * Структура в Realtime Database:
 *
 * rooms/
 *   ABCD/
 *     host:   "<id игрока-хоста>"
 *     guest:  "<id гостя>"        (появляется, когда второй игрок вошёл)
 *     events/
 *       -Nx1...: { type: "move"|"throw", fighter, x, y | dirX, dirY, power, by }
 *       -Nx2...: { ... }
 *
 * Состояние игры (жизни, чей ход, победитель) не хранится —
 * каждый клиент вычисляет его из списка событий через replay().
 */
class FirebaseLobby(private val playerId: String) {

    // Ленивое создание: без настроенного Firebase приложение всё равно запустится,
    // и будет работать режим «вдвоём на одном телефоне».
    private val db by lazy { Firebase.database }

    private fun roomRef(code: String) = try {
        db.reference("rooms/$code")
    } catch (e: Throwable) {
        error("Firebase ещё не настроен — пока доступна игра вдвоём на одном телефоне")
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
    override val myId: String,
    override val myTeam: Team,
) : GameSession {

    override val room: Flow<RoomSnapshot?> = ref.valueEvents.map { snap ->
        if (!snap.exists) return@map null
        val events = snap.child("events").children
            .sortedBy { it.key ?: "" } // push-ключи Firebase идут в порядке времени
            .map { it.value<GameEvent>() }
        RoomSnapshot(
            code = code,
            hostId = snap.child("host").value<String?>() ?: "",
            guestId = snap.child("guest").value<String?>(),
            events = events,
        )
    }

    override suspend fun sendEvent(t: GameEvent) {
        ref.child("events").push().setValue(t.copy(by = myId))
    }

    override suspend fun leave() {
        // Хост удаляет комнату целиком, чтобы не копился мусор
        if (myTeam == Team.HOST) ref.removeValue()
    }
}
