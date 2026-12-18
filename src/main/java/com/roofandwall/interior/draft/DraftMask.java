package com.roofandwall.interior.draft;

import com.roofandwall.interior.customer.dto.CustomerItem;

import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 원문과 대체 값은 현재 요청에서만 사용하며 AI 서비스에 전달하지 않는다. */
record DraftMask(String preview, List<String> values, Block block) {
    record Block(String marker, String lines) {}
    private static final Pattern ISSUE = Pattern.compile("(?m)^(?:미해결 문제|해결한 문제) · .*?(?:\\n조치 · .*)?$");
    private static final Pattern SLOT = Pattern.compile("\\[\\[[A-Z]+]]");
    private static final String WEB =
            "(?i:https?://)\\S+|[\\p{L}\\p{N}._%+~-]++@[\\p{L}\\p{N}.-]+\\.[\\p{L}]{2,}";
    private static final Pattern NUMBER = Pattern.compile("\\p{Nd}++(?:[-.,:/]\\p{Nd}++)*+");
    private static final Pattern SENSITIVE = Pattern.compile(WEB+"|"+NUMBER.pattern());
    private static final Pattern CURRENCY = Pattern.compile("\\h*(?:[십백천만억조]+\\h*)?(?:원|달러|엔|유로)");

    static DraftMask prepare(String source, CustomerItem project) {
        return prepare(source,project,null);
    }

    static DraftMask prepare(String source, CustomerItem project, DraftKind kind) {
        var literals = Stream.of(project.getCustomerName(),project.getCustomerPhone(),
                        project.getProjectName(),project.getSiteAddress())
                .filter(v -> v != null && !v.isBlank()).distinct()
                .sorted(Comparator.comparingInt(String::length).reversed()).map(Pattern::quote).toList();
        // 고객명과 이메일 앞부분이 겹쳐도 도메인이 노출되지 않도록 주소 전체를 먼저 검사한다.
        var sensitive = literals.isEmpty() ? SENSITIVE : Pattern.compile(WEB+"|"+String.join("|",literals)+"|"+NUMBER.pattern());
        var values = new ArrayList<String>();
        var preview = sensitive.matcher(source).replaceAll(m -> {
            values.add(m.group());
            return token(values.size());
        });
        var mask=new DraftMask(preview,List.copyOf(values),null);
        if (kind==DraftKind.RECEIVABLE && source.replaceAll("\\h+"," ").contains(DraftComposer.PAYMENT_HEADING)) {
            return mask.protectPayments();
        }
        if (kind==DraftKind.WORK_LOG) {
            var issue=ISSUE.matcher(preview);
            if (issue.find()) return mask.protect("[[문제기록]]",issue.start(),issue.end());
        }
        return mask;
    }

    // 총액, 기한 경과분, 회차별 내역은 함께 보존한다. AI는 앞뒤 안내 문구만 다듬는다.
    private DraftMask protectPayments() {
        var slots=SLOT.matcher(preview);
        int first=-1,last=-1,index=0;
        while (slots.find()) {
            if (!NUMBER.matcher(values.get(index++)).matches()) continue;
            if (first<0) first=slots.start();
            last=slots.end();
        }
        if (first<0 || preview.lastIndexOf('\n',last)<first) return this;
        int start=preview.lastIndexOf('\n',first)+1;
        int end=preview.indexOf('\n',last);
        if (end<0) end=preview.length();
        return protect("[[수금내역]]",start,end);
    }

    private DraftMask protect(String marker,int start,int end) {
        return new DraftMask(preview.substring(0,start)+marker+preview.substring(end),
                values,new Block(marker,preview.substring(start,end)));
    }

    private static String token(int index) {
        var name = new StringBuilder();
        while (index>0) {
            index--;
            name.append((char)('A'+index%26));
            index /= 26;
        }
        return "[["+name.reverse()+"]]";
    }

    private static String currency(String text, int offset) {
        var match = CURRENCY.matcher(text).region(offset,text.length());
        return match.lookingAt() ? match.group().replaceAll("\\h+","") : "";
    }

    // 기호가 모두 일치하더라도 '원'을 '만원'으로 바꾸면 금액이 달라진다.
    String restore(String answer) {
        if (answer == null || answer.isBlank() || SENSITIVE.matcher(answer).find()) return null;
        String expected=preview;
        if (block!=null) {
            int at=answer.indexOf(block.marker());
            if (at<0 || at!=answer.lastIndexOf(block.marker())) return null;
            int end=at+block.marker().length();
            if ((at>0 && answer.charAt(at-1)!='\n') || (end<answer.length() && answer.charAt(end)!='\n')) return null;
            answer=answer.replace(block.marker(),block.lines());
            expected=preview.replace(block.marker(),block.lines());
        }
        var matcher = SLOT.matcher(answer);
        var original = SLOT.matcher(expected);
        int count=0, pos=0;
        var result = new StringBuilder();
        while (matcher.find()) {
            if (count>=values.size() || !original.find() || !original.group().equals(matcher.group())) return null;
            if (NUMBER.matcher(values.get(count)).matches()
                    && !currency(expected,original.end()).equals(currency(answer,matcher.end()))) return null;
            result.append(answer,pos,matcher.start()).append(values.get(count++));
            pos=matcher.end();
        }
        result.append(answer,pos,answer.length());
        return count == values.size() && result.length()<=4000 && result.indexOf("[[")<0 ? result.toString() : null;
    }
}
