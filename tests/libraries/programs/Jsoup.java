import org.jsoup.nodes.*;
import org.jsoup.safety.Safelist;

public class Jsoup {
    public static void main(String[] a) {
        Document d = org.jsoup.Jsoup.parse("<title>T</title><div class=a><p>One<p>Two <b>bold</div><a href=/x>é &amp; l</a><script>x<y</script>", "http://h/");
        System.out.println(d.title() + " " + d.select("div.a > p").eachText() + " " + d.select("a[href]").first().absUrl("href"));
        d.select("b").wrap("<i></i>");
        System.out.println(d.select("div").outerHtml());
        System.out.println(org.jsoup.Jsoup.clean("<a href='javascript:x()'>l</a><b onclick=1>b</b><script>s</script>", Safelist.basic()));
    }
}
