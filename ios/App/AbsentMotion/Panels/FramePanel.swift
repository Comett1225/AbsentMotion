import AmApp
import SwiftUI

struct FramePanel: View {
    let state: EditorState
    let layer: Layer

    var body: some View {
        if let scene = layer.nested, state.frameGridShown { FrameGrid(state: state, layer: layer, scene: scene).id(layer.id) }
        else if let scene = layer.nested {
            let count = Int(scene.frameCount), picking = layer.element(ref: NestedScenesKt.FrameRef) != nil
            let now = Double(state.sampleMs), shown = Int(layer.shownFrame(at: now, hostFps: state.scene.fps)), playing = layer.pickedLabel(at: now)
            let labels = scene.frameLabels, name = tr(R.layer_tool_frame)
            GeometryReader { space in
                let height = space.size.height, strip = min(px(150), height - px(113) - px(80))
                let room = height >= px(113) + px(80) + px(100), rows = height >= px(113) + px(100) + strip + px(130)
                VStack(spacing: px(28)) {
                    HStack(spacing: px(17)) {
                        Step(icon: DrawingIcons.shared.Prev, name: tr(R.draw_previous_frame)) { pick(shown - 1, count) }
                        label("\(shown + 1) / \(count)", 15.5, picking ? Am.OnDark : Am.OnDarkDim).lineLimit(1).frame(width: px(300), height: px(113)).background(Am.Well).rounded(4).contentShape(Rectangle())
                            .twoTaps(type: { state.askNumber(label: name, value: Float(shown + 1), unit: "", min: 1, max: Float(count), confirm: false) { pick(Int($0.floatValue.rounded()) - 1, count) } })
                        Step(icon: DrawingIcons.shared.Next, name: tr(R.draw_next_frame)) { pick(shown + 1, count) }
                        if picking {
                            Press(action: { state.edit { $0.doCopy(node: $0.node.withChild(name: "frame", node: nil), t: $0.t, snap: $0.snap) } }) {
                                label(tr(R.group_retime_off), 14, Am.OnDark).lineLimit(1).minimumScaleFactor(0.65).padding(.horizontal, px(34)).frame(height: px(113)).background(Am.Button).rounded(4)
                            }
                        }
                    }
                    .padding(.horizontal, px(40))
                    if room { FrameStrip(state: state, layer: layer, count: count, shown: shown, size: strip) { pick($0, count) }.id(layer.id) }
                    if rows {
                        if labels.isEmpty {
                            label(tr(R.frame_labels_hint), 12, Am.OnDarkDim).lineLimit(2).multilineTextAlignment(.center).padding(.horizontal, px(40))
                        } else {
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: px(14)) {
                                    let play = playing?.play ?? .loop
                                    ForEach(Array(labels.enumerated()), id: \.offset) { _, part in
                                        Part(text: part.name, chosen: playing?.from == part.from) { state.edit { $0.withPickedLabel(from: part.from, play: play) } }
                                    }
                                    if let playing {
                                        ForEach([(LabelPlay.loop, R.frame_label_loop), (LabelPlay.once, R.frame_label_once)], id: \.1) { way, text in
                                            Part(text: tr(text), chosen: play == way) { state.edit { $0.withPickedLabel(from: playing.from, play: way) } }
                                        }
                                    }
                                }
                                .padding(.horizontal, px(40))
                            }
                        }
                    }
                }
                .frame(width: space.size.width, height: height)
            }
        }
    }

    private func pick(_ frame: Int, _ count: Int) {
        guard count > 0 else { return }
        let wrapped = ((frame % count) + count) % count
        state.edit { $0.withPickedFrame(frame: Int32(wrapped)) }
    }
}

private struct FrameStrip: View {
    let state: EditorState
    let layer: Layer
    let count: Int
    let shown: Int
    let size: CGFloat
    let pick: (Int) -> Void
    @State private var visible: Set<Int> = []

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: px(10)) {
                    ForEach(0..<count, id: \.self) { frame in
                        Press(action: { pick(frame) }) {
                            ZStack(alignment: .bottomTrailing) {
                                FramePicture(state: state, layer: layer, frame: frame, pixels: 96).padding(px(8))
                                label("\(frame + 1)", 9, Am.OnDark).shadow(color: .black, radius: 3).padding(.horizontal, px(8)).padding(.vertical, px(2))
                            }
                            .frame(width: size, height: size).background(Am.Well).rounded(4)
                            .overlay { if frame == shown { RoundedRectangle(cornerRadius: 4, style: .continuous).strokeBorder(Am.Accent, lineWidth: 2) } }
                        }
                        .id(frame).onAppear { visible.insert(frame) }.onDisappear { visible.remove(frame) }
                    }
                }
                .padding(.horizontal, px(40))
            }
            .onAppear { proxy.scrollTo(max(shown - 2, 0), anchor: .leading) }
            .onChange(of: shown) { if !visible.contains(shown) { proxy.scrollTo(max(shown - 2, 0), anchor: .leading) } }
        }
        .frame(height: size)
    }
}

