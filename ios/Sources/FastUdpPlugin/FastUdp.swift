import Foundation

@objc public class FastUdp: NSObject {
    @objc public func echo(_ value: String) -> String {
        print(value)
        return value
    }
}
