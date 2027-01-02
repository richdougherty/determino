//! What the library calls the objects that certificates name: each by its numbers, its short name and its long one.

use crate::crypto::der::name_read;

/// What begins alike, and for each of those how it goes on, its short name, and its long one where that differs.
type Names = (&'static str, &'static [(&'static str, &'static str, &'static str)]);

const NAMES: &[Names] = &[
    (
        "2.5.4",
        &[
            ("3", "CN", "commonName"),
            ("4", "SN", "surname"),
            ("5", "serialNumber", ""),
            ("6", "C", "countryName"),
            ("7", "L", "localityName"),
            ("8", "ST", "stateOrProvinceName"),
            ("9", "street", "streetAddress"),
            ("10", "O", "organizationName"),
            ("11", "OU", "organizationalUnitName"),
            ("12", "title", ""),
            ("13", "description", ""),
            ("14", "searchGuide", ""),
            ("15", "businessCategory", ""),
            ("16", "postalAddress", ""),
            ("17", "postalCode", ""),
            ("18", "postOfficeBox", ""),
            ("19", "physicalDeliveryOfficeName", ""),
            ("20", "telephoneNumber", ""),
            ("21", "telexNumber", ""),
            ("22", "teletexTerminalIdentifier", ""),
            ("23", "facsimileTelephoneNumber", ""),
            ("24", "x121Address", ""),
            ("25", "internationaliSDNNumber", ""),
            ("26", "registeredAddress", ""),
            ("27", "destinationIndicator", ""),
            ("28", "preferredDeliveryMethod", ""),
            ("29", "presentationAddress", ""),
            ("30", "supportedApplicationContext", ""),
            ("31", "member", ""),
            ("32", "owner", ""),
            ("33", "roleOccupant", ""),
            ("34", "seeAlso", ""),
            ("35", "userPassword", ""),
            ("36", "userCertificate", ""),
            ("37", "cACertificate", ""),
            ("38", "authorityRevocationList", ""),
            ("39", "certificateRevocationList", ""),
            ("40", "crossCertificatePair", ""),
            ("41", "name", ""),
            ("42", "GN", "givenName"),
            ("43", "initials", ""),
            ("44", "generationQualifier", ""),
            ("45", "x500UniqueIdentifier", ""),
            ("46", "dnQualifier", ""),
            ("47", "enhancedSearchGuide", ""),
            ("48", "protocolInformation", ""),
            ("49", "distinguishedName", ""),
            ("50", "uniqueMember", ""),
            ("51", "houseIdentifier", ""),
            ("52", "supportedAlgorithms", ""),
            ("53", "deltaRevocationList", ""),
            ("54", "dmdName", ""),
            ("65", "pseudonym", ""),
            ("72", "role", ""),
        ],
    ),
    (
        "0.9.2342.19200300.100.1",
        &[("1", "UID", "userId"), ("3", "mail", "rfc822Mailbox"), ("25", "DC", "domainComponent")],
    ),
    (
        "1.2.840.113549.1.9",
        &[
            ("1", "emailAddress", ""),
            ("2", "unstructuredName", ""),
            ("7", "challengePassword", ""),
            ("8", "unstructuredAddress", ""),
        ],
    ),
    (
        "2.5.29",
        &[
            ("9", "subjectDirectoryAttributes", "X509v3 Subject Directory Attributes"),
            ("14", "subjectKeyIdentifier", "X509v3 Subject Key Identifier"),
            ("15", "keyUsage", "X509v3 Key Usage"),
            ("16", "privateKeyUsagePeriod", "X509v3 Private Key Usage Period"),
            ("17", "subjectAltName", "X509v3 Subject Alternative Name"),
            ("18", "issuerAltName", "X509v3 Issuer Alternative Name"),
            ("19", "basicConstraints", "X509v3 Basic Constraints"),
            ("20", "crlNumber", "X509v3 CRL Number"),
            ("21", "CRLReason", "X509v3 CRL Reason Code"),
            ("23", "holdInstructionCode", "Hold Instruction Code"),
            ("24", "invalidityDate", "Invalidity Date"),
            ("27", "deltaCRL", "X509v3 Delta CRL Indicator"),
            ("28", "issuingDistributionPoint", "X509v3 Issuing Distribution Point"),
            ("29", "certificateIssuer", "X509v3 Certificate Issuer"),
            ("30", "nameConstraints", "X509v3 Name Constraints"),
            ("31", "crlDistributionPoints", "X509v3 CRL Distribution Points"),
            ("32", "certificatePolicies", "X509v3 Certificate Policies"),
            ("32.0", "anyPolicy", "X509v3 Any Policy"),
            ("33", "policyMappings", "X509v3 Policy Mappings"),
            ("35", "authorityKeyIdentifier", "X509v3 Authority Key Identifier"),
            ("36", "policyConstraints", "X509v3 Policy Constraints"),
            ("37", "extendedKeyUsage", "X509v3 Extended Key Usage"),
            ("37.0", "anyExtendedKeyUsage", "Any Extended Key Usage"),
            ("46", "freshestCRL", "X509v3 Freshest CRL"),
            ("54", "inhibitAnyPolicy", "X509v3 Inhibit Any Policy"),
            ("55", "targetInformation", "X509v3 AC Targeting"),
            ("56", "noRevAvail", "X509v3 No Revocation Available"),
        ],
    ),
    (
        "1.3.6.1.5.5.7.1",
        &[
            ("1", "authorityInfoAccess", "Authority Information Access"),
            ("2", "biometricInfo", "Biometric Info"),
            ("3", "qcStatements", ""),
            ("4", "ac-auditEntity", ""),
            ("5", "ac-targeting", ""),
            ("6", "aaControls", ""),
            ("7", "sbgp-ipAddrBlock", ""),
            ("8", "sbgp-autonomousSysNum", ""),
            ("9", "sbgp-routerIdentifier", ""),
            ("10", "ac-proxying", ""),
            ("11", "subjectInfoAccess", "Subject Information Access"),
            ("14", "proxyCertInfo", "Proxy Certificate Information"),
        ],
    ),
    (
        "1.3.6.1.5.5.7.2",
        &[
            ("1", "id-qt-cps", "Policy Qualifier CPS"),
            ("2", "id-qt-unotice", "Policy Qualifier User Notice"),
            ("3", "textNotice", ""),
        ],
    ),
    (
        "1.3.6.1.5.5.7.3",
        &[
            ("1", "serverAuth", "TLS Web Server Authentication"),
            ("2", "clientAuth", "TLS Web Client Authentication"),
            ("3", "codeSigning", "Code Signing"),
            ("4", "emailProtection", "E-mail Protection"),
            ("5", "ipsecEndSystem", "IPSec End System"),
            ("6", "ipsecTunnel", "IPSec Tunnel"),
            ("7", "ipsecUser", "IPSec User"),
            ("8", "timeStamping", "Time Stamping"),
            ("9", "OCSPSigning", "OCSP Signing"),
            ("10", "DVCS", "dvcs"),
        ],
    ),
    (
        "1.3.6.1.5.5.7.48",
        &[
            ("1", "OCSP", ""),
            ("2", "caIssuers", "CA Issuers"),
            ("3", "ad_timestamping", "AD Time Stamping"),
            ("4", "AD_DVCS", "ad dvcs"),
            ("5", "caRepository", "CA Repository"),
            ("1.5", "noCheck", "OCSP No Check"),
        ],
    ),
    (
        "1.3.6.1.4.1.311",
        &[
            ("2.1.14", "msExtReq", "Microsoft Extension Request"),
            ("2.1.21", "msCodeInd", "Microsoft Individual Code Signing"),
            ("2.1.22", "msCodeCom", "Microsoft Commercial Code Signing"),
            ("10.3.1", "msCTLSign", "Microsoft Trust List Signing"),
            ("10.3.3", "msSGC", "Microsoft Server Gated Crypto"),
            ("10.3.4", "msEFS", "Microsoft Encrypted File System"),
            ("17.1", "CSPName", "Microsoft CSP Name"),
            ("17.2", "LocalKeySet", "Microsoft Local Key set"),
            ("20.2.2", "msSmartcardLogin", "Microsoft Smartcardlogin"),
            ("20.2.3", "msUPN", "Microsoft Universal Principal Name"),
        ],
    ),
    (
        "2.16.840.1.113730",
        &[
            ("1", "nsCertExt", "Netscape Certificate Extension"),
            ("2", "nsDataType", "Netscape Data Type"),
            ("1.1", "nsCertType", "Netscape Cert Type"),
            ("1.2", "nsBaseUrl", "Netscape Base Url"),
            ("1.3", "nsRevocationUrl", "Netscape Revocation Url"),
            ("1.4", "nsCaRevocationUrl", "Netscape CA Revocation Url"),
            ("1.7", "nsRenewalUrl", "Netscape Renewal Url"),
            ("1.8", "nsCaPolicyUrl", "Netscape CA Policy Url"),
            ("1.12", "nsSslServerName", "Netscape SSL Server Name"),
            ("1.13", "nsComment", "Netscape Comment"),
            ("2.5", "nsCertSequence", "Netscape Certificate Sequence"),
            ("4.1", "nsSGC", "Netscape Server Gated Crypto"),
        ],
    ),
    (
        "1.2.840.113549.1.1",
        &[
            ("1", "rsaEncryption", ""),
            ("2", "RSA-MD2", "md2WithRSAEncryption"),
            ("3", "RSA-MD4", "md4WithRSAEncryption"),
            ("4", "RSA-MD5", "md5WithRSAEncryption"),
            ("5", "RSA-SHA1", "sha1WithRSAEncryption"),
            ("7", "RSAES-OAEP", "rsaesOaep"),
            ("8", "MGF1", "mgf1"),
            ("9", "PSPECIFIED", "pSpecified"),
            ("10", "RSASSA-PSS", "rsassaPss"),
            ("11", "RSA-SHA256", "sha256WithRSAEncryption"),
            ("12", "RSA-SHA384", "sha384WithRSAEncryption"),
            ("13", "RSA-SHA512", "sha512WithRSAEncryption"),
            ("14", "RSA-SHA224", "sha224WithRSAEncryption"),
        ],
    ),
    (
        "1.2.840.10045",
        &[
            ("2.1", "id-ecPublicKey", ""),
            ("3.1.7", "prime256v1", ""),
            ("4.1", "ecdsa-with-SHA1", ""),
            ("4.2", "ecdsa-with-Recommended", ""),
            ("4.3", "ecdsa-with-Specified", ""),
            ("4.3.1", "ecdsa-with-SHA224", ""),
            ("4.3.2", "ecdsa-with-SHA256", ""),
            ("4.3.3", "ecdsa-with-SHA384", ""),
            ("4.3.4", "ecdsa-with-SHA512", ""),
        ],
    ),
    ("1.2.840.10040.4", &[("1", "DSA", "dsaEncryption"), ("3", "DSA-SHA1", "dsaWithSHA1")]),
    ("1.3.101", &[("110", "X25519", ""), ("111", "X448", ""), ("112", "ED25519", ""), ("113", "ED448", "")]),
    (
        "2.16.840.1.101.3.4",
        &[
            ("2.1", "SHA256", "sha256"),
            ("2.2", "SHA384", "sha384"),
            ("2.3", "SHA512", "sha512"),
            ("2.4", "SHA224", "sha224"),
            ("2.6", "SHA512-256", "sha512-256"),
            ("3.1", "dsa_with_SHA224", ""),
            ("3.2", "dsa_with_SHA256", ""),
            ("3.17", "id-ml-dsa-44", "ML-DSA-44"),
            ("3.18", "id-ml-dsa-65", "ML-DSA-65"),
            ("3.19", "id-ml-dsa-87", "ML-DSA-87"),
        ],
    ),
    ("1.3.14.3.2", &[("26", "SHA1", "sha1"), ("27", "DSA-SHA1-old", "dsaWithSHA1-old")]),
];

/// Below these the library knows more than stands above.
const KNOWS_MORE: [&str; 35] = [
    "0.3.4401",
    "0.9.2342.19200300.100",
    "1.0.10118.3",
    "1.2.392.200011",
    "1.2.410",
    "1.2.643.2",
    "1.2.840.10040.2",
    "1.2.840.10045.1",
    "1.2.840.10045.3",
    "1.2.840.10046.2",
    "1.2.840.113533.7",
    "1.2.840.113549.1.1",
    "1.2.840.113549.1.3",
    "1.2.840.113549.1.5",
    "1.2.840.113549.1.7",
    "1.2.840.113549.1.9",
    "1.2.840.113549.1.12",
    "1.2.840.113549.2",
    "1.2.840.113549.3",
    "1.3.101.1.4",
    "1.3.132.0",
    "1.3.132.1",
    "1.3.133.16.840.63",
    "1.3.14.3",
    "1.3.36.3",
    "1.3.6.1.4.1.188.7",
    "1.3.6.1.4.1.1466.344",
    "1.3.6.1.4.1.3029.1",
    "1.3.6.1.5.5",
    "1.3.6.1.7",
    "2.16.840.1.101.3.4.1",
    "2.16.840.1.101.3.4.4",
    "2.23.42",
    "2.23.43",
    "2.5.8",
];

/// And all below these stands there.
const IS_ALL: [&str; 7] =
    ["2.5.4", "2.5.29", "1.3.6.1.5.5.7.1", "1.3.6.1.5.5.7.2", "1.3.6.1.5.5.7.3", "1.2.840.10045.2", "1.2.840.10045.4"];

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Known {
    Named(&'static str, &'static str),
    Not,
    /// The library may have a name for it.
    Untold,
}

/// What these bytes of a name are known by.
pub fn known(bytes: &[u8]) -> Known {
    let Some(numbers) = name_read(bytes) else { return Known::Not };
    fn below<'a>(all: &'a str, one: &str) -> Option<&'a str> {
        all.strip_prefix(one)?.strip_prefix('.')
    }
    for (begins, all) in NAMES {
        let Some(rest) = below(&numbers, begins) else { continue };
        if let Some((_, short, long)) = all.iter().find(|n| n.0 == rest) {
            return Known::Named(short, if long.is_empty() { short } else { long });
        }
    }
    if IS_ALL.iter().any(|k| below(&numbers, k).is_some()) {
        return Known::Not;
    }
    // The ways there have names of their own.
    let is_on_the_way = || {
        let ways = NAMES.iter().map(|n| n.0).chain(KNOWS_MORE);
        ways.chain(["2.5.1.5", "1.3.6.1.5", "2.23"]).any(|w| w == numbers || below(w, &numbers).is_some())
    };
    if KNOWS_MORE.iter().any(|k| below(&numbers, k).is_some()) || is_on_the_way() {
        Known::Untold
    } else {
        Known::Not
    }
}

/// Whether these bytes are this name.
pub fn is(bytes: &[u8], numbers: &str) -> bool {
    name_read(bytes).is_some_and(|n| n == numbers)
}
