//! What the library finds wrong, and as what Conscrypt throws it.

use crate::jvm::Trouble;

pub(crate) const ELSE: &str = "java/lang/RuntimeException";
pub(crate) const KEY: &str = "java/security/InvalidKeyException";
pub(crate) const PADDING: &str = "javax/crypto/BadPaddingException";
pub(crate) const PARAMETER: &str = "java/security/InvalidAlgorithmParameterException";
const SIGNATURE: &str = "java/security/SignatureException";
pub(crate) const PARSING: &str = "com/android/org/conscrypt/OpenSSLX509CertificateFactory$ParsingException";
pub(crate) const ARGUMENT: &str = "java/lang/IllegalArgumentException";

/// The errors of each part of the library: the reason's number.
pub(crate) const REASONS: &[(&str, &str, u32)] = &[
    ("BN", "CALLED_WITH_EVEN_MODULUS", 104),
    ("BN", "BIGNUM_TOO_LONG", 102),
    ("BN", "DIV_BY_ZERO", 105),
    ("BN", "NEGATIVE_NUMBER", 109),
    ("DSA", "BAD_Q_VALUE", 100),
    ("DSA", "MODULUS_TOO_LARGE", 102),
    ("DSA", "DECODE_ERROR", 105),
    ("DSA", "INVALID_PARAMETERS", 107),
    ("EVP", "MISSING_PARAMETERS", 118),
    ("EVP", "INVALID_PARAMETERS", 133),
    ("EVP", "INVALID_BUFFER_SIZE", 137),
    ("EVP", "PRIVATE_KEY_WAS_NOT_SEED", 139),
    ("EVP", "internal error", 68),
    ("EVP", "function should not have been called", 66),
    ("RSA", "MODULUS_TOO_LARGE", 128),
    ("RSA", "KEY_SIZE_TOO_SMALL", 126),
    ("RSA", "BAD_RSA_PARAMETERS", 104),
    ("RSA", "BAD_E_VALUE", 101),
    ("RSA", "D_OUT_OF_RANGE", 147),
    ("RSA", "N_NOT_EQUAL_P_Q", 132),
    ("RSA", "D_E_NOT_CONGRUENT_TO_1", 119),
    ("RSA", "CRT_VALUES_INCORRECT", 111),
    ("RSA", "TOO_MANY_ITERATIONS", 141),
    ("RSA", "DATA_TOO_LARGE_FOR_MODULUS", 115),
    ("RSA", "VALUE_MISSING", 144),
    ("RSA", "DATA_LEN_NOT_EQUAL_TO_MOD_LEN", 112),
    ("RSA", "DIGEST_TOO_BIG_FOR_RSA_KEY", 118),
    ("RSA", "BLOCK_TYPE_IS_NOT_01", 107),
    ("RSA", "BAD_FIXED_HEADER_DECRYPT", 102),
    ("RSA", "BAD_PAD_BYTE_COUNT", 103),
    ("RSA", "NULL_BEFORE_BLOCK_MISSING", 131),
    ("RSA", "DATA_TOO_LARGE_FOR_KEY_SIZE", 114),
    ("RSA", "PKCS_DECODING_ERROR", 137),
    ("RSA", "OAEP_DECODING_ERROR", 133),
    ("RSA", "SLEN_CHECK_FAILED", 138),
    ("RSA", "DATA_TOO_SMALL", 116),
    ("RSA", "UNKNOWN_PADDING_TYPE", 143),
    ("EVP", "BUFFER_TOO_SMALL", 100),
    ("EVP", "COMMAND_NOT_SUPPORTED", 101),
    ("EVP", "DECODE_ERROR", 102),
    ("EVP", "ENCODE_ERROR", 105),
    ("EVP", "EXPECTING_A_EC_KEY", 106),
    ("EVP", "EXPECTING_AN_RSA_KEY", 107),
    ("EVP", "ILLEGAL_OR_UNSUPPORTED_PADDING_MODE", 109),
    ("EVP", "INVALID_DIGEST_TYPE", 111),
    ("EVP", "INVALID_MGF1_MD", 113),
    ("EVP", "INVALID_OPERATION", 114),
    ("EVP", "INVALID_PADDING_MODE", 115),
    ("EVP", "INVALID_PSS_SALTLEN", 116),
    ("EVP", "OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE", 125),
    ("EVP", "UNSUPPORTED_ALGORITHM", 128),
    ("EVP", "NOT_A_PRIVATE_KEY", 130),
    ("EVP", "INVALID_PEER_KEY", 134),
    ("EC", "COORDINATES_OUT_OF_RANGE", 101),
    ("EC", "DECODE_ERROR", 128),
    ("EC", "ENCODE_ERROR", 129),
    ("EC", "GROUP_MISMATCH", 130),
    ("EC", "INCOMPATIBLE_OBJECTS", 106),
    ("EC", "INVALID_COFACTOR", 131),
    ("EC", "INVALID_COMPRESSED_POINT", 107),
    ("EC", "INVALID_ENCODING", 109),
    ("EC", "INVALID_FIELD", 110),
    ("EC", "INVALID_FORM", 111),
    ("EC", "INVALID_GROUP_ORDER", 112),
    ("EC", "INVALID_PRIVATE_KEY", 113),
    ("EC", "INVALID_SCALAR", 133),
    ("EC", "MISSING_PARAMETERS", 114),
    ("EC", "passed a null parameter", 67),
    ("EC", "POINT_AT_INFINITY", 119),
    ("EC", "POINT_IS_NOT_ON_CURVE", 120),
    ("EC", "UNKNOWN_GROUP", 123),
    ("ECDSA", "BAD_SIGNATURE", 100),
    ("ECDSA", "MISSING_PARAMETERS", 101),
    ("ECDSA", "passed a null parameter", 67),
    ("ECDH", "NO_PRIVATE_VALUE", 101),
    ("ECDH", "POINT_ARITHMETIC_FAILURE", 102),
    ("RSA", "PADDING_CHECK_FAILED", 136),
    ("RSA", "NO_PUBLIC_EXPONENT", 130),
    ("RSA", "WRONG_SIGNATURE_LENGTH", 145),
    ("RSA", "BAD_SIGNATURE", 105),
    ("RSA", "BAD_ENCODING", 100),
    ("RSA", "BAD_VERSION", 106),
    ("RSA", "DATA_TOO_LARGE", 113),
    ("RSA", "internal error", 68),
    ("RSA", "FIRST_OCTET_INVALID", 122),
    ("RSA", "LAST_OCTET_INVALID", 127),
    ("RSA", "SLEN_RECOVERY_FAILED", 139),
    ("BN", "BAD_ENCODING", 117),
    ("EC", "BUFFER_TOO_SMALL", 100),
    ("EVP", "DIFFERENT_KEY_TYPES", 103),
    ("EVP", "INVALID_SIGNATURE", 131),
    ("X509", "passed a null parameter", 67),
    ("X509", "INVALID_BIT_STRING_BITS_LEFT", 109),
    ("X509", "INVALID_PSS_PARAMETERS", 112),
    ("X509", "PUBLIC_KEY_DECODE_ERROR", 125),
    ("X509", "NAME_TOO_LONG", 135),
    ("X509", "INVALID_PARAMETER", 136),
    ("X509", "SIGNATURE_ALGORITHM_MISMATCH", 137),
    ("X509", "INVALID_FIELD_FOR_VERSION", 139),
    ("X509", "INVALID_VERSION", 140),
    ("PEM", "BAD_BASE64_DECODE", 100),
    ("PEM", "BAD_END_LINE", 102),
    ("PEM", "BAD_IV_CHARS", 103),
    ("PEM", "BAD_PASSWORD_READ", 104),
    ("PEM", "NOT_DEK_INFO", 107),
    ("PEM", "NOT_ENCRYPTED", 108),
    ("PEM", "NOT_PROC_TYPE", 109),
    ("PEM", "NO_START_LINE", 110),
    ("PEM", "NO_DATA", 116),
    ("PEM", "SHORT_HEADER", 112),
    ("PEM", "UNSUPPORTED_ENCRYPTION", 114),
    ("PEM", "UNSUPPORTED_PROC_TYPE_VERSION", 115),
    ("PKCS7", "BAD_PKCS7_VERSION", 100),
    ("PKCS7", "NOT_PKCS7_SIGNED_DATA", 101),
    ("X509V3", "TRAILING_DATA_IN_EXTENSION", 164),
    ("ASN1", "AUX_ERROR", 101),
    ("ASN1", "BAD_OBJECT_HEADER", 103),
    ("ASN1", "BOOLEAN_IS_WRONG_LENGTH", 106),
    ("ASN1", "DECODE_ERROR", 109),
    ("ASN1", "DIGEST_AND_KEY_TYPE_NOT_SUPPORTED", 111),
    ("ASN1", "EXPLICIT_LENGTH_MISMATCH", 119),
    ("ASN1", "EXPLICIT_TAG_NOT_CONSTRUCTED", 120),
    ("ASN1", "FIELD_MISSING", 121),
    ("ASN1", "HEADER_TOO_LONG", 123),
    ("ASN1", "INVALID_BIT_STRING_BITS_LEFT", 141),
    ("ASN1", "INVALID_BMPSTRING", 142),
    ("ASN1", "INVALID_OBJECT_ENCODING", 146),
    ("ASN1", "INVALID_UNIVERSALSTRING", 149),
    ("ASN1", "INVALID_UTF8STRING", 150),
    ("ASN1", "MISSING_VALUE", 155),
    ("ASN1", "MSTRING_NOT_UNIVERSAL", 156),
    ("ASN1", "MSTRING_WRONG_TAG", 157),
    ("ASN1", "NESTED_ASN1_ERROR", 158),
    ("ASN1", "NOT_ENOUGH_DATA", 162),
    ("ASN1", "NO_MATCHING_CHOICE_TYPE", 163),
    ("ASN1", "NULL_IS_WRONG_LENGTH", 164),
    ("ASN1", "SEQUENCE_LENGTH_MISMATCH", 168),
    ("ASN1", "SEQUENCE_NOT_CONSTRUCTED", 169),
    ("ASN1", "STRING_TOO_SHORT", 174),
    ("ASN1", "TOO_LONG", 177),
    ("ASN1", "TYPE_NOT_CONSTRUCTED", 178),
    ("ASN1", "TYPE_NOT_PRIMITIVE", 179),
    ("ASN1", "UNKNOWN_SIGNATURE_ALGORITHM", 184),
    ("ASN1", "WRONG_PUBLIC_KEY_TYPE", 189),
    ("ASN1", "WRONG_TAG", 190),
    ("ASN1", "NESTED_TOO_DEEP", 192),
    ("ASN1", "BAD_TEMPLATE", 193),
    ("ASN1", "INVALID_BIT_STRING_PADDING", 194),
    ("ASN1", "INVALID_INTEGER", 196),
];

