package com.glasssuite.xposed

import com.glasssuite.xposed.core.update.GitHubUpdater
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubUpdaterTest {

    @Test
    fun detectsNewerSemanticVersionsCorrectly() {
        assertTrue(GitHubUpdater.isNewerVersion("v1.0.1", "1.0.0"))
        assertTrue(GitHubUpdater.isNewerVersion("1.0.2", "v1.0.1"))
        assertTrue(GitHubUpdater.isNewerVersion("v1.1.0", "1.0.9"))
        assertTrue(GitHubUpdater.isNewerVersion("v2.0.0", "1.9.9"))
        assertTrue(GitHubUpdater.isNewerVersion("v1.0.1-hotfix", "1.0.0"))
    }

    @Test
    fun rejectsSameOlderOrMalformedVersions() {
        assertFalse(GitHubUpdater.isNewerVersion("v1.0.1", "1.0.1"))
        assertFalse(GitHubUpdater.isNewerVersion("1.0.0", "1.0.1"))
        assertFalse(GitHubUpdater.isNewerVersion("v0.9.9", "1.0.0"))
        assertFalse(GitHubUpdater.isNewerVersion("", "1.0.1"))
        assertFalse(GitHubUpdater.isNewerVersion("invalid", "1.0.1"))
    }
}
