import CoreImage.CIFilterBuiltins
import RideCore
import SwiftUI

struct GroupNews: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let group = model.group
        if group.isActive, let banner = group.banner {
            HStack(spacing: 10) {
                Image(systemName: banner.urgent ? "exclamationmark.triangle.fill" : "person.2.wave.2.fill")
                VStack(alignment: .leading, spacing: 4) {
                    Text(banner.text).font(.headline).lineLimit(dynamicTypeSize.isAccessibilitySize ? nil : (banner.urgent ? 5 : 2))
                    if banner.text.hasPrefix("Sent:") {
                        Text("Sent means the relay accepted it when confirmed, not that a friend read it. Some relays cannot confirm acceptance.")
                            .font(.footnote)
                    }
                }
                Spacer(minLength: 0)
                if banner.urgent {
                    Button { group.dismissBanner() } label: {
                        Image(systemName: "xmark").frame(width: RideTheme.ridingTarget, height: RideTheme.ridingTarget).contentShape(Rectangle())
                    }
                    .accessibilityLabel("Dismiss")
                }
            }
            .foregroundStyle(banner.urgent ? Color.white : RideTheme.onCobalt)
            .padding(.horizontal, 14)
            .frame(minHeight: 48)
            .background(banner.urgent ? RideTheme.red : RideTheme.cobalt, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            .accessibilityIdentifier("groupBanner")
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }
}

/// How far each friend is, on screen for as long as the rider is in a group.
struct GroupFriends: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    var openGroup: (() -> Void)? = nil

    var body: some View {
        let group = model.group
        if group.isActive {
            VStack(alignment: .leading, spacing: 8) {
                if dynamicTypeSize.isAccessibilitySize {
                    ScrollView(.vertical) {
                        VStack(alignment: .leading, spacing: 8) { friends(group) }
                    }
                    .frame(maxHeight: 240)
                } else {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) { friends(group) }
                    }
                    .scrollClipDisabled()
                }
                if model.offlineMap.isShown, !group.riders.isEmpty {
                    Text("Friends cannot be shown on the offline map.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
        }
    }

    /// It would cover the times standing on the routes.
    private var choosingRoute: Bool {
        if case .preview = model.stage { true } else { false }
    }

    @ViewBuilder
    private func friends(_ group: GroupRide) -> some View {
        if group.connection != .online {
            chip(name: group.connection == .connecting ? "Connecting…" : "No connection", detail: "Friends may have moved",
                 color: RideTheme.warning)
        } else if group.riders.isEmpty, !choosingRoute {
            Button {
                if let openGroup { openGroup() } else { model.showingGroup = true }
            } label: {
                chip(name: "Just you so far", detail: "Share the invite", color: .gray)
            }
            .buttonStyle(PressStyle())
            .accessibilityHint("Opens the group ride")
            .accessibilityIdentifier("inviteChip")
        }
        ForEach(group.riders) { rider in
            Button { model.provider?.focusOnRider(rider.id) } label: {
                chip(name: GroupRide.titled(rider), detail: group.detail(rider),
                     color: rider.isStale(at: group.now) ? .gray : GroupPalette.color(rider.slot))
            }
            .buttonStyle(PressStyle())
            .disabled(model.offlineMap.isShown || model.provider == nil)
            .accessibilityHint(model.offlineMap.isShown ? "Friends cannot be shown on the offline map" : "Shows them on the map")
            .accessibilityIdentifier("groupRider-\(rider.slot)")
        }
    }

    private func chip(name: String, detail: String, color: Color) -> some View {
        HStack(spacing: 8) {
            Circle().fill(color).frame(width: 12, height: 12)
            VStack(alignment: .leading, spacing: 0) {
                Text(name).font(.subheadline.weight(.bold))
                Text(detail).font(.caption.weight(.medium)).monospacedDigit().opacity(0.8)
            }
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: dynamicTypeSize.isAccessibilitySize ? .infinity : 240, alignment: .leading)
        }
        .padding(.horizontal, 12)
        .frame(minWidth: RideTheme.ridingTarget, maxWidth: dynamicTypeSize.isAccessibilitySize ? .infinity : nil,
               minHeight: RideTheme.ridingTarget, alignment: .leading)
        .mapGlassSurface(Capsule())
        .contentShape(Capsule())
    }
}

