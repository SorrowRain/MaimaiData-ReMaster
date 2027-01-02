import SwiftUI
import UIKit

/// Keep a single press on the enclosing scroll view while SwiftUI moves the cards.
/// The transparent probe has no hit area. A pan before the hold stays a normal scroll.
struct CardReorderGesture: UIViewRepresentable {
    let editing: Bool
    let edge: CGFloat
    let onInstall: (Probe) -> Void
    let canLift: (CGPoint) -> Bool
    let lift: (CGPoint) -> Bool
    let move: (CGPoint, CGSize, Bool) -> Void
    let finish: (Bool) -> Void

    func makeUIView(context: Context) -> Probe {
        let probe = Probe()
        probe.isUserInteractionEnabled = false
        probe.isAccessibilityElement = false
        return probe
    }

    func updateUIView(_ view: Probe, context: Context) {
        view.actions = self
        onInstall(view)
        view.install()
    }

    static func dismantleUIView(_ view: Probe, coordinator: ()) { view.detach(asyncFinish: true) }

    final class Probe: UIView, UIGestureRecognizerDelegate {
        var actions: CardReorderGesture?
        private weak var scroll: UIScrollView?
        private var heldRowY: CGFloat?
        private var rowRestoreGeneration: UInt64 = 0
        private weak var touch: UITouch?
        private let waiting = NSHashTable<UIGestureRecognizer>.weakObjects()
        private lazy var liftFeedback: UIImpactFeedbackGenerator = {
            if #available(iOS 17.5, *) { return UIImpactFeedbackGenerator(style: .light, view: self) }
            return UIImpactFeedbackGenerator(style: .light)
        }()
        private lazy var hold: UILongPressGestureRecognizer = {
            let recognizer = UILongPressGestureRecognizer(target: self, action: #selector(change))
            recognizer.allowableMovement = RatingCardHold.movement
            // Do not swallow touches unless `lift` actually succeeds; `cancelPressedControls()`
            // handles cancelling competing controls inside the scroll view once lifted.
            recognizer.cancelsTouchesInView = false
            recognizer.delegate = self
            return recognizer
        }()
        private var displayLink: CADisplayLink?
        private var pickup = CGPoint.zero
        private var edgeScroll: CGFloat = 0
        private var moved = false

        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil { detach(asyncFinish: true) } else { install() }
        }

        func install() {
            guard window != nil else { return }
            guard scroll == nil else { return }
            var ancestor = superview
            while let view = ancestor {
                if let scroll = view as? UIScrollView {
                    self.scroll = scroll
                    scroll.addGestureRecognizer(hold)
                    return
                }
                ancestor = view.superview
            }
        }

        // A queue card above the tapped row can appear, resize as its data arrives,
        // or disappear. Keep the row at its original viewport position until the next touch.
        func preserveRow(at y: CGFloat) {
            guard let scroll, !scroll.isDragging, !scroll.isDecelerating else { return }
            rowRestoreGeneration &+= 1
            heldRowY = convert(CGPoint(x: 0, y: y), to: scroll).y - scroll.contentOffset.y
        }

        func rowMoved(to y: CGFloat) {
            guard heldRowY != nil else { return }
            rowRestoreGeneration &+= 1
            let token = rowRestoreGeneration
            // Adjust immediately before CoreAnimation commits this frame so the row never flashes down.
            restoreRow(at: y, clampToContentSize: false)
            // Re-verify once UIScrollView commits its updated contentSize (e.g. if the queue shrank).
            DispatchQueue.main.async { [weak self] in
                guard let self, self.rowRestoreGeneration == token else { return }
                self.restoreRow(at: y, clampToContentSize: true)
            }
        }

        private func restoreRow(at y: CGFloat, clampToContentSize: Bool) {
            guard let heldRowY, let scroll, scroll.window != nil, actions?.editing == false,
                  !scroll.isDragging, !scroll.isDecelerating else { return }
            let desired = convert(CGPoint(x: 0, y: y), to: scroll).y - heldRowY
            let minimum = -scroll.adjustedContentInset.top
            let target: CGFloat
            if clampToContentSize {
                let maximum = max(minimum, scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom)
                target = min(max(desired, minimum), maximum)
            } else {
                target = max(desired, minimum)
            }
            if abs(target - scroll.contentOffset.y) > 0.5 { scroll.contentOffset.y = target }
        }

        func releaseRow() {
            rowRestoreGeneration &+= 1
            heldRowY = nil
        }

