package app.iris.telegram

import android.content.Context
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.security.SecureRandom
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class IrisChat(
    val id: Long,
    val title: String,
    val lastMessage: String = "",
    val kind: String = "Все",
    val lastMessageDate: Int = 0,
    val unreadCount: Int = 0
)

data class IrisMessage(
    val id: Long,
    val text: String,
    val outgoing: Boolean,
    val mediaFileId: Int? = null,
    val mediaPath: String? = null,
    val mediaFileName: String? = null,
    val mediaKind: String? = null,
    val mediaMimeType: String? = null,
    val mediaProgress: Float? = null,
    val translatedText: String? = null,
    val translationInProgress: Boolean = false,
    val date: Int = 0
)
data class IrisContact(val id: Long, val name: String, val username: String, val phone: String)
data class IrisProfile(val id: Long, val name: String, val username: String, val phone: String, val isPremium: Boolean)
data class IrisAccount(val key: String, val name: String, val phone: String, val active: Boolean)

sealed class IrisAuthState {
    data object NotConfigured : IrisAuthState()
    data object Connecting : IrisAuthState()
    data object WaitingPhone : IrisAuthState()
    data object WaitingCode : IrisAuthState()
    data object WaitingEmailAddress : IrisAuthState()
    data object WaitingEmailCode : IrisAuthState()
    data object WaitingPassword : IrisAuthState()
    data object WaitingRegistration : IrisAuthState()
    data object Ready : IrisAuthState()
    data class Error(val message: String) : IrisAuthState()
}

/** Thin Android-facing wrapper around the official TDLib Java client. */
object TdLibManager {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var client: Client? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var currentApiId: Int = 0
    @Volatile private var currentApiHash: String = ""
    @Volatile private var pendingInitError: String? = null
    @Volatile private var activeAccountKey: String = "default"
    @Volatile private var pendingAccountKey: String? = null
    @Volatile private var pendingAccountApiId: Int = 0
    @Volatile private var pendingAccountApiHash: String = ""
    @Volatile private var accountSwitchInProgress: Boolean = false
    private val accountsBeingRemoved = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile private var clientGeneration: Long = 0L
    @Volatile private var notificationsEnabled: Boolean = false
    @Volatile private var appInForeground: Boolean = true
    private const val MESSAGE_CHANNEL = "iris_messages"

    private var stateBeforeError: IrisAuthState = IrisAuthState.NotConfigured
    private val _authState = MutableStateFlow<IrisAuthState>(IrisAuthState.NotConfigured)
    val authState: StateFlow<IrisAuthState> = _authState

    private val _chats = MutableStateFlow<List<IrisChat>>(emptyList())
    val chats: StateFlow<List<IrisChat>> = _chats
    private val _chatsLoaded = MutableStateFlow(false)
    val chatsLoaded: StateFlow<Boolean> = _chatsLoaded
    private val _messages = MutableStateFlow<List<IrisMessage>>(emptyList())
    val messages: StateFlow<List<IrisMessage>> = _messages
    private val _messagesLoaded = MutableStateFlow(false)
    val messagesLoaded: StateFlow<Boolean> = _messagesLoaded
    private val _contacts = MutableStateFlow<List<IrisContact>>(emptyList())
    val contacts: StateFlow<List<IrisContact>> = _contacts
    private val _contactsLoaded = MutableStateFlow(false)
    val contactsLoaded: StateFlow<Boolean> = _contactsLoaded
    private val _profile = MutableStateFlow<IrisProfile?>(null)
    val profile: StateFlow<IrisProfile?> = _profile
    private val _accounts = MutableStateFlow<List<IrisAccount>>(emptyList())
    val accounts: StateFlow<List<IrisAccount>> = _accounts
    @Volatile private var activeChatId: Long = 0L

    fun start(context: Context, apiId: Int, apiHash: String, accountKey: String = activeAccountKey) {
        if (apiId <= 0 || apiHash.isBlank()) {
            _authState.value = IrisAuthState.NotConfigured
            return
        }
        if (client != null) return
        appContext = context.applicationContext
        activeAccountKey = accountKey.takeIf { it.matches(Regex("[a-z0-9_]{1,48}")) } ?: "default"
        runCatching {
            IrisSecureStore.put(context, "active_account_key", activeAccountKey)
            ensureAccountListed(context, activeAccountKey)
        }.onFailure {
            _authState.value = IrisAuthState.Error("Не удалось безопасно открыть список аккаунтов: " + (it.message ?: "ошибка хранилища"))
            return
        }
        currentApiId = apiId
        currentApiHash = apiHash
        _authState.value = IrisAuthState.Connecting
        _chatsLoaded.value = false
        try {
            val generation = ++clientGeneration
            client = Client.create({ update ->
                if (generation == clientGeneration) {
                    main.post {
                        // Re-check after queueing: an old client's update may have been
                        // waiting on the main thread while the user switched accounts.
                        if (generation == clientGeneration) handleUpdate(update)
                    }
                }
            }, null, null)
        } catch (error: Throwable) {
            currentApiHash = ""
            _authState.value = IrisAuthState.Error(error.message ?: "Не удалось запустить Telegram")
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        notificationsEnabled = enabled
    }

    fun setAppInForeground(foreground: Boolean) {
        appInForeground = foreground
    }

    private fun notifyIncomingMessage(message: TdApi.Message) {
        val context = appContext ?: return
        if (!notificationsEnabled || appInForeground) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(MESSAGE_CHANNEL) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(MESSAGE_CHANNEL, "Новые сообщения", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val chatTitle = _chats.value.firstOrNull { it.id == message.chatId }?.title ?: "Telegram"
            val openApp = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, MESSAGE_CHANNEL)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(chatTitle)
                .setContentText(messagePreview(message).take(160))
                .setContentIntent(openApp)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            val notificationId = (message.id xor (message.id ushr 32)).toInt()
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked while the app is in the background.
        } catch (_: Exception) {
            // Notification failure must never interrupt TDLib message processing.
        }
    }

