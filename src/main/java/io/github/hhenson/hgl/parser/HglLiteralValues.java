package io.github.hhenson.hgl.parser;

import com.intellij.psi.tree.IElementType;
import io.github.hhenson.hgl.psi.HglTypes;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;

/**
 * The value rules of a literal token, read from its text alone: escapes and the end of a string
 * (LEX-2, LEX-15, LEX-24, LEX-25), the numeric domains (LEX-7, LEX-20, LEX-23), duration units
 * (LEX-13), tenor counts (LEX-28), calendar, clock and offset fields (LEX-11, LEX-19), the UTC
 * instant that a written offset gives (LEX-19) and the form of a zone name (LEX-12). The lexer
 * settles a literal's shape; these are the compiler's checks of its value (hgl_lexer
 * {@code literal.rs} and the lexer's string reading), and a text the lexer did not take as a
 * literal of the kind has no problem here. Whether a zone exists is a provider check at run time
 * and is not made.
 */
public final class HglLiteralValues {

    /** 2^63, the magnitude an integer literal may have only under a unary minus (LEX-7). */
    static final BigInteger LEAST_MAGNITUDE = BigInteger.ONE.shiftLeft(63);

    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    /** Duration units, largest first, and their microseconds (LEX-13): one day is 86,400 seconds. */
    private static final List<String> DURATION_UNITS = List.of("d", "h", "m", "s", "ms", "us");
    private static final long[] UNIT_MICROSECONDS = {86_400_000_000L, 3_600_000_000L, 60_000_000L, 1_000_000L, 1_000L, 1L};

    /** Tenor units (LEX-28) and how many of the smaller unit each is. */
    private static final List<String> TENOR_UNITS = List.of("Y", "M", "W", "D", "B");
    private static final long[] TENOR_SCALE = {12, 1, 7, 1, 1};

    private static final String TEXT_BLOCK = "\"\"\"";

    private HglLiteralValues() {
    }

    /** What is wrong with the value of a literal token of {@code type}, or null when nothing is. */
    public static String problem(IElementType type, CharSequence text) {
        String literal = text.toString();
        if (type == HglTypes.STRING_LITERAL) return string(literal);
        if (type == HglTypes.INT_LITERAL) return integer(literal);
        if (type == HglTypes.FLOAT_LITERAL) return floating(literal);
        if (type == HglTypes.TEMPORAL_LITERAL) {
            if (literal.startsWith("@")) return temporal(literal);
            if (!literal.isEmpty() && Character.isUpperCase(literal.charAt(literal.length() - 1))) return tenor(literal);
            return duration(literal);
        }
        return null;
    }

    /** Whether an integer literal is 2^63, an integer only as the direct operand of a unary minus (LEX-7). */
    public static boolean isLeastMagnitude(CharSequence text) {
        BigInteger magnitude = magnitude(text.toString());
        return magnitude != null && magnitude.equals(LEAST_MAGNITUDE);
    }

    // ---- Strings (LEX-2, LEX-15, LEX-24, LEX-25) ------------------------------

    private static String string(String text) {
        if (text.startsWith(TEXT_BLOCK) && text.length() >= 2 * TEXT_BLOCK.length() && text.endsWith(TEXT_BLOCK)) {
            return textBlock(text.substring(TEXT_BLOCK.length(), text.length() - TEXT_BLOCK.length()));
        }
        // One line: the lexer ends the token at a closing quote or before the line break.
        int at = 1;
        while (at < text.length()) {
            char character = text.charAt(at);
            if (character == '"') return null;
            if (character != '\\') {
                at++;
                continue;
            }
            if (at + 1 == text.length()) break; // a `\` before the line break belongs to the string (LEX-15)
            String escape = escape(text, at);
            if (escape != null) return escape;
            at += escapeLength(text, at);
        }
        return "string has no closing quote: a string closes on the line it opens on (LEX-2)";
    }

