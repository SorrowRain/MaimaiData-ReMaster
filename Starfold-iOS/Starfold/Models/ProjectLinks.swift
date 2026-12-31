import Foundation

/// The public repository is also the trusted source of release tags.
enum ProjectLinks {
    static let repository = URL(string: "https://github.com/SorrowRain/MaimaiData-ReMaster")!
    static let issues = repository.appending(path: "issues")
    static let license = repository.appending(path: "blob/main/LICENSE")
    static let releases = repository.appending(path: "releases")
    static let releaseFeed = repository.appending(path: "releases.atom")
    static let releaseTagPrefix = releases.appending(path: "tag/v").absoluteString
}