/// Where BoringSSL gives up without a word.
pub(crate) const UNTOLD: &str = "";

/// An error of BoringSSL's as Conscrypt throws it: some have a class of their own, the others that of the method.
pub(crate) fn wrong(of: &str, name: &'static str, otherwise: &'static str) -> Trouble {
    if name == UNTOLD {
        return says(otherwise, "Unknown BoringSSL error");
    }
    if of.is_empty() {
        return crate::guest::Stop(format!("{name} on Android isn't modelled")).into();
    }
    let (number, text) = match of {
        "BN" => (3, "bignum routines"),
        "RSA" => (4, "RSA routines"),
        "EVP" => (6, "public key routines"),
        "DSA" => (10, "DSA routines"),
        "EC" => (15, "elliptic curve routines"),
        "ECDSA" => (26, "ECDSA routines"),
        "PEM" => (9, "PEM routines"),
        "X509" => (11, "X.509 certificate routines"),
        "ASN1" => (12, "ASN.1 encoding routines"),
        "PKCS7" => (18, "PKCS7 routines"),
        "X509V3" => (20, "X509 V3 routines"),
        _ => (27, "ECDH routines"),
    };
    let class = match (of, name) {
        ("RSA", "BLOCK_TYPE_IS_NOT_01" | "PKCS_DECODING_ERROR") => PADDING,
        ("RSA", "BAD_SIGNATURE" | "WRONG_SIGNATURE_LENGTH") => SIGNATURE,
        ("RSA", "MODULUS_TOO_LARGE" | "NO_PUBLIC_EXPONENT") => KEY,
        ("RSA", "DATA_TOO_LARGE" | "DATA_TOO_LARGE_FOR_MODULUS" | "DATA_TOO_LARGE_FOR_KEY_SIZE") => {
            "javax/crypto/IllegalBlockSizeException"
        }
        ("EVP", "MISSING_PARAMETERS" | "INVALID_PEER_KEY" | "DECODE_ERROR" | "NOT_A_PRIVATE_KEY") => KEY,
        ("EVP", "UNSUPPORTED_ALGORITHM") | ("ASN1", "UNKNOWN_SIGNATURE_ALGORITHM") => {
            "java/security/NoSuchAlgorithmException"
        }
        ("ASN1", "WRONG_PUBLIC_KEY_TYPE") => KEY,
        ("EVP", "BUFFER_TOO_SMALL") => ARGUMENT,
        _ => otherwise,
    };
    let reason = REASONS.iter().find(|r| (r.0, r.1) == (of, name)).expect("an error of the library's").2;
    fails(class, number << 24 | reason, text, name)
}

pub(crate) fn says(class: &'static str, text: &str) -> Trouble {
    Trouble::Throw(class, Some(text.into()))
}

pub(crate) fn null(text: Option<&str>) -> Trouble {
    Trouble::Throw("java/lang/NullPointerException", text.map(|t| t.into()))
}

pub(crate) fn gone(what: &str) -> Trouble {
    crate::guest::Stop(format!("{what} that BoringSSL has freed on Android")).into()
}

/// The part of the library that finds something wrong first, and what.
pub(crate) type Why = (&'static str, &'static str);

/// Right for the library, but not modelled.
pub(crate) const NO_CURVE: Why = ("EC", "UNKNOWN_GROUP");
pub(crate) const BAD_KEY: Why = ("EVP", "DECODE_ERROR");

/// An error of BoringSSL's as Conscrypt tells it: its number, the part of the library, and its name.
pub(super) fn fails(class: &'static str, number: u32, part: &str, name: &str) -> Trouble {
    Trouble::Throw(class, Some(format!("error:{number:08x}:{part}:OPENSSL_internal:{name}")))
}
