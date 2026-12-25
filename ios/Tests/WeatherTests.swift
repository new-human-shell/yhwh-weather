import XCTest

final class WeatherTests: XCTestCase {
    func testUnitsCityPickerAndWorkshop() throws {
        let app = XCUIApplication()
        app.launch()
        let locationPrompt = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.firstMatch
        if locationPrompt.waitForExistence(timeout: 4), locationPrompt.buttons["Don’t Allow"].exists {
            locationPrompt.buttons["Don’t Allow"].tap()
        }
        let units = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Switch to'")).firstMatch
        XCTAssertTrue(units.waitForExistence(timeout: 25))
        let original = units.label
        units.tap()
        XCTAssertNotEqual(original, units.label)
        let city = app.buttons.matching(NSPredicate(format: "label == 'Choose a city' OR label == 'Change city'")).firstMatch
        city.tap()
        XCTAssertTrue(app.buttons["Search"].waitForExistence(timeout: 5))
        app.buttons["Cancel"].tap()
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Connect agent'")).firstMatch.tap()
        XCTAssertTrue(app.staticTexts["Agent workshop"].waitForExistence(timeout: 10))
    }
}
