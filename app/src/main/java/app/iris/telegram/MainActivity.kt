package app.iris.telegram

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val IrisBg = Color(0xFF101019)
private val IrisPanel = Color(0xFF1B1B29)
private val IrisAccent = Color(0xFF9B78FF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { IrisApp() }
    }
}

private data class DemoChat(val title: String, val preview: String, val time: String)

@Composable
private fun IrisApp() {
    var tab by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    val chats = remember {
        listOf(
            DemoChat("Избранное", "Личные заметки и файлы", "19:42"),
            DemoChat("Iris — новости", "Обновления приложения", "18:20"),
            DemoChat("Telegram", "Здесь появятся реальные чаты после подключения TDLib", "вчера")
        )
    }
    MaterialTheme(colorScheme = darkColorScheme(primary = IrisAccent, background = IrisBg,
        surface = IrisPanel, onBackground = Color.White, onSurface = Color.White)) {
        Scaffold(containerColor = IrisBg, bottomBar = {
            NavigationBar(containerColor = IrisPanel) {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.Chat, contentDescription = null) }, label = { Text("Чаты") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.Contacts, contentDescription = null) }, label = { Text("Контакты") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) }, label = { Text("Настройки") })
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
                Spacer(Modifier.height(22.dp))
                Text("IRIS", color = IrisAccent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(when (tab) { 0 -> "Сообщения"; 1 -> "Контакты"; else -> "Настройки" },
                    color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(18.dp))
                when (tab) {
                    0 -> {
                        OutlinedTextField(value = query, onValueChange = { query = it },
                            modifier = Modifier.fillMaxWidth(), placeholder = { Text("Поиск чатов") },
                            singleLine = true, shape = RoundedCornerShape(16.dp))
                        Spacer(Modifier.height(12.dp))
                        Surface(color = IrisPanel, shape = RoundedCornerShape(14.dp)) {
                            Text("Демонстрационный режим · Telegram ещё не подключён",
                                modifier = Modifier.padding(14.dp), color = Color(0xFFFFD18A), fontSize = 12.sp)
                        }
                        LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
                            items(chats.filter { it.title.contains(query, true) || it.preview.contains(query, true) }) { chat ->
                                Row(Modifier.fillMaxWidth().clickable { }.padding(vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(48.dp).background(IrisAccent.copy(alpha = .2f),
                                        RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                                        Text(chat.title.take(1), color = IrisAccent, fontWeight = FontWeight.Bold)
                                    }
                                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                        Text(chat.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                                        Text(chat.preview, color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                                    }
                                    Text(chat.time, color = Color.Gray, fontSize = 11.sp)
                                }
                                HorizontalDivider(color = Color.White.copy(alpha = .06f))
                            }
                        }
                    }
                    1 -> Text("Контакты появятся после подключения Telegram.", color = Color.LightGray)
                    else -> {
                        SettingRow("Тема", "Тёмная")
                        SettingRow("Папки чатов", "Будут доступны после подключения Telegram")
                        SettingRow("Подключение без VPN", "Зависит от доступности Telegram в сети")
                        SettingRow("Версия", "0.1.0 · предварительная сборка")
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingRow(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = Color.LightGray, fontSize = 12.sp)
    }
    HorizontalDivider(color = Color.White.copy(alpha = .06f))
}
