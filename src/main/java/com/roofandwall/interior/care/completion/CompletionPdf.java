package com.roofandwall.interior.care.completion;

import com.roofandwall.interior.care.completion.CompletionService.Inspection;
import com.roofandwall.interior.care.completion.CompletionService.Picture;
import com.roofandwall.interior.care.completion.CompletionService.Warranty;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.core.io.ClassPathResource;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/** 준공 시 확정한 고객·현장 정보와 고객 전달용 내용만 출력한다. */
final class CompletionPdf {
    private static final Color INK = new Color(29, 49, 43), GREEN = new Color(27, 95, 77),
            MUTED = new Color(82, 105, 98), LIGHT = new Color(233, 243, 237), RULE = new Color(213, 225, 219);
    private static final float HEIGHT = PDRectangle.A4.getHeight();
    private static final float LEFT = 40, RIGHT = PDRectangle.A4.getWidth() - LEFT, WIDTH = RIGHT - LEFT;
    private static final float LIMIT = 770, BODY = 10.5f, LEADING = 16, VALUE_X = 148;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu.MM.dd");
    private final PDDocument pdf;
    private final PDType0Font font;
    private final String title;
    private final String reference;
    private PDPageContentStream stream;
    private float y;

    private CompletionPdf(PDDocument pdf, PDType0Font font, Inspection item, String title) {
        this.pdf=pdf;
        this.font=font;
        this.title=title;
        this.reference="준공번호 "+item.id();
    }

