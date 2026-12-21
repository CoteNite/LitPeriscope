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
    func testOfficialEntryCanOpenAccountSettingsAndReturnAfterFullLogout() {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()

        let account = app.buttons["账户设置"].firstMatch
        XCTAssertTrue(account.wait(for: \.isHittable, toEqual: true, timeout: 15))
        account.tap()
        XCTAssertTrue(app.buttons["登录教务"].firstMatch.waitForExistence(timeout: 5))
        let logout = app.buttons["完全退出"].firstMatch
        XCTAssertTrue(logout.wait(for: \.isHittable, toEqual: true, timeout: 5))
        logout.tap()
        let confirm = app.buttons["确认完全退出"].firstMatch
        XCTAssertTrue(confirm.wait(for: \.isHittable, toEqual: true, timeout: 5))
        confirm.tap()
        XCTAssertTrue(account.wait(for: \.isHittable, toEqual: true, timeout: 5))
    }
}