    private fun handleUpdate(update: TdApi.Object) {
        val generation = clientGeneration
        when (update.getConstructor()) {
            TdApi.UpdateAuthorizationState.CONSTRUCTOR -> {
                val state = (update as TdApi.UpdateAuthorizationState).authorizationState
                when (state.getConstructor()) {
                    TdApi.AuthorizationStateWaitTdlibParameters.CONSTRUCTOR -> {
                        val context = appContext ?: return
                        val params = TdApi.SetTdlibParameters()
                        val databaseDir = if (activeAccountKey == "default") context.filesDir.resolve("tdlib")
                            else context.filesDir.resolve("tdlib_accounts").resolve(activeAccountKey)
                        val filesDir = if (activeAccountKey == "default") context.filesDir.resolve("tdlib-files")
                            else context.filesDir.resolve("tdlib-files").resolve(activeAccountKey)
                        databaseDir.mkdirs()
                        filesDir.mkdirs()
                        params.databaseDirectory = databaseDir.absolutePath
                        params.filesDirectory = filesDir.absolutePath
                        params.databaseEncryptionKey = try {
                            databaseEncryptionKey(context, activeAccountKey)
                        } catch (error: Exception) {
                            pendingInitError = "Не удалось открыть зашифрованную локальную базу: ${error.message ?: "ошибка ключа"}"
                            client?.send(TdApi.Close(), null)
                            return
                        }
                        params.useFileDatabase = true
                        params.useChatInfoDatabase = true
                        params.useMessageDatabase = true
                        params.useSecretChats = true
                        params.apiId = currentApiId
                        params.apiHash = currentApiHash
                        // Avoid retaining an extra long-lived copy of the API hash in the Iris singleton.
                        currentApiHash = ""
                        params.systemLanguageCode = context.resources.configuration.locales[0].toLanguageTag()
                        params.deviceModel = Build.MODEL ?: "Android"
                        params.systemVersion = Build.VERSION.RELEASE ?: "Android"
                        params.applicationVersion = "0.6.0"
                        client?.send(params) { result ->
                            if (result is TdApi.Error) {
                                pendingInitError = result.message
                                client?.send(TdApi.Close(), null)
                            }
                        }
                    }
                    TdApi.AuthorizationStateWaitPhoneNumber.CONSTRUCTOR -> main.post {
                        if (generation == clientGeneration) _authState.value = IrisAuthState.WaitingPhone
                    }
                    TdApi.AuthorizationStateWaitCode.CONSTRUCTOR -> main.post {
                        if (generation == clientGeneration) _authState.value = IrisAuthState.WaitingCode
                    }
                    TdApi.AuthorizationStateWaitEmailAddress.CONSTRUCTOR -> main.post {
                        if (generation == clientGeneration) _authState.value = IrisAuthState.WaitingEmailAddress
                    }
                    TdApi.AuthorizationStateWaitEmailCode.CONSTRUCTOR -> main.post {
                        if (generation == clientGeneration) _authState.value = IrisAuthState.WaitingEmailCode
                    }
                    TdApi.AuthorizationStateWaitRegistration.CONSTRUCTOR -> main.post {
                        if (generation == clientGeneration) _authState.value = IrisAuthState.WaitingRegistration
                    }
                    TdApi.AuthorizationStateWaitPassword.CONSTRUCTOR -> main.post {
                        if (generation == clientGeneration) _authState.value = IrisAuthState.WaitingPassword
                    }
                    TdApi.AuthorizationStateReady.CONSTRUCTOR -> {
                        main.post { if (generation == clientGeneration) _authState.value = IrisAuthState.Ready }
                        refreshAccountData()
                        val activeClient = client
                        activeClient?.send(TdApi.LoadChats(TdApi.ChatListMain(), 1000)) { result ->
                            if (generation == clientGeneration) {
                                when (result) {
                                    is TdApi.Ok -> main.post { if (generation == clientGeneration) _chatsLoaded.value = true }
                                    is TdApi.Error -> if (result.code != 404) postError(result.message, generation)
                                }
                            }
                        }
                    }
                    TdApi.AuthorizationStateLoggingOut.CONSTRUCTOR,
                    TdApi.AuthorizationStateClosing.CONSTRUCTOR -> main.post {
                        if (generation == clientGeneration) _authState.value = IrisAuthState.Connecting
                    }
                    TdApi.AuthorizationStateClosed.CONSTRUCTOR -> main.post {
                        if (generation != clientGeneration) return@post
                        client = null
                        currentApiHash = ""
                        activeChatId = 0L
                        _chats.value = emptyList()
                        _messages.value = emptyList()
                        _contacts.value = emptyList()
                        _profile.value = null
                        _chatsLoaded.value = false
                        _messagesLoaded.value = false
                        _contactsLoaded.value = false
                        val nextKey = pendingAccountKey
                        if (nextKey != null) {
                            val context = appContext
                            val nextId = pendingAccountApiId
                            val nextHash = pendingAccountApiHash
                            pendingAccountKey = null
                            pendingAccountApiHash = ""
                            pendingAccountApiId = 0
                            accountSwitchInProgress = false
                            if (context != null && nextId > 0 && nextHash.isNotBlank()) {
                                start(context, nextId, nextHash, nextKey)
                            } else {
                                _authState.value = IrisAuthState.Error("Не удалось переключить аккаунт: отсутствуют данные приложения")
                            }
                        } else {
                            stateBeforeError = IrisAuthState.NotConfigured
                            val message = pendingInitError ?: "Соединение с Telegram закрыто"
                            pendingInitError = null
                            _authState.value = IrisAuthState.Error(message)
                        }
                    }
                }
            }
            TdApi.UpdateNewChat.CONSTRUCTOR -> {
                val chat = (update as TdApi.UpdateNewChat).chat
                updateChat(chat, generation)
            }
            TdApi.UpdateChatTitle.CONSTRUCTOR -> {
                val item = update as TdApi.UpdateChatTitle
                val old = _chats.value.firstOrNull { it.id == item.chatId }
                if (old != null) main.post {
                    if (generation != clientGeneration) return@post
                    _chats.value = _chats.value.map {
                        if (it.id == item.chatId) it.copy(title = item.title) else it
                    }
                }
            }
            TdApi.UpdateNewMessage.CONSTRUCTOR -> {
                val message = (update as TdApi.UpdateNewMessage).message
                main.post {
                    if (generation != clientGeneration) return@post
                    if (message.chatId == activeChatId) {
                        _messages.value = (_messages.value + toIrisMessage(message)).distinctBy { it.id }
                    }
                    if (!message.isOutgoing) notifyIncomingMessage(message)
                }
            }
            TdApi.UpdateFile.CONSTRUCTOR -> {
                val file = (update as TdApi.UpdateFile).file
                val path = file.local.path.takeIf { file.local.isDownloadingCompleted && it.isNotBlank() }
                val progress = if (file.size > 0L) {
                    (file.local.downloadedSize.toDouble() / file.size.toDouble()).toFloat().coerceIn(0f, 1f)
                } else null
                main.post {
                    if (generation != clientGeneration) return@post
                    _messages.value = _messages.value.map { message ->
                        if (message.mediaFileId == file.id) {
                            message.copy(
                                mediaPath = path ?: message.mediaPath,
                                mediaProgress = if (file.local.isDownloadingCompleted) 1f else progress
                            )
                        } else message
                    }
                }
            }
            TdApi.UpdateChatReadInbox.CONSTRUCTOR -> {
                val item = update as TdApi.UpdateChatReadInbox
                main.post {
                    if (generation != clientGeneration) return@post
                    _chats.value = _chats.value.map {
                        if (it.id == item.chatId) it.copy(unreadCount = item.unreadCount) else it
                    }
                }
            }
            TdApi.UpdateChatLastMessage.CONSTRUCTOR -> {
                val item = update as TdApi.UpdateChatLastMessage
                val preview = item.lastMessage?.let { messagePreview(it) } ?: ""
                main.post {
                    if (generation != clientGeneration) return@post
                    _chats.value = _chats.value.map {
                        if (it.id == item.chatId) it.copy(
                            lastMessage = preview,
                            lastMessageDate = item.lastMessage?.date ?: it.lastMessageDate
                        ) else it
                    }.sortedByDescending { it.lastMessageDate }
                }
            }
        }
    }

