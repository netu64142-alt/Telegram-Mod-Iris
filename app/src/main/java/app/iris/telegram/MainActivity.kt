package app.iris.telegram

import android.os.Bundle
import android.graphics.BitmapFactory
import android.content.Intent
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.text.SimpleDateFormat
import android.os.Build
import android.view.WindowManager
import android.widget.Toast
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class IrisPalette(val bg: Color, val panel: Color, val accent: Color, val outgoing: Color, val incoming: Color)
private val IrisPaletteLocal = androidx.compose.runtime.staticCompositionLocalOf {
    IrisPalette(Color(0xFF101019), Color(0xFF1B1B29), Color(0xFF9B78FF), Color(0xFF46366C), Color(0xFF1B1B29))
}

class MainActivity : FragmentActivity() {
    var appLockEnabled by mutableStateOf(false)
        private set
    var appUnlocked by mutableStateOf(true)
        private set
    private var biometricPromptActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lockPreferenceExists = IrisSecureStore.contains(this, "app_lock_enabled")
        val storedLockPreference = IrisSecureStore.get(this, "app_lock_enabled")
        // If a stored lock flag cannot be authenticated/decrypted, fail closed.
        appLockEnabled = if (lockPreferenceExists) storedLockPreference != "false" else false
        appUnlocked = !appLockEnabled
        TdLibManager.setNotificationsEnabled(IrisSecureStore.get(this, "notifications_enabled") == "true")
        TdLibManager.setAppInForeground(true)
        if (lockPreferenceExists && storedLockPreference == null) {
            Toast.makeText(this, "Не удалось проверить настройку защиты. Iris заблокирован до подтверждения личности.", Toast.LENGTH_LONG).show()
        }
        // Prevent screenshots, screen recording, and sensitive task snapshots in Recents.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        enableEdgeToEdge()
        setContent {
            IrisApp(
                locked = appLockEnabled && !appUnlocked,
                appLockEnabled = appLockEnabled,
                onUnlock = { showBiometricPrompt() },
                onAppLockChange = { updateAppLockEnabled(it) }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        TdLibManager.setAppInForeground(true)
    }

    // Do not launch BiometricPrompt automatically from onResume. A cancelled prompt
    // must leave the explicit unlock screen visible instead of immediately reopening it.
    override fun onPause() {
        TdLibManager.setAppInForeground(false)
        if (appLockEnabled && !biometricPromptActive) appUnlocked = false
        super.onPause()
    }

    private fun updateAppLockEnabled(enabled: Boolean) {
        if (enabled) {
            val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            } else {
                BiometricManager.Authenticators.BIOMETRIC_WEAK
            }
            val availability = BiometricManager.from(this).canAuthenticate(authenticators)
            if (availability != BiometricManager.BIOMETRIC_SUCCESS) {
                Toast.makeText(this, "Настройте отпечаток, распознавание лица или блокировку экрана телефона", Toast.LENGTH_LONG).show()
                return
            }
        }
        runCatching { IrisSecureStore.put(this, "app_lock_enabled", enabled.toString()) }
            .onFailure {
                Toast.makeText(this, "Не удалось сохранить настройку защиты", Toast.LENGTH_LONG).show()
                return
            }
        appLockEnabled = enabled
        if (!enabled) appUnlocked = true
        Toast.makeText(this, if (enabled) "Защита Iris включена" else "Защита Iris выключена", Toast.LENGTH_SHORT).show()
    }

