"""Compile the controller's actual persistence code on macOS without loading UIKit.
Only UI field storage and the UserDefaults suite are substituted.
"""
from pathlib import Path
import sys

root, dest = map(Path, sys.argv[1:])
source = (root / 'App/ReceiverViewController.swift').read_text()


def member(signature):
    begin = source.index('    ' + signature)
    # All members in this controller end with a closing brace at member indentation.
    if '\n' not in source[begin:source.index('}', begin)]:
        return source[begin:source.index('}', begin) + 1]
    end = source.index('\n    }', begin) + len('\n    }')
    return source[begin:end]


def between(first, following):
    begin = source.index(first)
    return source[begin:source.index(following, begin)]


switch = member('@objc private func headUnitOutputChanged()')
if not (switch.index('saveMotorcycleAddress()') < switch.index('loadMotorcycleAddress()')
        < switch.index('saveHeadUnitOutput()')):
    raise ValueError('recheck settings switch path')
brands = between('        let brands: [(String, [HeadUnitOutput])]', '        headUnitOutput.groups')
restore = between('        let savedOutput = defaults.object(forKey: "headUnitOutputV2")',
                  '        headUnitOutput.addTarget')
save_id = next(line for line in source.splitlines() if '"headUnitOutputV2"' in line and '.set(' in line)
methods = '\n'.join(member(s) for s in (
    'private enum HeadUnitOutput: Int', 'private var outputMode: HeadUnitOutput',
    'private var motorcycleAddressKey:', 'private func loadMotorcycleAddress()',
    '@objc private func saveMotorcycleAddress()'))