    private fun accountKeys(context: Context): MutableList<String> {
        val stored = IrisSecureStore.get(context, "account_keys")
        if (IrisSecureStore.contains(context, "account_keys") && stored == null) {
            throw IllegalStateException("зашифрованный список аккаунтов повреждён или недоступен")
        }
        val keys = stored.orEmpty().split(',').filter { it.matches(Regex("[a-z0-9_]{1,48}")) }.distinct().toMutableList()
        if (keys.isEmpty()) keys.add("default")
        return keys
    }

    private fun refreshAccountList(context: Context) {
        val keys = accountKeys(context)
        _accounts.value = keys.map { key ->
            IrisAccount(
                key = key,
                name = IrisSecureStore.get(context, "account_label_$key")?.takeIf { it.isNotBlank() } ?: if (key == "default") "Основной аккаунт" else "Аккаунт",
                phone = IrisSecureStore.get(context, "account_phone_$key").orEmpty(),
                active = key == activeAccountKey
            )
        }
    }

    private fun ensureAccountListed(context: Context, key: String) {
        val keys = accountKeys(context)
        if (key !in keys) {
            keys.add(key)
            IrisSecureStore.put(context, "account_keys", keys.joinToString(","))
        }
        refreshAccountList(context)
    }

    fun currentAccountKey(): String = activeAccountKey

