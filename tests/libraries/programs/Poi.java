import java.io.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** A sheet with a formula and a date, written as .xlsx, read again and worked out. */
public class Poi {
    public static void main(String[] a) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (Workbook w = new XSSFWorkbook()) {
            Sheet s = w.createSheet("one");
            for (int i = 0; i < 5; i++) { Row r = s.createRow(i); r.createCell(0).setCellValue("n" + i); r.createCell(1).setCellValue(i * 1.5); }
            CellStyle c = w.createCellStyle(); c.setDataFormat(w.createDataFormat().getFormat("yyyy-mm-dd"));
            Cell d = s.createRow(5).createCell(0); d.setCellValue(java.time.LocalDate.of(2024, 2, 29)); d.setCellStyle(c);
            s.getRow(5).createCell(1).setCellFormula("SUM(B1:B5)*2");
            w.write(o);
        }
        try (Workbook w = WorkbookFactory.create(new ByteArrayInputStream(o.toByteArray()))) {
            Sheet s = w.getSheet("one"); DataFormatter f = new DataFormatter(java.util.Locale.UK); FormulaEvaluator e = w.getCreationHelper().createFormulaEvaluator();
            for (Row r : s) System.out.println(f.formatCellValue(r.getCell(0)) + " " + f.formatCellValue(r.getCell(1), e));
        }
    }
}