    private fun showBiometricPrompt() {
        if (!appLockEnabled || appUnlocked || biometricPromptActive || isFinishing) return
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        }
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(this, "Биометрия или блокировка экрана недоступна", Toast.LENGTH_LONG).show()
            return
        }
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                biometricPromptActive = false
                appUnlocked = true
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                biometricPromptActive = false
                appUnlocked = false
            }
        })
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Разблокировать Iris")
            .setSubtitle("Подтвердите личность, чтобы открыть приложение")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(authenticators)
        } else {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                .setNegativeButtonText("Отмена")
        }
        biometricPromptActive = true
        try {
            prompt.authenticate(builder.build())
        } catch (error: Exception) {
            biometricPromptActive = false
            appUnlocked = false
            Toast.makeText(
                this,
                "Не удалось открыть окно разблокировки: ${error.message ?: "ошибка"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}

@Composable
private fun IrisApp(
    locked: Boolean,
    appLockEnabled: Boolean,
    onUnlock: () -> Unit,
    onAppLockChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("iris_private", android.content.Context.MODE_PRIVATE) }
    fun loadApiCredential(name: String): String {
        // If an encrypted entry exists but cannot be authenticated/decrypted, fail closed.
        // Never fall back to a legacy plaintext value or a build-time embedded secret.
        if (IrisSecureStore.contains(context, name)) {
            val decrypted = IrisSecureStore.get(context, name) ?: return ""
            // If an earlier migration encrypted the value but failed to remove its old
            // plaintext copy, retry that cleanup only after authenticated decryption.
            if (prefs.contains(name)) runCatching { prefs.edit().remove(name).commit() }
            return decrypted
        }
        val legacyValue = prefs.getString(name, null)
        if (!legacyValue.isNullOrBlank()) {
            return runCatching {
                IrisSecureStore.put(context, name, legacyValue)
                check(prefs.edit().remove(name).commit()) { "Не удалось удалить старые незашифрованные данные" }
                legacyValue
            }.getOrElse {
                Toast.makeText(context, "Не удалось безопасно перенести настройки. Повторите запуск после проверки хранилища.", Toast.LENGTH_LONG).show()
                ""
            }
        }
        return ""
    }
    val savedApiId = remember { loadApiCredential("api_id") }
    var savedApiHash by remember { mutableStateOf(loadApiCredential("api_hash")) }
    var apiId by remember { mutableStateOf(savedApiId) }
    var apiHash by remember { mutableStateOf(savedApiHash) }
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var emailCode by remember { mutableStateOf("") }
    var firstName by remember { mutableStateOf("") }
    var lastName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var messageText by remember { mutableStateOf("") }
    var selectedChat by remember { mutableStateOf<IrisChat?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf("Чаты") }
    var hideReadReceipts by remember { mutableStateOf(IrisSecureStore.get(context, "hide_read_receipts") == "true") }
    var messageFontSize by remember {
        mutableStateOf(IrisSecureStore.get(context, "message_font_size")?.toFloatOrNull()?.coerceIn(12f, 22f) ?: 16f)
    }
    var telegramStyle by remember {
        mutableStateOf(IrisSecureStore.get(context, "telegram_style") == "true")
    }
    var customTheme by remember {
        mutableStateOf(IrisSecureStore.get(context, "custom_theme") ?: "violet")
    }
    var compactChats by remember { mutableStateOf(IrisSecureStore.get(context, "compact_chats") == "true") }
    var showChatPreviews by remember { mutableStateOf(IrisSecureStore.get(context, "show_chat_previews") != "false") }
    var notificationsEnabled by remember { mutableStateOf(IrisSecureStore.get(context, "notifications_enabled") == "true") }
    val palette = when {
        telegramStyle -> IrisPalette(Color(0xFF0E1621), Color(0xFF17212B), Color(0xFF3390EC), Color(0xFF2B5278), Color(0xFF182533))
        customTheme == "blue" -> IrisPalette(Color(0xFF101820), Color(0xFF1B2936), Color(0xFF4DA3FF), Color(0xFF244C73), Color(0xFF1B2936))
        customTheme == "green" -> IrisPalette(Color(0xFF101A17), Color(0xFF1B2B24), Color(0xFF42C98A), Color(0xFF245B43), Color(0xFF1B2B24))
        customTheme == "pink" -> IrisPalette(Color(0xFF1A111A), Color(0xFF2A1B2A), Color(0xFFFF79B8), Color(0xFF693451), Color(0xFF2A1B2A))
        else -> IrisPalette(Color(0xFF101019), Color(0xFF1B1B29), Color(0xFF9B78FF), Color(0xFF46366C), Color(0xFF1B1B29))
    }
    val auth by TdLibManager.authState.collectAsState()
    val chats by TdLibManager.chats.collectAsState()
    val chatsLoaded by TdLibManager.chatsLoaded.collectAsState()
    val messages by TdLibManager.messages.collectAsState()
    val messagesLoaded by TdLibManager.messagesLoaded.collectAsState()
    val contacts by TdLibManager.contacts.collectAsState()
    val contactsLoaded by TdLibManager.contactsLoaded.collectAsState()
    val profile by TdLibManager.profile.collectAsState()
    val accounts by TdLibManager.accounts.collectAsState()
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            runCatching { IrisSecureStore.put(context, "notifications_enabled", "true") }
                .onSuccess {
                    notificationsEnabled = true
                    TdLibManager.setNotificationsEnabled(true)
                }
                .onFailure { Toast.makeText(context, "Не удалось сохранить настройку уведомлений", Toast.LENGTH_LONG).show() }
        } else {
            Toast.makeText(context, "Разрешение на уведомления не выдано", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        val id = savedApiId.toIntOrNull() ?: 0
        if (id > 0 && savedApiHash.isNotBlank()) {
            val accountKey = IrisSecureStore.get(context, "active_account_key") ?: "default"
            TdLibManager.start(context, id, savedApiHash, accountKey)
            savedApiHash = ""
            apiHash = ""
        }
    }
    BackHandler(enabled = selectedChat != null || showSettings || selectedTab != "Чаты") {
        if (selectedChat != null) selectedChat = null else if (showSettings) showSettings = false else selectedTab = "Чаты"
    }

    androidx.compose.runtime.CompositionLocalProvider(IrisPaletteLocal provides palette) {
    MaterialTheme(colorScheme = darkColorScheme(primary = palette.accent, background = palette.bg,
        surface = palette.panel, onBackground = Color.White, onSurface = Color.White)) {
        Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), color = palette.bg) {
            when {
                locked -> LockScreen(onUnlock)
                selectedChat != null && auth is IrisAuthState.Ready -> {
                    val chat = selectedChat!!
                    LaunchedEffect(chat.id, hideReadReceipts) {
                        TdLibManager.openChat(chat.id, markAsRead = !hideReadReceipts)
                    }
                    ChatScreen(chat, messages, messagesLoaded, messageText, messageFontSize, { messageText = it }, {
                        val outgoing = messageText.trim()
                        if (outgoing.isNotEmpty()) {
                            TdLibManager.sendMessage(chat.id, outgoing) { error ->
                                if (error == null) {
                                    if (selectedChat?.id == chat.id && messageText.trim() == outgoing) messageText = ""
                                } else Toast.makeText(context, "Не удалось отправить сообщение: $error", Toast.LENGTH_LONG).show()
                            }
                        }
                    }, { body, sendAt ->
                        TdLibManager.scheduleMessage(chat.id, body, sendAt) { error ->
                            if (error == null) {
                                if (selectedChat?.id == chat.id && messageText.trim() == body.trim()) messageText = ""
                                Toast.makeText(context, "Сообщение добавлено в запланированные", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Не удалось запланировать: $error", Toast.LENGTH_LONG).show()
                            }
                        }
                    }, { selectedChat = null })
                }
                auth is IrisAuthState.Ready -> Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        when (selectedTab) {
                            "Чаты" -> ChatListScreen(chats, chatsLoaded, compactChats, showChatPreviews, { selectedChat = it }, { selectedTab = "Настройки" })
                            "Контакты" -> ContactsTabScreen(contacts, contactsLoaded, { userId ->
                                TdLibManager.openContact(userId) { chat -> if (chat != null) selectedChat = chat }
                            }, { TdLibManager.refreshAccountData() })
                            "Настройки" -> SettingsScreen(
                                appLockEnabled, onAppLockChange, hideReadReceipts,
                                { enabled -> runCatching { IrisSecureStore.put(context, "hide_read_receipts", enabled.toString()) }
                                    .onSuccess { hideReadReceipts = enabled }
                                    .onFailure { Toast.makeText(context, "Не удалось сохранить настройку приватности", Toast.LENGTH_LONG).show() } },
                                messageFontSize, compactChats, showChatPreviews, telegramStyle, customTheme,
                                { enabled -> runCatching { IrisSecureStore.put(context, "telegram_style", enabled.toString()) }
                                    .onSuccess { telegramStyle = enabled }
                                    .onFailure { Toast.makeText(context, "Не удалось сохранить оформление", Toast.LENGTH_LONG).show() } },
                                { theme -> runCatching { IrisSecureStore.put(context, "custom_theme", theme) }
                                    .onSuccess { customTheme = theme }
                                    .onFailure { Toast.makeText(context, "Не удалось сохранить тему", Toast.LENGTH_LONG).show() } },
                                { size -> val safe = size.coerceIn(12f, 22f)
                                    runCatching { IrisSecureStore.put(context, "message_font_size", safe.toString()) }
                                        .onSuccess { messageFontSize = safe }
                                        .onFailure { Toast.makeText(context, "Не удалось сохранить размер текста", Toast.LENGTH_LONG).show() } },
                                { enabled -> runCatching { IrisSecureStore.put(context, "compact_chats", enabled.toString()) }.onSuccess { compactChats = enabled }.onFailure { Toast.makeText(context, "Не удалось сохранить настройку", Toast.LENGTH_LONG).show() } },
                                { enabled -> runCatching { IrisSecureStore.put(context, "show_chat_previews", enabled.toString()) }.onSuccess { showChatPreviews = enabled }.onFailure { Toast.makeText(context, "Не удалось сохранить настройку", Toast.LENGTH_LONG).show() } },
                                {
                                    TdLibManager.optimizeMediaCache { error ->
                                        Toast.makeText(context, error?.let { "Не удалось очистить кэш: $it" } ?: "Кэш Telegram оптимизирован", Toast.LENGTH_LONG).show()
                                    }
                                },
                                notificationsEnabled,
                                { enabled ->
                                    if (enabled && Build.VERSION.SDK_INT >= 33 &&
                                        ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                                    ) {
                                        notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        runCatching { IrisSecureStore.put(context, "notifications_enabled", enabled.toString()) }
                                            .onSuccess {
                                                notificationsEnabled = enabled
                                                TdLibManager.setNotificationsEnabled(enabled)
                                            }
                                            .onFailure { Toast.makeText(context, "Не удалось сохранить настройку уведомлений", Toast.LENGTH_LONG).show() }
                                    }
                                },
                                accounts,
                                {
                                    messageText = ""
                                    selectedChat = null
                                    val savedId = IrisSecureStore.get(context, "api_id")?.toIntOrNull() ?: 0
                                    val savedHash = IrisSecureStore.get(context, "api_hash").orEmpty()
                                    TdLibManager.addAccount(context, savedId, savedHash)
                                },
                                { key ->
                                    messageText = ""
                                    selectedChat = null
                                    val savedId = IrisSecureStore.get(context, "api_id")?.toIntOrNull() ?: 0
                                    val savedHash = IrisSecureStore.get(context, "api_hash").orEmpty()
                                    TdLibManager.switchAccount(context, key, savedId, savedHash)
                                },
                                { key ->
                                    TdLibManager.removeAccount(context, key) { error ->
                                        Toast.makeText(context, error?.let { "Не удалось удалить аккаунт: $it" } ?: "Локальные данные аккаунта удалены", Toast.LENGTH_LONG).show()
                                    }
                                },
                                { selectedTab = "Чаты" }
                            )
                            else -> ProfileTabScreen(profile, { selectedTab = "Настройки" }, { selectedTab = "Чаты" }, { TdLibManager.refreshAccountData() })
                        }
                    }
                    TelegramBottomBar(selectedTab) { selectedTab = it }
                }
                auth is IrisAuthState.WaitingPhone -> AuthInputScreen(
                    title = "Вход в Telegram",
                    subtitle = "Введите номер телефона в международном формате.",
                    value = phone, onValue = { phone = it }, button = "Продолжить",
                    keyboard = KeyboardType.Phone, onSubmit = { TdLibManager.submitPhone(phone) }
                )
                auth is IrisAuthState.WaitingCode -> AuthInputScreen(
                    title = "Код подтверждения",
                    subtitle = "Введите код, который Telegram отправил вам.",
                    value = code, onValue = { code = it }, button = "Подтвердить",
                    keyboard = KeyboardType.Number, onSubmit = { val entered = code; code = ""; TdLibManager.submitCode(entered) }
                )
                auth is IrisAuthState.WaitingEmailAddress -> AuthInputScreen(
                    title = "Электронная почта",
                    subtitle = "Введите адрес электронной почты для подтверждения входа.",
                    value = email, onValue = { email = it }, button = "Продолжить",
                    keyboard = KeyboardType.Email, onSubmit = { TdLibManager.submitEmailAddress(email) }
                )
                auth is IrisAuthState.WaitingEmailCode -> AuthInputScreen(
                    title = "Код из почты",
                    subtitle = "Введите код, отправленный Telegram на вашу почту.",
                    value = emailCode, onValue = { emailCode = it }, button = "Подтвердить",
                    keyboard = KeyboardType.Number, onSubmit = { val entered = emailCode; emailCode = ""; TdLibManager.submitEmailCode(entered) }
                )
                auth is IrisAuthState.WaitingRegistration -> RegistrationScreen(
                    firstName, { firstName = it }, lastName, { lastName = it }
                ) { TdLibManager.registerUser(firstName, lastName) }
                auth is IrisAuthState.WaitingPassword -> AuthInputScreen(
                    title = "Облачный пароль",
                    subtitle = "Введите пароль двухэтапной проверки Telegram.",
                    value = password, onValue = { password = it }, button = "Войти",
                    keyboard = KeyboardType.Password, onSubmit = { val entered = password; password = ""; TdLibManager.submitPassword(entered) },
                    secret = true
                )
                auth is IrisAuthState.Error -> ErrorScreen((auth as IrisAuthState.Error).message) { TdLibManager.dismissError() }
                auth is IrisAuthState.Connecting -> LoadingScreen()
                else -> ApiCredentialsScreen(apiId, { apiId = it }, apiHash, { apiHash = it }) {
                    val id = apiId.trim().toIntOrNull()
                    if (id != null && id > 0 && apiHash.isNotBlank()) {
                        val enteredHash = apiHash.trim()
                        runCatching {
                            IrisSecureStore.put(context, "api_id", id.toString())
                            IrisSecureStore.put(context, "api_hash", enteredHash)
                        }.onSuccess {
                            TdLibManager.start(context, id, enteredHash)
                            apiHash = ""
                        }.onFailure {
                            Toast.makeText(context, "Не удалось безопасно сохранить API-данные: ${it.message ?: "ошибка"}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun ApiCredentialsScreen(
    apiId: String, onApiId: (String) -> Unit,
    apiHash: String, onApiHash: (String) -> Unit,
    onContinue: () -> Unit
) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("IRIS", color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text("Подключение Telegram", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text("Для подключения нужны API-данные Telegram. Получите их на my.telegram.org → API development tools. Они сохраняются в зашифрованном виде на этом устройстве.", color = Color.LightGray)
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(apiId, onApiId, Modifier.fillMaxWidth(), label = { Text("API ID") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(apiHash, onApiHash, Modifier.fillMaxWidth(), label = { Text("API Hash") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Spacer(Modifier.height(18.dp))
        Button(onClick = onContinue, Modifier.fillMaxWidth(), enabled = apiId.toIntOrNull()?.let { it > 0 } == true && apiHash.isNotBlank()) {
            Text("Подключить")
        }
        TextButton(onClick = { uriHandler.openUri("https://my.telegram.org/apps") }) {
            Text("Открыть my.telegram.org")
        }
    }
}

@Composable
private fun AuthInputScreen(
    title: String, subtitle: String, value: String, onValue: (String) -> Unit,
    button: String, keyboard: KeyboardType, onSubmit: () -> Unit, secret: Boolean = false
) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("IRIS", color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.Bold)
        Text(title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(subtitle, color = Color.LightGray)
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(
            value = value, onValueChange = onValue, modifier = Modifier.fillMaxWidth(),
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onSubmit, Modifier.fillMaxWidth(), enabled = value.isNotBlank()) { Text(button) }
    }
}

@Composable
private fun RegistrationScreen(
    firstName: String, onFirstName: (String) -> Unit,
    lastName: String, onLastName: (String) -> Unit,
    onSubmit: () -> Unit
) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("Создание аккаунта", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Введите имя и фамилию для нового аккаунта Telegram.", color = Color.LightGray)
        Spacer(Modifier.height(18.dp))
        OutlinedTextField(firstName, onFirstName, Modifier.fillMaxWidth(), label = { Text("Имя") }, singleLine = true)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(lastName, onLastName, Modifier.fillMaxWidth(), label = { Text("Фамилия (необязательно)") }, singleLine = true)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onSubmit, Modifier.fillMaxWidth(), enabled = firstName.isNotBlank()) { Text("Создать аккаунт") }
    }
}

@Composable
private fun LoadingScreen() {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CircularProgressIndicator(color = IrisPaletteLocal.current.accent)
        Spacer(Modifier.height(14.dp))
        Text("Подключение к Telegram…", color = Color.White)
    }
}

@Composable
private fun ErrorScreen(message: String, onDismiss: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("Не удалось подключиться", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(message, color = Color.LightGray)
        Spacer(Modifier.height(12.dp))
        Text("Проверьте интернет и данные входа. Если Telegram недоступен в вашей сети, приложение не сможет обойти блокировку.", color = Color.Gray, fontSize = 13.sp)
        Spacer(Modifier.height(18.dp))
        Button(onClick = onDismiss, Modifier.fillMaxWidth()) { Text("Вернуться") }
    }
}

@Composable
private fun ChatListScreen(
    chats: List<IrisChat>,
    chatsLoaded: Boolean,
    compactChats: Boolean,
    showChatPreviews: Boolean,
    onSelect: (IrisChat) -> Unit,
    onOpenSettings: () -> Unit
) {
    val palette = IrisPaletteLocal.current
    val telegramUi = palette.accent == Color(0xFF3390EC)
    var query by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("Все") }
    val folders = listOf("Все", "Личные", "Группы", "Каналы")
    val visibleChats = chats.filter { (folder == "Все" || it.kind == folder) && (query.isBlank() || it.title.contains(query, true) || it.lastMessage.contains(query, true)) }
    Column(Modifier.fillMaxSize().padding(horizontal = if (telegramUi) 0.dp else 18.dp)) {
        Spacer(Modifier.height(if (telegramUi) 8.dp else 22.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = if (telegramUi) 16.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("◉", color = palette.accent, fontSize = 26.sp)
            Text(if (telegramUi) "Telegram" else "IRIS", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(start = 10.dp))
            TextButton(onClick = onOpenSettings) { Text("⋮", color = Color.White, fontSize = 25.sp) }
        }
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = if (telegramUi) 12.dp else 0.dp), placeholder = { Text("⌕  Поиск чатов") }, singleLine = true)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.padding(horizontal = if (telegramUi) 12.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            folders.forEach { item ->
                FilterChip(selected = folder == item, onClick = { folder = item }, label = { Text(item) })
            }
        }
        when {
            chats.isEmpty() && !chatsLoaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = IrisPaletteLocal.current.accent)
                    Spacer(Modifier.height(12.dp))
                    Text("Загрузка чатов…", color = Color.LightGray)
                }
            }
            visibleChats.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (chats.isEmpty()) "Пока нет чатов" else "Ничего не найдено", color = Color.LightGray)
            }
            else -> LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
                items(visibleChats, key = { it.id }) { chat ->
                    Row(Modifier.fillMaxWidth().clickable { onSelect(chat) }.padding(horizontal = if (telegramUi) 16.dp else 0.dp, vertical = if (compactChats) 5.dp else if (telegramUi) 8.dp else 13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(if (telegramUi) 52.dp else 48.dp).background(palette.accent.copy(alpha = .2f), RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
                            Text(chat.title.trim().split(Regex("\\s+")).take(2).joinToString("") { it.take(1) }.uppercase().ifBlank { "?" }, color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(chat.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                            if (showChatPreviews) Text(chat.lastMessage.ifBlank { " " }, color = Color.LightGray, fontSize = 12.sp, maxLines = 1)
                        }
                        if (chat.unreadCount > 0) {
                            Box(
                                Modifier.background(palette.accent, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    HorizontalDivider(color = Color.White.copy(alpha = .06f))
                }
            }
        }
    }
}

@Composable
private fun TelegramBottomBar(selectedTab: String, onSelect: (String) -> Unit) {
    val palette = IrisPaletteLocal.current
    val items = listOf(
        Triple("Чаты", Icons.Default.ChatBubbleOutline, "Чаты"),
        Triple("Контакты", Icons.Default.Contacts, "Контакты"),
        Triple("Настройки", Icons.Default.Settings, "Настройки"),
        Triple("Профиль", Icons.Default.Person, "Профиль")
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)
        .background(palette.panel.copy(alpha = .97f), RoundedCornerShape(34.dp))
        .padding(6.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        items.forEach { (label, icon, description) ->
            val active = selectedTab == label
            Column(Modifier.weight(1f).clip(RoundedCornerShape(28.dp))
                .background(if (active) palette.accent.copy(alpha = .18f) else Color.Transparent)
                .clickable { onSelect(label) }.padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, contentDescription = description, tint = if (active) palette.accent else Color.White, modifier = Modifier.size(23.dp))
                Text(label, color = if (active) palette.accent else Color.White, fontSize = 11.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun ContactsTabScreen(
    contacts: List<IrisContact>,
    loaded: Boolean,
    onOpen: (Long) -> Unit,
    onRefresh: () -> Unit
) {
    val palette = IrisPaletteLocal.current
    var query by remember { mutableStateOf("") }
    val visible = contacts.filter { it.name.contains(query, true) || it.username.contains(query, true) || it.phone.contains(query, true) }
    Column(Modifier.fillMaxSize().background(palette.bg).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Контакты", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onRefresh) { Text("Обновить", color = palette.accent) }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = { Text("Поиск контактов") }, singleLine = true)
        Spacer(Modifier.height(8.dp))
        when {
            !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = palette.accent) }
            visible.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (contacts.isEmpty()) "Контактов пока нет" else "Ничего не найдено", color = Color.LightGray)
            }
            else -> LazyColumn {
                items(visible, key = { it.id }) { contact ->
                    Row(Modifier.fillMaxWidth().clickable { onOpen(contact.id) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).background(palette.panel, RoundedCornerShape(50)), contentAlignment = Alignment.Center) {
                            Text(contact.name.take(1).uppercase(), color = palette.accent, fontWeight = FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(contact.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text(listOf(contact.username.takeIf { it.isNotBlank() }?.let { "@$it" }, contact.phone.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · ").ifBlank { "Telegram" }, color = Color.LightGray, fontSize = 13.sp)
                        }
                    }
                    HorizontalDivider(color = Color.White.copy(alpha = .06f))
                }
            }
        }
    }
}

@Composable
private fun ProfileTabScreen(
    profile: IrisProfile?,
    onOpenSettings: () -> Unit,
    onOpenChats: () -> Unit,
    onRefresh: () -> Unit
) {
    val palette = IrisPaletteLocal.current
    Column(Modifier.fillMaxSize().background(palette.bg).padding(20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Профиль", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onRefresh) { Text("Обновить", color = palette.accent) }
        }
        Spacer(Modifier.height(28.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(104.dp).background(palette.panel, RoundedCornerShape(60.dp)), contentAlignment = Alignment.Center) {
                    Text(profile?.name?.take(1)?.uppercase() ?: "?", color = palette.accent, fontSize = 48.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(12.dp))
                Text(profile?.name ?: "Загрузка профиля…", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                if (profile?.isPremium == true) Text("Telegram Premium", color = palette.accent, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(28.dp))
        Column(Modifier.fillMaxWidth().background(palette.panel, RoundedCornerShape(18.dp)).padding(16.dp)) {
            Text("Телефон", color = Color.LightGray, fontSize = 12.sp)
            Text(profile?.phone?.takeIf { it.isNotBlank() } ?: "Не указан", color = Color.White, fontSize = 17.sp)
            Spacer(Modifier.height(18.dp))
            Text("Имя пользователя", color = Color.LightGray, fontSize = 12.sp)
            Text(profile?.username?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Не задан", color = Color.White, fontSize = 17.sp)
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) { Text("Настройки") }
        OutlinedButton(onClick = onOpenChats, modifier = Modifier.fillMaxWidth()) { Text("Чаты") }
    }
}

@Composable
private fun ChatScreen(
    chat: IrisChat, messages: List<IrisMessage>, messagesLoaded: Boolean, text: String,
    messageFontSize: Float, onText: (String) -> Unit, onSend: () -> Unit,
    onSchedule: (String, Long) -> Unit, onBack: () -> Unit
) {
    val palette = IrisPaletteLocal.current
    val context = LocalContext.current
    val messageListState = rememberLazyListState()
    var showScheduledDialog by remember { mutableStateOf(false) }
    var scheduledMessages by remember { mutableStateOf<List<IrisMessage>>(emptyList()) }
    var scheduledLoading by remember { mutableStateOf(false) }
    var scheduledError by remember { mutableStateOf<String?>(null) }
    var olderMessagesLoading by remember(chat.id) { mutableStateOf(false) }
    var hasOlderMessages by remember(chat.id) { mutableStateOf(true) }
    if (showScheduledDialog) {
        AlertDialog(
            onDismissRequest = { showScheduledDialog = false },
            title = { Text("Запланированные сообщения") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    when {
                        scheduledLoading -> CircularProgressIndicator()
                        scheduledError != null -> Text(scheduledError!!, color = Color(0xFFFF9999))
                        scheduledMessages.isEmpty() -> Text("Запланированных сообщений нет")
                        else -> scheduledMessages.forEach { item ->
                            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                Text(
                                    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(item.date.toLong() * 1000L)),
                                    color = palette.accent,
                                    fontSize = 12.sp
                                )
                                Text(item.text, color = Color.White, fontSize = 14.sp)
                                TextButton(
                                    onClick = {
                                        TdLibManager.deleteScheduledMessage(chat.id, item.id) { error ->
                                            if (error != null) {
                                                Toast.makeText(context, "Не удалось отменить отправку: $error", Toast.LENGTH_LONG).show()
                                            } else {
                                                scheduledMessages = scheduledMessages.filterNot { it.id == item.id }
                                            }
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                                ) { Text("Отменить отправку", color = Color(0xFFFF9999), fontSize = 12.sp) }
                            }
                            HorizontalDivider(color = Color.White.copy(alpha = .08f))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showScheduledDialog = false }) { Text("Закрыть") }
            }
        )
    }
    LaunchedEffect(messages.size, messagesLoaded) {
        if (messagesLoaded && messages.isNotEmpty()) {
            val lastVisible = messageListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (lastVisible == -1 || lastVisible >= messages.size - 3) {
                messageListState.animateScrollToItem(messages.lastIndex)
            }
        }
    }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val uploadAccountKey = TdLibManager.currentAccountKey()
            Thread {
                var copiedFile: File? = null
                try {
                    val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
                    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                    val directory = File(context.cacheDir, "iris_uploads").resolve(uploadAccountKey).apply { mkdirs() }
                    // Remove only abandoned temporary uploads older than seven days.
                    // Recent files may still be read by TDLib while an upload is active.
                    val staleBefore = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
                    directory.listFiles()?.filter { it.isFile && it.lastModified() < staleBefore }?.forEach { it.delete() }
                    val suffix = extension?.let { ".$it" } ?: ""
                    val outputFile = File(directory, "upload_${UUID.randomUUID()}$suffix")
                    copiedFile = outputFile
                    val input = context.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Не удалось прочитать выбранный файл")
                    input.use { source ->
                        FileOutputStream(outputFile).use { target ->
                            val buffer = ByteArray(64 * 1024)
                            val reserveBytes = 8L * 1024L * 1024L
                            while (true) {
                                val count = source.read(buffer)
                                if (count < 0) break
                                if (count == 0) continue
                                // No artificial upload-size cap: stop only if the device is
                                // running out of cache storage, preserving room for Android.
                                if (directory.usableSpace < count.toLong() + reserveBytes) {
                                    throw IllegalStateException("Недостаточно свободного места для подготовки файла")
                                }
                                target.write(buffer, 0, count)
                            }
                            target.fd.sync()
                        }
                    }
                    val readyFile = outputFile
                    if (TdLibManager.currentAccountKey() != uploadAccountKey) {
                        readyFile.delete()
                        throw IllegalStateException("Аккаунт изменился. Файл не был отправлен.")
                    }
                    Handler(Looper.getMainLooper()).post {
                        if (TdLibManager.currentAccountKey() != uploadAccountKey) {
                            readyFile.delete()
                            Toast.makeText(context, "Аккаунт изменился. Файл не был отправлен.", Toast.LENGTH_LONG).show()
                            return@post
                        }
                        TdLibManager.sendMedia(chat.id, readyFile.absolutePath, mimeType in setOf("image/jpeg", "image/png", "image/webp")) { error ->
                            if (error != null) {
                                Toast.makeText(context, "Не удалось отправить файл: $error", Toast.LENGTH_LONG).show()
                            } else {
                                Toast.makeText(context, "Файл передан Telegram для отправки", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } catch (error: Exception) {
                    copiedFile?.delete()
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(context, error.message ?: "Не удалось подготовить файл", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().background(IrisPaletteLocal.current.panel).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад", tint = Color.White) }
            Text(chat.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f), maxLines = 1)
            TextButton(onClick = {
                showScheduledDialog = true
                scheduledLoading = true
                scheduledError = null
                TdLibManager.getScheduledMessages(chat.id) { list, error ->
                    scheduledMessages = list
                    scheduledError = error
                    scheduledLoading = false
                }
            }) { Text("Запланировано", fontSize = 11.sp) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !messagesLoaded -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = IrisPaletteLocal.current.accent
                )
                messages.isEmpty() -> Text(
                    "Пока нет сообщений",
                    color = Color.LightGray,
                    modifier = Modifier.align(Alignment.Center)
                )
                else -> LazyColumn(
                    state = messageListState,
                    modifier = Modifier.fillMaxSize().padding(12.dp),
                    reverseLayout = false,
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    if (hasOlderMessages && messages.size >= 50) {
                        item(key = "load_older_messages") {
                            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                TextButton(
                                    enabled = !olderMessagesLoading,
                                    onClick = {
                                        olderMessagesLoading = true
                                        TdLibManager.loadOlderMessages(chat.id) { added, error ->
                                            olderMessagesLoading = false
                                            if (error != null) {
                                                Toast.makeText(context, "Не удалось загрузить историю: $error", Toast.LENGTH_LONG).show()
                                            } else if (added == 0) {
                                                hasOlderMessages = false
                                            }
                                        }
                                    }
                                ) {
                                    Text(if (olderMessagesLoading) "Загружаю…" else "Загрузить предыдущие сообщения")
                                }
                            }
                        }
                    }
                    items(messages, key = { it.id }) { message ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.outgoing) Arrangement.End else Arrangement.Start) {
                            Surface(color = if (message.outgoing) palette.outgoing else palette.incoming, shape = RoundedCornerShape(14.dp)) {
                                Column(Modifier.widthIn(max = 300.dp).padding(10.dp)) {
                                    if (message.text.isNotBlank()) {
                                        SelectionContainer {
                                            Text(message.text, color = Color.White, fontSize = messageFontSize.sp)
                                        }
                                        if (message.translatedText != null) {
                                            Spacer(Modifier.height(5.dp))
                                            Text(message.translatedText, color = Color(0xFFB9E6C9), fontSize = messageFontSize.sp)
                                        } else {
                                            TextButton(
                                                onClick = {
                                                    TdLibManager.translateMessage(message.id) { error ->
                                                        if (error != null) Toast.makeText(context, "Перевод недоступен: $error", Toast.LENGTH_LONG).show()
                                                    }
                                                },
                                                enabled = !message.translationInProgress,
                                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                                            ) { Text(if (message.translationInProgress) "Перевожу…" else "Перевести на русский", fontSize = 11.sp) }
                                        }
                                    }
                                    if (message.mediaFileId != null) {
                                        Spacer(Modifier.height(6.dp))
                                        if (message.mediaKind == "photo" && !message.mediaPath.isNullOrBlank()) {
                                            var photo by remember(message.mediaPath) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
                                            LaunchedEffect(message.mediaPath) {
                                                val path = message.mediaPath
                                                photo = withContext(Dispatchers.IO) {
                                                    if (path.isNullOrBlank()) null else runCatching {
                                                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                                        BitmapFactory.decodeFile(path, bounds)
                                                        var sample = 1
                                                        while (bounds.outWidth / sample > 1280 || bounds.outHeight / sample > 1280) sample *= 2
                                                        val options = BitmapFactory.Options().apply { inSampleSize = sample }
                                                        BitmapFactory.decodeFile(path, options)?.asImageBitmap()
                                                    }.getOrNull()
                                                }
                                            }
                                            if (photo != null) {
                                                Image(
                                                    bitmap = photo!!,
                                                    contentDescription = "Полученное фото",
                                                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                                                    contentScale = ContentScale.Fit
                                                )
                                            } else {
                                                Text("Не удалось открыть изображение", color = Color.LightGray, fontSize = 12.sp)
                                            }
                                        } else if (message.mediaPath != null) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("Загружено: ${message.mediaFileName ?: "медиафайл"}", color = Color.LightGray, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                                TextButton(onClick = {
                                                    runCatching {
                                                        val allowedRoot = File(context.filesDir, "tdlib-files").canonicalFile
                                                        val file = File(message.mediaPath!!).canonicalFile
                                                        require(file.isFile && file.path.startsWith(allowedRoot.path + File.separator)) {
                                                            "Файл находится вне защищённой папки загрузок"
                                                        }
                                                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                                                        val mime = message.mediaMimeType?.takeIf { it.contains("/") && !it.contains("..") } ?: "*/*"
                                                        val viewIntent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                        context.startActivity(Intent.createChooser(viewIntent, "Открыть файл"))
                                                    }.onFailure {
                                                        Toast.makeText(context, "Не удалось открыть файл: ${it.message ?: "ошибка"}", Toast.LENGTH_LONG).show()
                                                    }
                                                }) { Text("Открыть") }
                                            }
                                        } else {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f)) {
                                                    Text(message.mediaFileName ?: when (message.mediaKind) {
                                                        "photo" -> "Фото"
                                                        "video" -> "Видео"
                                                        "audio" -> "Аудио"
                                                        "voice" -> "Голосовое сообщение"
                                                        "animation" -> "Анимация"
                                                        "sticker" -> "Стикер"
                                                        else -> "Файл"
                                                    }, color = Color.White, fontSize = 13.sp, maxLines = 2)
                                                    if (message.mediaProgress != null && message.mediaProgress < 1f) {
                                                        LinearProgressIndicator(progress = { message.mediaProgress ?: 0f }, modifier = Modifier.fillMaxWidth())
                                                    }
                                                }
                                                TextButton(onClick = {
                                                    TdLibManager.downloadMessageMedia(message.id) { error ->
                                                        if (error != null) Toast.makeText(context, "Не удалось загрузить: $error", Toast.LENGTH_LONG).show()
                                                    }
                                                }) { Text(if (message.mediaProgress != null && message.mediaProgress < 1f) "${(message.mediaProgress * 100).toInt()}%" else "Скачать") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(IrisPaletteLocal.current.panel).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { attachmentPicker.launch(arrayOf("*/*")) }) {
                Icon(Icons.Default.AttachFile, contentDescription = "Прикрепить фото или файл", tint = IrisPaletteLocal.current.accent)
            }
            OutlinedTextField(value = text, onValueChange = onText, modifier = Modifier.weight(1f), placeholder = { Text("Сообщение") }, maxLines = 4, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { if (text.isNotBlank()) onSend() }))
            IconButton(onClick = {
                if (text.isNotBlank()) {
                    val now = Calendar.getInstance()
                    now.add(Calendar.HOUR_OF_DAY, 1)
                    val dateDialog = DatePickerDialog(
                        context,
                        { _, year, month, day ->
                            val timeDialog = TimePickerDialog(
                                context,
                                { _, hour, minute ->
                                    val scheduled = Calendar.getInstance().apply {
                                        set(Calendar.YEAR, year)
                                        set(Calendar.MONTH, month)
                                        set(Calendar.DAY_OF_MONTH, day)
                                        set(Calendar.HOUR_OF_DAY, hour)
                                        set(Calendar.MINUTE, minute)
                                        set(Calendar.SECOND, 0)
                                        set(Calendar.MILLISECOND, 0)
                                    }
                                    if (scheduled.timeInMillis <= System.currentTimeMillis() + 5000L) {
                                        Toast.makeText(context, "Выберите будущее время", Toast.LENGTH_SHORT).show()
                                    } else {
                                        onSchedule(text.trim(), scheduled.timeInMillis / 1000L)
                                    }
                                },
                                now.get(Calendar.HOUR_OF_DAY),
                                now.get(Calendar.MINUTE),
                                true
                            )
                            timeDialog.show()
                        },
                        now.get(Calendar.YEAR),
                        now.get(Calendar.MONTH),
                        now.get(Calendar.DAY_OF_MONTH)
                    )
                    dateDialog.datePicker.maxDate = System.currentTimeMillis() + 367L * 24L * 60L * 60L * 1000L
                    dateDialog.show()
                }
            }, enabled = text.isNotBlank()) {
                Icon(Icons.Default.Schedule, contentDescription = "Запланировать сообщение", tint = IrisPaletteLocal.current.accent)
            }
            IconButton(onClick = onSend, enabled = text.isNotBlank()) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Отправить", tint = IrisPaletteLocal.current.accent)
            }
        }
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("IRIS", color = IrisPaletteLocal.current.accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text("Приложение заблокировано", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Подтвердите личность с помощью биометрии или блокировки экрана телефона.", color = Color.LightGray)
        Spacer(Modifier.height(22.dp))
        Button(onClick = onUnlock, modifier = Modifier.fillMaxWidth()) { Text("Разблокировать") }
    }
}

@Composable
private fun SettingsScreen(
    appLockEnabled: Boolean,
    onAppLockChange: (Boolean) -> Unit,
    hideReadReceipts: Boolean,
    onHideReadReceiptsChange: (Boolean) -> Unit,
    messageFontSize: Float,
    compactChats: Boolean,
    showChatPreviews: Boolean,
    telegramStyle: Boolean,
    customTheme: String,
    onTelegramStyleChange: (Boolean) -> Unit,
    onCustomThemeChange: (String) -> Unit,
    onMessageFontSizeChange: (Float) -> Unit,
    onCompactChatsChange: (Boolean) -> Unit,
    onShowChatPreviewsChange: (Boolean) -> Unit,
    onClearMediaCache: () -> Unit,
    notificationsEnabled: Boolean,
    onNotificationsChange: (Boolean) -> Unit,
    accounts: List<IrisAccount>,
    onAddAccount: () -> Unit,
    onSwitchAccount: (String) -> Unit,
    onRemoveAccount: (String) -> Unit,
    onBack: () -> Unit
) {
    val palette = IrisPaletteLocal.current
    var accountPendingRemoval by remember { mutableStateOf<IrisAccount?>(null) }
    if (accountPendingRemoval != null) {
        AlertDialog(
            onDismissRequest = { accountPendingRemoval = null },
            title = { Text("Удалить аккаунт с устройства?") },
            text = { Text("Будут удалены локальная база TDLib и загруженные файлы этого аккаунта. Сам аккаунт Telegram и сообщения в облаке не удаляются.") },
            confirmButton = {
                TextButton(onClick = {
                    accountPendingRemoval?.let { onRemoveAccount(it.key) }
                    accountPendingRemoval = null
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { accountPendingRemoval = null }) { Text("Отмена") } }
        )
    }
    Column(Modifier.fillMaxSize().padding(22.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Назад") }
            Text("Настройки", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(22.dp))
        Text("Аккаунты Telegram", color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().background(palette.panel, RoundedCornerShape(16.dp)).padding(12.dp)) {
            accounts.forEach { account ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(account.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                        if (account.phone.isNotBlank()) Text(account.phone, color = Color.LightGray, fontSize = 12.sp)
                    }
                    if (account.active) {
                        Text("Активен", color = palette.accent, fontSize = 12.sp)
                    } else {
                        TextButton(onClick = { onSwitchAccount(account.key) }) { Text("Переключить", fontSize = 12.sp) }
                        if (account.key.startsWith("acc_")) {
                            TextButton(onClick = { accountPendingRemoval = account }) { Text("Удалить", color = Color(0xFFFF7777), fontSize = 12.sp) }
                        }
                    }
                }
            }
            Button(onClick = onAddAccount, modifier = Modifier.fillMaxWidth()) { Text("Добавить аккаунт") }
            Text("Каждый аккаунт хранится в отдельной зашифрованной базе TDLib.", color = Color.LightGray, fontSize = 11.sp)
        }
        Spacer(Modifier.height(22.dp))
        Text("Безопасность", color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().background(IrisPaletteLocal.current.panel, RoundedCornerShape(16.dp)).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Блокировка Iris", color = Color.White, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text("Отпечаток, лицо или PIN/пароль экрана устройства", color = Color.LightGray, fontSize = 12.sp)
            }
            Switch(checked = appLockEnabled, onCheckedChange = onAppLockChange)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Защита включается после настройки биометрии или блокировки экрана Android. При сворачивании приложения потребуется повторное подтверждение.",
            color = Color.Gray,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(24.dp))
        Text("Приватность", color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().background(IrisPaletteLocal.current.panel, RoundedCornerShape(16.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Не отправлять отметку о прочтении", color = Color.White, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text("Iris не будет вызывать TDLib ViewMessages при открытии истории. Telegram может учитывать прочтение и другими способами.", color = Color.LightGray, fontSize = 12.sp)
            }
            Switch(checked = hideReadReceipts, onCheckedChange = onHideReadReceiptsChange)
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().background(palette.panel, RoundedCornerShape(16.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Уведомления о сообщениях", color = Color.White, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text("Показывать уведомления, пока Iris работает в фоне. Это не заменяет push-доставку после остановки приложения.", color = Color.LightGray, fontSize = 12.sp)
            }
            Switch(checked = notificationsEnabled, onCheckedChange = onNotificationsChange)
        }
        Spacer(Modifier.height(24.dp))
        Text("Список чатов", color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.SemiBold)
        Column(Modifier.fillMaxWidth().background(IrisPaletteLocal.current.panel, RoundedCornerShape(16.dp)).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Компактный список", color = Color.White); Text("Уменьшить расстояние между чатами", color = Color.LightGray, fontSize = 12.sp) }; Switch(checked = compactChats, onCheckedChange = onCompactChatsChange) }
            HorizontalDivider(color = Color.White.copy(alpha = .08f))
            Row(verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("Предпросмотр сообщений", color = Color.White); Text("Скрывать текст последнего сообщения в списке", color = Color.LightGray, fontSize = 12.sp) }; Switch(checked = showChatPreviews, onCheckedChange = onShowChatPreviewsChange) }
        }
        Spacer(Modifier.height(24.dp))
        Text("Хранилище", color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().background(IrisPaletteLocal.current.panel, RoundedCornerShape(16.dp)).padding(16.dp)) {
            Text("Очистка кэша медиа", color = Color.White, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text("Telegram удалит устаревшие локальные копии медиа по своим правилам. Переписки и сообщения не удаляются.", color = Color.LightGray, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onClearMediaCache, modifier = Modifier.fillMaxWidth()) { Text("Оптимизировать кэш") }
        }
        Spacer(Modifier.height(24.dp))
        Text("Внешний вид", color = IrisPaletteLocal.current.accent, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().background(IrisPaletteLocal.current.panel, RoundedCornerShape(16.dp)).padding(16.dp)) {
            Text("Режим оформления", color = Color.White, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = telegramStyle, onClick = { onTelegramStyleChange(true) }, label = { Text("Оригинал Telegram") })
                FilterChip(selected = !telegramStyle, onClick = { onTelegramStyleChange(false) }, label = { Text("Кастом Iris") })
            }
            if (!telegramStyle) {
                Spacer(Modifier.height(10.dp))
                Text("Цветовая тема Iris", color = Color.LightGray, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("violet" to "Фиолетовая", "blue" to "Синяя", "green" to "Зелёная", "pink" to "Розовая").forEach { (key, title) ->
                        FilterChip(selected = customTheme == key, onClick = { onCustomThemeChange(key) }, label = { Text(title, fontSize = 11.sp) })
                    }
                }
            } else {
                Spacer(Modifier.height(4.dp))
                Text("Оформление по образцу оригинального Telegram Android.", color = Color.LightGray, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth().background(palette.panel, RoundedCornerShape(16.dp)).padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Размер текста сообщений", color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(messageFontSize.toInt().toString() + " sp", color = palette.accent, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = messageFontSize,
                onValueChange = onMessageFontSizeChange,
                valueRange = 12f..22f,
                steps = 9
            )
            Text("Настройка применяется сразу и сохраняется на устройстве.", color = Color.LightGray, fontSize = 12.sp)
        }
    }
}