    fun addAccount(context: Context, apiId: Int, apiHash: String) {
        if (apiId <= 0 || apiHash.isBlank()) {
            main.post { postError("Сначала сохраните корректные API ID и API Hash") }
            return
        }
        val newKey = "acc_" + java.util.UUID.randomUUID().toString().replace("-", "")
        switchAccount(context, newKey, apiId, apiHash)
    }

    fun switchAccount(context: Context, accountKey: String, apiId: Int, apiHash: String) {
        if (!accountKey.matches(Regex("[a-z0-9_]{1,48}")) || apiId <= 0 || apiHash.isBlank()) {
            main.post { postError("Не удалось проверить параметры аккаунта") }
            return
        }
        if (accountKey == activeAccountKey && client != null) return
        if (accountKey in accountsBeingRemoved) {
            main.post { postError("Этот аккаунт уже удаляется с устройства") }
            return
        }
        if (accountSwitchInProgress) return
        runCatching { ensureAccountListed(context, accountKey) }.onFailure {
            main.post { postError("Не удалось сохранить список аккаунтов: " + (it.message ?: "ошибка")) }
            return
        }
        val active = client
        if (active == null) {
            start(context, apiId, apiHash, accountKey)
            return
        }
        accountSwitchInProgress = true
        pendingAccountKey = accountKey
        pendingAccountApiId = apiId
        pendingAccountApiHash = apiHash
        _authState.value = IrisAuthState.Connecting
        val generation = clientGeneration
        active.send(TdApi.Close()) { result ->
            if (generation == clientGeneration && result is TdApi.Error) main.post {
                if (generation != clientGeneration || !accountSwitchInProgress) return@post
                pendingAccountKey = null
                pendingAccountApiId = 0
                pendingAccountApiHash = ""
                accountSwitchInProgress = false
                _authState.value = IrisAuthState.Error("Не удалось закрыть текущий аккаунт: " + result.message)
            }
        }
    }

    fun removeAccount(context: Context, accountKey: String, onResult: (String?) -> Unit) {
        if (!accountKey.matches(Regex("acc_[a-f0-9]{32}")) || accountKey == activeAccountKey) {
            main.post { onResult("Нельзя удалить активный или системный аккаунт") }
            return
        }
        if (!accountsBeingRemoved.add(accountKey)) {
            main.post { onResult("Удаление этого аккаунта уже выполняется") }
            return
        }
        Thread {
            try {
                val databaseRoot = context.filesDir.resolve("tdlib_accounts").canonicalFile
                val filesRoot = context.filesDir.resolve("tdlib-files").canonicalFile
                val uploadsRoot = context.cacheDir.resolve("iris_uploads").canonicalFile
                val databaseDir = databaseRoot.resolve(accountKey).canonicalFile
                val filesDir = filesRoot.resolve(accountKey).canonicalFile
                val uploadsDir = uploadsRoot.resolve(accountKey).canonicalFile
                require(databaseDir.parentFile == databaseRoot && filesDir.parentFile == filesRoot && uploadsDir.parentFile == uploadsRoot) {
                    "Недопустимый путь данных аккаунта"
                }
                check(databaseDir.deleteRecursively()) { "Не удалось удалить локальную базу аккаунта" }
                check(filesDir.deleteRecursively()) { "Не удалось удалить файлы аккаунта" }
                check(uploadsDir.deleteRecursively()) { "Не удалось удалить временные файлы аккаунта" }
                IrisSecureStore.remove(context, "tdlib_db_key_$accountKey")
                IrisSecureStore.remove(context, "account_label_$accountKey")
                IrisSecureStore.remove(context, "account_phone_$accountKey")
                val keys = accountKeys(context).filterNot { it == accountKey }
                IrisSecureStore.put(context, "account_keys", keys.joinToString(","))
                refreshAccountList(context)
                main.post { onResult(null) }
            } catch (error: Exception) {
                main.post { onResult(error.message ?: "Не удалось удалить аккаунт с устройства") }
            } finally {
                accountsBeingRemoved.remove(accountKey)
            }
        }.start()
    }