struct HazardTiles: View {
    let select: (GroupMessage.HazardKind) -> Bool
    @State private var wasRefused = false

    var body: some View {
        LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible())], spacing: 10) {
            ForEach(GroupMessage.HazardKind.allCases, id: \.self) { kind in
                Button { wasRefused = !select(kind) } label: {
                    VStack(spacing: 6) {
                        Image(systemName: Self.symbol(kind)).font(.title2)
                        Text(kind.rawValue.capitalized).font(.subheadline.weight(.semibold)).multilineTextAlignment(.center)
                    }
                    .foregroundStyle(Color.primary)
                    .frame(maxWidth: .infinity, minHeight: 76)
                    .background(Color.primary.opacity(0.08), in: RoundedRectangle(cornerRadius: 16))
                    .contentShape(Rectangle())
                }
                .accessibilityIdentifier("groupHazard-\(kind.rawValue)")
            }
        }
        .buttonStyle(.plain)
        if wasRefused {
            Text("Couldn't mark the hazard. Wait a moment and try again.")
                .font(.footnote).foregroundStyle(RideTheme.warning)
        }
    }

    private static func symbol(_ kind: GroupMessage.HazardKind) -> String {
        switch kind {
        case .pothole: "circle.dotted"
        case .gravel: "mountain.2.fill"
        case .water: "drop.fill"
        case .police: "shield.fill"
        case .roadblock: "nosign"
        }
    }
}

struct HazardButton: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        if model.group.isActive {
            Button { model.openHazardPicker() } label: {
                VStack(spacing: 2) {
                    Image(systemName: "exclamationmark.triangle.fill").font(.title2.weight(.semibold))
                        .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                    if dynamicTypeSize < .accessibility1 { Text("Hazard").font(.caption2.weight(.semibold)) }
                }
                .foregroundStyle(.black)
                .frame(minWidth: 60, maxWidth: .infinity, minHeight: 60)
                .background(Color.orange, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                .contentShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
            }
            .buttonStyle(PressStyle())
            .accessibilityLabel("Mark a hazard")
            .disabled(!model.group.knowsPosition)
            .accessibilityIdentifier("markHazardButton")
            .sheet(isPresented: Binding(get: { model.showingHazardPicker }, set: { if !$0 { model.closeHazardPicker() } })) {
                NavigationStack {
                    List {
                        Section {
                            HazardTiles { kind in
                                guard model.group.mark(kind) else { return false }
                                model.closeHazardPicker()
                                return true
                            }
                        } footer: {
                            Text("Use these only while stopped, or ask a pillion to.")
                        }
                    }
                    .rideListStyle()
                    .navigationTitle("Mark a hazard")
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { model.closeHazardPicker() } } }
                }
                .presentationDetents(dynamicTypeSize.isAccessibilitySize ? [.large] : [.medium, .large])
            }
        }
    }
}