    /** The layout and escapes of a text block's body, the text between its delimiters (LEX-25). */
    private static String textBlock(String body) {
        for (int at = 0; at < body.length(); ) {
            if (body.charAt(at) != '\\') {
                at++;
                continue;
            }
            if (at + 1 == body.length() || isLineBreak(body.charAt(at + 1))) {
                return "a `\\` at the end of a text-block line is not an escape (LEX-25)";
            }
            String escape = escape(body, at);
            if (escape != null) return escape;
            at += escapeLength(body, at);
        }
        int first = lineBreakLength(body, 0);
        if (first == 0) return "a line break must directly follow the opening `\"\"\"` of a text block (LEX-25)";
        int lineStart = first;
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        for (int at = first; at < body.length(); ) {
            int length = lineBreakLength(body, at);
            if (length == 0) {
                at++;
                continue;
            }
            lines.add(body.substring(lineStart, at));
            at += length;
            lineStart = at;
        }
        String indentation = body.substring(lineStart);
        if (!isBlank(indentation)) {
            return "only spaces and tabs may come before the closing `\"\"\"` of a text block (LEX-25)";
        }
        for (String line : lines) {
            if (!isBlank(line) && !line.startsWith(indentation)) {
                return "a text-block line does not start with the indentation of the closing `\"\"\"` (LEX-25)";
            }
        }
        return null;
    }

    /** The problem with the escape at the `\` at {@code at}, or null for a defined one. */
    private static String escape(String text, int at) {
        char next = text.charAt(at + 1);
        if (next == '"' || next == '\\' || next == 'n' || next == 'r' || next == 't') return null;
        if (next == 'u') {
            int digits = unicodeDigits(text, at);
            if (digits < 0) return "`\\u` must be followed by `{`, one to six hexadecimal digits and `}` (LEX-2)";
            if (digits > 6 || !isScalar(text.substring(at + 3, at + 3 + digits))) {
                return "`" + text.substring(at, at + 4 + digits) + "` names no Unicode scalar value (LEX-24)";
            }
            return null;
        }
        return "unknown escape `\\" + new String(Character.toChars(text.codePointAt(at + 1))) + "` (LEX-2)";
    }

    private static int escapeLength(String text, int at) {
        char next = text.charAt(at + 1);
        if (next == 'u') {
            int digits = unicodeDigits(text, at);
            return digits < 0 ? 2 : 4 + digits;
        }
        return 1 + Character.charCount(text.codePointAt(at + 1));
    }

    /** The hexadecimal digits of a well-formed `\\u{...}` at {@code at}, or -1. */
    private static int unicodeDigits(String text, int at) {
        int open = at + 2;
        if (open >= text.length() || text.charAt(open) != '{') return -1;
        int end = open + 1;
        while (end < text.length() && Character.digit(text.charAt(end), 16) >= 0 && text.charAt(end) < 128) end++;
        int digits = end - open - 1;
        return digits == 0 || end >= text.length() || text.charAt(end) != '}' ? -1 : digits;
    }

    private static boolean isScalar(String hex) {
        int value = Integer.parseInt(hex, 16);
        return value <= 0x10FFFF && (value < 0xD800 || value > 0xDFFF);
    }

    private static boolean isLineBreak(char character) {
        return character == '\n' || character == '\r';
    }

    /** The length of the line break (LF, CRLF or CR, LEX-15) at {@code at}, or 0. */
    private static int lineBreakLength(String text, int at) {
        if (at >= text.length()) return 0;
        if (text.charAt(at) == '\n') return 1;
        if (text.charAt(at) != '\r') return 0;
        return at + 1 < text.length() && text.charAt(at + 1) == '\n' ? 2 : 1;
    }