    fun refreshAccountData() {
        val active = client ?: return
        val generation = clientGeneration
        active.send(TdApi.GetMe()) { result ->
            if (generation == clientGeneration && result is TdApi.User) {
                val name = listOf(result.firstName, result.lastName).filter { it.isNotBlank() }.joinToString(" ")
                main.post {
                    if (generation == clientGeneration) {
                        _profile.value = IrisProfile(result.id, name.ifBlank { "Telegram" }, result.usernames?.activeUsernames?.firstOrNull().orEmpty(), result.phoneNumber, result.isPremium)
                        appContext?.let { context ->
                            runCatching {
                                IrisSecureStore.put(context, "account_label_$activeAccountKey", name.ifBlank { "Telegram" })
                                IrisSecureStore.put(context, "account_phone_$activeAccountKey", result.phoneNumber)
                                refreshAccountList(context)
                            }
                        }
                    }
                }
            }
        }
        active.send(TdApi.GetContacts()) { result ->
            if (generation == clientGeneration && result is TdApi.Users) {
                val mapped = result.userIds.filter { it > 0L }.map { userId ->
                    IrisContact(userId, "Загрузка…", "", "")
                }
                main.post {
                    if (generation == clientGeneration) {
                        _contacts.value = mapped
                        _contactsLoaded.value = true
                    }
                }
                mapped.forEach { contact ->
                    active.send(TdApi.GetUser(contact.id)) { userResult ->
                        if (generation == clientGeneration && userResult is TdApi.User) {
                            val name = listOf(userResult.firstName, userResult.lastName).filter { it.isNotBlank() }.joinToString(" ")
                            val updated = IrisContact(userResult.id, name.ifBlank { "Пользователь" }, userResult.usernames?.activeUsernames?.firstOrNull().orEmpty(), userResult.phoneNumber)
                            main.post {
                                if (generation == clientGeneration) {
                                    _contacts.value = _contacts.value.map { if (it.id == updated.id) updated else it }
                                }
                            }
                        }
                    }
                }
            } else if (generation == clientGeneration && result is TdApi.Error) {
                main.post { if (generation == clientGeneration) _contactsLoaded.value = true }
            }
        }
    }

    fun openContact(userId: Long, onReady: (IrisChat?) -> Unit) {
        val active = client ?: run {
            main.post { onReady(null) }
            return
        }
        val generation = clientGeneration
        active.send(TdApi.CreatePrivateChat(userId, true)) { result ->
            if (generation == clientGeneration) {
                if (result is TdApi.Chat) {
                    updateChat(result, generation)
                    main.post {
                        if (generation == clientGeneration) onReady(IrisChat(result.id, result.title, result.lastMessage?.let { messagePreview(it) } ?: "", "Личные"))
                    }
                } else {
                    main.post { if (generation == clientGeneration) onReady(null) }
                }
            }
        }
    }

    private fun databaseEncryptionKey(context: Context, accountKey: String): ByteArray {
        fun decodeAndValidate(encoded: String): ByteArray {
            val decoded = Base64.decode(encoded, Base64.NO_WRAP)
            require(decoded.size == 32) { "неверная длина ключа базы TDLib" }
            return decoded
        }

        val preferenceName = if (accountKey == "default") "tdlib_db_key" else "tdlib_db_key_$accountKey"
        val secure = IrisSecureStore.get(context, preferenceName)
        if (secure != null) return decodeAndValidate(secure)
        if (IrisSecureStore.contains(context, preferenceName)) {
            throw IllegalStateException("ключ базы аккаунта повреждён или недоступен в Android Keystore")
        }

        // Only the original default account has a legacy plaintext database key.
        if (accountKey == "default") {
            val legacyPrefs = context.getSharedPreferences("iris_private", Context.MODE_PRIVATE)
            val legacy = legacyPrefs.getString("tdlib_db_key", null)
            if (legacy != null) {
                val key = decodeAndValidate(legacy)
                IrisSecureStore.put(context, preferenceName, legacy)
                check(legacyPrefs.edit().remove("tdlib_db_key").commit()) {
                    "не удалось удалить старый незашифрованный ключ базы"
                }
                return key
            }
        }

        val databaseDir = if (accountKey == "default") context.filesDir.resolve("tdlib")
            else context.filesDir.resolve("tdlib_accounts").resolve(accountKey)
        if (databaseDir.exists()) {
            val existingFiles = databaseDir.listFiles()
                ?: throw IllegalStateException("не удалось проверить содержимое локальной базы аккаунта")
            if (existingFiles.isNotEmpty()) {
                throw IllegalStateException("ключ зашифрованной базы аккаунта отсутствует; новый ключ не будет создан поверх старых данных")
            }
        }

        val key = ByteArray(32)
        SecureRandom().nextBytes(key)
        IrisSecureStore.put(context, preferenceName, Base64.encodeToString(key, Base64.NO_WRAP))
        return key
    }

    private fun updateChat(chat: TdApi.Chat, expectedGeneration: Long? = null) {
        val preview = chat.lastMessage?.let { messagePreview(it) } ?: ""
        main.post {
            if (expectedGeneration != null && expectedGeneration != clientGeneration) return@post
            val kind = when (val type = chat.type) {
                is TdApi.ChatTypePrivate -> "Личные"
                is TdApi.ChatTypeBasicGroup -> "Группы"
                is TdApi.ChatTypeSupergroup -> if (type.isChannel) "Каналы" else "Группы"
                is TdApi.ChatTypeSecret -> "Личные"
                else -> "Все"
            }
            val next = _chats.value.filterNot { it.id == chat.id } +
                IrisChat(chat.id, chat.title, preview, kind, chat.lastMessage?.date ?: 0, chat.unreadCount)
            _chats.value = next.sortedByDescending { it.lastMessageDate }
        }
    }