/// Start, join or run a group ride.
struct GroupSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var pasted = ""
    @State private var pasteFailed = false
    @State private var confirmingHelp = false
    @State private var confirmingLeave = false

    var body: some View {
        @Bindable var group = model.group
        NavigationStack {
            List {
                Group {
                    if group.isActive { active(group) } else { joining(group) }
                }
                .listRowBackground(RideTheme.card)
            }
            .rideListStyle()
            .navigationTitle("Group ride")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
        .tint(RideTheme.cobalt)
        .onDisappear { pasted = ""; group.dismissOffer() }
    }

    /// Why nothing can be done about a group now, or what is wrong with an invitation.
    @ViewBuilder
    private func notices(_ group: GroupRide) -> some View {
        if !group.isActive || group.offered != nil, let reason = model.groupBlocker {
            Section { Label(reason, systemImage: "exclamationmark.triangle").foregroundStyle(RideTheme.warning) }
        }
        if let problem = group.problem {
            Section {
                Text(problem).foregroundStyle(RideTheme.warning).accessibilityIdentifier("groupProblem")
            }
        }
    }

    // MARK: Not in a group

    @ViewBuilder
    private func joining(_ group: GroupRide) -> some View {
        @Bindable var group = group
        notices(group)
        Section {
            TextField("Your name", text: $group.name)
                .textContentType(.givenName)
                .autocorrectionDisabled()
                .accessibilityIdentifier("groupNameField")
        } footer: {
            Text("What friends see next to your arrow.")
        }
        Section {
            Text("Everyone with this link can see your name, position, speed, direction and shared messages. Anyone with the link can pass it on. Sharing stops when you leave, end your ride, or 12 hours pass. Messages are encrypted; the relay can't read them.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        Section {
            if let offered = group.offered {
                Button("Join this group", systemImage: "person.2.fill") { model.joinGroup(offered) }
                    .bold()
                    .disabled(!group.hasName || model.groupBlocker != nil)
                    .accessibilityIdentifier("joinGroupButton")
            } else {
                if group.rejoinable != nil {
                    let layout = dynamicTypeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout())
                    layout {
                        Button { model.rejoinGroup() } label: {
                            HStack(alignment: .firstTextBaseline, spacing: 12) {
                                Image(systemName: "arrow.uturn.forward").accessibilityHidden(true)
                                Text("Rejoin your last group")
                                    .lineLimit(nil)
                                    .multilineTextAlignment(.leading)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                            .disabled(!group.hasName || model.groupBlocker != nil)
                            .accessibilityIdentifier("rejoinGroupButton")
                        if !dynamicTypeSize.isAccessibilitySize { Spacer() }
                        RowMenu(name: "Rejoin your last group") {
                            Button("Forget it", systemImage: "trash", role: .destructive) { group.forget() }
                        }
                    }
                    .buttonStyle(.borderless)
                    .swipeActions { Button("Forget it", role: .destructive) { group.forget() } }
                }
                Button("Start a group", systemImage: "plus.circle.fill") { model.startGroup() }
                    .disabled(!group.hasName || model.groupBlocker != nil)
                    .accessibilityIdentifier("startGroupButton")
            }
        }
        if group.offered != nil {
            Section {
                Button("Don't join", role: .cancel) { group.dismissOffer() }.accessibilityIdentifier("declineGroupButton")
            }
        } else {
            Section("Have an invite?") {
                HStack {
                    TextField("Paste the link", text: $pasted)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        .accessibilityIdentifier("groupLinkField")
                    Button("Open") {
                        pasteFailed = !model.openGroupLink(pasted)
                        if !pasteFailed { pasted = "" }
                    }
                    .disabled(pasted.isEmpty)
                    .buttonStyle(.borderless)
                }
                if pasteFailed { Text("That isn't a group ride link.").font(.footnote).foregroundStyle(.red) }
            }
        }
    }

    // MARK: In a group

    @ViewBuilder
    private func active(_ group: GroupRide) -> some View {
        @Bindable var group = group
        notices(group)
        if let offered = group.offered {
            Section {
                Text("You can be in only one group. Everyone with the other link can see your name, position, speed, direction and shared messages. Anyone with the link can pass it on. Sharing stops when you leave, end your ride, or 12 hours pass.")
                    .font(.footnote).foregroundStyle(.secondary)
                Button("Leave this group and join the other", systemImage: "arrow.left.arrow.right") { model.joinGroup(offered) }
                    .disabled(model.groupBlocker != nil)
                    .accessibilityIdentifier("switchGroupButton")
                Button("Stay in this one", role: .cancel) { group.dismissOffer() }.accessibilityIdentifier("declineGroupButton")
            } header: {
                Text("Another invitation")
            }
        }
        // Until somebody joins, inviting is all there is to do.
        if group.riders.isEmpty { invite(group) }
        Section {
            LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible())], spacing: 10) {
                note("Fuel stop", "fuelpump.fill", .fuel)
                note("Wait for me", "hand.raised.fill", .wait)
                note("Pulling over", "parkingsign", .pullOver)
                note("Go on without me", "arrow.forward.circle.fill", .goOn)
                note("All good", "hand.thumbsup.fill", .allGood)
                note("Need help", "exclamationmark.triangle.fill", .help)
            }
            .buttonStyle(.plain)
            .listRowInsets(EdgeInsets(top: 10, leading: 10, bottom: 10, trailing: 10))
            if group.noteIsWaiting { waiting }
        } header: {
            Text("Tell the group")
        } footer: {
            Text("Use these only while stopped, or ask a pillion to. Need help reaches only this group, not emergency services.")
        }
        .alert("Tell everyone you need help?", isPresented: $confirmingHelp) {
            Button("Send", role: .destructive) { send(.help) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Asks this group only. This is not emergency services, and delivery is not guaranteed.")
        }

        Section {
            HazardTiles { kind in
                guard model.markHazard(kind) else { return false }
                dismiss()
                return true
            }
            .disabled(!group.knowsPosition)
            .listRowInsets(EdgeInsets(top: 10, leading: 10, bottom: 10, trailing: 10))
        } header: {
            Text("Mark a hazard")
        } footer: {
            Text(group.knowsPosition ? "Use these only while stopped, or ask a pillion to. Pins expire after 30 minutes."
                 : "Location unavailable — can't mark a hazard. Try again when a position is available.")
        }

        Section("Riders") {
            if group.riders.isEmpty { Text("Nobody else yet.").foregroundStyle(.secondary) }
            ForEach(group.riders) { rider in
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 12) {
                        Circle().fill(rider.isStale(at: group.now) ? .gray : GroupPalette.color(rider.slot)).frame(width: 14, height: 14)
                            .accessibilityHidden(true)
                        Text(GroupRide.titled(rider))
                    }
                    Text(group.detail(rider)).font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
                }
            }
        }

        if group.roster.plan != nil || model.shareableItinerary != nil {
            Section {
                if let plan = group.roster.plan, let final = plan.places.last {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("To \(final.label)")
                        if plan.places.count > 1 {
                            Text("via \(plan.places.dropLast().map(\.label).joined(separator: ", "))")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Button("Follow \(GroupRide.called(plan.by))'s route", systemImage: "arrow.triangle.turn.up.right.diamond.fill") {
                        model.followGroupPlan()
                    }
                    .disabled(!model.canOpenGroupPlace)
                    .accessibilityIdentifier("followPlanButton")
                }
                if model.shareableItinerary != nil {
                    Button(group.offeredPlan == nil ? "Share destination and stops" : "Share destination and stops again",
                           systemImage: "square.and.arrow.up.on.square") {
                        model.sharePlanWithGroup()
                        dismiss()
                    }
                    .accessibilityIdentifier("sharePlanButton")
                }
                if group.planIsWaiting { waiting }
            } header: {
                Text("Shared route")
            } footer: {
                Text(model.isRiding ? "Following replaces the rest of your ride once the new route is ready. Each phone gets its own directions; a GPX line is not shared."
                     : "Each phone gets its own directions. A GPX line is not shared.")
            }
        }

        Section("Meeting point") {
            if group.meetIsWaiting { waiting }
            if let meet = group.meetingPoint, let place = meet.at {
                Label("Set by \(GroupRide.called(meet.by))", systemImage: "flag.fill")
                Button("Ride there", systemImage: "location.north.fill") { model.rideToMeetingPoint(place) }
                    .disabled(!model.canOpenGroupPlace)
                    .accessibilityIdentifier("rideToMeetingButton")
                Button("Call it off", systemImage: "flag.slash", role: .destructive) { group.meet(at: nil) }
            }
            Button("Meet where I am", systemImage: "mappin.and.ellipse") { group.meet(at: group.here) }
                .disabled(!group.knowsPosition)
                .accessibilityIdentifier("meetHereButton")
            if let target = model.ride?.activeTarget {
                Button("Meet at \(target.label.isEmpty ? "my destination" : target.label)", systemImage: "flag.checkered") {
                    group.meet(at: target.coordinate)
                }
            }
        }

        if !group.riders.isEmpty { invite(group) }
        Section {
            Picker("My place", selection: $group.role) {
                Text("Rider").tag(GroupMessage.Role?.none)
                ForEach(GroupMessage.Role.allCases, id: \.self) { Text(GroupRide.title($0)).tag(GroupMessage.Role?.some($0)) }
            }
            .accessibilityIdentifier("groupRolePicker")
            Picker("Warn when apart by", selection: $group.warnMetres) {
                ForEach(GroupRide.warnChoices, id: \.self) { Text($0 == 0 ? "Off" : "\(Int($0 / 1_000)) km").tag($0) }
            }
            .accessibilityIdentifier("groupWarnPicker")
        } footer: {
            Text("Warns about friends behind you, and when you fall behind the lead. Sweep rides last.")
        }
        Section {
            Button("Leave the group", role: .destructive) { confirmingLeave = true }
                .frame(maxWidth: .infinity)
                .accessibilityIdentifier("leaveGroupButton")
                .alert("Leave the group?", isPresented: $confirmingLeave) {
                    Button("Leave", role: .destructive) { group.leave() }.accessibilityIdentifier("confirmLeaveGroupButton")
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Your position stops being shared. Friends may still see your last place for a while.")
                }
        }
    }

    @ViewBuilder private func invite(_ group: GroupRide) -> some View {
        if let link = group.link {
            Section {
                InviteCode(text: link.absoluteString)
                ShareLink(item: link) { Label("Send the invite", systemImage: "square.and.arrow.up") }
                    .accessibilityIdentifier("shareGroupButton")
            } header: {
                Text("Invite")
            } footer: {
                Text("Friends can scan this with the Camera app. Anyone with the link can pass it on. If it is shared with someone you don't trust, start a new group.")
            }
        }
    }

    private var waiting: some View {
        Label("Waiting for signal. Friends may not have received it; delivery is not guaranteed.", systemImage: "clock.arrow.circlepath")
            .font(.footnote)
            .foregroundStyle(RideTheme.warning)
            .accessibilityIdentifier("groupWaiting")
    }

    private func note(_ title: String, _ symbol: String, _ kind: GroupMessage.Note) -> some View {
        Button {
            if kind == .help { confirmingHelp = true } else { send(kind) }
        } label: {
            VStack(spacing: 6) {
                Image(systemName: symbol).font(.title2)
                Text(title).font(.subheadline.weight(.semibold)).multilineTextAlignment(.center)
            }
            .foregroundStyle(kind == .help ? Color.white : Color.primary)
            .frame(maxWidth: .infinity, minHeight: 76)
            .background(kind == .help ? RideTheme.red : Color.primary.opacity(0.08), in: RoundedRectangle(cornerRadius: 16))
            .contentShape(Rectangle())
        }
        .accessibilityIdentifier("groupNote-\(kind.rawValue)")
    }

    private func send(_ kind: GroupMessage.Note) {
        model.group.say(kind)
        dismiss()
    }

}

