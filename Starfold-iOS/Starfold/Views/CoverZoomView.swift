import SwiftUI

struct CoverZoomView: View {
    let song: SongData

    @ObservedObject var assetChanges = CatalogAssetChanges.shared
    @State private var loadedImage: (sources: [CatalogImageSource], image: UIImage)?
    @State private var isLoading = true

    var body: some View {
        let key = CatalogImageRequest(identity: CatalogImageSource.covers(for: song), revision: assetChanges.coverRevision)
        PhotoPreviewScaffold(
            title: song.title,
            image: loadedImage?.sources == key.identity ? loadedImage?.image : nil,
            imagePadding: AppTheme.Space.l,
            accessibilityLabel: "\(song.title) 封面，可双击或双指缩放",
            shareAccessibilityLabel: "分享封面",
            saveAccessibilityLabel: "保存封面到相册",
            fileNamePrefix: "\(Bundle.appDisplayName)_Cover_\(song.id)"
        ) {
            coverPlaceholder
        }
        .task(id: key) {
            // Retry a missing cover on repair, but keep a valid preview stable while zooming or saving.
            guard !Task.isCancelled, loadedImage?.sources != key.identity else { return }
            isLoading = true
            loadedImage = nil
            let fetched = await CoverImageCache.shared.loadCover(song: song)
            guard !Task.isCancelled else { return }
            loadedImage = fetched.map { (key.identity, $0) }
            isLoading = false
        }
    }

    @ViewBuilder
    private var coverPlaceholder: some View {
        if isLoading {
            VStack(spacing: AppTheme.Space.m) {
                ProgressView()
                    .tint(.white)
                Text("正在加载曲绘…")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.white.opacity(0.75))
            }
        } else {
            VStack(spacing: AppTheme.Space.m) {
                Image("song_jacket_placeholder")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 220, height: 220)
                    .clipShape(RoundedRectangle(cornerRadius: AppTheme.Radius.chip, style: .continuous))
                Text("曲绘加载失败，请检查网络连接")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.white.opacity(0.75))
            }
        }
    }
}
