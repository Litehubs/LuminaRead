package com.luminaread.parser;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/** Writes the physical page count, followed by optional form-feed-separated UTF-8 text. */
final class PdfTextWorker {
    private PdfTextWorker() {}

    public static void main(String[] args) throws IOException {
        var source = PdfWorkerProcess.readSource();
        PdfWorkerProcess.checkSource(source);
        try (var document = Loader.loadPDF(source.toFile());
             var output = new DataOutputStream(new FileOutputStream(FileDescriptor.out))) {
            int count = document.getNumberOfPages();
            if (count < 1 || count > PdfParser.MAX_PAGES) throw new IOException("Недопустимое число страниц PDF");
            output.writeInt(count);
            if (!document.getCurrentAccessPermission().canExtractContent()) return;

            try (var writer = new OutputStreamWriter(new TextOutput(output), StandardCharsets.UTF_8)) {
                var stripper = new PDFTextStripper() {
                    private int nextPage = 1;

                    @Override protected void startPage(PDPage page) throws IOException {
                        // PDFBox skips pages that have no content stream.
                        while (nextPage < getCurrentPageNo()) {
                            getOutput().write('\f');
                            nextPage++;
                        }
                    }

                    @Override protected void endPage(PDPage page) throws IOException {
                        getOutput().write('\f');
                        nextPage++;
                    }

                    @Override protected void writeString(String text) throws IOException {
                        super.writeString(text.replace('\f', ' '));
                    }
                };
                stripper.setPageEnd("");
                stripper.writeText(document, writer);
            }
        }
    }

    private static final class TextOutput extends FilterOutputStream {
        private long remaining = PdfParser.MAX_EXTRACTED_TEXT_BYTES;

        TextOutput(DataOutputStream output) {
            super(output);
        }

        @Override public void write(int value) throws IOException {
            reserve(1);
            out.write(value);
        }

        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            reserve(length);
            out.write(bytes, offset, length);
        }

        private void reserve(int length) throws IOException {
            if (length > remaining) throw new IOException("Текст PDF превышает допустимый размер");
            remaining -= length;
        }
    }
}
