package com.fsck.k9.ui.managefolders

import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.fsck.k9.ui.managefolders.FolderManagementContract.Effect
import com.fsck.k9.ui.managefolders.FolderManagementContract.Event
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FolderManagementViewModelTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val accountId = AccountIdFactory.create()
    private val folderManagementOperations = FakeFolderManagementOperations()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `state should tell whether folder management is supported`() {
        folderManagementOperations.isSupported = true
        assertThat(createTestSubject().state.value.isFolderManagementSupported).isTrue()

        folderManagementOperations.isSupported = false
        assertThat(createTestSubject().state.value.isFolderManagementSupported).isFalse()
    }

    @Test
    fun `CreateFolder should trim name and emit success`() = runTest {
        val testSubject = createTestSubject()

        testSubject.effect.test {
            testSubject.event(Event.CreateFolder("  New  ", parentFolderId = 42L))

            assertThat(awaitItem()).isEqualTo(Effect.OperationSucceeded(FolderOperation.CREATE))
        }
        assertThat(folderManagementOperations.calls).containsExactly("create:New:42")
    }

    @Test
    fun `RenameFolder should emit success`() = runTest {
        val testSubject = createTestSubject()

        testSubject.effect.test {
            testSubject.event(Event.RenameFolder(folderId = 1L, newName = "Renamed"))

            assertThat(awaitItem()).isEqualTo(Effect.OperationSucceeded(FolderOperation.RENAME))
        }
        assertThat(folderManagementOperations.calls).containsExactly("rename:1:Renamed")
    }

    @Test
    fun `DeleteFolder failure should emit failure with message`() = runTest {
        folderManagementOperations.failure = MessagingException("mailboxHasChild")
        val testSubject = createTestSubject()

        testSubject.effect.test {
            testSubject.event(Event.DeleteFolder(folderId = 1L))

            assertThat(awaitItem()).isEqualTo(Effect.OperationFailed(FolderOperation.DELETE, "mailboxHasChild"))
        }
    }

    private fun createTestSubject() = FolderManagementViewModel(
        accountId = accountId,
        folderManagementOperations = folderManagementOperations,
        logger = TestLogger(),
        ioDispatcher = testDispatcher,
    )

    private class FakeFolderManagementOperations : FolderManagementOperations {
        var isSupported = false
        var failure: Exception? = null
        val calls = mutableListOf<String>()

        override fun isFolderManagementSupported(accountId: AccountId) = isSupported

        override fun createFolder(accountId: AccountId, name: String, parentFolderId: Long?) {
            record("create:$name:$parentFolderId")
        }

        override fun renameFolder(accountId: AccountId, folderId: Long, newName: String) {
            record("rename:$folderId:$newName")
        }

        override fun deleteFolder(accountId: AccountId, folderId: Long) {
            record("delete:$folderId")
        }

        private fun record(call: String) {
            failure?.let { throw it }
            calls += call
        }
    }
}