/// Its own view, so it is drawn once per invite and not each time a friend moves.
struct InviteCode: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var prepared: (text: String, image: UIImage)?
    let text: String
    /// Slow to make.
    nonisolated private static let context = CIContext()

    static func revealsCode(in phase: ScenePhase) -> Bool { phase == .active }

    var body: some View {
        let visible = Self.revealsCode(in: scenePhase)
        Group {
            if visible, let prepared, prepared.text == text {
                Image(uiImage: prepared.image)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .padding(12)
                    .background(.white, in: RoundedRectangle(cornerRadius: 16))
                    .frame(maxWidth: 210)
                    .frame(maxWidth: .infinity)
                    .accessibilityLabel("QR code to join this group")
                    .privacySensitive()
            } else if !visible {
                Text("Invite hidden")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, minHeight: 180)
                    .accessibilityIdentifier("groupInviteHidden")
            }
        }
        .task(id: visible ? text : nil) {
            guard visible else { prepared = nil; return }
            let image = await Task.detached(priority: .userInitiated) { [text] in Self.qrCode(text) }.value
            guard !Task.isCancelled else { return }
            prepared = image.map { (text, UIImage(cgImage: $0)) }
        }
    }

    nonisolated private static func qrCode(_ text: String) -> CGImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        return filter.outputImage.flatMap { context.createCGImage($0, from: $0.extent) }
    }
}
