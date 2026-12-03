package com.snowballs.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.snowballs.net.FirebaseLobby
import com.snowballs.net.GameSession
import com.snowballs.game.Difficulty
import com.snowballs.net.AiSession
import com.snowballs.net.randomId
import kotlinx.coroutines.launch

val Ice = Color(0xFF1E6FB8)
val TeamRed = Color(0xFFE0453A)
val TeamBlue = Color(0xFF2F7BE0)

@Composable
fun App() {
    MaterialTheme(colorScheme = lightColorScheme(primary = Ice)) {
        // id игрока живёт, пока запущено приложение
        val playerId = remember { randomId() }
        val lobby = remember { FirebaseLobby(playerId) }
        var session by remember { mutableStateOf<GameSession?>(null) }
        val scope = rememberCoroutineScope()

        val s = session
        if (s == null) {
            MenuScreen(lobby = lobby, onStart = { session = it })
        } else {
            GameScreen(
                session = s,
                onExit = {
                    scope.launch { runCatching { s.leave() } }
                    session = null
                },
            )
        }
    }
}

@Composable
private fun MenuScreen(lobby: FirebaseLobby, onStart: (GameSession) -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var difficulty by remember { mutableStateOf(Difficulty.NORMAL) }

    fun run(block: suspend () -> GameSession) {
        busy = true; error = null
        scope.launch {
            try { onStart(block()) } catch (e: Throwable) { error = e.message ?: "Ошибка сети" }
            busy = false
        }
    }

    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFFDCEEFF), Color.White)))
            .safeDrawingPadding()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.widthIn(max = 420.dp),
        ) {
            Text("❄ Снежки ❄", fontSize = 42.sp, fontWeight = FontWeight.Black, color = Ice)
            Text(
                "Зажми своего человечка: тащи — он бегает, держи — копится сила, отпусти — снежок летит. " +
                    "Стрелка показывает, куда долетит. В голову — двойной урон!",
                fontSize = 14.sp, color = Color.DarkGray,
            )
            Spacer(Modifier.height(8.dp))

            // --- Против компьютера ---
            Text("Против компьютера", fontWeight = FontWeight.Bold, color = Ice)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Difficulty.entries.forEach { d ->
                    FilterChip(
                        selected = difficulty == d,
                        onClick = { difficulty = d },
                        label = { Text(d.title) },
                    )
                }
            }
            Button(onClick = { onStart(AiSession(difficulty)) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Играть против компьютера")
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))

            // --- Онлайн ---
            Text("Онлайн с другом", fontWeight = FontWeight.Bold, color = Ice)
            OutlinedButton(onClick = { run { lobby.createRoom() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Создать онлайн-игру")
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.uppercase().take(4) },
                    label = { Text("Код комнаты") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { run { lobby.joinRoom(code) } }, enabled = !busy && code.length == 4) {
                    Text("Войти")
                }
            }

            if (busy) CircularProgressIndicator()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
