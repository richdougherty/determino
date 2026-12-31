import java.io.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.text.PDFTextStripper;

/** A document of two pages with text and a line, written, read again, its text taken out. */
public class PdfBox {
    public static void main(String[] a) throws Exception {
        java.util.logging.LogManager.getLogManager().reset();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (PDDocument d = new PDDocument()) {
            for (int i = 1; i < 3; i++) {
                PDPage p = new PDPage(); d.addPage(p);
                try (PDPageContentStream s = new PDPageContentStream(d, p)) {
                    s.beginText(); s.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12); s.newLineAtOffset(72, 700); s.showText("Page " + i + ": hello, world"); s.endText();
                    s.moveTo(72, 690); s.lineTo(300, 690); s.stroke();
                }
            }
            d.getDocumentInformation().setTitle("Two");
            d.save(o);
        }
        try (PDDocument d = Loader.loadPDF(o.toByteArray())) {
            System.out.println(d.getNumberOfPages() + " " + d.getDocumentInformation().getTitle());
            System.out.println(new PDFTextStripper().getText(d));
        }
        System.exit(0);
    }
}
