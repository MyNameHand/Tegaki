package mihon.feature.migration.list.cover

/**
 * Tegaki: the covers found for one migrating entry and the one that will be used. [picked] is
 * chosen by [CoverPicker] until the user chooses one ([byUser]).
 */
data class CoverChoice(
    val candidates: List<CoverFinder.Found> = emptyList(),
    val picked: CoverFinder.Found? = null,
    val byUser: Boolean = false,
    val searching: Boolean = false,
)
