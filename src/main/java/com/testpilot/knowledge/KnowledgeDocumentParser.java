package com.testpilot.knowledge;

import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.pdf.PDFParser;
import org.apache.tika.parser.pdf.PDFParserConfig;
import org.apache.tika.parser.txt.TXTParser;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Component;
import org.xml.sax.ContentHandler;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Component
public class KnowledgeDocumentParser {
    private static final int CHUNK_SIZE = 850;
    private static final int OVERLAP = 120;

    public List<String> parse(String filename, InputStream input) {
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        var parser = switch (extension) {
            case "pdf" -> new PDFParser();
            case "md", "txt", "json" -> new TXTParser();
            default -> throw new IllegalArgumentException("只支持 PDF、Markdown、TXT 和 JSON");
        };
        var metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, filename);
        var context = new ParseContext();
        var pdf = new PDFParserConfig();
        pdf.setOcrStrategy(PDFParserConfig.OCR_STRATEGY.NO_OCR);
        pdf.setExtractInlineImages(false);
        context.set(PDFParserConfig.class, pdf);
        context.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractor() {
            @Override public boolean shouldParseEmbedded(Metadata m) { return false; }
            @Override public void parseEmbedded(InputStream in, ContentHandler handler, Metadata m, boolean output) {}
        });

        var handler = new BodyContentHandler(160_000);
        try {
            parser.parse(input, handler, metadata, context);
        } catch (Exception error) {
            throw new IllegalArgumentException("文档无法提取文本，或提取后的文本超过 16 万字符", error);
        }
        String text = handler.toString().replace("\r\n", "\n").strip();
        if (text.isBlank()) {
            throw new IllegalArgumentException("文档没有文本。扫描版 PDF 请先完成 OCR");
        }

        int[] codePoints = text.codePoints().toArray();
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < codePoints.length;) {
            int end = Math.min(start + CHUNK_SIZE, codePoints.length);
            if (end < codePoints.length) {
                for (int candidate = end; candidate > start + CHUNK_SIZE / 2; candidate--) {
                    if (codePoints[candidate - 1] == '\n') {
                        end = candidate;
                        break;
                    }
                }
            }
            String chunk = new String(codePoints, start, end - start).strip();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            if (end == codePoints.length) {
                break;
            }
            start = end - OVERLAP;
        }
        return List.copyOf(chunks);
    }
}
