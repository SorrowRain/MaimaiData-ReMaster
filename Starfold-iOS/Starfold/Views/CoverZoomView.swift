import SwiftUI

struct CoverZoomView: View {
    let song: SongData
    // A mapping change can replace the preview, but cannot grant a second manual request.
    @State private var nextLoadIsUserInitiated = true

    var body: some View {
        let request = OriginalCoverRequest(song: song)
        OriginalCoverPreview(title: song.title, request: request, nextLoadIsUserInitiated: $nextLoadIsUserInitiated)
            .id(request)
    }
}

private struct OriginalCoverPreview: View {
    let title: String
    let request: OriginalCoverRequest
    @Binding var nextLoadIsUserInitiated: Bool
    @State private var original: UIImage?
    @State private var failed = false

    var body: some View {
        PhotoPreviewScaffold(
            title: title,
            image: original,
            imagePadding: AppTheme.Space.l,
            accessibilityLabel: "\(title) 封面，可双击或双指缩放",
            shareAccessibilityLabel: "分享封面",
            saveAccessibilityLabel: "保存封面到相册",
            fileNamePrefix: "\(Bundle.appDisplayName)_Cover_\(request.songID)"
        ) {
            placeholder
        }
    }

    @ViewBuilder
    private var placeholder: some View {
        if failed {
            VStack(spacing: AppTheme.Space.m) {
                Image(systemName: "exclamationmark.triangle")
                    .font(AppTheme.Typography.metricHero)
                    .foregroundStyle(.white.opacity(0.55))
                    .accessibilityHidden(true)
                Text("原图加载失败")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.white.opacity(0.75))
                AppInlineButton(title: "重试", icon: "arrow.clockwise", tint: .white) {
                    nextLoadIsUserInitiated = true
                    failed = false
                }
                .accessibilityLabel("重试加载原图")
            }
        } else {
            VStack(spacing: AppTheme.Space.m) {
                ProgressView()
                    .tint(.white)
                Text("正在加载原图…")
                    .font(AppTheme.Typography.caption)
                    .foregroundStyle(.white.opacity(0.75))
            }
            .task { @MainActor in
                guard !Task.isCancelled else { return }
                let userInitiated = nextLoadIsUserInitiated
                nextLoadIsUserInitiated = false
                let image = await CoverImageCache.shared.loadOriginalCover(request, userInitiated: userInitiated)
                guard !Task.isCancelled else { return }
                if let image {
                    original = image
                } else {
                    failed = true
                }
            }
        }
    }
}
