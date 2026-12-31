import java.io.*;
import javax.xml.transform.stream.StreamSource;
import net.sf.saxon.s9api.*;

/** XSLT 3 and XQuery. */
public class Saxon {
    public static void main(String[] a) throws Exception {
        Processor p = new Processor(false);
        XdmNode d = p.newDocumentBuilder().build(new StreamSource(new StringReader("<l><i n='3'>c</i><i n='1'>a</i><i n='1'>b</i></l>")));
        XQueryEvaluator q = p.newXQueryCompiler().compile("for $i in //i group by $n := $i/@n order by $n return <g n='{$n}'>{string-join($i, '+')}</g>").load();
        q.setContextItem(d);
        System.out.println(q.evaluate());
        XsltTransformer t = p.newXsltCompiler().compile(new StreamSource(new StringReader("<xsl:stylesheet version='3.0' xmlns:xsl='http://www.w3.org/1999/XSL/Transform'><xsl:output omit-xml-declaration='yes'/><xsl:template match='/'><o><xsl:for-each select='//i'><xsl:sort select='@n' data-type='number'/><xsl:value-of select=\"upper-case(.) || format-number(@n * 1000, '#,##0.0')\"/>;</xsl:for-each></o></xsl:template></xsl:stylesheet>"))).load();
        StringWriter w = new StringWriter();
        t.setInitialContextNode(d); t.setDestination(p.newSerializer(w)); t.transform();
        System.out.println(w);
        XPathSelector x = p.newXPathCompiler().compile("sum(1 to 100) idiv 7").load();
        System.out.println(x.evaluateSingle());
    }
}
