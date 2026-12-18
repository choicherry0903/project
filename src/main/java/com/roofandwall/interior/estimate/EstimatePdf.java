package com.roofandwall.interior.estimate;

import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.core.io.ClassPathResource;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/** 확정한 고객용 항목만 출력한다. 상담·사내 메모와 변경 사유는 제외한다. */
final class EstimatePdf {
    private static final Color GREEN = new Color(27, 95, 77), INK = new Color(29, 49, 43),
            MUTED = new Color(82, 105, 98), LIGHT = new Color(233, 243, 237), RULE = new Color(216,228,221);
    private static final float HEIGHT = PDRectangle.A4.getHeight();
    private final PDDocument pdf;
    private final PDType0Font font;
    private final EstimateBook.Document doc;
    private PDPageContentStream stream;
    private float y;

    static byte[] render(EstimateBook.Document doc) throws IOException {
        try (var pdf = new PDDocument();
             var source = new ClassPathResource("fonts/NanumGothic-Regular.ttf").getInputStream()) {
            var writer = new EstimatePdf(pdf,PDType0Font.load(pdf,source,true),doc);
            pdf.getDocumentInformation().setTitle("공사 견적서 · " + doc.header().revision() + "차");
            try {
                writer.write();
            } finally {
                if (writer.stream != null) writer.stream.close();
            }
            writer.footer();
            var out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private EstimatePdf(PDDocument pdf, PDType0Font font, EstimateBook.Document doc) {
        this.pdf = pdf;
        this.font = font;
        this.doc = doc;
    }

    private void write() throws IOException {
        var h = doc.header();
        page();
        field("수신",doc.customer() + " 귀하");
        field("현장",doc.site());
        field("주소",doc.address());
        field("발행",doc.issuer());
        field("견적 유효일",h.until()==null ? "별도 협의" : h.until().toString());
        y += 10;
        box(40,y,515,50,GREEN);
        text("총 견적 금액  (세금 포함)",54,y+30,11,Color.WHITE);
        right(h.amount() + " 원",540,y+32,19,Color.WHITE);
        y += 72;
        tableHead();
        for (var item : doc.items()) row(item);
        if (y + 116 > 775) page();
        y+=10;
        subtotal("품목 합계",h.beforeDiscount());
        subtotal("할인", EstimateBook.money(h.discount()));
        subtotal("공급가액", EstimateBook.money(h.supply()));
        subtotal("세액 (" + h.percent() + ")", EstimateBook.money(h.tax()));
        box(40,y,515,34,LIGHT);
        text("합계",335,y+22,11,GREEN);
        right(h.amount() + " 원",545,y+22,12,GREEN);
        y+=56;
        if (h.scope()!=null && !h.scope().isBlank()) field("포함 공사",h.scope());
        if (h.excluded()!=null && !h.excluded().isBlank()) field("제외 공사",h.excluded());
    }

    private void page() throws IOException {
        if (stream!=null) stream.close();
        var page = new PDPage(PDRectangle.A4);
        pdf.addPage(page);
        stream = new PDPageContentStream(pdf,page);
        box(40,38,4,25,GREEN);
        text("공사 견적서",56,59,21,INK);
        var h = doc.header();
        right("견적 " + h.id() + "   /   " + h.revision() + "차     ·     " + h.confirmed().substring(0,10),555,56,10,GREEN);
        box(40,79,515,1,GREEN);
        y=97;
    }

    private void footer() throws IOException {
        for (int i=0;i<pdf.getNumberOfPages();i++) {
            try (var footer = new PDPageContentStream(pdf,pdf.getPage(i), PDPageContentStream.AppendMode.APPEND,true,true)) {
                stream=footer;
                box(40,790,515,0.7f,RULE);
                text("공사 견적서   /   " + doc.header().revision() + "차",40,810,9,MUTED);
                right((i+1)+"   /   "+pdf.getNumberOfPages(),555,810,9,MUTED);
            }
        }
    }

    private void field(String name, String value) throws IOException {
        boolean first = true;
        for (String line : lines(value,404,10)) {
            if (y+17>775) { page(); first=true; }
            if (first) text(name,40,y+10,10,GREEN);
            text(line,145,y+10,10,INK);
            first=false;
            y+=16;
        }
        y+=5;
    }

    private void tableHead() throws IOException {
        box(40,y,515,28,LIGHT);
        text("공정 / 품목",50,y+18,10,GREEN);
        right("수량",298,y+18,10,GREEN);
        text("단위",310,y+18,10,GREEN);
        right("단가 (원)",435,y+18,10,GREEN);
        right("금액 (원)",545,y+18,10,GREEN);
        y+=28;
    }

    private void row(EstimateBook.Item item) throws IOException {
        var product=lines((item.category()+" / "+item.name()).replaceAll("\\s+", " "),184,9.5f);
        var unit=lines(item.unit().replaceAll("\\s+", " "),38,9);
        float height = 16 + Math.max(product.size(),unit.size())*14;
        if (y+height>775) { page(); tableHead(); }
        for (int i=0;i<product.size();i++) text(product.get(i),50,y+18+i*14,9.5f,INK);
        for (int i=0;i<unit.size();i++) text(unit.get(i),310,y+18+i*14,9,INK);
        number(item.units(),298,60);
        number(item.unitPrice(),435,82);
        number(item.lineTotal(),545,104);
        y+=height;
        box(40,y,515,0.6f,RULE);
    }

    private void number(String value, int x, int width) throws IOException {
        float size=Math.min(9.5f, width*1000f/font.getStringWidth(value));
        right(value,x,y+18,size,INK);
    }

    private void subtotal(String label,String amount) throws IOException {
        text(label,335,y+12,9,MUTED);
        right(amount,545,y+12,10,INK);
        y+=17;
    }

    private List<String> lines(String input,float width,float size) throws IOException {
        var lines=new ArrayList<String>();
        var line=new StringBuilder();
        float used=0;
        // 배포 글꼴에 없는 호환 단위 기호는 동일한 SI 표기로 인쇄한다.
        String printable = Normalizer.normalize(input.replace("\r","").replace("\t","  ")
                .replace("㎟","mm²").replace("㎠","cm²").replace("㎡","m²").replace("㎢","km²")
                .replace("㎣","mm³").replace("㎤","cm³").replace("㎥","m³").replace("㎦","km³")
                .replace("℃","°C"), Normalizer.Form.NFC);
        for (int cp : printable.codePoints().toArray()) {
            if (cp=='\n') {
                lines.add(line.toString()); line.setLength(0); used=0; continue;
            }
            if (Character.isISOControl(cp)) continue;
            String ch=Character.toString(cp);
            float advance;
            try {
                advance=font.getStringWidth(ch);
            } catch (IllegalArgumentException missingGlyph) {
                ch=Normalizer.normalize(ch, Normalizer.Form.NFKC);
                try {
                    advance=font.getStringWidth(ch);
                } catch (IllegalArgumentException unsupported) {
                    ch="?";
                    advance=font.getStringWidth(ch);
                }
            }
            if (used+advance*size/1000f>width) {
                lines.add(line.toString()); line.setLength(0); used=0;
            }
            line.append(ch);
            used+=advance*size/1000f;
        }
        lines.add(line.toString());
        return lines;
    }

    private void right(String s,float x,float top,float size,Color color) throws IOException {
        text(s,x-font.getStringWidth(s)*size/1000f,top,size,color);
    }

    private void text(String s,float x,float top,float size,Color color) throws IOException {
        stream.beginText();
        stream.setFont(font,size);
        stream.setNonStrokingColor(color);
        stream.newLineAtOffset(x,HEIGHT-top);
        stream.showText(s);
        stream.endText();
    }

    private void box(float x,float top,float width,float height,Color color) throws IOException {
        stream.setNonStrokingColor(color);
        stream.addRect(x,HEIGHT-top-height,width,height);
        stream.fill();
    }
}
