package in.demo.filing.organisation;

import java.io.*;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.*;
import org.apache.pdfbox.text.PDFTextStripper;

final class Papers {
    record Check(int pages, boolean searchable, String text) {}
    record Part(String label, byte[] bytes) {}

    static Check inspect(byte[] bytes) throws IOException {
        try (var pdf = Loader.loadPDF(bytes)) {
            int count = pdf.getNumberOfPages();
            if (pdf.isEncrypted() || count < 1 || count > 500)
                throw new IOException("Page limit or encryption");
            var catalog = pdf.getDocumentCatalog();
            boolean ready = catalog.getAcroForm() == null && catalog.getOpenAction() == null
                && pdf.getSignatureDictionaries().isEmpty() && catalog.getNames() == null;
            var text = new StringBuilder();
            var stripper = new PDFTextStripper();
            for (int i = 1; i <= count; i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String page = stripper.getText(pdf);
                ready &= !page.isBlank() && pdf.getPage(i - 1).getAnnotations().isEmpty();
                if (text.length() < 200000) text.append(page.replace('\0', ' ')).append(' ');
            }
            return new Check(count, ready, text.substring(0, Math.min(text.length(), 200000)));
        }
    }

    static byte[] assemble(List<Part> parts) {
        try (var result = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var index = new PDPage(PDRectangle.A4);
            result.addPage(index);
            var merger = new PDFMergerUtility();
            var outline = new PDDocumentOutline();
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (var pen = new PDPageContentStream(result, index)) {
                pen.beginText();
                pen.setFont(font, 14);
                pen.newLineAtOffset(40, 790);
                pen.showText("SIMULATION ONLY - Telangana High Court - Civil writ");
                pen.setFont(font, 10);
                pen.newLineAtOffset(0, -28);
                pen.showText("Master index / Preparation copy / No court submission or signature");
                for (Part part : parts) {
                    int first = result.getNumberOfPages() + 1;
                    try (var source = Loader.loadPDF(part.bytes())) {
                        source.getDocumentCatalog().setDocumentOutline(null);
                        merger.appendDocument(result, source);
                    }
                    var bookmark = new PDOutlineItem();
                    bookmark.setTitle(part.label());
                    bookmark.setDestination(result.getPage(first - 1));
                    outline.addLast(bookmark);
                    pen.newLineAtOffset(0, -21);
                    pen.showText(part.label() + "    pp. " + first + "-" + result.getNumberOfPages());
                }
                pen.endText();
            }
            result.getDocumentCatalog().setDocumentOutline(outline);
            result.save(output);
            if (output.size() > 20000000) throw new IllegalStateException("Over 20 MB. Hold for split review.");
            return output.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("PDF assembly failed");
        }
    }
}
