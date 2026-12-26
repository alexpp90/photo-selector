import Foundation
import Testing
@testable import PhotoSelectorKit

@Suite("check_no_test_hooks.sh")
struct NoTestHooksScriptTests {
    private static var script: String {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("scripts/check_no_test_hooks.sh").path
    }

    private func runScript(on contents: String) throws -> Int32 {
        let file = FileManager.default.temporaryDirectory
            .appendingPathComponent("hooks-fixture-\(UUID().uuidString)")
        try Data(contents.utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/bash")
        process.arguments = [Self.script, file.path]
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        try process.run()
        process.waitUntilExit()
        return process.terminationStatus
    }

    @Test("A release-like binary passes, even with the refusal literals a release keeps")
    func releasePasses() throws {
        let release = "PhotoSelectorApp\n--ui-scenario\n--ui-self-test\nPST_SHOW_GUI\nThis build has no UI test hooks\n"
        #expect(try runScript(on: release) == 0)
    }

    @Test("A hooks build fails, by type name and by hook-only literal")
    func hooksBuildFails() throws {
        #expect(try runScript(on: "UIScenarioRunner\n") != 0)
        #expect(try runScript(on: "scenario-artifacts\n") != 0)
        #expect(try runScript(on: "layout.boundary_slot_retains_frame\n") != 0)
        #expect(try runScript(on: "slot_next at last photo=\n") != 0)
    }
}

/// The self-test's verdict must reach the exit status (a FAIL line once ended in "all checks passed").
@Suite("UI self-test exit status")
struct SelfTestExitStatusTests {
    private func source(_ relative: String) throws -> String {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        return try String(contentsOf: root.appendingPathComponent(relative), encoding: .utf8)
    }

    @Test("The app exits with the report's verdict, not through NSApp.terminate (which always ends with 0)")
    func exitCarriesVerdict() throws {
        let app = try source("src/PhotoSelectorApp/PhotoSelectorApp.swift")
        // Old code: `NSApp.terminate(passed ? 0 : 1)` ran first and ended the process with status 0.
        #expect(!app.contains("NSApp.terminate(passed"))
        #expect(app.contains("exit(passed ? 0 : 1)"))
    }

    @Test("The smoke script also fails on a report that says a check failed")
    func scriptReadsReport() throws {
        let script = try source("scripts/ui_smoke_test.sh")
        #expect(script.contains("report.get(\"passed\") is not True"))
        #expect(script.contains("report_failed"))
    }

    @Test("The lazy-score check switches AI scoring on first: its default is off")
    func lazyScoreCheckMatchesDefault() throws {
        #expect(AppSettingsDefaults.aestheticScoringEnabled == false)
        let runner = try source("src/PhotoSelectorApp/UISelfTestRunner.swift")
        let check = try #require(runner.range(of: "scoring.ai_score_arrives_lazily"))
        let before = String(runner[runner.startIndex..<check.lowerBound])
        let switchOn = try #require(before.range(of: "aestheticScoringEnabled = true", options: .backwards))
        #expect(runner.distance(from: switchOn.upperBound, to: check.lowerBound) < 1_500)
    }
}
