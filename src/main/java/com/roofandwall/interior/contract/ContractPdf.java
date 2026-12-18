package com.roofandwall.interior.contract;

import com.roofandwall.interior.billing.BillingLedger;
import com.roofandwall.interior.billing.BillingLedger.Change;
import com.roofandwall.interior.billing.BillingLedger.Contract;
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
import java.util.List;
import java.util.Locale;

/** 최초 계약과 해당 변경 건의 확정값만 인쇄한다. 수금·내부 이력·이후 변경은 출력 대상에서 제외한다. */
final class ContractPdf {
    private static final Color INK = new Color(29, 49, 43), GREEN = new Color(27, 95, 77),
            MUTED = new Color(82, 105, 98), LIGHT = new Color(233, 243, 237), RULE = new Color(213, 225, 219);
    private static final float HEIGHT = PDRectangle.A4.getHeight();
    private static final float LEFT = 40, RIGHT = PDRectangle.A4.getWidth() - LEFT, WIDTH = RIGHT - LEFT;
    private static final float LIMIT = 770, BODY = 10.5f, LEADING = 16, VALUE_X = 148;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu.MM.dd");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu.MM.dd HH:mm:ss");
    private final PDDocument pdf;
    private final PDType0Font font;
    private final String title;
    private final String reference;
    private PDPageContentStream stream;
    private float y;

    private ContractPdf(PDDocument pdf, PDType0Font font, Contract contract, Change change) {
        this.pdf = pdf;
        this.font = font;
        title = change == null ? "공사 계약서" : change.delta() < 0 ? "공사 감액 합의서" : "추가 공사 합의서";
        reference = "계약번호 " + contract.id() + (change == null ? "" : "    /    변경번호 " + change.id());
    }

    static byte[] render(Contract contract, Change change) throws IOException {
        try (var pdf = new PDDocument();
             var source = new ClassPathResource("fonts/NanumGothic-Regular.ttf").getInputStream()) {
            var writer = new ContractPdf(pdf, PDType0Font.load(pdf, source, true), contract, change);
            pdf.getDocumentInformation().setTitle(writer.title + " · " + writer.reference);
            try {
                writer.write(contract, change);
            } finally {
                if (writer.stream != null) writer.stream.close();
            }
            writer.footers();
            var out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private void write(Contract contract, Change change) throws IOException {
        page();
        boolean original = change == null;
        if (original) {
            amount(0, 2, "견적 금액", money(contract.quoted()));
            amount(1, 2, "최초 계약 금액", money(contract.original()));
        } else {
            amount(0, 3, "변경 전 계약 금액", money(change.before()));
            amount(1, 3, change.delta() < 0 ? "감액" : "추가 금액",
                    (change.delta() > 0 ? "+" : "") + money(change.delta()));
            amount(2, 3, "변경 후 계약 금액", money(change.after()));
        }
        y += 72;
        section("01   계약 당사자와 현장",
                row("발주자", contract.customer()),
                row("발주자 연락처", contract.phone()),
                row("시공자", contract.issuer()),
                row("공사 현장", contract.site()),
                row("현장 주소", contract.address()),
                row("공사 기간", DATE.format(contract.startDate()) + "  -  " + DATE.format(contract.endDate())));
        if (!original) {
            section("02   변경 합의 내용",
                    row("변경 기준 견적", estimate(change.revision(), change.estimateId())),
                    row("변경 사유", change.reason()));
        }
        String basis = estimate(contract.revision(), contract.estimateId());
        section(original ? "02   공사 범위와 특약" : "03   최초 계약 내용",
                row("기준 견적", original ? basis : basis + "     ·     최초 계약 금액 " + money(contract.original())),
                row("공사 범위", contract.scope()),
                row("제외 공사", contract.excluded()),
                row("특약 사항", contract.terms()));
        var when = row("동의 일시", TIME.format(original ? contract.consentedAt() : change.consentedAt()) + "  (한국 시간)");
        var method = row("동의 방법", original ? contract.method() : change.method());
        // 서명란과 해당 문서의 동의 일시·방법은 한 페이지에서 함께 확인할 수 있게 배치한다.
        if (y + 27 + when.height() + method.height() + 8 + 95 > LIMIT) page();
        section(original ? "03   계약 동의 및 서명" : "04   변경 동의 및 서명", when, method);
        if (y + 95 > LIMIT) page();
        y += 15;
        signature(LEFT, "발주자");
        signature(LEFT + WIDTH / 2 + 12, "시공자");
    }

    private static String estimate(int revision, long id) {
        return revision + "차 견적서  (견적번호 " + id + ")";
    }

    private static String money(long value) {
        return BillingLedger.money(value) + " 원";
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

    private void amount(int index, int columns, String label, String value) throws IOException {
        float width = WIDTH / columns;
        float x = LEFT + index * width;
        boolean total = index == columns - 1;
        box(x, y, width, 61, total ? GREEN : LIGHT);
        if (index == 1 && !total) box(x, y + 10, 1, 41, RULE);
        text(label, x + 14, y + 20, 9.5f, total ? Color.WHITE : GREEN);
        float size = Math.min(columns == 2 ? 17 : 14, (width - 28) * 1000 / font.getStringWidth(value));
        right(value, x + width - 14, y + 45, size, total ? Color.WHITE : INK);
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
                    // 계약 내용의 글자가 유실되지 않도록 없는 글리프는 원래 문자 코드로 표시한다.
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
