import XCTest
@testable import SyncCore

final class FrameAnalysisTests: XCTestCase {
    let w = 64
    let h = 36

    private func picture(_ bar: (Int, Int) -> Bool) -> [UInt8] {
        (0..<(w * h)).map { i in
            let x = i % w, y = i / w
            return bar(x, y) ? 0 : UInt8(40 + (x * 3 + y * 2) % 180)
        }
    }

    func testBlackFrameIsNotUsable() {
        XCTAssertFalse(FrameAnalysis.analyze([UInt8](repeating: 0, count: w * h), width: w, height: h).usable)
        XCTAssertFalse(FrameAnalysis.analyze([UInt8](repeating: 4, count: w * h), width: w, height: h).usable)
    }

    func testFlatGrayIsNotUsable() {
        XCTAssertFalse(FrameAnalysis.analyze([UInt8](repeating: 120, count: w * h), width: w, height: h).usable)
    }

    func testPlainPictureIsKeptWhole() {
        XCTAssertEqual(FrameAnalysis.analyze(picture { _, _ in false }, width: w, height: h),
                       FrameAnalysis.Result(left: 0, top: 0, right: 1, bottom: 1, usable: true))
    }

    func testLetterboxBarsAreCropped() {
        let r = FrameAnalysis.analyze(picture { _, y in y < 5 || y >= h - 5 }, width: w, height: h)
        XCTAssertTrue(r.usable)
        XCTAssertEqual(r.top, 5.0 / Double(h))
        XCTAssertEqual(r.bottom, Double(h - 5) / Double(h))
        XCTAssertEqual(r.left, 0)
        XCTAssertEqual(r.right, 1)
    }

    func testPillarboxBarsAreCropped() {
        let r = FrameAnalysis.analyze(picture { x, _ in x < 8 || x >= w - 8 }, width: w, height: h)
        XCTAssertTrue(r.usable)
        XCTAssertEqual(r.left, 8.0 / Double(w))
        XCTAssertEqual(r.right, Double(w - 8) / Double(w))
        XCTAssertEqual(r.top, 0)
    }

    func testDarkBandOnOneSideIsPartOfThePicture() {
        let r = FrameAnalysis.analyze(picture { _, y in y < 8 }, width: w, height: h)
        XCTAssertTrue(r.usable)
        XCTAssertEqual(r.top, 0)
        XCTAssertEqual(r.bottom, 1)
    }
}
