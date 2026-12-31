package dev.sorrowrain.starfold.models

/** The public repository is also the trusted source of release tags. */
internal object ProjectLinks {
    const val REPOSITORY = "https://github.com/SorrowRain/MaimaiData-ReMaster"
    const val ISSUES = "$REPOSITORY/issues"
    const val LICENSE = "$REPOSITORY/blob/main/LICENSE"
    const val RELEASES = "$REPOSITORY/releases"
    const val RELEASE_FEED = "$REPOSITORY/releases.atom"
    const val RELEASE_TAG_PREFIX = "$RELEASES/tag/v"
}