    private fun toIrisMessage(message: TdApi.Message): IrisMessage {
        val content = message.content
        val file: TdApi.File? = when (content) {
            is TdApi.MessagePhoto -> content.photo.sizes.maxByOrNull { it.width.toLong() * it.height.toLong() }?.photo
            is TdApi.MessageVideo -> content.video.video
            is TdApi.MessageDocument -> content.document.document
            is TdApi.MessageAudio -> content.audio.audio
            is TdApi.MessageVoiceNote -> content.voiceNote.voice
            is TdApi.MessageVideoNote -> content.videoNote.video
            is TdApi.MessageAnimation -> content.animation.animation
            is TdApi.MessageSticker -> content.sticker.sticker
            else -> null
        }
        val fileName = when (content) {
            is TdApi.MessageDocument -> content.document.fileName
            is TdApi.MessageVideo -> content.video.fileName
            is TdApi.MessageAudio -> content.audio.fileName
            else -> null
        }
        val kind = when (content) {
            is TdApi.MessagePhoto -> "photo"
            is TdApi.MessageVideo -> "video"
            is TdApi.MessageDocument -> "document"
            is TdApi.MessageAudio -> "audio"
            is TdApi.MessageVoiceNote -> "voice"
            is TdApi.MessageVideoNote -> "video"
            is TdApi.MessageAnimation -> "animation"
            is TdApi.MessageSticker -> "sticker"
            else -> null
        }
        val mimeType = when (content) {
            is TdApi.MessagePhoto -> "image/jpeg"
            is TdApi.MessageVideo -> content.video.mimeType
            is TdApi.MessageDocument -> content.document.mimeType
            is TdApi.MessageAudio -> content.audio.mimeType
            is TdApi.MessageVoiceNote -> content.voiceNote.mimeType
            is TdApi.MessageVideoNote -> "video/mp4"
            is TdApi.MessageAnimation -> content.animation.mimeType
            is TdApi.MessageSticker -> "image/webp"
            else -> null
        }
        val caption = when (content) {
            is TdApi.MessagePhoto -> content.caption.text
            is TdApi.MessageVideo -> content.caption.text
            is TdApi.MessageDocument -> content.caption.text
            is TdApi.MessageAudio -> content.caption.text
            is TdApi.MessageVoiceNote -> content.caption.text
            is TdApi.MessageAnimation -> content.caption.text
            else -> ""
        }
        val completedPath = file?.local?.path?.takeIf { file.local.isDownloadingCompleted && it.isNotBlank() }
        val progress = file?.let {
            if (it.size > 0L) (it.local.downloadedSize.toDouble() / it.size.toDouble()).toFloat().coerceIn(0f, 1f)
            else null
        }
        return IrisMessage(
            message.id,
            messagePreview(message).let { preview -> if (caption.isNotBlank()) "$preview · $caption" else preview },
            message.isOutgoing,
            file?.id,
            completedPath,
            fileName,
            kind,
            mimeType,
            progress,
            date = message.date
        )
    }

    fun getScheduledMessages(chatId: Long, onResult: (List<IrisMessage>, String?) -> Unit) {
        val active = client
        val generation = clientGeneration
        if (active == null) {
            main.post { onResult(emptyList(), "Нет подключения к Telegram") }
            return
        }
        active.send(TdApi.GetChatScheduledMessages(chatId)) { result ->
            if (generation == clientGeneration) main.post {
                if (generation != clientGeneration) return@post
                when (result) {
                    is TdApi.Messages -> onResult(result.messages.map { toIrisMessage(it) }.sortedBy { it.date }, null)
                    is TdApi.Error -> onResult(emptyList(), result.message)
                    else -> onResult(emptyList(), "Telegram не вернул список запланированных сообщений")
                }
            }
        }
    }

    fun deleteScheduledMessage(chatId: Long, messageId: Long, onResult: (String?) -> Unit = {}) {
        val active = client
        val generation = clientGeneration
        if (active == null) {
            main.post { onResult("Нет подключения к Telegram") }
            return
        }
        active.send(TdApi.DeleteMessages(chatId, longArrayOf(messageId), true)) { result ->
            if (generation == clientGeneration) main.post {
                if (generation != clientGeneration) return@post
                when (result) {
                    is TdApi.Ok -> onResult(null)
                    is TdApi.Error -> onResult(result.message)
                    else -> onResult("Telegram не подтвердил удаление запланированного сообщения")
                }
            }
        }
    }
    fun translateMessage(messageId: Long, targetLanguage: String = "ru", onResult: (String?) -> Unit = {}) {
        val active = client
        val generation = clientGeneration
        val chatId = activeChatId
        val message = _messages.value.firstOrNull { it.id == messageId }
        if (active == null || message == null || message.text.isBlank()) {
            main.post { onResult("Текст сообщения недоступен для перевода") }
            return
        }
        _messages.value = _messages.value.map {
            if (it.id == messageId) it.copy(translationInProgress = true) else it
        }
        active.send(
            TdApi.TranslateText(TdApi.FormattedText(message.text, emptyArray()), targetLanguage, "neutral")
        ) { result ->
            if (generation == clientGeneration && chatId == activeChatId) main.post {
                if (generation != clientGeneration || chatId != activeChatId) return@post
                when (result) {
                    is TdApi.FormattedText -> {
                        _messages.value = _messages.value.map {
                            if (it.id == messageId) it.copy(translatedText = result.text, translationInProgress = false) else it
                        }
                        onResult(null)
                    }
                    is TdApi.Error -> {
                        _messages.value = _messages.value.map {
                            if (it.id == messageId) it.copy(translationInProgress = false) else it
                        }
                        onResult(result.message)
                    }
                    else -> {
                        _messages.value = _messages.value.map {
                            if (it.id == messageId) it.copy(translationInProgress = false) else it
                        }
                        onResult("Telegram не вернул перевод")
                    }
                }
            }
        }
    }

