import com.ibm.icu.text.*;
import com.ibm.icu.util.*;
import java.util.*;

/** Languages: plurals, numbers in words, dates, order, breaking text, turning letters. */
public class Icu {
    public static void main(String[] a) {
        System.out.println(new MessageFormat("{n, plural, one {# file} few {# файла} other {# файлов}}", new ULocale("ru")).format(Map.of("n", 3)));
        System.out.println(new RuleBasedNumberFormat(ULocale.GERMAN, RuleBasedNumberFormat.SPELLOUT).format(1234));
        DateFormat d = DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.SHORT, ULocale.JAPAN); d.setTimeZone(com.ibm.icu.util.TimeZone.getTimeZone("Asia/Tokyo"));
        System.out.println(d.format(new Date(0)));
        String[] w = {"zebra", "Äpfel", "apfel", "Zahn", "ähnlich"}; Arrays.sort(w, Collator.getInstance(ULocale.GERMAN)::compare);
        System.out.println(String.join(" ", w));
        BreakIterator b = BreakIterator.getWordInstance(ULocale.forLanguageTag("th")); b.setText("สวัสดีชาวโลก"); StringBuilder s = new StringBuilder(); for (int i = b.first(); i != BreakIterator.DONE; i = b.next()) s.append(i).append(' ');
        System.out.println(s);
        System.out.println(Transliterator.getInstance("Any-Latin; Latin-ASCII").transliterate("Привет Ελλάδα"));
        System.out.println(NumberFormat.getCurrencyInstance(new ULocale("hi_IN")).format(1234567.891));
    }
}