    private static boolean isBlank(String line) {
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) != ' ' && line.charAt(i) != '\t') return false;
        }
        return true;
    }

    // ---- Numbers (LEX-7, LEX-20, LEX-22, LEX-23) ------------------------------

    private static String integer(String text) {
        BigInteger magnitude = magnitude(text);
        if (magnitude == null || magnitude.compareTo(LEAST_MAGNITUDE) <= 0) return null;
        return "integer literal `" + text + "` is outside the i64 domain (" + (text.startsWith("0x") || text.startsWith("0b") ? "LEX-23" : "LEX-7") + ")";
    }

    private static BigInteger magnitude(String text) {
        String digits = text.replace("_", "");
        int radix = 10;
        if (digits.startsWith("0x")) {
            radix = 16;
            digits = digits.substring(2);
        } else if (digits.startsWith("0b")) {
            radix = 2;
            digits = digits.substring(2);
        }
        try {
            return new BigInteger(digits, radix);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String floating(String text) {
        double value;
        try {
            // Java reads a decimal as the nearest double, ties to even (LEX-20).
            value = Double.parseDouble(text.replace("_", ""));
        } catch (NumberFormatException e) {
            return null;
        }
        return Double.isInfinite(value)
            ? "float literal `" + text + "` is too large for f64: it rounds to infinity (LEX-20)"
            : null;
    }

    // ---- Durations and tenors (LEX-13, LEX-28) --------------------------------

    private static String duration(String text) {
        String plain = text.replace("_", "");
        BigInteger total = BigInteger.ZERO;
        int previous = -1;
        int at = 0;
        while (at < plain.length()) {
            int wholeEnd = run(plain, at, true);
            int fractionStart = wholeEnd;
            int fractionEnd = wholeEnd;
            if (wholeEnd < plain.length() && plain.charAt(wholeEnd) == '.') {
                fractionStart = wholeEnd + 1;
                fractionEnd = run(plain, fractionStart, true);
            }
            int unitEnd = run(plain, fractionEnd, false);
            int unit = DURATION_UNITS.indexOf(plain.substring(fractionEnd, unitEnd));
            if (unit < 0 || wholeEnd == at) return null;
            if (previous >= 0 && unit == previous) {
                return "duration `" + text + "` uses the unit `" + DURATION_UNITS.get(unit) + "` more than once (LEX-13)";
            }
            if (previous >= 0 && unit < previous) {
                return "duration `" + text + "` is out of order: `" + DURATION_UNITS.get(unit) + "` cannot follow `"
                    + DURATION_UNITS.get(previous) + "`; units go from largest to smallest (LEX-13)";
            }
            previous = unit;
            String fraction = plain.substring(fractionStart, fractionEnd);
            if (!fraction.isEmpty() && unitEnd < plain.length()) {
                return "duration `" + text + "` has a fraction before its final part (LEX-13)";
            }
            BigInteger scale = BigInteger.valueOf(UNIT_MICROSECONDS[unit]);
            total = total.add(new BigInteger(plain.substring(at, wholeEnd)).multiply(scale));
            String significant = fraction.replaceAll("0+$", "");
            if (!significant.isEmpty()) {
                BigInteger[] scaled = new BigInteger(significant).multiply(scale).divideAndRemainder(BigInteger.TEN.pow(significant.length()));
                if (scaled[1].signum() != 0) {
                    return "duration `" + text + "` is not a whole number of microseconds (LEX-13)";
                }
                total = total.add(scaled[0]);
            }
            at = unitEnd;
        }
        return total.compareTo(LONG_MAX) > 0 ? "duration `" + text + "` is outside the duration domain (LEX-13)" : null;
    }

    private static String tenor(String text) {
        String plain = text.replace("_", "");
        BigInteger months = BigInteger.ZERO;
        BigInteger days = BigInteger.ZERO;
        BigInteger business = BigInteger.ZERO;
        for (int at = 0; at < plain.length(); ) {
            int digits = run(plain, at, true);
            int unitEnd = run(plain, digits, false);
            int unit = TENOR_UNITS.indexOf(plain.substring(digits, unitEnd));
            if (unit < 0 || digits == at) return null;
            BigInteger count = new BigInteger(plain.substring(at, digits)).multiply(BigInteger.valueOf(TENOR_SCALE[unit]));
            if (unit <= 1) months = months.add(count);
            else if (unit <= 3) days = days.add(count);
            else business = count;
            at = unitEnd;
        }
        boolean outside = months.compareTo(LONG_MAX) > 0 || days.compareTo(LONG_MAX) > 0 || business.compareTo(LONG_MAX) > 0;
        return outside ? "tenor `" + text + "` has a count outside the i64 domain (LEX-28)" : null;
    }

    /** The end of the run of digits ({@code digits}) or letters at {@code at}. */
    private static int run(String text, int at, boolean digits) {
        int end = at;
        while (end < text.length() && (digits ? isDigit(text.charAt(end)) : isLetter(text.charAt(end)))) end++;
        return end;
    }

    private static boolean isDigit(char character) {
        return character >= '0' && character <= '9';
    }

    private static boolean isLetter(char character) {
        return character >= 'a' && character <= 'z' || character >= 'A' && character <= 'Z';
    }

    // ---- Dates, times, offsets and zones (LEX-11, LEX-12, LEX-19) -------------

    private static String temporal(String text) {
        Fields fields = new Fields(text);
        fields.at = 1;
        String problem;
        if (fields.peek(0) == '[') {
            problem = fields.zone();
        } else if (fields.peek(4) == '-') {
            problem = fields.date();
            if (problem == null && fields.eat('T')) {
                problem = fields.time();
                char next = fields.peek(0);
                boolean offset = next == 'Z' || next == '+' || next == '-';
                if (problem == null && offset) problem = fields.offset();
                if (problem == null && fields.peek(0) == '[') problem = fields.zone();
                if (problem == null && offset && !fields.malformed) problem = fields.instantRange();
            }
        } else {
            problem = fields.time();
            if (problem == null && fields.peek(0) == '[') problem = fields.zone();
        }
        // Text that is not one whole literal is the lexer's to reject.
        return fields.malformed ? null : problem;
    }

    /** Reads the fields of a temporal literal from left to right, as the compiler's FieldReader does. */
    private static final class Fields {
        final String text;
        int at;
        boolean malformed;
        int year, month, day, hour, minute, offsetMinutes;

        Fields(String text) {
            this.text = text;
        }

        char peek(int ahead) {
            return at + ahead < text.length() ? text.charAt(at + ahead) : '\0';
        }

        boolean eat(char character) {
            if (peek(0) != character) return false;
            at++;
            return true;
        }

        int number(int count) {
            int value = 0;
            for (int i = 0; i < count; i++) {
                char digit = peek(0);
                if (!isDigit(digit)) {
                    malformed = true;
                    return 0;
                }
                value = value * 10 + (digit - '0');
                at++;
            }
            return value;
        }

        void expect(char character) {
            if (!eat(character)) malformed = true;
        }

        String date() {
            int start = at;
            year = number(4);
            expect('-');
            month = number(2);
            expect('-');
            day = number(2);
            if (malformed) return null;
            String written = text.substring(start, at);
            if (year == 0) return "date `" + written + "` is outside the years 1 to 9999 (LEX-11)";
            if (month < 1 || month > 12) return "date `" + written + "` has no month " + text.substring(start + 5, start + 7) + " (LEX-11)";
            if (day == 0 || day > daysInMonth(year, month)) {
                return "date `" + written + "` does not exist: " + text.substring(start, start + 7) + " has no day " + text.substring(start + 8, start + 10) + " (LEX-11)";
            }
            return null;
        }

        String time() {
            int start = at;
            hour = number(2);
            expect(':');
            minute = number(2);
            int second = 0;
            if (eat(':')) {
                second = number(2);
                if (eat('.')) {
                    int digits = 0;
                    while (digits < 6 && isDigit(peek(0))) {
                        at++;
                        digits++;
                    }
                    if (digits == 0) malformed = true;
                }
            }
            if (malformed) return null;
            return hour > 23 || minute > 59 || second > 59
                ? "time `" + text.substring(start, at) + "` does not exist: hours are 00 to 23, minutes and seconds 00 to 59 (LEX-11)"
                : null;
        }

        String offset() {
            int start = at;
            if (eat('Z')) return null;
            int sign = text.charAt(at++) == '-' ? -1 : 1;
            int hours = number(2);
            int minutes = eat(':') ? number(2) : 0;
            if (malformed) return null;
            offsetMinutes = sign * (hours * 60 + minutes);
            return hours > 23 || minutes > 59
                ? "offset `" + text.substring(start, at) + "` does not exist: hours are 00 to 23, minutes 00 to 59 (LEX-19)"
                : null;
        }

        /** The instant of the fields read so far. An offset has no seconds, so they cannot change its year. */
        String instantRange() {
            int utcYear = LocalDateTime.of(year, month, day, hour, minute).minusMinutes(offsetMinutes).getYear();
            return utcYear < 1 || utcYear > 9999
                ? "the UTC instant of `" + text + "` is outside the years 1 to 9999 (LEX-19)"
                : null;
        }

        String zone() {
            expect('[');
            int close = text.indexOf(']', at);
            if (malformed || close < 0) {
                malformed = true;
                return null;
            }
            String name = text.substring(at, close);
            at = close + 1;
            for (int i = 0; i < name.length(); i++) {
                char character = name.charAt(i);
                if (!isDigit(character) && !isLetter(character) && "_-+./".indexOf(character) < 0) {
                    malformed = true;
                    return null;
                }
            }
            if (name.isEmpty()) return "zone name is empty (LEX-12)";
            for (String component : name.split("/", -1)) {
                if (component.isEmpty()) {
                    return "zone name `" + name + "` has an empty component: `/` stands only between two components (LEX-12)";
                }
                if (component.equals(".") || component.equals("..")) {
                    return "zone name `" + name + "` has the component `" + component + "` (LEX-12)";
                }
            }
            return name.length() > 255 ? "zone name is longer than 255 bytes (LEX-12)" : null;
        }
    }

    private static int daysInMonth(int year, int month) {
        boolean leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
        return switch (month) {
            case 2 -> leap ? 29 : 28;
            case 4, 6, 9, 11 -> 30;
            default -> 31;
        };
    }
}
