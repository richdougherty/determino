use super::*;

/// What is said of these pieces, one line for each event, with where it is.
fn all(parser: &mut Parser, pieces: &[&[u8]]) -> Vec<String> {
    let mut said = vec![];
    for (i, piece) in pieces.iter().chain([&&b""[..]]).enumerate() {
        parser.feed(piece, i == pieces.len());
        loop {
            let step = parser.step();
            let (line, column) = parser.place();
            said.push(match step {
                Step::Event(Event::Text(text)) => format!("{line}:{column} {text:?}"),
                Step::Event(Event::Start { name, attributes }) => {
                    let whole = |n: &Name| format!("{{{}}}{}:{}", n.uri, n.prefix, n.local);
                    let given = attributes.iter().map(|(n, v)| format!(" {}={v:?}", whole(n)));
                    format!("{line}:{column} {}{}", whole(&name), given.collect::<String>())
                }
                Step::Event(e) => format!("{line}:{column} {e:?}"),
                Step::Done => break,
                Step::Failed(e) => {
                    said.push(format!("{line}:{column} {}", e.says()));
                    return said;
                }
            });
        }
    }
    said
}

fn of(text: &str) -> Vec<String> {
    all(&mut Parser::new("UTF-8", true), &[text.as_bytes()])
}

fn last(text: &str) -> String {
    of(text).pop().unwrap()
}

const DOCUMENT: &str =
    "<?xml version='1.0'?>\n<a xmlns='u' xmlns:p='v' p:x=' 1 &lt;'>t&amp;\r\nu<p:b/><![CDATA[<]]></a>\n<!--c-->";

#[test]
fn says_what_a_document_has_in_its_order_and_where() {
    let expected = [
        "2:0 StartNamespace { prefix: \"\", uri: \"u\" }",
        "2:0 StartNamespace { prefix: \"p\", uri: \"v\" }",
        "2:0 {u}:a {v}p:x=\" 1 <\"",
        "2:39 \"t\"",
        "2:40 \"&\"",
        "2:45 \"\\n\"",
        "3:0 \"u\"",
        "3:1 {v}p:b",
        "3:7 End",
        "3:7 StartCdata",
        "3:16 \"<\"",
        "3:17 EndCdata",
        "3:20 End",
        "3:20 EndNamespace",
        "3:20 EndNamespace",
        "4:0 Comment(\"c\")",
    ];
    assert_eq!(of(DOCUMENT), expected);
}

#[test]
fn says_the_same_of_small_pieces_and_in_other_codings() {
    let whole = of(DOCUMENT);
    let small: Vec<&[u8]> = DOCUMENT.as_bytes().chunks(1).collect();
    assert_eq!(all(&mut Parser::new("UTF-8", true), &small), whole);
    for (name, order) in [("UTF-16LE", u16::to_le_bytes as fn(u16) -> [u8; 2]), ("UTF-16", u16::to_be_bytes)] {
        let bytes: Vec<u8> = DOCUMENT.encode_utf16().flat_map(order).collect();
        assert_eq!(all(&mut Parser::new(name, true), &[&bytes]), whole);
    }
}

#[test]
fn entities_stand_for_what_was_declared_first() {
    let dtd = "<!DOCTYPE a [<!ENTITY e '<b>&f;</b>'><!ENTITY f 'x&#13;&#38;lt;'><!ENTITY f 'late'><!ATTLIST a c NMTOKENS ' &f;  y '>]>";
    let said = of(&format!("{dtd}<a>&e;</a>"));
    // All that an entity stands for is where it is named.
    let at = dtd.len();
    let within = at + "<a c='x y'>".len() - " c='x y'".len();
    let expected = [
        format!("1:{at} {{}}:a {{}}:c=\"x <  y\""),
        format!("1:{within} {{}}:b"),
        format!("1:{within} \"x\\r\""),
        format!("1:{within} \"<\""),
        format!("1:{within} End"),
        format!("1:{} End", within + 3),
    ];
    let expected = expected.map(|e| e.replace("x <  y", "x < y"));
    assert_eq!(said[2..], expected);
}

#[test]
fn an_external_entity_is_read_by_a_parser_of_its_own() {
    let mut parser = Parser::new("UTF-8", true);
    parser.feed(b"<!DOCTYPE a [<!ENTITY x SYSTEM 's'><!ENTITY e 'v'>]><a xmlns:p='u'>&x;</a>", false);
    let context = loop {
        match parser.step() {
            Step::Event(Event::Entity { context, system, .. }) if system == "s" => break context,
            Step::Event(_) => {}
            other => panic!("{other:?}"),
        }
    };
    let mut child = parser.child(&context);
    assert_eq!(all(&mut child, &[b"<p:c>&e;&x;"]), ["1:0 {u}p:c", "1:5 \"v\"", "1:8 recursive entity reference"]);
    parser.refuse();
    assert_eq!(parser.step(), Step::Failed(Error::ExternalEntity));
}

#[test]
fn what_is_wrong_is_told_with_where_it_stands() {
    for (text, says) in [
        ("", "1:0 no element found"),
        ("<a>", "1:3 no element found"),
        ("<a></b>", "1:5 mismatched tag"),
        ("<a b='1' b='2'/>", "1:9 duplicate attribute"),
        ("<a>&x;</a>", "1:3 undefined entity"),
        ("<a>]]></a>", "1:5 not well-formed (invalid token)"),
        ("<a/><b/>", "1:4 junk after document element"),
        (" <?xml version='1.0'?><a/>", "1:1 XML or text declaration not at start of entity"),
        ("<?xml version='1.0' standalone='x'?><a/>", "1:32 XML declaration not well-formed"),
        ("<a xmlns:p=''/>", "1:0 must not undeclare prefix"),
        ("<p:a/>", "1:0 unbound prefix"),
        ("<a><![CDATA[x", "1:13 unclosed CDATA section"),
        ("<!DOCTYPE a [<!ELEMENT a (b,c|d)>]><a/>", "1:29 syntax error"),
        ("<!DOCTYPE a [<!ENTITY e '<b>'>]><a>&e;</b></a>", "1:35 asynchronous entity"),
    ] {
        assert_eq!(last(text), says, "{text}");
    }
}

#[test]
fn entities_of_entities_are_refused_once_they_are_too_many() {
    let mut dtd = "<!DOCTYPE a [<!ENTITY e0 'lol'>".to_string();
    for i in 1..9 {
        dtd += &format!("<!ENTITY e{i} '{}'>", format!("&e{};", i - 1).repeat(10));
    }
    let said = last(&format!("{dtd}]><a b='&e8;'/>"));
    assert!(said.ends_with("limit on input amplification factor (from DTD and entities) breached"), "{said}");
}

#[test]
fn one_that_was_written_down_goes_on_as_it_was() {
    let (first, second) = DOCUMENT.as_bytes().split_at(60);
    let mut parser = Parser::new("UTF-8", true);
    let before = {
        parser.feed(first, false);
        std::iter::from_fn(|| if let Step::Event(e) = parser.step() { Some(e) } else { None }).count()
    };
    let mut copy: Parser = serde_json::from_str(&serde_json::to_string(&parser).unwrap()).unwrap();
    assert_eq!(copy, parser);
    let said = all(&mut copy, &[second]);
    assert_eq!(said, of(DOCUMENT)[before..]);
}
