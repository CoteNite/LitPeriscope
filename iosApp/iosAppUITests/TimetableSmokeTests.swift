import XCTest

final class TimetableSmokeTests: XCTestCase {
    @MainActor
    func testShowsSampleWeek() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["--sample-timetable"]
        app.launch()

        let title = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label == %@", "共享课表样例")).firstMatch
        XCTAssertTrue(title.wait(for: \.isHittable, toEqual: true, timeout: 15), "课表样例标题不可见")

        for label in ["高等数学", "09:00–10:40", "教一楼 101"] {
            let text = app.staticTexts.matching(NSPredicate(format: "label == %@", label)).firstMatch
            XCTAssertTrue(text.wait(for: \.isHittable, toEqual: true, timeout: 5), "样例文字不可见：\(label)")
        }
    }

    @MainActor
    func testOfficialEntryCanOpenAccountSettings() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        openAccountSettings(in: app)

        let login = app.buttons.matching(
            NSPredicate(format: "label == %@ OR label == %@", "登录教务", "重新登录")
        ).firstMatch
        XCTAssertTrue(login.waitForExistence(timeout: 5))
    }

    #if targetEnvironment(simulator)
    @MainActor
    func testFullLogoutReturnsToTimetable() throws {
        try XCTSkipUnless(
            ProcessInfo.processInfo.environment["LUOLIT_TEST_CLEAN_SIMULATOR"] == "1",
            "完全退出只在 CI 新建的模拟器上执行"
        )
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        openAccountSettings(in: app)

        let logout = app.buttons["完全退出"].firstMatch
        XCTAssertTrue(logout.wait(for: \.isHittable, toEqual: true, timeout: 5))
        logout.tap()
        let confirm = app.buttons["确认完全退出"].firstMatch
        XCTAssertTrue(confirm.wait(for: \.isHittable, toEqual: true, timeout: 5))
        confirm.tap()
        XCTAssertTrue(app.buttons["账户设置"].firstMatch.wait(for: \.isHittable, toEqual: true, timeout: 5))
    }
    #endif

    @MainActor
    private func openAccountSettings(in app: XCUIApplication) {
        let account = app.buttons["账户设置"].firstMatch
        XCTAssertTrue(account.wait(for: \.isHittable, toEqual: true, timeout: 15))
        account.tap()
    }
}