# Other tests in this binary supply MotorcycleProfile and the actual display profile.
prefix = '''
import Foundation
enum NinebotOutput { enum Mode { case fiveInch, sevenInch, fourThreeInch } }
enum NativeReceiver { enum ReconnectingInstrument { case ninebot, zeeho62, zeeho, cfmoto, other } }
final class KoveSettingsFixture {
    struct Imported {
        enum Engine { case ninebotFiveV1, ninebotSevenV1, declaredJPEGV1 }
        let engine: Engine
        let id: String
    }
    let vehiclePresets: [Imported] = []
    let importedVehicle: Imported? = nil
    final class Field { var text: String?; var selectedSegmentIndex = 0 }
    let defaults: UserDefaults
    init(defaults: UserDefaults) { self.defaults = defaults }
    let headUnitOutput = Field(), motorcycleAddressField = Field()
    let eryaVideoPortField = Field(), eryaControlPortField = Field()
    var motorcycleLoadedAddressKey: String?
    func updateMotorcycleStatus(_ message: String) {}
'''
code = prefix + methods + '\n    func restore() {\n' + restore + '    }\n'
code += '    func persistSelection() {\n' + save_id + '\n    }\n'
code += '    func checkBrands() {\n' + brands + '''
        let instruments = HeadUnitOutput.menuOrder.filter { $0.usesInstrumentWiFi }
        precondition(instruments.count == 82 && instruments.allSatisfy { $0.recoveryInstrument != nil })
        precondition(brands.flatMap { $0.1 }.map { $0.rawValue }.sorted() == instruments.map { $0.rawValue }.sorted())
        let kove = brands.filter { $0.1.contains(.kove450RRManIsland2) }
        precondition(kove.count == 1 && kove[0].0 == CWL("凯越") && kove[0].1.contains(.kove450RR)
                     && kove[0].1.contains(.kove800XHard) && !kove[0].1.contains(.koveInstrument))
        precondition(brands.filter { $0.0 == CWL("春风") }.map { $0.1 } ==
                     [[.cfmoto5, .cfmoto62, .cfmoto700MT, .cfmoto800MT, .cfmoto800MTX, .cfmoto450MT, .cfmoto450NK, .cfmoto675NK, .cfmoto800NK, .cfmoto800NKAdvanced, .cfmoto675SRR, .cfmoto500SR]])
        precondition(HeadUnitOutput.cfmoto800MTX.title.hasSuffix(CWL("（实验）")))
        precondition(brands.filter { $0.0 == CWL("本田") }.map { $0.1 } ==
                     [[.ns150la, .sundiroNS125LA, .ns150gx25, .wuyangNWG150, .wuyangNWZ150, .nwt150Pro2025, .nwt150Compatible, .wuyangNWF150]])
        precondition(brands.filter { $0.0 == CWL("豪爵") }.map { $0.1 } == [[.ufr150vvl]])
        precondition(brands.filter { $0.0 == CWL("台铃") }.map { $0.1 } == [[.tailing, .tailingSeven]])
        precondition(HeadUnitOutput.tailingSeven.title.hasSuffix(CWL("（实验）")))
        precondition(HeadUnitOutput.wuyangNWG150.title.hasSuffix(CWL("（实验）")))
        precondition(HeadUnitOutput.ufr150vvl.title.hasSuffix(CWL("（实验）")))
        precondition(brands.filter { $0.0 == CWL("张雪") }.map { $0.1 } == [[.zxmoto820r, .zxmoto25, .zxmoto26]])
        precondition(brands.filter { $0.0 == CWL("首驱") }.map { $0.1 } == [[.shouqu, .shouqu5, .shouqu5JPEG, .shouqu62]])
    }
    func verify() {
        let known: [HeadUnitOutput] = [.browser, .carLife, .airPlay, .tailing, .ninebot, .zeeho, .ninebotSeven,
            .ninebot43, .zeehoSEPlus, .zeehoAE2, .cfmoto5, .cfmoto62, .cfmoto700MT, .cfmoto800MT, .cfmoto675SRR,
            .benelliTRK, .vogeDS800X, .zontes368E, .zontes368G, .zontes703RR, .qjSRT550, .kove625X, .moriniXCape1200,
            .kove450Rally, .kove800X, .shouqu, .zeehoAE4i, .koveInstrument, .zxmoto25, .zxmoto26, .ns150la,
            .sundiroNS125LA, .ns150gx25, .zongshenRT150E, .zeehoAE5i, .kove650, .qjSaisai450, .qjSaisai600RS, .cfmoto500SR,
            .vogeSR150C, .kove800XEasyConn, .kove800XTravel24, .kove450R, .kove450RR, .kove450RRHighPerf, .kove450RRManIsland2,
            .kove800XHard, .shouqu5, .shouqu62, .shouqu5JPEG, .zxmoto820r, .zeehoAE6, .wuyangNWG150, .ufr150vvl, .tailingSeven]
        for (id, expected) in known.enumerated() {
            precondition(expected.rawValue == id)
            if expected == .koveInstrument {
                defaults.set(id, forKey: "headUnitOutputV2")
                restore()
                precondition(outputMode == .browser && !HeadUnitOutput.menuOrder.contains(expected))
                continue
            }
            defaults.set(id, forKey: "headUnitOutputV2")
            restore()
            precondition(outputMode == expected && expected.rawValue == id)
            persistSelection()
            precondition(defaults.integer(forKey: "headUnitOutputV2") == id)
            precondition(HeadUnitOutput.menuOrder.filter { $0 == expected }.count == 1)
        }
        for (id, expected) in [(55, HeadUnitOutput.benelli552X2024), (56, .benelli552X2024Test2),
                               (57, .benelli552X2025), (58, .benelli552X2026), (59, .zeehoAE3),
                               (60, .zontes150D), (61, .cfmoto800MTX), (62, .voge250RR),
                               (63, .nwt150Pro2025), (64, .cfmoto450MT), (65, .cfmoto450NK), (66, .cfmoto675NK),
                               (67, .cfmoto800NKAdvanced), (68, .wuyangNWF150), (69, .storr500), (70, .vogeDS625X),
                               (71, .nwt150Compatible), (72, .wuyangNWZ150), (73, .cfmoto800NK), (74, .symHusky150),
                               (75, .zontes175V), (76, .symCruisym250), (77, .kymcoH150), (78, .likemoto250),
                               (79, .niuNX), (80, .cycloneRT250), (81, .qjXiao600), (82, .vogeSR250GT), (83, .qj550ES), (84, .cycloneRC401), (85, .kaiweiT502X)] {
            defaults.set(id, forKey: "headUnitOutputV2")
            restore()
            precondition(outputMode == expected && expected.rawValue == id)
            persistSelection()
            precondition(defaults.integer(forKey: "headUnitOutputV2") == id)
            precondition(HeadUnitOutput.menuOrder.filter { $0 == expected }.count == 1)
        }
        defaults.set(201, forKey: "headUnitOutputV2")
        restore()
        precondition(outputMode == .carLinkDirect && outputMode.rawValue == 201)
        persistSelection()
        precondition(defaults.integer(forKey: "headUnitOutputV2") == 201)
        checkBrands()
        precondition(HeadUnitOutput.zxmoto820r.eylink && !HeadUnitOutput.zxmoto25.eylink && !HeadUnitOutput.zxmoto26.eylink)
        precondition(HeadUnitOutput.kove450RR.motorcycleProfile?.transport == .erya)
        precondition(HeadUnitOutput.kove800XHard.motorcycleProfile == .kove800XHard)
        precondition(HeadUnitOutput.shouqu5JPEG.motorcycleProfile == .shouqu5JPEG)
        precondition(HeadUnitOutput.menuOrder.filter { $0.motorcycleProfile?.transport == .kove450RRH264 } == [.kove450RRManIsland2])
        precondition(HeadUnitOutput.kove450RR.title.hasSuffix(CWL("（实验）")))
        precondition(!HeadUnitOutput.kove450RRManIsland2.title.hasSuffix(CWL("（实验）")))
        precondition(!HeadUnitOutput.zeehoAE6.title.hasSuffix(CWL("（实验）")))
        for (mode, width, height) in [(HeadUnitOutput.shouqu5, 800, 432), (.shouqu62, 1024, 512)] {
            let profile = mode.motorcycleProfile
            precondition(profile?.transport == .shouqu && profile?.shouquVideoSize?.width == width
                         && profile?.shouquVideoSize?.height == height && profile?.fps == 20)
        }
        precondition(HeadUnitOutput.shouqu.motorcycleProfile?.shouquVideoSize == nil && MotorcycleProfile.shouqu.fps == 5)
        func select(_ mode: HeadUnitOutput) {
            headUnitOutput.selectedSegmentIndex = mode.menuIndex
            if motorcycleLoadedAddressKey != nil { saveMotorcycleAddress() }
            loadMotorcycleAddress()
            persistSelection()
        }
        select(.kove450RR)
        motorcycleAddressField.text = "192.0.2.11"; eryaVideoPortField.text = "12011"; eryaControlPortField.text = "12013"
        select(.kove450RRManIsland2)
        precondition(motorcycleAddressField.text == "192.168.13.1" && eryaVideoPortField.text == "11111" && eryaControlPortField.text == "11113")
        motorcycleAddressField.text = "192.0.2.22"; eryaVideoPortField.text = "13011"; eryaControlPortField.text = "13013"
        select(.kove450RR)
        precondition(motorcycleAddressField.text == "192.0.2.11" && eryaVideoPortField.text == "12011" && eryaControlPortField.text == "12013")
        select(.kove450RRManIsland2)
        let next = KoveSettingsFixture(defaults: defaults)
        next.restore(); next.loadMotorcycleAddress()
        precondition(next.outputMode == .kove450RRManIsland2 && next.motorcycleAddressField.text == "192.0.2.22")
        precondition(next.eryaVideoPortField.text == "13011" && next.eryaControlPortField.text == "13013")
        // Older test builds used these numbers while keeping the same per-model address keys.
        for oldID in [28, 32, 35] {
            defaults.set(oldID, forKey: "headUnitOutputV2")
            let upgraded = KoveSettingsFixture(defaults: defaults)
            upgraded.restore()
            precondition(upgraded.outputMode != .kove450RRManIsland2 && defaults.integer(forKey: "headUnitOutputV2") == oldID)
            upgraded.headUnitOutput.selectedSegmentIndex = HeadUnitOutput.kove450RRManIsland2.menuIndex
            upgraded.loadMotorcycleAddress()
            upgraded.persistSelection()
            precondition(defaults.integer(forKey: "headUnitOutputV2") == 45 && upgraded.motorcycleAddressField.text == "192.0.2.22")
            precondition(upgraded.eryaVideoPortField.text == "13011" && upgraded.eryaControlPortField.text == "13013")
        }
        defaults.set(9999, forKey: "headUnitOutputV2"); defaults.set(1, forKey: "headUnitOutput")
        restore(); precondition(outputMode == .carLife)
    }
}
func verifyKoveSettings() {
    let suite = "CarWithin.settings-smoke." + UUID().uuidString
    let defaults = UserDefaults(suiteName: suite)!
    defer { defaults.removePersistentDomain(forName: suite) }
    KoveSettingsFixture(defaults: defaults).verify()
    print("PASS settings: IDs 0...85, retired ID 27, manual reselection from 28/32/35 to 45, brand menus, independent JPEG/H.264 IP and ports, restart, KOVE EY and Shouqu routes")
}
'''
dest.write_text(code.replace('@objc private', 'private').replace('UserDefaults.standard', 'defaults'))
