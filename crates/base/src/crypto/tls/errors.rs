//! What goes wrong, as the library tells it: a reason, and where in its sources it stands, as texts of errors have it.

use serde::{Deserialize, Serialize};

/// A reason of a part of the library.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Told {
    /// The part's number, and the reason's in it.
    pub number: u32,
    pub part: String,
    pub reason: String,
    pub file: String,
    pub line: u32,
    /// Whether there is more about it, which only its address shows.
    pub has_more: bool,
}

/// One after another, the oldest first.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Errors(pub Vec<Told>);

/// Where the library keeps them: no more than these, and the newest stay.
const MOST: usize = 15;

impl Errors {
    pub fn adds(&mut self, told: Told) {
        self.0.push(told);
        if self.0.len() > MOST {
            self.0.remove(0);
        }
    }
}

/// Those of TLS by their numbers, and those that every part has.
const REASONS: &[(&str, u32)] = &[
    ("BUFFER_LIB", 7),
    ("passed a null parameter", 67),
    ("function should not have been called", 66),
    ("internal error", 68),
    ("overflow", 69),
    ("APP_DATA_IN_HANDSHAKE", 100),
    ("ATTEMPT_TO_REUSE_SESSION_IN_DIFFERENT_CONTEXT", 101),
    ("BAD_ALERT", 102),
    ("BAD_CHANGE_CIPHER_SPEC", 103),
    ("BAD_ECC_CERT", 107),
    ("BAD_ECPOINT", 108),
    ("BAD_HANDSHAKE_RECORD", 109),
    ("BAD_HELLO_REQUEST", 110),
    ("BAD_LENGTH", 111),
    ("BAD_PACKET_LENGTH", 112),
    ("BAD_SIGNATURE", 114),
    ("BAD_WRITE_RETRY", 118),
    ("BIO_NOT_SET", 119),
    ("BUFFER_TOO_SMALL", 121),
    ("CA_DN_LENGTH_MISMATCH", 122),
    ("CA_DN_TOO_LONG", 123),
    ("CERTIFICATE_VERIFY_FAILED", 125),
    ("CERT_CB_ERROR", 126),
    ("CERT_LENGTH_MISMATCH", 127),
    ("CLIENTHELLO_PARSE_FAILED", 131),
    ("CLIENTHELLO_TLSEXT", 132),
    ("CONNECTION_REJECTED", 133),
    ("CONNECTION_TYPE_NOT_SET", 134),
    ("DATA_LENGTH_TOO_LONG", 136),
    ("DECODE_ERROR", 137),
    ("DECRYPTION_FAILED", 138),
    ("DECRYPTION_FAILED_OR_BAD_RECORD_MAC", 139),
    ("DIGEST_CHECK_FAILED", 142),
    ("ENCRYPTED_LENGTH_TOO_LONG", 146),
    ("ERROR_ADDING_EXTENSION", 147),
    ("ERROR_IN_RECEIVED_CIPHER_LIST", 148),
    ("ERROR_PARSING_EXTENSION", 149),
    ("EXCESSIVE_MESSAGE_SIZE", 150),
    ("EXTRA_DATA_IN_MESSAGE", 151),
    ("HANDSHAKE_FAILURE_ON_CLIENT_HELLO", 154),
    ("HTTPS_PROXY_REQUEST", 155),
    ("HTTP_REQUEST", 156),
    ("INAPPROPRIATE_FALLBACK", 157),
    ("INVALID_COMMAND", 158),
    ("INVALID_MESSAGE", 159),
    ("INVALID_SSL_SESSION", 160),
    ("LENGTH_MISMATCH", 162),
    ("MISSING_EXTENSION", 164),
    ("MISSING_TMP_ECDH_KEY", 167),
    ("MIXED_SPECIAL_OPERATOR_WITH_GROUPS", 168),
    ("NO_CERTIFICATE_ASSIGNED", 173),
    ("NO_CERTIFICATE_SET", 174),
    ("NO_CIPHERS_AVAILABLE", 175),
    ("NO_CIPHER_MATCH", 177),
    ("NO_COMPRESSION_SPECIFIED", 178),
    ("NO_PRIVATE_KEY_ASSIGNED", 181),
    ("NO_RENEGOTIATION", 182),
    ("NO_SHARED_CIPHER", 184),
    ("OLD_SESSION_CIPHER_NOT_RETURNED", 187),
    ("OLD_SESSION_VERSION_NOT_RETURNED", 188),
    ("PARSE_TLSEXT", 190),
    ("PEER_DID_NOT_RETURN_A_CERTIFICATE", 192),
    ("PEER_ERROR_UNSUPPORTED_CERTIFICATE_TYPE", 193),
    ("PROTOCOL_IS_SHUTDOWN", 194),
    ("PSK_IDENTITY_NOT_FOUND", 195),
    ("PSK_NO_CLIENT_CB", 196),
    ("PSK_NO_SERVER_CB", 197),
    ("RECORD_LENGTH_MISMATCH", 199),
    ("RECORD_TOO_LARGE", 200),
    ("RENEGOTIATION_ENCODING_ERR", 201),
    ("RENEGOTIATION_MISMATCH", 202),
    ("RESUMED_EMS_SESSION_WITHOUT_EMS_EXTENSION", 204),
    ("RESUMED_NON_EMS_SESSION_WITH_EMS_EXTENSION", 205),
    ("SERVERHELLO_TLSEXT", 207),
    ("SESSION_ID_CONTEXT_UNINITIALIZED", 208),
    ("SESSION_MAY_NOT_BE_CREATED", 209),
    ("SSL3_EXT_INVALID_SERVERNAME", 213),
    ("SSL_HANDSHAKE_FAILURE", 215),
    ("SSL_SESSION_ID_CONTEXT_TOO_LONG", 216),
    ("TOO_MANY_EMPTY_FRAGMENTS", 219),
    ("TOO_MANY_WARNING_ALERTS", 220),
    ("UNEXPECTED_EXTENSION", 222),
    ("UNEXPECTED_MESSAGE", 223),
    ("UNEXPECTED_OPERATOR_IN_GROUP", 224),
    ("UNEXPECTED_RECORD", 225),
    ("UNINITIALIZED", 226),
    ("UNKNOWN_ALERT_TYPE", 227),
    ("UNKNOWN_CERTIFICATE_TYPE", 228),
    ("UNKNOWN_CIPHER_RETURNED", 229),
    ("UNKNOWN_SSL_VERSION", 234),
    ("UNSAFE_LEGACY_RENEGOTIATION_DISABLED", 236),
    ("UNSUPPORTED_CIPHER", 237),
    ("UNSUPPORTED_COMPRESSION_ALGORITHM", 238),
    ("UNSUPPORTED_ELLIPTIC_CURVE", 239),
    ("UNSUPPORTED_PROTOCOL", 240),
    ("WRONG_CERTIFICATE_TYPE", 241),
    ("WRONG_CIPHER_RETURNED", 242),
    ("WRONG_CURVE", 243),
    ("WRONG_MESSAGE_TYPE", 244),
    ("WRONG_SIGNATURE_TYPE", 245),
    ("WRONG_SSL_VERSION", 246),
    ("WRONG_VERSION_NUMBER", 247),
    ("INVALID_OUTER_RECORD_TYPE", 251),
    ("NO_COMMON_SIGNATURE_ALGORITHMS", 253),
    ("EXCESS_HANDSHAKE_DATA", 255),
    ("INVALID_COMPRESSION_LIST", 256),
    ("DUPLICATE_EXTENSION", 257),
    ("MISSING_KEY_SHARE", 258),
    ("INVALID_ALPN_PROTOCOL", 259),
    ("TOO_MANY_KEY_UPDATES", 260),
    ("BLOCK_CIPHER_PAD_IS_WRONG", 261),
    ("NO_CIPHERS_SPECIFIED", 262),
    ("RENEGOTIATION_EMS_MISMATCH", 263),
    ("DUPLICATE_KEY_SHARE", 264),
    ("NO_GROUPS_SPECIFIED", 265),
    ("NO_SHARED_GROUP", 266),
    ("PRE_SHARED_KEY_MUST_BE_LAST", 267),
    ("OLD_SESSION_PRF_HASH_MISMATCH", 268),
    ("INVALID_SCT_LIST", 269),
    ("TOO_MUCH_SKIPPED_EARLY_DATA", 270),
    ("PSK_IDENTITY_BINDER_COUNT_MISMATCH", 271),
    ("CANNOT_PARSE_LEAF_CERT", 272),
    ("SERVER_CERT_CHANGED", 273),
    ("WRONG_VERSION_ON_EARLY_DATA", 278),
    ("NO_SUPPORTED_VERSIONS_ENABLED", 280),
    ("EMPTY_HELLO_RETRY_REQUEST", 282),
    ("HANDSHAKE_NOT_COMPLETE", 284),
    ("SERVER_ECHOED_INVALID_SESSION_ID", 286),
    ("SECOND_SERVERHELLO_VERSION_MISMATCH", 288),
    ("APPLICATION_DATA_ON_SHUTDOWN", 291),
    ("UNCOMPRESSED_CERT_TOO_LARGE", 293),
    ("UNKNOWN_CERT_COMPRESSION_ALG", 294),
    ("INVALID_SIGNATURE_ALGORITHM", 295),
    ("TLS13_DOWNGRADE", 297),
    ("TOO_MUCH_READ_EARLY_DATA", 300),
    ("KEY_USAGE_BIT_INCORRECT", 302),
    ("INCONSISTENT_CLIENT_HELLO", 303),
    ("NO_APPLICATION_PROTOCOL", 307),
    ("ECH_SERVER_CONFIG_AND_PRIVATE_KEY_MISMATCH", 310),
    ("ECH_SERVER_CONFIG_UNSUPPORTED_EXTENSION", 311),
    ("UNSUPPORTED_ECH_SERVER_CONFIG", 312),
    ("ECH_SERVER_WOULD_HAVE_NO_RETRY_CONFIGS", 313),
    ("INVALID_CLIENT_HELLO_INNER", 314),
    ("INVALID_ALPN_PROTOCOL_LIST", 315),
    ("INVALID_ECH_PUBLIC_NAME", 317),
    ("INVALID_ECH_CONFIG_LIST", 318),
    ("ECH_REJECTED", 319),
    ("INVALID_OUTER_EXTENSION", 320),
    ("INCONSISTENT_ECH_NEGOTIATION", 321),
    ("INVALID_SPAKE2PLUSV1_VALUE", 324),
    ("PAKE_EXHAUSTED", 325),
    ("PEER_PAKE_MISMATCH", 326),
    ("UNSUPPORTED_CREDENTIAL_LIST", 327),
    ("DUPLICATE_GROUP", 330),
    ("INVALID_PSK_FOR_CONNECTION", 331),
    ("NO_SUPPORTED_PSK_MODE", 332),
    ("UNSUPPORTED_CERTIFICATE", 334),
    ("UNUSABLE_ECH_CONFIG_LIST", 337),
    ("SSLV3_ALERT_CLOSE_NOTIFY", 1000),
    ("SSLV3_ALERT_UNEXPECTED_MESSAGE", 1010),
    ("SSLV3_ALERT_BAD_RECORD_MAC", 1020),
    ("TLSV1_ALERT_DECRYPTION_FAILED", 1021),
    ("TLSV1_ALERT_RECORD_OVERFLOW", 1022),
    ("SSLV3_ALERT_DECOMPRESSION_FAILURE", 1030),
    ("SSLV3_ALERT_HANDSHAKE_FAILURE", 1040),
    ("SSLV3_ALERT_NO_CERTIFICATE", 1041),
    ("SSLV3_ALERT_BAD_CERTIFICATE", 1042),
    ("SSLV3_ALERT_UNSUPPORTED_CERTIFICATE", 1043),
    ("SSLV3_ALERT_CERTIFICATE_REVOKED", 1044),
    ("SSLV3_ALERT_CERTIFICATE_EXPIRED", 1045),
    ("SSLV3_ALERT_CERTIFICATE_UNKNOWN", 1046),
    ("SSLV3_ALERT_ILLEGAL_PARAMETER", 1047),
    ("TLSV1_ALERT_UNKNOWN_CA", 1048),
    ("TLSV1_ALERT_ACCESS_DENIED", 1049),
    ("TLSV1_ALERT_DECODE_ERROR", 1050),
    ("TLSV1_ALERT_DECRYPT_ERROR", 1051),
    ("TLSV1_ALERT_EXPORT_RESTRICTION", 1060),
    ("TLSV1_ALERT_PROTOCOL_VERSION", 1070),
    ("TLSV1_ALERT_INSUFFICIENT_SECURITY", 1071),
    ("TLSV1_ALERT_INTERNAL_ERROR", 1080),
    ("TLSV1_ALERT_INAPPROPRIATE_FALLBACK", 1086),
    ("TLSV1_ALERT_USER_CANCELLED", 1090),
    ("TLSV1_ALERT_NO_RENEGOTIATION", 1100),
    ("TLSV1_ALERT_UNSUPPORTED_EXTENSION", 1110),
    ("TLSV1_ALERT_CERTIFICATE_UNOBTAINABLE", 1111),
    ("TLSV1_ALERT_UNRECOGNIZED_NAME", 1112),
    ("TLSV1_ALERT_BAD_CERTIFICATE_STATUS_RESPONSE", 1113),
    ("TLSV1_ALERT_BAD_CERTIFICATE_HASH_VALUE", 1114),
    ("TLSV1_ALERT_UNKNOWN_PSK_IDENTITY", 1115),
    ("TLSV1_ALERT_CERTIFICATE_REQUIRED", 1116),
    ("TLSV1_ALERT_NO_APPLICATION_PROTOCOL", 1120),
    ("TLSV1_ALERT_ECH_REQUIRED", 1121),
];

