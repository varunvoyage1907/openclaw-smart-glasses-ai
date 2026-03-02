import Foundation
import CommonCrypto

/// Service to generate LiveKit access tokens locally
/// In production, this should be done server-side
class TokenService {
    
    static let shared = TokenService()
    
    private init() {}
    
    /// Generate a LiveKit access token
    func generateToken(
        apiKey: String,
        apiSecret: String,
        roomName: String,
        participantIdentity: String,
        participantName: String? = nil
    ) -> String {
        let now = Date()
        let expiry = now.addingTimeInterval(3600) // 1 hour
        
        // JWT Header
        let header: [String: Any] = [
            "alg": "HS256",
            "typ": "JWT"
        ]
        
        // JWT Payload (LiveKit claims)
        let payload: [String: Any] = [
            "iss": apiKey,
            "sub": participantIdentity,
            "name": participantName ?? participantIdentity,
            "iat": Int(now.timeIntervalSince1970),
            "exp": Int(expiry.timeIntervalSince1970),
            "nbf": Int(now.timeIntervalSince1970),
            "video": [
                "roomJoin": true,
                "room": roomName,
                "canPublish": true,
                "canSubscribe": true,
                "canPublishData": true,
            ]
        ]
        
        // Encode header and payload
        let headerData = try! JSONSerialization.data(withJSONObject: header)
        let payloadData = try! JSONSerialization.data(withJSONObject: payload)
        
        let headerBase64 = base64URLEncode(headerData)
        let payloadBase64 = base64URLEncode(payloadData)
        
        // Create signature
        let signatureInput = "\(headerBase64).\(payloadBase64)"
        let signature = hmacSHA256(signatureInput, key: apiSecret)
        let signatureBase64 = base64URLEncode(signature)
        
        return "\(headerBase64).\(payloadBase64).\(signatureBase64)"
    }
    
    private func base64URLEncode(_ data: Data) -> String {
        return data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
    
    private func hmacSHA256(_ string: String, key: String) -> Data {
        let keyData = key.data(using: .utf8)!
        let messageData = string.data(using: .utf8)!
        
        var hmac = [UInt8](repeating: 0, count: Int(CC_SHA256_DIGEST_LENGTH))
        
        keyData.withUnsafeBytes { keyBytes in
            messageData.withUnsafeBytes { messageBytes in
                CCHmac(
                    CCHmacAlgorithm(kCCHmacAlgSHA256),
                    keyBytes.baseAddress,
                    keyData.count,
                    messageBytes.baseAddress,
                    messageData.count,
                    &hmac
                )
            }
        }
        
        return Data(hmac)
    }
}
