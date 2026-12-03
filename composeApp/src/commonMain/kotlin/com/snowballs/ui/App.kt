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
import com.snowballs.net.LocalSession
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
                "Зажми человечка, оттяни палец назад и отпусти. " +
                    "Чем сильнее оттянешь — тем дальше и больнее снежок. В голову — двойной урон!",
                fontSize = 14.sp, color = Color.DarkGray,
            )
            Spacer(Modifier.height(8.dp))

            Button(onClick = { run { lobby.createRoom() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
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

            OutlinedButton(onClick = { onStart(LocalSession()) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Вдвоём на одном телефоне")
            }

            if (busy) CircularProgressIndicator()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