    fun downloadMessageMedia(messageId: Long, onResult: (String?) -> Unit = {}) {
        val message = _messages.value.firstOrNull { it.id == messageId }
        val fileId = message?.mediaFileId
        val active = client
        if (fileId == null || active == null) {
            main.post { onResult("Медиафайл недоступен для загрузки") }
            return
        }
        active.send(TdApi.DownloadFile(fileId, 16, 0L, 0L, false)) { result ->
            main.post {
                if (result is TdApi.Error) onResult(result.message) else onResult(null)
            }
        }
    }

    private fun messagePreview(message: TdApi.Message): String {
        return when (val content = message.content) {
            is TdApi.MessageText -> content.text.text
            is TdApi.MessagePhoto -> "Фото"
            is TdApi.MessageVideo -> "Видео"
            is TdApi.MessageDocument -> "Файл"
            is TdApi.MessageAudio -> "Аудио"
            is TdApi.MessageVoiceNote -> "Голосовое сообщение"
            else -> "Сообщение"
        }
    }

    private fun postError(message: String, expectedGeneration: Long? = null) {
        main.post {
            if (expectedGeneration != null && expectedGeneration != clientGeneration) return@post
            stateBeforeError = _authState.value
            _authState.value = IrisAuthState.Error(message)
        }
    }

    fun dismissError() {
        _authState.value = stateBeforeError
    }

    fun submitPhone(phone: String) {
        val generation = clientGeneration
        client?.send(TdApi.SetAuthenticationPhoneNumber(phone.trim(), null)) { result ->
            if (generation == clientGeneration && result is TdApi.Error) postError(result.message, generation)
        }
    }

    fun submitCode(code: String) {
        val generation = clientGeneration
        client?.send(TdApi.CheckAuthenticationCode(code.trim())) { result ->
            if (generation == clientGeneration && result is TdApi.Error) postError(result.message, generation)
        }
    }

    fun submitEmailAddress(email: String) {
        val generation = clientGeneration
        client?.send(TdApi.SetAuthenticationEmailAddress(email.trim())) { result ->
            if (generation == clientGeneration && result is TdApi.Error) postError(result.message, generation)
        }
    }