    static byte[] render(String title, String kind, Inspection item, List<Warranty> warranties, List<Picture> pictures)
            throws IOException {
        try (var pdf = new PDDocument();
             var source = new ClassPathResource("fonts/NanumGothic-Regular.ttf").getInputStream()) {
            var writer = new CompletionPdf(pdf, PDType0Font.load(pdf, source, true), item, title);
            pdf.getDocumentInformation().setTitle(writer.title + " · " + writer.reference);
            try {
                writer.write(kind, item, warranties, pictures);
            } finally {
                if (writer.stream != null) writer.stream.close();
            }
            writer.footers();
            var out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private void write(String kind, Inspection item, List<Warranty> warranties, List<Picture> photos) throws IOException {
        page();
        section("01   현장 정보",row("공사 현장",item.site()),row("주소",item.address()),
                row("고객",item.customer()+"   ·   "+item.phone()),row("시공사",item.issuer()),
                row("준공 확인 일시",item.completion()+"  (한국 시간)"));
        switch (kind) {
            case "completion" -> section("02   공사 완료 점검",
                    row("약정 공사 범위","시공 범위 이행 확인"),row("마감 상태","마감 상태 확인"),
                    row("설비 작동","설비 및 기능 확인"),row("현장 정리","청소 및 잔여 자재 정리 확인"),
                    row("관리자 승인",item.approval()+"  (한국 시간)"),row("고객 확인 방법",item.method()));
            case "handover" -> section("02   고객 확인 및 인수인계",
                    row("인수인계 내용",item.handover()),row("고객 확인 방법",item.method()));
            case "warranty" -> {
                for (var w:warranties)
                    section("공종별 보증 조건",row("공종",w.process()),
                            row("보증 기간",DATE.format(w.start())+"  -  "+DATE.format(w.end())),row("보증 내용",w.terms()));
            }
            case "photos" -> pictures(photos);
            default -> throw new IllegalArgumentException("문서 종류를 확인해 주세요.");
        }
        if (y+112>LIMIT) page();
        heading("서명 확인");
        y+=12;
        signature(LEFT,"고객");
        signature(LEFT+WIDTH/2+12,"시공자");
    }

    private void pictures(List<Picture> photos) throws IOException {
        var rooms=new LinkedHashMap<String,List<Picture>>();
        for (var photo:photos) rooms.computeIfAbsent(photo.room(),k -> new ArrayList<>()).add(photo);
        int remaining=photos.size();
        for (var room:rooms.entrySet()) {
            var before=room.getValue().stream().filter(p -> p.phase().equals("BEFORE")).toList();
            var after=room.getValue().stream().filter(p -> p.phase().equals("AFTER")).toList();
            for (int index=0;index<Math.max(before.size(),after.size());index++) {
                var name=row("공간",room.getKey());
                remaining-=(index<before.size()?1:0)+(index<after.size()?1:0);
                if (y+name.height()+221+(remaining==0 ? 112 : 0)>LIMIT) page();
                section("공간별 시공 전후",name);
                photo(LEFT,"시공 전",before,index);
                photo(LEFT+WIDTH/2+5,"시공 후",after,index);
                y+=180;
            }
        }
    }

    private void photo(float x,String caption,List<Picture> photos,int index) throws IOException {
        float width=WIDTH/2-5,height=141;
        box(x,y,width,height,LIGHT);
        if (index<photos.size()) {
            var image=PDImageXObject.createFromByteArray(pdf,photos.get(index).bytes(),caption);
            float scale=Math.min(width/image.getWidth(),height/image.getHeight());
            float w=image.getWidth()*scale,h=image.getHeight()*scale;
            stream.drawImage(image,x+(width-w)/2,HEIGHT-y-(height+h)/2,w,h);
        } else text("선택한 사진 없음",x+width/2-36,y+74,10,MUTED);
        text(caption,x+4,y+157,10,GREEN);
    }

    private void page() throws IOException {
        if (stream != null) stream.close();
        var page = new PDPage(PDRectangle.A4);
        pdf.addPage(page);
        stream = new PDPageContentStream(pdf, page);
        box(LEFT, 37, 4, 25, GREEN);
        text(title, LEFT + 16, 58, 21, INK);
        right(reference, RIGHT, 56, 10, GREEN);
        box(LEFT, 76, WIDTH, 1, GREEN);
        y = 93;
    }

    private void footers() throws IOException {
        for (int i = 0; i < pdf.getNumberOfPages(); i++) {
            try (var footer = new PDPageContentStream(pdf, pdf.getPage(i), PDPageContentStream.AppendMode.APPEND, true, true)) {
                stream = footer;
                box(LEFT, 790, WIDTH, 0.7f, RULE);
                text(title + "   /   " + reference, LEFT, 810, 9, MUTED);
                right((i + 1) + "   /   " + pdf.getNumberOfPages(), RIGHT, 810, 9, MUTED);
            }
        }
    }

    private record Row(String label, List<String> lines) {
        float height() { return 9 + LEADING * lines.size(); }
    }

    private Row row(String label, String value) throws IOException {
        return new Row(label, wrap(value == null || value.isBlank() ? "미기재" : value));
    }

    private void section(String heading, Row... rows) throws IOException {
        if (y + 32 + Math.min(81, rows[0].height()) > LIMIT) page();
        heading(heading);
        for (var row : rows) {
            int start = 0;
            while (start < row.lines().size()) {
                int available = (int) ((LIMIT - y - 9) / LEADING);
                int remaining = row.lines().size() - start;
                if (available < Math.min(remaining, 3)) {
                    page();
                    heading(heading + "  (계속)");
                    available = (int) ((LIMIT - y - 9) / LEADING);
                }
                int count = Math.min(remaining, available);
                text(row.label(), LEFT + 4, y + 16, 10, MUTED);
                for (int i = 0; i < count; i++)
                    text(row.lines().get(start + i), VALUE_X, y + 16 + i * LEADING, BODY, INK);
                y += count * LEADING + 9;
                start += count;
                box(LEFT, y, WIDTH, 0.55f, RULE);
            }
        }
        y += 8;
    }

    private void heading(String label) throws IOException {
        text(label, LEFT, y + 18, 12, GREEN);
        box(LEFT, y + 26, WIDTH, 0.8f, GREEN);
        y += 27;
    }

    private void signature(float x, String party) throws IOException {
        float w = WIDTH / 2 - 12;
        text(party + " 서명", x, y + 12, 10.5f, GREEN);
        right("(서명 또는 인)", x + w, y + 52, 9, MUTED);
        box(x, y + 62, w, 0.7f, MUTED);
    }

    private List<String> wrap(String input) throws IOException {
        var result = new ArrayList<String>();
        var line = new StringBuilder();
        float used = 0;
        String normalized = Normalizer.normalize(input.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "  ")
                .replace("㎡", "m²").replace("㎥", "m³").replace("℃", "°C"), Normalizer.Form.NFC);
        for (int cp : normalized.codePoints().toArray()) {
            if (cp == '\n') {
                result.add(line.toString());
                line.setLength(0);
                used = 0;
                continue;
            }
            if (Character.isISOControl(cp)) continue;
            String glyph = Character.toString(cp);
            float advance;
            try {
                advance = font.getStringWidth(glyph);
            } catch (IllegalArgumentException unsupported) {
                glyph = Normalizer.normalize(glyph, Normalizer.Form.NFKC);
                try {
                    advance = font.getStringWidth(glyph);
                } catch (IllegalArgumentException missing) {
                    // 문서 내용의 글자가 유실되지 않도록 없는 글리프는 원래 문자 코드로 표시한다.
                    glyph = String.format(Locale.ROOT, "[U+%04X]", cp);
                    advance = font.getStringWidth(glyph);
                }
            }
            if (used + advance * BODY / 1000 > RIGHT - VALUE_X - 4) {
                result.add(line.toString());
                line.setLength(0);
                used = 0;
            }
            line.append(glyph);
            used += advance * BODY / 1000;
        }
        result.add(line.toString());
        return result;
    }

    private void right(String value, float right, float baseline, float size, Color color) throws IOException {
        text(value, right - font.getStringWidth(value) * size / 1000, baseline, size, color);
    }

    private void text(String value, float x, float baseline, float size, Color color) throws IOException {
        stream.beginText();
        stream.setFont(font, size);
        stream.setNonStrokingColor(color);
        stream.newLineAtOffset(x, HEIGHT - baseline);
        stream.showText(value);
        stream.endText();
    }

    private void box(float x, float top, float width, float height, Color color) throws IOException {
        stream.setNonStrokingColor(color);
        stream.addRect(x, HEIGHT - top - height, width, height);
        stream.fill();
    }
}
