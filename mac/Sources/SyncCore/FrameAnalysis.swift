import Foundation

/// Looks at a small grayscale copy of a captured player frame: finds letterbox /
/// pillarbox bars to crop and tells whether the picture shows anything (a failed
/// capture is uniformly black). Swift port of android/core FrameAnalysis.
public enum FrameAnalysis {
    /// Crop box as fractions of the frame, and whether the frame is worth keeping.
    public struct Result: Equatable {
        public var left: Double
        public var top: Double
        public var right: Double
        public var bottom: Double
        public var usable: Bool

        public init(left: Double, top: Double, right: Double, bottom: Double, usable: Bool) {
            self.left = left
            self.top = top
            self.right = right
            self.bottom = bottom
            self.usable = usable
        }
    }

    static let dark = 20.0
    static let minStddev = 6.0
    static let minMean = 10.0

    /// `lum`: row-major luminance (0...255) of a `width` x `height` thumbnail of the frame.
    public static func analyze(_ lum: [UInt8], width: Int, height: Int) -> Result {
        precondition(width > 0 && height > 0 && lum.count >= width * height)
        let unusable = Result(left: 0, top: 0, right: 1, bottom: 1, usable: false)
        func rowMean(_ y: Int) -> Double {
            var s = 0
            for x in 0..<width { s += Int(lum[y * width + x]) }
            return Double(s) / Double(width)
        }
        func colMean(_ x: Int, _ y0: Int, _ y1: Int) -> Double {
            var s = 0
            for y in y0..<y1 { s += Int(lum[y * width + x]) }
            return Double(s) / Double(y1 - y0)
        }

        var top = 0
        while top < height && rowMean(top) < dark { top += 1 }
        var bottom = height
        while bottom > top && rowMean(bottom - 1) < dark { bottom -= 1 }
        if bottom - top < height / 4 { return unusable }
        // Bars come in pairs; a dark band on one side only is part of the picture.
        if abs(top - (height - bottom)) > max(1, height / 18) {
            top = 0
            bottom = height
        }

        var left = 0
        while left < width && colMean(left, top, bottom) < dark { left += 1 }
        var right = width
        while right > left && colMean(right - 1, top, bottom) < dark { right -= 1 }
        if right - left < width / 4 { return unusable }
        if abs(left - (width - right)) > max(1, width / 18) {
            left = 0
            right = width
        }

        var sum = 0.0
        var sq = 0.0
        for y in top..<bottom {
            for x in left..<right {
                let v = Double(lum[y * width + x])
                sum += v
                sq += v * v
            }
        }
        let n = Double((bottom - top) * (right - left))
        let mean = sum / n
        let stddev = (max(sq / n - mean * mean, 0)).squareRoot()
        return Result(left: Double(left) / Double(width), top: Double(top) / Double(height),
                      right: Double(right) / Double(width), bottom: Double(bottom) / Double(height),
                      usable: stddev >= minStddev && mean >= minMean)
    }
}
