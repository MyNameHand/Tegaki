package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupScanlatorFilter
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Test

@OptIn(ExperimentalSerializationApi::class)
@Suppress("DEPRECATION")
class TegakiBackupFieldsTest {

    private val filters = listOf(BackupScanlatorFilter("Group A", priority = 0, excluded = false))

    private fun roundTrip(manga: BackupManga): BackupManga =
        ProtoBuf.decodeFromByteArray(ProtoBuf.encodeToByteArray(manga))

    @Test
    fun `new backups carry filters and the detected mode in the 7000 block`() {
        val restored = roundTrip(
            BackupManga(source = 1, url = "/a", scanlatorFilters = filters, detectedReadingMode = 4),
        )
        restored.scanlatorFilters shouldBe filters
        restored.detectedReadingMode shouldBe 4
        restored.legacyScanlatorFilters.shouldBeEmpty()
    }

    @Test
    fun `backups from 1_0_9 and older still give their filters at 900`() {
        val restored = roundTrip(BackupManga(source = 1, url = "/a", legacyScanlatorFilters = filters))
        restored.scanlatorFilters.shouldBeEmpty()
        restored.legacyScanlatorFilters shouldBe filters
    }

    @Test
    fun `apps that don't know the 7000 block read the rest of the backup`() {
        // Stands in for Komikku/Mihon: same fields minus Tegaki's, decoding a Tegaki backup.
        val bytes = ProtoBuf.encodeToByteArray(
            BackupManga(source = 1, url = "/a", title = "T", scanlatorFilters = filters, detectedReadingMode = 4),
        )
        val other = ProtoBuf.decodeFromByteArray<OtherAppManga>(bytes)
        other.title shouldBe "T"
        other.url shouldBe "/a"
    }

    @kotlinx.serialization.Serializable
    private data class OtherAppManga(
        @kotlinx.serialization.protobuf.ProtoNumber(1) val source: Long,
        @kotlinx.serialization.protobuf.ProtoNumber(2) val url: String,
        @kotlinx.serialization.protobuf.ProtoNumber(3) val title: String = "",
    )
}
