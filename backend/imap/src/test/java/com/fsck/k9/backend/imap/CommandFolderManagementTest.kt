package com.fsck.k9.backend.imap

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import net.thunderbird.core.common.exception.MessagingException
import org.junit.Test

class CommandFolderManagementTest {
    private val imapStore = TestImapStore(folderPathDelimiter = ".")
    private val testSubject = CommandFolderManagement(imapStore)

    @Test
    fun `createFolder() without parent should create top-level folder`() {
        val folder = imapStore.addFolder("New")

        testSubject.createFolder(name = "New", parentFolderServerId = null)

        assertThat(folder.wasCreated).isTrue()
    }

    @Test
    fun `createFolder() with parent should create folder using the path delimiter`() {
        imapStore.addFolder("Parent")
        val folder = imapStore.addFolder("Parent.New")

        testSubject.createFolder(name = "New", parentFolderServerId = "Parent")

        assertThat(folder.wasCreated).isTrue()
    }

    @Test
    fun `createFolder() should throw when server refuses to create folder`() {
        val folder = imapStore.addFolder("New").apply { createResult = false }

        assertFailure {
            testSubject.createFolder(name = "New", parentFolderServerId = null)
        }.isInstanceOf<MessagingException>()
        assertThat(folder.wasCreated).isFalse()
    }

    @Test
    fun `createFolder() should reject name containing the path delimiter`() {
        imapStore.addFolder("a.b")

        assertFailure {
            testSubject.createFolder(name = "a.b", parentFolderServerId = null)
        }.isInstanceOf<MessagingException>()
    }

    @Test
    fun `renameFolder() should keep parent path`() {
        val folder = imapStore.addFolder("Parent.Old")

        testSubject.renameFolder(folderServerId = "Parent.Old", newName = "New")

        assertThat(folder.renamedTo).isEqualTo("Parent.New")
    }

    @Test
    fun `renameFolder() of top-level folder`() {
        val folder = imapStore.addFolder("Old")

        testSubject.renameFolder(folderServerId = "Old", newName = "New")

        assertThat(folder.renamedTo).isEqualTo("New")
    }

    @Test
    fun `deleteFolder() should delete folder`() {
        val folder = imapStore.addFolder("Folder")

        testSubject.deleteFolder("Folder")

        assertThat(folder.wasDeleted).isTrue()
    }
}