impl Told {
    pub fn of_tls(reason: &str, file: &str, line: u32) -> Told {
        let number = REASONS.iter().find(|r| r.0 == reason).unwrap_or_else(|| panic!("{reason} has a number")).1;
        let file = format!("external/boringssl/src/ssl/{file}.cc");
        let (part, reason) = ("SSL routines".into(), reason.into());
        Told { number: 16 << 24 | number, part, reason, file, line, has_more: false }
    }

    /// An alert that the other side sent.
    pub fn of_alert(alert: u8, line: u32) -> Told {
        let number = 1000 + alert as u32;
        let reason = REASONS.iter().find(|r| r.1 == number).map_or_else(|| format!("reason({number})"), |r| r.0.into());
        let told = Told::of_tls("BAD_ALERT", "tls_record", line);
        Told { number: 16 << 24 | number, reason, has_more: true, ..told }
    }

    /// One of another part of the library: that part's number and name, and the file under `crypto`.
    pub fn of(part: (u32, &str), reason: (u32, &str), file: &str, line: u32) -> Told {
        let file = format!("external/boringssl/src/crypto/{file}");
        Told {
            number: part.0 << 24 | reason.0,
            part: part.1.into(),
            reason: reason.1.into(),
            file,
            line,
            has_more: false,
        }
    }

    /// With more about it than its reason.
    pub fn more(self) -> Told {
        Told { has_more: true, ..self }
    }

    /// As it is told with no more about where.
    pub fn text(&self) -> String {
        format!("error:{:08x}:{}:OPENSSL_internal:{}", self.number, self.part, self.reason)
    }
}

/// A reason of TLS's own: its name, the file without its ending, and the line.
#[macro_export]
macro_rules! told {
    ($reason:expr, $file:expr, $line:expr) => {
        $crate::crypto::tls::errors::Told::of_tls($reason, $file, $line)
    };
}
