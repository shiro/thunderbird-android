package com.fsck.k9.mailstore

import app.k9mail.legacy.mailstore.MessageStoreManager
import assertk.assertThat
import assertk.assertions.isEqualTo
import com.fsck.k9.FakeLegacyAccount
import com.fsck.k9.K9RobolectricTest
import com.fsck.k9.backend.api.FolderInfo
import com.fsck.k9.backend.api.updateFolders
import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.MessageDownloadState
import com.fsck.k9.mail.internet.MimeMessage
import com.fsck.k9.storage.messages.DefaultMessageStoreFactory
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.core.android.account.fake.FakeLegacyAccountManager
import net.thunderbird.core.common.mail.Flag
import net.thunderbird.feature.account.AccountIdFactory
import org.junit.Before
import org.junit.Test
import org.koin.core.component.get
import org.koin.core.component.inject
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module

class ExistingSmimeMessageDecryptorTest : K9RobolectricTest() {
    private val localStoreProvider: LocalStoreProvider by inject()
    private val saveMessageDataCreator: SaveMessageDataCreator by inject()

    private val accountId = AccountIdFactory.create()
    private val key = SmimeTestData.createKey("CN=Alice")
    private var keyLookups = 0
    private lateinit var messageStoreManager: MessageStoreManager
    private lateinit var testSubject: ExistingSmimeMessageDecryptor

    @Before
    fun setUp() {
        val account = FakeLegacyAccount.create(id = accountId).copy(smimeKeyAlias = KEY_ALIAS)
        val accountManager = FakeLegacyAccountManager(initialAccounts = listOf(account))
        // LocalFolder looks up the account through DI
        loadKoinModules(module { single<LegacyAccountManager> { accountManager } })
        // Not the DI singleton: app startup may already have created it with the mocked account manager
        messageStoreManager = MessageStoreManager(
            DefaultMessageStoreFactory(
                accountManager = accountManager,
                localStoreProvider = localStoreProvider,
                storageFilesProviderFactory = get(),
                basicPartInfoExtractor = get(),
                generalSettingsManager = get(),
                localMessageUidPrefixProvider = get(),
            ),
        )

        testSubject = ExistingSmimeMessageDecryptor(
            accountManager = accountManager,
            localStoreProvider = localStoreProvider,
            messageStoreManager = messageStoreManager,
            saveMessageDataCreator = saveMessageDataCreator,
            smimeMessageDecryptor = SmimeMessageDecryptor(
                keyProvider = { alias ->
                    keyLookups++
                    if (alias == KEY_ALIAS) key else null
                },
                logger = TestLogger(),
            ),
            logger = TestLogger(),
        )
    }

    @Test
    fun `decryptExistingMessages() should replace stored encrypted message and keep id and flags`() = runTest {
        saveEncryptedMessage(flags = setOf(Flag.SEEN, Flag.FLAGGED))
        val messageIdBefore = queryMessage().id

        testSubject.decryptExistingMessages(accountId)

        assertThat(queryMessage()).isEqualTo(decryptedMessage(messageIdBefore))
    }

    @Test
    fun `decryptOpenedMessage() should decrypt a message that is still stored encrypted`() = runTest {
        saveEncryptedMessage(flags = setOf(Flag.SEEN, Flag.FLAGGED))
        val messageIdBefore = queryMessage().id

        testSubject.decryptOpenedMessage(accountId, queryFolderId(), MESSAGE_SERVER_ID)

        assertThat(queryMessage()).isEqualTo(decryptedMessage(messageIdBefore))
    }

    @Test
    fun `decrypted messages are not looked at again when decrypting or opening them`() = runTest {
        saveEncryptedMessage(flags = setOf(Flag.SEEN))
        testSubject.decryptExistingMessages(accountId)
        keyLookups = 0

        testSubject.decryptExistingMessages(accountId)
        testSubject.decryptOpenedMessage(accountId, queryFolderId(), MESSAGE_SERVER_ID)

        assertThat(keyLookups).isEqualTo(0)
    }

    private fun decryptedMessage(id: Long) = StoredMessage(
        id = id,
        mimeType = "multipart/alternative",
        read = 1,
        flagged = 1,
        fulltext = "Hello encrypted world",
    )

    private fun queryFolderId(): Long {
        return localStoreProvider.getInstance(accountId).database.execute(false) { db ->
            db.rawQuery("SELECT folder_id FROM messages WHERE uid = ?", arrayOf(MESSAGE_SERVER_ID)).use { cursor ->
                cursor.moveToFirst()
                cursor.getLong(0)
            }
        }
    }

    private suspend fun saveEncryptedMessage(flags: Set<Flag>) {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val backendStorage = K9BackendStorage(
            messageStore = messageStore,
            folderSettingsProvider = createFolderSettingsProvider(),
            saveMessageDataCreator = saveMessageDataCreator,
            listeners = emptyList(),
        )
        backendStorage.updateFolders {
            createFolders(listOf(FolderInfo(FOLDER_SERVER_ID, "Inbox", FolderType.INBOX)))
        }

        val message = MimeMessage.parseMimeMessage(
            SmimeTestData.createEncryptedMessageText(key).byteInputStream(),
            true,
        ).apply {
            uid = MESSAGE_SERVER_ID
            setFlags(flags, true)
        }

        // Stored without decryption, like a message downloaded before an S/MIME key was configured
        backendStorage.getFolder(FOLDER_SERVER_ID).saveMessage(message, MessageDownloadState.FULL)
    }

    private fun queryMessage(): StoredMessage {
        return localStoreProvider.getInstance(accountId).database.execute(false) { db ->
            db.rawQuery(
                "SELECT m.id, m.mime_type, m.read, m.flagged, f.fulltext FROM messages m " +
                    "LEFT JOIN messages_fulltext f ON f.docid = m.id WHERE m.uid = ?",
                arrayOf(MESSAGE_SERVER_ID),
            ).use { cursor ->
                cursor.moveToFirst()
                StoredMessage(
                    id = cursor.getLong(0),
                    mimeType = cursor.getString(1),
                    read = cursor.getInt(2),
                    flagged = cursor.getInt(3),
                    fulltext = cursor.getString(4)?.trim(),
                )
            }
        }
    }

    private data class StoredMessage(
        val id: Long,
        val mimeType: String,
        val read: Int,
        val flagged: Int,
        val fulltext: String?,
    )

    private companion object {
        const val KEY_ALIAS = "alias"
        const val FOLDER_SERVER_ID = "INBOX"
        const val MESSAGE_SERVER_ID = "1"
    }
}
