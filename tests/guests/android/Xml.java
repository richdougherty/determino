import java.io.*;
import org.xml.sax.*;
import org.xml.sax.ext.*;
import org.xml.sax.helpers.*;
import javax.xml.parsers.*;
/** What Android's parser of XML calls, in which order, with what and where. */
public class Xml {
  static String esc(String s) {
    if (s == null) return "null"; StringBuilder b = new StringBuilder();
    for (char c : s.toCharArray()) if (c < 32 || c > 126) b.append("\\").append(Integer.toHexString(c)); else b.append(c); return b.toString();
  }
  static class H extends DefaultHandler2 {
    Locator l; String throwsAt = ""; Attributes kept; XMLReader r; StringBuilder out = new StringBuilder();
    void say(String s) throws SAXException {
      out.append(" ").append(l == null ? "" : l.getLineNumber() + ":" + l.getColumnNumber() + " ").append(esc(s)).append("\n");
      if (!throwsAt.isEmpty() && s.startsWith(throwsAt)) { if (throwsAt.endsWith("!")) throw new IllegalStateException("of " + s); throw new SAXException("at " + s); }
    }
    public void setDocumentLocator(Locator x) { l = x; }
    public void startDocument() throws SAXException { say("startDocument"); }
    public void endDocument() throws SAXException { say("endDocument"); }
    public void startPrefixMapping(String p, String u) throws SAXException { say("startPrefix " + p + "=" + u + (p == p.intern() && u == u.intern())); }
    public void endPrefixMapping(String p) throws SAXException { say("endPrefix " + p); }
    public void startElement(String u, String n, String q, Attributes a) throws SAXException {
      StringBuilder b = new StringBuilder("start {" + u + "}" + n + " " + q + " " + (q == q.intern() && n == n.intern() && u == u.intern()));
      for (int i = 0; i < a.getLength(); i++) {
        b.append(" [{" + a.getURI(i) + "}" + a.getLocalName(i) + " " + a.getQName(i) + " " + a.getType(i) + "=" + a.getValue(i) + "]");
        b.append(a.getIndex(a.getQName(i))).append(a.getIndex(a.getURI(i), a.getLocalName(i))).append(a.getValue(a.getQName(i)).equals(a.getValue(i))).append(a.getValue(a.getURI(i), a.getLocalName(i)).equals(a.getValue(i)));
      }
      if (a.getLength() > 0) {
        b.append(" ").append(a.getIndex("nope")).append(a.getIndex("", "nope")).append(a.getValue("nope")).append(a.getValue("x:nope")).append(a.getURI(99)).append(a.getValue(-1)).append(a.getIndex("z:x")).append(a.getValue("nope", "x")).append(a.getType("nope")).append(a.getType(0));
        try { a.getIndex((String) null); } catch (NullPointerException e) { b.append(" null"); } try { a.getValue(null, "x"); } catch (NullPointerException e) { b.append(" null"); } try { a.getIndex("", null); } catch (NullPointerException e) { b.append(" null"); }
        kept = a; AttributesImpl c = new AttributesImpl(a); b.append(c.getLength()).append(c.getValue(0));
      }
      say(b.toString());
    }
    public void endElement(String u, String n, String q) throws SAXException { say("end {" + u + "}" + n + " " + q + " " + (q == q.intern())); }
    public void characters(char[] c, int at, int n) throws SAXException { say("text " + at + " " + n + (c.length >= n) + " " + (n > 60 ? n + " of them " + new String(c, at, n).hashCode() : new String(c, at, n))); }
    public void ignorableWhitespace(char[] c, int at, int n) throws SAXException { say("space " + n); }
    public void processingInstruction(String t, String d) throws SAXException { say("pi " + t + "|" + d); }
    public void skippedEntity(String n) throws SAXException { say("skipped " + n); }
    public void comment(char[] c, int at, int n) throws SAXException { say("comment " + new String(c, at, n)); }
    public void startCDATA() throws SAXException { say("startCDATA"); }
    public void endCDATA() throws SAXException { say("endCDATA"); }
    public void startDTD(String n, String p, String s) throws SAXException { say("startDTD " + n + " " + p + " " + s); }
    public void endDTD() throws SAXException { say("endDTD"); }
    public void startEntity(String n) throws SAXException { say("startEntity " + n); }
    public void notationDecl(String n, String p, String s) throws SAXException { say("notation " + n + " " + p + " " + s); }
    public void unparsedEntityDecl(String n, String p, String s, String t) throws SAXException { say("unparsed " + n + " " + p + " " + s + " " + t); }
    public InputSource resolveEntity(String n, String p, String b, String s) throws SAXException, IOException { return resolveEntity(p, s); }
    public InputSource resolveEntity(String p, String s) throws SAXException, IOException {
      say("resolve " + p + " " + s);
      String name = s.substring(s.lastIndexOf('/') + 1);
      if (name.equals("none")) return null; if (name.equals("fails")) throw new IOException("no such entity"); if (name.equals("empty")) return new InputSource(new StringReader(""));
      if (name.equals("bytes")) { InputSource i = new InputSource(new ByteArrayInputStream("<in>b\u00e9</in>".getBytes("ISO-8859-1"))); i.setEncoding("ISO-8859-1"); i.setSystemId("bytes-id"); i.setPublicId("bytes-p"); return i; }
      if (name.equals("bad")) return new InputSource(new StringReader("<in>"));
      return new InputSource(new StringReader("<in a='1'>deep &e;</in>tail"));
    }
  }
  /** A reader that gives so many at a time. */
  static class Slow extends Reader {
    final Reader of; final int most; Slow(String s, int n) { of = new StringReader(s); most = n; }
    public int read(char[] b, int at, int n) throws IOException { return of.read(b, at, Math.min(n, most)); }
    public void close() {}
  }
  static void t(String name, String xml, String throwsAt, boolean spaces, int most, InputSource in) {
    H h = new H(); h.throwsAt = throwsAt; String end;
    try {
      SAXParserFactory f = SAXParserFactory.newInstance(); f.setNamespaceAware(spaces); XMLReader r = f.newSAXParser().getXMLReader(); h.r = r;
      r.setContentHandler(h); r.setDTDHandler(h); r.setEntityResolver(h); r.setErrorHandler(h); r.setProperty("http://xml.org/sax/properties/lexical-handler", h);
      if (in == null) in = new InputSource(most == 0 ? new StringReader(xml) : new Slow(xml, most)); in.setSystemId("http://a.b/c/d.xml"); r.parse(in); end = "done";
    } catch (SAXParseException e) { end = e.getClass().getName() + " " + e.getMessage() + " " + e.getLineNumber() + ":" + e.getColumnNumber() + " " + e.getSystemId() + " " + e.getPublicId() + " " + e.getException();
    } catch (Throwable e) { end = e + " " + (e.getCause()); }
    if (h.l != null) end += " " + h.l.getLineNumber() + ":" + h.l.getColumnNumber();
    if (h.kept != null) try { h.kept.getValue(0); end += " still there"; } catch (IllegalStateException e) { end += " " + e.getMessage(); }
    System.out.println(name + " {\n" + h.out + "} " + esc(end));
  }
  static void t(String name, String xml) { t(name, xml, "", true, 0, null); }
  static InputSource bytes(String s, String charset, String says) throws Exception { InputSource i = new InputSource(new ByteArrayInputStream(s.getBytes(charset))); i.setEncoding(says); return i; }
  public static void main(String[] a) throws Exception {
    String doc = "<?xml version='1.0' encoding=\"UTF-8\"?>\n<!-- first -->\n<?go now ?><a xmlns='u' xmlns:p='v' p:x=' 1 &lt;' x='\u00e9'>t&amp;\r\nu<p:b q='1'/><![CDATA[<]]]>\ud83d\ude00</a>\n<!--last--> ";
    t("plain", doc); t("no namespaces", doc, "", false, 0, null); t("one by one", doc, "", true, 1, null); t("sevens", doc, "", true, 7, null);
    String dtd = "<!DOCTYPE a PUBLIC ' -//x  y ' 'sys' [<!ENTITY e 'v<b/>'><!ENTITY x SYSTEM 'there'><!ENTITY y PUBLIC 'pp' 'bytes'><!ENTITY z SYSTEM 'none'><!ENTITY w SYSTEM 'empty'><!ENTITY f SYSTEM 'fails'><!ENTITY g SYSTEM 'bad'>"
      + "<!NOTATION n PUBLIC 'np'><!NOTATION m SYSTEM 'ms'><!ENTITY u SYSTEM 'us' NDATA n><!ATTLIST a d CDATA 'def' t NMTOKENS ' m  n '>]>";
    t("dtd", dtd + "<a t='  o   p '>&e;&x;&y;&z;&w;<c d='&#65;&quot;'/></a>"); t("fails", dtd + "<a>&f;</a>"); t("bad", dtd + "<a>&g;</a>"); t("in value", dtd + "<a b='&x;'/>"); t("unparsed", dtd + "<a>&u;</a>"); t("skipped", dtd + "<a>&nope;<b c='&nope;'/></a>"); t("dtd plain", dtd + "<a>&x;</a>", "", false, 0, null);
    for (String s : new String[] {"", "x", "<a>", "<a></b>", "<a b='1' b='2'/>", "<a b=1/>", "<a>&nope;</a>", "<a><</a>", "<a>]]></a>", "<p:a/>", "<a xmlns:p=''/>", "<a xmlns:xml='x'/>", "<a xmlns:xmlns='x'/>", "<a/><b/>", "<a/>x", " <?xml version='1.0'?><a/>", "<?xml?><a/>", "<?xml version='1.0' encoding='KOI8-R'?><a/>", "<?xml version='1.0' standalone='maybe'?><a/>", "<a>&#0;</a>", "<a>\u0001</a>", "<a>\ud83d</a>", "<!DOCTYPE a [<!ENTITY e '&e;'>]><a>&e;</a>", "<!DOCTYPE a [<!ENTITY e '<b>'>]><a>&e;</b></a>", "<!DOCTYPE a [<!ELEMENT a (b,c|d)>]><a/>", "<!DOCTYPE a [<!ENTITY e '%p;'>]><a/>", "<!DOCTYPE a PUBLIC '{' 'x'><a/>", "<a><![CDATA[x</a>", "<a><!-- -- --></a>", "<a p:b='1'/>", "<a xmlns:p='u' xmlns:q='u' p:b='1' q:b='2'/>", "<a\n\n b='<'/>", "<a>\n  <b>\n</a>"}) t("<" + esc(s) + ">", s);
    for (String s : new String[] {"startDocument", "startPrefix", "start {", "text", "pi", "comment", "startCDATA", "end {", "end {!", "endPrefix", "endDocument"}) t("throws " + s, doc, s, true, 0, null);
    for (String s : new String[] {"startDTD", "notation", "unparsed", "resolve", "text deep"}) t("throws " + s, dtd + "<a>&x;</a>\n", s, true, 0, null);
    t("utf-8", null, "", true, 0, bytes(doc, "UTF-8", null)); t("utf-16", null, "", true, 0, bytes(doc, "UTF-16", null)); t("utf-16le", null, "", true, 0, bytes(doc, "UTF-16LE", "UTF-16LE")); t("latin", null, "", true, 0, bytes("<a b='\u00e9'>\u00b5\u00ff</a>", "ISO-8859-1", "ISO-8859-1")); t("ascii", null, "", true, 0, bytes("<a>\u00e9</a>", "UTF-8", "US-ASCII")); t("other", null, "", true, 0, bytes("<a>\u00e9</a>", "UTF-8", "KOI8-R")); t("wrong utf-8", null, "", true, 0, new InputSource(new ByteArrayInputStream(new byte[] {'<', 'a', '>', (byte) 0xc3, '<', '/', 'a', '>'})));
    StringBuilder b = new StringBuilder("<a>"); for (int i = 0; i < 900; i++) b.append("word").append(i).append(i % 50 == 0 ? "\n" : "\u00fc "); b.append("<b x='").append(new String(new char[3000]).replace('\0', 'y')).append("'/><!--").append(new String(new char[2000]).replace('\0', 'z')).append("--></a>");
    t("long", b.toString()); t("long bytes", null, "", true, 0, bytes(b.toString(), "UTF-8", null)); t("long pieces", b.toString(), "", true, 1500, null);
    SAXParser p = SAXParserFactory.newInstance().newSAXParser(); H h = new H(); p.parse(new ByteArrayInputStream("<a x='1'><b/></a>".getBytes()), h); System.out.print(h.out); h = new H(); p.parse(new ByteArrayInputStream("<again/>".getBytes()), h); System.out.print(h.out);
    XMLReader r = p.getXMLReader(); for (String s : new String[] {"namespaces", "namespace-prefixes", "validation", "external-general-entities", "nope"}) for (int i = 0; i < 2; i++) try { if (i == 1) { r.setFeature("http://xml.org/sax/features/" + s, true); System.out.print("set "); } System.out.println(s + " " + r.getFeature("http://xml.org/sax/features/" + s)); } catch (SAXException e) { System.out.println(s + " " + e); }
  }
}