private struct Part: View {
    let text: String
    let chosen: Bool
    let action: () -> Void

    var body: some View {
        Press(action: action) { label(text, 13, chosen ? Am.OnAccent : Am.OnDark).lineLimit(1).padding(.horizontal, px(30)).frame(height: px(90)).background(chosen ? Am.Accent : Am.Button).rounded(4) }
    }
}

private struct Step: View {
    let icon: ImageVector
    let name: String
    let action: () -> Void

    var body: some View { Press(name, action: action) { Icon(icon, 24).frame(width: px(113), height: px(113)).background(Am.Button).rounded(4) } }
}

private struct FramePicture: View {
    let state: EditorState
    let layer: Layer
    let frame: Int
    let pixels: Int32

    var body: some View {
        Hosted(make: { FrameThumb(layer: layer, frame: Int32(frame), engine: state.engine, px: pixels) }, start: { $0.start() }, stop: { $0.stop() }) { thumb in
            if let picture = thumb.picture { Image(uiImage: picture).resizable().scaledToFit() } else { Color.clear }
        }
    }
}

struct FrameGridButton: View {
    let state: EditorState

    var body: some View {
        Press(tr(R.frame_all), action: { animate { state.frameGrid = true } }) {
            HStack(spacing: 8) { Icon(HomeIcons.shared.Squares, 20); label(tr(R.frame_all), 13, Am.OnDark).lineLimit(1).minimumScaleFactor(0.6) }
                .padding(.horizontal, 12).frame(height: 34).background(Am.Button).rounded(4)
        }
        .tutorialGuard()
    }
}

private struct FrameGrid: View {
    let state: EditorState
    let layer: Layer
    let scene: AmApp.Scene
    @State private var visible: Set<Int> = []
    @State private var frames: [Int]
    @State private var filled = 0

    init(state: EditorState, layer: Layer, scene: AmApp.Scene) {
        self.state = state
        self.layer = layer
        self.scene = scene
        _frames = State(initialValue: Self.listed(scene, state.frameFilter))
    }

    private static func listed(_ scene: AmApp.Scene, _ filter: FrameFilter) -> [Int] {
        filter === FrameFilter.all ? Array(0..<Int(scene.frameCount)) : scene.framesShown(filter: filter).map(\.intValue)
    }