        func detach(asyncFinish: Bool = false) {
            releaseRow()
            stop(commit: false, asyncFinish: asyncFinish)
            scroll?.removeGestureRecognizer(hold)
            touch = nil
            waiting.removeAllObjects()
            scroll = nil
            actions = nil
        }

        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
            releaseRow()
            let point = touch.location(in: self)
            guard gestureRecognizer.state == .possible, let actions, bounds.contains(point),
                  actions.canLift(point) else { return false }
            // The same recognizer survives the transition to editing. Pick the delay
            // at touch-down, including when the previous lift changed modes.
            hold.minimumPressDuration = actions.editing ? RatingCardHold.editDelay : RatingCardHold.browseDelay
            waiting.removeAllObjects()
            self.touch = touch
            pickup = touch.location(in: window)
            return true
        }

        override func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard gestureRecognizer === hold else { return super.gestureRecognizerShouldBegin(gestureRecognizer) }
            guard let actions else { return false }
            let point = gestureRecognizer.location(in: window)
            return RatingCardHold.accepts(editing: actions.editing, overSwitcher: false,
                                          travel: hypot(point.x - pickup.x, point.y - pickup.y))
        }

        // SwiftUI buttons register a press on touch-down. Keep the hold eligible
        // while the finger is still, but never drag a card and scroll together.
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool {
            guard gestureRecognizer.state == .possible, !(other is UIPanGestureRecognizer) else { return false }
            waiting.add(other)
            return true
        }

        // Cancel only this touch's taps and presses owned inside the scroll view.
        // Ancestor navigation/tab recognizers and scroll pans stay untouched.
        private func cancelPressedControls() {
            guard let touch, let scroll else { return }
            for other in touch.gestureRecognizers ?? [] {
                guard other !== hold, other.isEnabled, !(other is UIPanGestureRecognizer),
                      other is UITapGestureRecognizer || waiting.contains(other),
                      let owner = other.view, !(owner is UIWindow),
                      owner.isDescendant(of: scroll) else { continue }
                other.isEnabled = false
                other.isEnabled = true
            }
            var ancestor = touch.view
            while let view = ancestor, view !== scroll {
                if let control = view as? UIControl, control.isTracking { control.cancelTracking(with: nil) }
                ancestor = view.superview
            }
            waiting.removeAllObjects()
        }

        @objc private func change() {
            switch hold.state {
            case .began:
                guard let actions, actions.lift(hold.location(in: self)) else {
                    hold.isEnabled = false
                    hold.isEnabled = true
                    return
                }
                cancelPressedControls()
                // Entering edit mode already has a page-level haptic.
                if actions.editing { liftFeedback.impactOccurred() }
                pickup = hold.location(in: window)
                edgeScroll = 0
                moved = false
                displayLink?.invalidate()
                displayLink = nil
                let link = CADisplayLink(target: self, selector: #selector(frame(_:)))
                link.add(to: .main, forMode: .common)
                displayLink = link
            case .changed:
                let point = hold.location(in: window)
                moved = moved || hypot(point.x - pickup.x, point.y - pickup.y) > hold.allowableMovement / 2
                if moved { updatePosition(elapsed: 0) }
            case .ended:
                if moved { updatePosition(elapsed: 0) }
                stop(commit: moved)
            case .failed, .cancelled:
                stop(commit: false)
            default: break
            }
        }

        @objc private func frame(_ link: CADisplayLink) {
            if moved { updatePosition(elapsed: min(link.targetTimestamp - link.timestamp, 0.05)) }
        }

        private func updatePosition(elapsed: TimeInterval) {
            guard displayLink != nil, let scroll, let actions else { return }
            let visible = scroll.bounds.inset(by: scroll.adjustedContentInset)
            let y = hold.location(in: scroll).y
            let edge = min(actions.edge, visible.height / 3)
            let distance = min(0, y - visible.minY - edge) + max(0, y - visible.maxY + edge)
            let lower = -scroll.adjustedContentInset.top
            let upper = max(lower, scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom)
            if elapsed > 0 && distance != 0 {
                let velocity = min(edge, max(-edge, distance)) * 10
                let before = scroll.contentOffset.y
                let offset = min(upper, max(lower, before + velocity * elapsed))
                if (offset - before) * velocity > 0 {
                    scroll.contentOffset.y = offset
                    edgeScroll += scroll.contentOffset.y - before
                }
            }
            // The lifted view tracks the content. Landing thresholds track only the
            // finger and deliberate edge scrolling, even if regrouping shrinks the page.
            let point = hold.location(in: window)
            let translation = CGSize(width: point.x - pickup.x, height: point.y - pickup.y + edgeScroll)
            let atBottom = y > visible.maxY - edge / 2 && scroll.contentOffset.y >= upper - 1
            actions.move(hold.location(in: self), translation, atBottom)
        }

        private func stop(commit: Bool, asyncFinish: Bool = false) {
            guard let link = displayLink else { return }
            displayLink = nil
            link.invalidate()
            guard let finish = actions?.finish else { return }
            if asyncFinish {
                Task { @MainActor in finish(commit) }
            } else {
                finish(commit)
            }
        }
    }
}
