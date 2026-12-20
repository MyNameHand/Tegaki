package mihon.core.migration.migrations

import eu.kanade.domain.sync.SyncPreferences
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext

/**
 * Tegaki: the WebDAV sync folder default changed from "komikku" to "tegaki". Anyone updating with WebDAV already set
 * up and the folder left at its default keeps syncing to "komikku" instead of an empty new folder.
 */
class PinWebDavFolderMigration : Migration {
    override val version: Float = 11f

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val syncPreferences = migrationContext.get<SyncPreferences>() ?: return false
        val folder = syncPreferences.webDavFolder()
        if (syncPreferences.webDavUrl().get().isNotBlank() && !folder.isSet()) {
            folder.set(SyncPreferences.LEGACY_WEBDAV_FOLDER)
        }
        return true
    }
}