    var body: some View {
        let settings = state.settings, shown = Int(layer.shownFrame(at: Double(state.sampleMs), hostFps: state.scene.fps))
        let names = Dictionary(scene.frameLabels.map { (Int($0.from), $0.name) }, uniquingKeysWith: { first, _ in first })
        VStack(spacing: 0) {
            HStack(spacing: 6) {
                HStack(spacing: 6) {
                    ThinSwitch(settings.frameKeys, name: tr(R.frame_create_key)) { settings.frameKeys = $0 }.fixedSize().scaleEffect(0.8).frame(width: 52)
                    label(tr(R.frame_create_key), 13, Am.OnDark).lineLimit(2).multilineTextAlignment(.leading).minimumScaleFactor(0.3).wide(.leading).contentShape(Rectangle())
                        .onTapGesture { Haptic.tap(); settings.frameKeys.toggle() }.accessibilityHidden(true)
                }
                .wide()
                FrameChoice(all: FramePlay.entries, chosen: state.framePlay, text: { $0.text }) { state.framePlay = $0 }
            }
            .padding(.horizontal, 6).frame(height: 40)
            if frames.isEmpty { label(tr(R.frame_labels_hint), 12, Am.OnDarkDim).multilineTextAlignment(.center).padding(20).fill() }
            else {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVGrid(columns: settings.frameList ? [GridItem(.flexible())] : [GridItem(.adaptive(minimum: CGFloat(settings.frameSize)), spacing: 4)], spacing: 4) {
                            ForEach(frames, id: \.self) { frame in
                                cell(frame, names[frame], frame == shown, settings.frameList, CGFloat(settings.frameSize)).id(frame)
                                    .onAppear { visible.insert(frame) }.onDisappear { visible.remove(frame) }
                            }
                        }
                        .padding(.horizontal, 6).padding(.vertical, 2)
                    }
                    .onAppear { proxy.scrollTo(shown) }
                    .onChange(of: shown) { if !visible.contains(shown) { proxy.scrollTo(shown) } }
                    .onChange(of: settings.frameList) { proxy.scrollTo(shown) }
                }
                .fill().id(filled)
            }
            HStack(spacing: 6) {
                tool(HomeIcons.shared.Squares, R.home_view_cards, !settings.frameList) { settings.frameList = false }
                tool(HomeIcons.shared.Rows, R.home_view_list, settings.frameList) { settings.frameList = true }
                FrameChoice(all: FrameFilter.entries, chosen: state.frameFilter, text: { $0.text }) { state.frameFilter = $0 }
                ThinSlider(Float(settings.frameSize), range: 48...200) { settings.frameSize = Int32($0.rounded()) }.wide().accessibilityLabel(tr(R.panel_size))
            }
            .padding(.horizontal, 6).frame(height: 40)
        }
        .onChange(of: state.frameFilter) { frames = Self.listed(scene, state.frameFilter); filled += 1 }
        .onChange(of: scene.node) { frames = Self.listed(scene, state.frameFilter) }
    }

    private func pick(_ frame: Int) {
        let play = state.framePlay, key = state.settings.frameKeys, time = state.sampleMs, fps = state.scene.fps
        state.edit { $0.withGridPick(frame: Int32(frame), play: play, key: key, timeMs: time, hostFps: fps) }
    }

    private func cell(_ frame: Int, _ name: String?, _ shown: Bool, _ list: Bool, _ size: CGFloat) -> some View {
        let title = tr(R.frame_number, "\(frame + 1)")
        return Press(name.map { "\(title), \($0)" } ?? title, action: { pick(frame) }) {
            Group {
                if list {
                    let height = max(size * 0.6, 36)
                    HStack(spacing: 10) {
                        FramePicture(state: state, layer: layer, frame: frame, pixels: ShapeThumbnailKt.GRID_FRAME_PX).padding(3).box(height)
                        label(title, 13, Am.OnDark).lineLimit(1).fixedSize()
                        label(name ?? "", 13, Am.OnDarkDim).lineLimit(1).wide(.trailing)
                    }
                    .padding(.trailing, 10).frame(height: height)
                } else {
                    Color.clear.aspectRatio(1, contentMode: .fit).overlay { FramePicture(state: state, layer: layer, frame: frame, pixels: ShapeThumbnailKt.GRID_FRAME_PX).padding(3) }
                        .overlay(alignment: .bottom) {
                            HStack(spacing: 3) { label(name ?? "", 9, Am.OnDark).lineLimit(1).wide(.leading); label("\(frame + 1)", 9, Am.OnDark).lineLimit(1).fixedSize() }
                                .shadow(color: .black, radius: 3).padding(.horizontal, 4).padding(.vertical, 1)
                        }
                }
            }
            .background(Am.Well).rounded(4)
            .overlay { if shown { RoundedRectangle(cornerRadius: 4, style: .continuous).strokeBorder(Am.Accent, lineWidth: 2) } }
        }
        .accessibilityAddTraits(shown ? .isSelected : [])
    }

    private func tool(_ icon: ImageVector, _ name: Int32, _ on: Bool, action: @escaping () -> Void) -> some View {
        Press(tr(name), action: action) { Icon(icon, 20, on ? Am.Accent : Am.OnDark).box(34).background(on ? Am.Button : .clear).rounded(4) }.accessibilityAddTraits(on ? .isSelected : [])
    }
}

private struct FrameChoice<Item: AnyObject>: View {
    let all: [Item]
    let chosen: Item
    let text: (Item) -> Int32
    let choose: (Item) -> Void
    @State private var open = false
    @State private var at = CGRect.zero

    var body: some View {
        Press(action: { open = true }) {
            HStack(spacing: 4) {
                label(tr(text(chosen)), 13, Am.OnDark).lineLimit(1).minimumScaleFactor(0.3).wide(.leading)
                Icon(HomeIcons.shared.ChevronDown, 14, Am.OnDarkDim)
            }
            .padding(.leading, 10).padding(.trailing, 6).frame(height: 32).background(Am.Button).rounded(4)
        }
        .wide()
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { at = $0 }
        .layer(open) {
            Popup(at: at) { open = false } content: {
                ForEach(all.indices, id: \.self) { i in PopupItem(tr(text(all[i])), checked: all[i] === chosen) { choose(all[i]); open = false } }
            }
        }
    }
}
