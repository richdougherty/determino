package examples;

/** Uses classes from JDK platform modules (not java.base): java.sql's, defined by the platform loader. */
public class PlatformModules {
    public static void main(String[] args) {
        java.sql.SQLException e = new java.sql.SQLTimeoutException("timed out", "08000");
        System.out.println(e.getSQLState() + " " + java.sql.Date.valueOf("2026-11-10") + " " + java.sql.Types.VARCHAR);
    }

    /** java.xml, whose API is partly outside {@code java.*}/{@code javax.*} ({@code org.xml.sax}, {@code org.w3c.dom}). */
    public static String xml() throws Exception {
        javax.xml.parsers.SAXParser parser = javax.xml.parsers.SAXParserFactory.newInstance().newSAXParser();
        org.xml.sax.XMLReader reader = parser.getXMLReader();
        StringBuilder names = new StringBuilder();
        reader.setContentHandler(new org.xml.sax.helpers.DefaultHandler() {
            @Override
            public void startElement(String uri, String local, String qName, org.xml.sax.Attributes atts) {
                names.append(qName).append(' ');
            }
        });
        reader.parse(new org.xml.sax.InputSource(new java.io.StringReader("<a><b/><c/></a>")));
        org.w3c.dom.Document doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new org.xml.sax.InputSource(new java.io.StringReader("<x y='1'/>")));
        return names.toString().trim() + " " + doc.getDocumentElement().getAttribute("y");
    }

    /** javax.sql's DataSource, whose getConnection returns java.sql's Connection: inside with it, or not at all. */
    public static String dataSource() throws Exception {
        javax.sql.DataSource ds = (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(PlatformModules.class.getClassLoader(),
                new Class<?>[] {javax.sql.DataSource.class}, (p, m, a) -> m.getName().equals("getLoginTimeout") ? 7 : null);
        return "connection " + ds.getConnection() + ", login timeout " + ds.getLoginTimeout();
    }
}