    fun submitEmailCode(code: String) {
        val generation = clientGeneration
        client?.send(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(code.trim()))) { result ->
            if (generation == clientGeneration && result is TdApi.Error) postError(result.message, generation)
        }
    }

    fun registerUser(firstName: String, lastName: String) {
        val generation = clientGeneration
        client?.send(TdApi.RegisterUser(firstName.trim(), lastName.trim(), false)) { result ->
            if (generation == clientGeneration && result is TdApi.Error) postError(result.message, generation)
        }
    }

    fun submitPassword(password: String) {
        val generation = clientGeneration
        client?.send(TdApi.CheckAuthenticationPassword(password)) { result ->
            if (generation == clientGeneration && result is TdApi.Error) postError(result.message, generation)
        }
    }

    fun openChat(chatId: Long, markAsRead: Boolean = true) {
        val active = client ?: return
        val generation = clientGeneration
        activeChatId = chatId
        _messages.value = emptyList()
        _messagesLoaded.value = false
        active.send(TdApi.GetChatHistory(chatId, 0L, 0, 50, false)) { result ->
            if (generation == clientGeneration && result is TdApi.Messages) {
                val loaded = result.messages.map { toIrisMessage(it) }.reversed()
                val unreadIds = result.messages.filterNot { it.isOutgoing }.map { it.id }.toLongArray()
                main.post {
                    // Account generation and chat ID both have to match before applying data.
                    if (generation == clientGeneration && activeChatId == chatId) {
                        _messages.value = loaded.distinctBy { it.id }
                        _messagesLoaded.value = true
                        if (markAsRead && unreadIds.isNotEmpty()) {
                            active.send(TdApi.ViewMessages(chatId, unreadIds, null, true), null)
                        }
                    }
                }
            } else if (generation == clientGeneration && result is TdApi.Error) {
                main.post {
                    if (generation == clientGeneration && activeChatId == chatId) {
                        _messagesLoaded.value = true
                        stateBeforeError = _authState.value
                        _authState.value = IrisAuthState.Error(result.message)
                    }
                }
            }
        }
    }

    /** Loads the next older page without replacing the messages already visible. */
    fun loadOlderMessages(chatId: Long, onResult: (Int, String?) -> Unit = { _, _ -> }) {
        val active = client
        val generation = clientGeneration
        if (active == null || chatId != activeChatId) {
            main.post { onResult(0, "Нет активного чата или подключения") }
            return
        }
        val oldestMessageId = _messages.value.firstOrNull()?.id
        if (oldestMessageId == null) {
            main.post { onResult(0, null) }
            return
        }
        active.send(TdApi.GetChatHistory(chatId, oldestMessageId, 0, 50, false)) { result ->
            if (generation == clientGeneration && chatId == activeChatId) {
                main.post {
                    if (generation != clientGeneration || chatId != activeChatId) return@post
                    when (result) {
                        is TdApi.Messages -> {
                            val older = result.messages.map { toIrisMessage(it) }.reversed()
                            val existingIds = _messages.value.asSequence().map { it.id }.toHashSet()
                            val uniqueOlder = older.filterNot { it.id in existingIds }
                            _messages.value = uniqueOlder + _messages.value
                            onResult(uniqueOlder.size, null)
                        }
                        is TdApi.Error -> onResult(0, result.message)
                        else -> onResult(0, "Telegram не вернул историю сообщений")
                    }
                }
            }
        }
    }
    fun sendMessage(chatId: Long, text: String, onResult: (String?) -> Unit = {}) {
        val active = client
        val generation = clientGeneration
        if (active == null) {
            main.post { onResult("Нет подключения к Telegram") }
            return
        }
        if (text.isBlank()) {
            main.post { onResult("Нельзя отправить пустое сообщение") }
            return
        }
        val content = TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray()), null, true)
        active.send(TdApi.SendMessage(chatId, null, null, null, null, content)) { result ->
            if (generation == clientGeneration) main.post {
                if (generation != clientGeneration) return@post
                when (result) {
                    is TdApi.Error -> onResult(result.message)
                    is TdApi.Message -> onResult(null)
                    else -> onResult("Telegram не подтвердил отправку сообщения")
                }
            }
        }
    }

    fun scheduleMessage(chatId: Long, text: String, sendAtEpochSeconds: Long, onResult: (String?) -> Unit) {
        val activeClient = client
        val generation = clientGeneration
        if (activeClient == null) {
            main.post { onResult("Нет подключения к Telegram") }
            return
        }
        val now = System.currentTimeMillis() / 1000L
        if (text.isBlank()) {
            main.post { onResult("Нельзя запланировать пустое сообщение") }
            return
        }
        if (sendAtEpochSeconds <= now + 5L || sendAtEpochSeconds > now + 367L * 24L * 60L * 60L) {
            main.post { onResult("Выберите время от 5 секунд до 367 дней вперёд") }
            return
        }
        val options = TdApi.MessageSendOptions().apply {
            schedulingState = TdApi.MessageSchedulingStateSendAtDate(sendAtEpochSeconds.toInt(), 0)
        }
        val content = TdApi.InputMessageText(TdApi.FormattedText(text.trim(), emptyArray()), null, true)
        activeClient.send(TdApi.SendMessage(chatId, null, null, options, null, content)) { result ->
            if (generation == clientGeneration) main.post {
                if (generation != clientGeneration) return@post
                when (result) {
                    is TdApi.Error -> onResult(result.message)
                    is TdApi.Message -> onResult(null)
                    else -> onResult("Telegram не подтвердил запланированное сообщение")
                }
            }
        }
    }

    fun optimizeMediaCache(onResult: (String?) -> Unit) {
        val active = client
        if (active == null) {
            main.post { onResult("Нет подключения к Telegram") }
            return
        }
        // Let TDLib apply its documented default cache limits. This removes cached media
        // according to Telegram's retention rules; it does not delete messages or chats.
        active.send(
            TdApi.OptimizeStorage(-1L, -1, -1, -1, emptyArray(), longArrayOf(), longArrayOf(), true, 0)
        ) { result ->
            main.post {
                when (result) {
                    is TdApi.Error -> onResult(result.message)
                    is TdApi.StorageStatistics -> onResult(null)
                    else -> onResult("Telegram не подтвердил очистку кэша")
                }
            }
        }
    }

    fun sendMedia(chatId: Long, localPath: String, isPhoto: Boolean, onResult: (String?) -> Unit) {
        val localFile = TdApi.InputFileLocal(localPath)
        val content: TdApi.InputMessageContent = if (isPhoto) {
            val inputPhoto = TdApi.InputPhoto().apply { photo = localFile }
            TdApi.InputMessagePhoto().apply {
                photo = inputPhoto
                caption = TdApi.FormattedText("", emptyArray())
            }
        } else {
            val inputDocument = TdApi.InputDocument().apply { document = localFile }
            TdApi.InputMessageDocument().apply {
                document = inputDocument
                caption = TdApi.FormattedText("", emptyArray())
            }
        }
        val activeClient = client
        val generation = clientGeneration
        if (activeClient == null) {
            main.post { onResult("Нет подключения к Telegram") }
            return
        }
        activeClient.send(TdApi.SendMessage(chatId, null, null, null, null, content)) { result ->
            if (generation == clientGeneration) main.post {
                if (generation != clientGeneration) return@post
                when (result) {
                    is TdApi.Error -> onResult(result.message)
                    is TdApi.Message -> onResult(null)
                    else -> onResult("Telegram не подтвердил отправку файла")
                }
            }
        }
    }
}
