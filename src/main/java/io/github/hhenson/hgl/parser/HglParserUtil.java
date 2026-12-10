package io.github.hhenson.hgl.parser;

import com.intellij.lang.PsiBuilder;
import com.intellij.openapi.util.Key;
import com.intellij.lang.parser.GeneratedParserUtilBase;
import com.intellij.psi.TokenType;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.TokenSet;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import io.github.hhenson.hgl.psi.HglTokenSets;
import io.github.hhenson.hgl.psi.HglTypes;

/** Contextual names and generic look-ahead used by Hgl.bnf. */
@SuppressWarnings("unused")
public final class HglParserUtil extends GeneratedParserUtilBase {

    private HglParserUtil() {
    }

    /**
     * Priority passed to the generated {@code expr(b, l, g)} to parse a size
     * expression: every binary operator at or below comparison precedence is
     * excluded, so the parse stops before a closing {@code >}. The number is
     * the generated priority of {@code comparison_expr}; keep it in step with
     * the order of alternatives in the {@code expr} rule.
     */
    static final int SIZE_EXPRESSION_PRIORITY = 3;

    /** Tokens a generic-argument list may contain (can_occur_in_generic_arguments). */
    private static final TokenSet GENERIC_ARGUMENT_TOKENS = TokenSet.create(
            HglTypes.LBRACKET, HglTypes.RBRACKET, HglTypes.IDENTIFIER, HglTypes.COLONCOLON, HglTypes.DOT, HglTypes.LT, HglTypes.GT, HglTypes.COMMA,
            HglTypes.NEWLINE, HglTypes.INT_LITERAL, HglTypes.FLOAT_LITERAL, HglTypes.STRING_LITERAL,
            HglTypes.TEMPORAL_LITERAL, HglTypes.PLACEHOLDER, HglTypes.TRUE_KW, HglTypes.FALSE_KW,
            HglTypes.NULL_KW, HglTypes.LPAREN, HglTypes.RPAREN, HglTypes.PLUS, HglTypes.MINUS,
            HglTypes.STAR, HglTypes.SLASH, HglTypes.FLOOR_SLASH, HglTypes.PERCENT,
            HglTypes.BOOL_KW, HglTypes.I64_KW, HglTypes.F64_KW, HglTypes.STR_KW, HglTypes.DATE_KW,
            HglTypes.TIME_KW, HglTypes.DATETIME_KW, HglTypes.DURATION_KW, HglTypes.CIVIL_DATETIME_KW,
            HglTypes.ZONED_DATETIME_KW, HglTypes.ZONED_TIME_KW, HglTypes.TIMEZONE_KW, HglTypes.QUESTION, HglTypes.BYTES_KW, HglTypes.ANY_KW,
            HglTypes.DICT_KW, HglTypes.RESULT_KW, HglTypes.ATOMIC_KW, HglTypes.TUPLE_KW,
            HglTypes.LIST_KW, HglTypes.SET_KW, HglTypes.ENDPOINT_KW, HglTypes.TENOR_KW, HglTypes.ROLLING_WINDOW_KW, HglTypes.REF_KW,
            HglTypes.SIGNAL_KW, HglTypes.DELTA_KW, HglTypes.ERROR_KW,
            // GEN-10 expansions and GEN-14 constant expressions other than a closing `>`.
            HglTypes.ELLIPSIS, HglTypes.LE, HglTypes.GE, HglTypes.EQEQ, HglTypes.NEQ, HglTypes.SPACESHIP,
            HglTypes.ANDAND, HglTypes.OROR, HglTypes.BANG);

    private static final TokenSet GENERIC_TYPE_NAMES = TokenSet.create(
            HglTypes.IDENTIFIER, HglTypes.TUPLE_KW, HglTypes.LIST_KW, HglTypes.SET_KW, HglTypes.DICT_KW,
            HglTypes.ROLLING_WINDOW_KW, HglTypes.ATOMIC_KW, HglTypes.ENDPOINT_KW, HglTypes.RESULT_KW, HglTypes.DELTA_KW);

    /** The binary operators of the expression group; each takes a line break on either side (the *_op rules). */
    private static final TokenSet BINARY_OPERATORS = TokenSet.create(
            HglTypes.OROR, HglTypes.ANDAND, HglTypes.EQEQ, HglTypes.NEQ, HglTypes.LT, HglTypes.LE, HglTypes.GE,
            HglTypes.SPACESHIP, HglTypes.PLUS, HglTypes.MINUS, HglTypes.STAR, HglTypes.SLASH, HglTypes.FLOOR_SLASH,
            HglTypes.PERCENT);

    /**
     * LEX-5: inside an angle list a line break after these leaves the argument incomplete: a binary
     * operator, prefix {@code !} (unaryExpression) or a comma. Contextual {@code in} is checked apart.
     */
    private static final TokenSet GROUPED_BREAK_AFTER = TokenSet.orSet(BINARY_OPERATORS,
            TokenSet.create(HglTypes.BANG, HglTypes.COMMA));

    /** LEX-5: inside an angle list these continue the argument or list after a line break. */
    private static final TokenSet GROUPED_BREAK_BEFORE = TokenSet.orSet(BINARY_OPERATORS,
            TokenSet.create(HglTypes.GT, HglTypes.COMMA, HglTypes.DOT));

    /**
     * Tokens that end an operand, so a following {@code in} can be the membership operator. A
     * keyword directly after {@code .} is a member name (member_name) and ends one too.
     */
    private static final TokenSet MEMBERSHIP_LEFT = TokenSet.create(
            HglTypes.IDENTIFIER, HglTypes.INT_LITERAL, HglTypes.FLOAT_LITERAL, HglTypes.STRING_LITERAL,
            HglTypes.TEMPORAL_LITERAL, HglTypes.PLACEHOLDER, HglTypes.TRUE_KW, HglTypes.FALSE_KW,
            HglTypes.NULL_KW, HglTypes.RPAREN, HglTypes.RBRACKET, HglTypes.RBRACE);

    /**
     * Tokens that begin a membership collection after {@code in}. A prefix operator or {@code .}
     * is left out: after a name {@code in} it also reads as a binary operator or a field.
     */
    private static final TokenSet MEMBERSHIP_RIGHT = TokenSet.create(
            HglTypes.IDENTIFIER, HglTypes.INT_LITERAL, HglTypes.FLOAT_LITERAL, HglTypes.STRING_LITERAL,
            HglTypes.TEMPORAL_LITERAL, HglTypes.PLACEHOLDER, HglTypes.TRUE_KW, HglTypes.FALSE_KW,
            HglTypes.NULL_KW, HglTypes.LPAREN, HglTypes.LBRACKET, HglTypes.LBRACE);

    private static final TokenSet TRIVIA = TokenSet.create(
            TokenType.WHITE_SPACE, HglTypes.LINE_COMMENT, HglTypes.BLOCK_COMMENT, HglTypes.DOC_COMMENT);

    private static final TokenSet CONSTRAINT_TYPE_START = TokenSet.create(
            HglTypes.IDENTIFIER, HglTypes.TENOR_KW, HglTypes.BYTES_KW, HglTypes.ANY_KW,
            HglTypes.BOOL_KW, HglTypes.I64_KW, HglTypes.F64_KW, HglTypes.STR_KW, HglTypes.DATE_KW,
            HglTypes.TIME_KW, HglTypes.DATETIME_KW, HglTypes.DURATION_KW, HglTypes.CIVIL_DATETIME_KW,
            HglTypes.ZONED_DATETIME_KW, HglTypes.ZONED_TIME_KW, HglTypes.TIMEZONE_KW,
            HglTypes.TUPLE_KW, HglTypes.LIST_KW, HglTypes.SET_KW, HglTypes.DICT_KW,
            HglTypes.ROLLING_WINDOW_KW, HglTypes.ATOMIC_KW, HglTypes.ENDPOINT_KW, HglTypes.SIGNAL_KW,
            HglTypes.RESULT_KW, HglTypes.ERROR_KW, HglTypes.DELTA_KW);

    /** Contextual keyword tokens by name; the grammar passes the name because Grammar-Kit passes a token reference as a parser. */
    private static final Map<String, IElementType> CONTEXTUAL_KEYWORDS = Map.ofEntries(
            Map.entry("APPLICATION_KW", HglTypes.APPLICATION_KW), Map.entry("WITHOUT_KW", HglTypes.WITHOUT_KW),
            Map.entry("INTEGRATION_TEST_KW", HglTypes.INTEGRATION_TEST_KW), Map.entry("TIMEOUT_KW", HglTypes.TIMEOUT_KW),
            Map.entry("SUPPRESS_WARNING_KW", HglTypes.SUPPRESS_WARNING_KW), Map.entry("STRIP_NULL_KW", HglTypes.STRIP_NULL_KW),
            Map.entry("ERRORS_KW", HglTypes.ERRORS_KW), Map.entry("EXPECT_KW", HglTypes.EXPECT_KW),
            Map.entry("CONST_KW", HglTypes.CONST_KW), Map.entry("TYPE_KW", HglTypes.TYPE_KW),
            Map.entry("CASE_KW", HglTypes.CASE_KW), Map.entry("DEFAULT_KW", HglTypes.DEFAULT_KW),
            Map.entry("IN_KW", HglTypes.IN_KW), Map.entry("NATIVE_KW", HglTypes.NATIVE_KW), Map.entry("EACH_KW", HglTypes.EACH_KW),
            Map.entry("PROPERTIES_KW", HglTypes.PROPERTIES_KW), Map.entry("UNBOUNDED_KW", HglTypes.UNBOUNDED_KW),
            Map.entry("DELTA_KW", HglTypes.DELTA_KW), Map.entry("ATOMIC_KW", HglTypes.ATOMIC_KW),
            Map.entry("TUPLE_KW", HglTypes.TUPLE_KW), Map.entry("LIST_KW", HglTypes.LIST_KW),
            Map.entry("SET_KW", HglTypes.SET_KW),
            Map.entry("ROLLING_WINDOW_KW", HglTypes.ROLLING_WINDOW_KW), Map.entry("REF_KW", HglTypes.REF_KW),
            Map.entry("SIGNAL_KW", HglTypes.SIGNAL_KW));

    private static IElementType keywordType(String name) {
        IElementType type = CONTEXTUAL_KEYWORDS.get(name);
        if (type == null) throw new IllegalArgumentException("unknown contextual keyword token " + name);
        return type;
    }

    private static boolean isIdentifierWithText(PsiBuilder b, IElementType keyword) {
        if (b.getTokenType() == keyword) return true;
        if (b.getTokenType() != HglTypes.IDENTIFIER) return false;
        String text = b.getTokenText();
        return text != null && text.contentEquals(keyword.toString());
    }

    /** Set while look-ahead parses speculatively: every remap must roll back with the parse. */
    private static final Key<Boolean> SPECULATIVE = Key.create("hgl.speculative");

    private static boolean remapAndAdvance(PsiBuilder b, IElementType keyword) {
        if (keyword == HglTypes.STRIP_NULL_KW || Boolean.TRUE.equals(b.getUserData(SPECULATIVE))) {
            b.remapCurrentTokenAndRestoreOnRollback(keyword);
        } else {
            b.remapCurrentToken(keyword);
        }
        b.advanceLexer();
        return true;
    }

    /** Consume the identifier spelled like {@code keyword} and remap it to that token type. */
    public static boolean kw(PsiBuilder b, int level, String keywordToken) {
        IElementType keyword = keywordType(keywordToken);
        if (!isIdentifierWithText(b, keyword)) return false;
        if (keyword == HglTypes.CONST_KW && b.lookAhead(1) != HglTypes.FN_KW &&
                b.lookAhead(1) != HglTypes.IDENTIFIER) return false;
        return remapAndAdvance(b, keyword);
    }

    /** Consume `const` as a constraint modifier only when a type follows. */
    public static boolean constraintConst(PsiBuilder b, int level) {
        if (!isIdentifierWithText(b, HglTypes.CONST_KW) ||
                !CONSTRAINT_TYPE_START.contains(b.lookAhead(1))) return false;
        return remapAndAdvance(b, HglTypes.CONST_KW);
    }

    /** {@link #kw} restricted to an identifier directly followed by {@code <}. */
    public static boolean typeKw(PsiBuilder b, int level, String keywordToken) {
        IElementType keyword = keywordType(keywordToken);
        if (!isIdentifierWithText(b, keyword)) return false;
        if (b.lookAhead(1) != HglTypes.LT) return false;
        return remapAndAdvance(b, keyword);
    }

    /** {@link #kw} restricted to an identifier followed by {@code {}. */
    public static boolean kwBeforeLBrace(PsiBuilder b, int level, String keywordToken) {
        IElementType keyword = keywordType(keywordToken);
        if (!isIdentifierWithText(b, keyword)) return false;
        if (b.lookAhead(1) != HglTypes.LBRACE) return false;
        return remapAndAdvance(b, keyword);
    }

    /** Alias of {@link #typeKw} for `delta<`, kept separate so the grammar reads as the guide does. */
    public static boolean kwBeforeLt(PsiBuilder b, int level, String keywordToken) {
        return typeKw(b, level, keywordToken);
    }

    /** Predicate: the current token is the identifier spelled like {@code keyword}. Consumes nothing. */
    public static boolean isKw(PsiBuilder b, int level, String keywordToken) {
        return isIdentifierWithText(b, keywordType(keywordToken));
    }

    /** LEX-27: an opening delimiter touches the name or expression before it. */
    public static boolean adjacent(PsiBuilder b, int level) {
        b.getTokenType(); // Position the builder on the delimiter before inspecting the gap.
        IElementType previous = b.rawLookup(-1);
        return previous != null && previous != HglTypes.NEWLINE &&
                !TRIVIA.contains(previous);
    }

    private static final Key<Boolean> GROUPED = Key.create("hgl.layout.grouped");

    public static boolean inGroup(PsiBuilder b, int level, Parser parser) {
        return withLayout(b, level, parser, true);
    }

    public static boolean inBlock(PsiBuilder b, int level, Parser parser) {
        return withLayout(b, level, parser, false);
    }

    private static boolean withLayout(PsiBuilder b, int level, Parser parser, boolean grouped) {
        return withLayout(b, level, parser, grouped, null);
    }

    /** Parse with a layout; a bracket, brace or parenthesis also ends any enclosing generic list's claim on `>`. */
    private static boolean withLayout(PsiBuilder b, int level, Parser parser, boolean grouped, Boolean gtCloses) {
        Boolean previous = b.getUserData(GROUPED);
        Boolean previousGt = b.getUserData(GT_CLOSES);
        b.putUserData(GROUPED, grouped);
        b.putUserData(GT_CLOSES, gtCloses);
        try {
            return parser.parse(b, level);
        } finally {
            b.putUserData(GROUPED, previous);
            b.putUserData(GT_CLOSES, previousGt);
        }
    }

    /** Set while a generic argument is parsed, cleared inside any nested group (GEN-14c). */
    private static final Key<Boolean> GT_CLOSES = Key.create("hgl.generic.gtCloses");

    /** GEN-14a: a value generic argument is a constant expression. */
    public static boolean genericValue(PsiBuilder b, int level) {
        return withLayout(b, level, (builder, l) -> HglParser.expr(builder, l + 1, -1), true, true);
    }

    /** GEN-14c: at the argument list's own level `>` closes it and compares nothing. */
    public static boolean gtCompares(PsiBuilder b, int level) {
        return !Boolean.TRUE.equals(b.getUserData(GT_CLOSES));
    }

    /** Inside parentheses, brackets or braces, where a line break continues the expression. */
    public static boolean grouped(PsiBuilder b, int level) {
        return Boolean.TRUE.equals(b.getUserData(GROUPED));
    }

    public static boolean continuesLine(PsiBuilder b, int level) {
        b.getTokenType(); // Advance past whitespace and comments before counting breaks.
        return Boolean.TRUE.equals(b.getUserData(GROUPED)) || precedingBreaks(b, true) < 2;
    }

    /** A multiline comment can separate statements even when the lexer has no NEWLINE token there. */
    public static boolean afterCommentBreak(PsiBuilder b, int level) {
        b.getTokenType(); // Skip leading whitespace and comments before examining them.
        return precedingBreaks(b, true) > 0;
    }

    /** Detect a comment break without looking back across a consumed NEWLINE. */
    public static boolean afterCommentBreakOnLine(PsiBuilder b, int level) {
        b.getTokenType();
        return precedingBreaks(b, false) > 0;
    }

    /** LEX-5/21: count up to two logical breaks. One multiline comment contributes one. */
    private static int precedingBreaks(PsiBuilder b, boolean countNewlines) {
        int breaks = 0;
        for (int i = -1; breaks < 2; i--) {
            IElementType token = b.rawLookup(i);
            if (token == HglTypes.NEWLINE) {
                if (!countNewlines) break;
                breaks++;
            } else if (token == HglTypes.BLOCK_COMMENT || token == HglTypes.DOC_COMMENT) {
                CharSequence source = b.getOriginalText();
                int end = b.rawTokenTypeStart(i + 1);
                for (int j = b.rawTokenTypeStart(i); j < end; j++) {
                    if (source.charAt(j) == '\n' || source.charAt(j) == '\r') {
                        breaks++;
                        break;
                    }
                }
            } else if (token == null || !TRIVIA.contains(token)) {
                break;
            }
        }
        return breaks;
    }

    private static final Key<Integer> HEADER_START = Key.create("hgl.header.start");

    public static boolean header(PsiBuilder b, int level, Parser parser) {
        Integer previous = b.getUserData(HEADER_START);
        b.putUserData(HEADER_START, b.rawTokenIndex());
        try {
            return parser.parse(b, level);
        } finally {
            b.putUserData(HEADER_START, previous);
        }
    }

    /** CTRL-9: outside a group, a header's first non-operator brace opens the body. */
    public static boolean braceInsideExpression(PsiBuilder b, int level) {
        Integer start = b.getUserData(HEADER_START);
        if (start == null) return true;
        int depth = 0;
        for (int i = start - b.rawTokenIndex(); i < 0; i++) {
            IElementType token = b.rawLookup(i);
            if (token == HglTypes.LPAREN || token == HglTypes.LBRACKET || token == HglTypes.LBRACE) depth++;
            if (token == HglTypes.RPAREN || token == HglTypes.RBRACKET || token == HglTypes.RBRACE) depth--;
        }
        return depth > 0;
    }

    /** Reject ordinary blocks before speculatively parsing their contents as a collection. */
    public static boolean hasBraceSeparator(PsiBuilder b, int level) {
        RawCursor cursor = new RawCursor(b);
        int depth = 0;
        for (cursor.next(); cursor.type() != null; cursor.next()) {
            IElementType token = cursor.type();
            if (token == HglTypes.RBRACE || token == HglTypes.RBRACKET || token == HglTypes.RPAREN) {
                if (depth == 0) return false;
                depth--;
            } else if (token == HglTypes.LBRACE || token == HglTypes.LBRACKET || token == HglTypes.LPAREN) {
                depth++;
            } else if (depth == 0 && (token == HglTypes.COMMA || token == HglTypes.COLON)) {
                return true;
            }
        }
        return false;
    }

    private static final Key<Boolean> INTEGRATION_BODY = Key.create("hgl.test.body");

    public static boolean integrationBlock(PsiBuilder b, int level, Parser block) {
        Boolean previous = b.getUserData(INTEGRATION_BODY);
        b.putUserData(INTEGRATION_BODY, true);
        try {
            return block.parse(b, level);
        } finally {
            b.putUserData(INTEGRATION_BODY, previous);
        }
    }

    public static boolean textIs(PsiBuilder b, int level, String name) {
        return name.equals(b.getTokenText());
    }

    public static boolean inIntegrationBody(PsiBuilder b, int level) {
        return Boolean.TRUE.equals(b.getUserData(INTEGRATION_BODY));
    }

    /** EXPR-1/10: configured unary operators bind above multiplicative operators. */
    public static boolean unaryExpression(PsiBuilder b, int level) {
        if (b.getTokenType() != HglTypes.MINUS && b.getTokenType() != HglTypes.BANG) return false;
        b.advanceLexer();
        operatorOptions(b, level + 1);
        HglParser.nls(b, level + 1);
        if (!HglParser.expr(b, level + 1, 5)) b.error("operand expected");
        return true;
    }

    /** Keep configured operands outside Grammar-Kit's expression-group expansion. */
    public static boolean operatorOptions(PsiBuilder b, int level) {
        return HglParser.symbol_options(b, level + 1);
    }

    /** Parse an expression at additive precedence and above (size_expression). */
    public static boolean sizeExpr(PsiBuilder b, int level) {
        return HglParser.expr(b, level + 1, SIZE_EXPRESSION_PRIORITY);
    }

    /**
     * Decide whether {@code name<} (or {@code name::name<}) at the current
     * position opens an applied struct constructor: every token up to the
     * matching {@code >} must be one a generic-argument list can contain, a
     * nested {@code <} must touch a name that can take generic arguments, a
     * parenthesised group is skipped by balance alone, a newline is admitted
     * as the list's grouped layout admits it (LEX-5): after {@code <}, {@code ,},
     * prefix {@code !} or a binary operator, or before {@code >}, {@code ,},
     * {@code .} or a binary operator, or on either side of an {@code in} that
     * stands between two operands (EXPR-21), never between two operands, nor
     * before an {@code in(} or {@code in[} that can start a statement calling or
     * indexing a name {@code in} (LEX-5) unless a list is already certain. After
     * a name this file declares generic (GEN-14, {@link #knownGeneric}) the
     * {@code <} opens a list and every break in it continues it. And
     * the closing delimiter precedes call arguments or configuration, or ends a callable argument.
     * Consumes nothing.
     */
    public static boolean appliedConstructorAhead(PsiBuilder b, int level) {
        return genericAhead(b, level, false) == APPLICATION;
    }

    public static boolean functionReferenceAhead(PsiBuilder b, int level) {
        return genericAhead(b, level, true) == APPLICATION;
    }

    /**
     * GEN-14: a name this file declares generic, touching a {@code <} whose list never closes.
     * The tree records the open list; the compiler reports generic.invalid_application.
     */
    public static boolean unclosedApplicationAhead(PsiBuilder b, int level) {
        if (b.getTokenType() != HglTypes.IDENTIFIER || b.rawLookup(1) != HglTypes.LT) return false;
        return genericAhead(b, level, false) == UNCLOSED && knownGeneric(b, String.valueOf(b.getTokenText()));
    }

    /** {@link #genericAhead} outcomes: no application, an application, or a list that never closes. */
    private static final int NONE = 0;
    private static final int APPLICATION = 1;
    private static final int UNCLOSED = 2;

    private static int genericAhead(PsiBuilder b, int level, boolean argumentReference) {
        if (b.getTokenType() != HglTypes.IDENTIFIER) return NONE;
        String name = String.valueOf(b.getTokenText());
        RawCursor cursor = new RawCursor(b);
        boolean touchesGeneric = cursor.followedBy(HglTypes.LT);
        cursor.next(); // past the identifier
        if (cursor.type() == HglTypes.COLONCOLON) {
            name = null; // A module-qualified name is not resolved here.
            cursor.next();
            if (cursor.type() != HglTypes.IDENTIFIER) return NONE;
            touchesGeneric = cursor.followedBy(HglTypes.LT);
            cursor.next();
        }
        if (!touchesGeneric) return NONE;

        int depth = 1;
        int parens = 0;
        IElementType previous = HglTypes.LT;
        int previousAt = cursor.offset();
        // A comma of this list's own level (outside brackets, parentheses and nested generic
        // arguments): no statement holds one, so the tokens are a list.
        boolean listComma = false;
        int brackets = 0;
        Boolean known = null;
        for (cursor.next(); cursor.type() != null; cursor.next()) {
            IElementType kind = cursor.type();
            if (parens > 0) {
                if (kind == HglTypes.LBRACE || kind == HglTypes.RBRACE) return UNCLOSED;
                if (kind == HglTypes.LPAREN) parens++;
                if (kind == HglTypes.RPAREN) parens--;
                continue;
            }
            if (kind == HglTypes.NEWLINE) {
                if (known == null) known = name != null && knownGeneric(b, name);
                if (known) continue;
                if (GROUPED_BREAK_AFTER.contains(previous) || cursor.isMembership(previousAt)) continue;
                int nextAt = cursor.pastNewlines();
                if (GROUPED_BREAK_BEFORE.contains(cursor.typeAt(nextAt))) continue;
                if (!cursor.isMembership(nextAt)) return NONE;
                // `in(` or `in[` starting a line can also begin a statement that calls or indexes a
                // name `in` (LEX-5, LEX-27); prefer it unless a list is certain: an enclosing group, a
                // comma already in this list, or an `in[...]` that no single index expression fills.
                IElementType touching = cursor.typeAt(nextAt + 1);
                if (touching != HglTypes.LPAREN && touching != HglTypes.LBRACKET) continue;
                if (grouped(b, level) || listComma) continue;
                if (touching == HglTypes.LBRACKET && !indexFills(b, level, nextAt + 1)) continue;
                return NONE;
            }
            if (!GENERIC_ARGUMENT_TOKENS.contains(kind) &&
                    !(previous == HglTypes.DOT && HglTokenSets.KEYWORDS.contains(kind))) return UNCLOSED;
            if (kind == HglTypes.LBRACKET) {
                brackets++;
            } else if (kind == HglTypes.RBRACKET) {
                if (brackets > 0) brackets--;
            } else if (kind == HglTypes.COMMA && brackets == 0 && depth == 1) {
                listComma = true;
            }
            if (kind == HglTypes.LPAREN) {
                parens++;
            } else if (kind == HglTypes.RPAREN) {
                return UNCLOSED;
            } else if (kind == HglTypes.LT && GENERIC_TYPE_NAMES.contains(cursor.rawPrevious())) {
                depth++;
            } else if (kind == HglTypes.GT) {
                depth--;
                if (depth == 0) {
                    cursor.next();
                    IElementType next = cursor.type();
                    if (argumentReference) {
                        if (next == HglTypes.NEWLINE) next = cursor.peekPastNewlines();
                        return next == HglTypes.COMMA || next == HglTypes.RPAREN ? APPLICATION : NONE;
                    }
                    return next == HglTypes.LPAREN || next == HglTypes.LBRACE ? APPLICATION : NONE;
                }
            }
            previous = kind;
            previousAt = cursor.offset();
        }
        return UNCLOSED;
    }

    /**
     * The bracket at raw offset {@code open} holds one clean expression reaching its {@code ]}:
     * an index (index_suffix). A comma belongs to the production that owns it, so
     * {@code [idx<1, 2>()]} is an index and {@code [1, 2]} and {@code [2,]} are not. Consumes nothing.
     */
    private static boolean indexFills(PsiBuilder b, int level, int open) {
        int inside = b.rawTokenIndex() + open + 1;
        Boolean speculative = b.getUserData(SPECULATIVE);
        b.putUserData(SPECULATIVE, true);
        PsiBuilder.Marker marker = enter_section_(b, level, _AND_);
        boolean result = false;
        try {
            while (b.getTokenType() != null && b.rawTokenIndex() < inside) b.advanceLexer();
            if (b.getTokenType() != null) {
                HglParser.nls(b, level + 1);
                if (withLayout(b, level + 1, (builder, l) -> HglParser.expr(builder, l + 1, -1), true, null)) {
                    HglParser.nls(b, level + 1);
                    result = b.getTokenType() == HglTypes.RBRACKET;
                }
            }
        } finally {
            exit_section_(b, level, marker, result, false, null);
            b.putUserData(SPECULATIVE, speculative);
        }
        return result;
    }

    private static final Key<Set<String>> GENERIC_DECLARATIONS = Key.create("hgl.generic.declarations");

    private static final TokenSet GENERIC_DECLARATION_KEYWORDS = TokenSet.create(
            HglTypes.FN_KW, HglTypes.STRUCT_KW, HglTypes.OPERATOR_KW);

    private static final TokenSet BINDING_BEFORE = TokenSet.create(
            HglTypes.LET_KW, HglTypes.VAR_KW, HglTypes.STATE_KW, HglTypes.CACHE_KW, HglTypes.FOR_KW,
            HglTypes.INJECT_KW, HglTypes.LPAREN, HglTypes.COMMA);

    private static final TokenSet APPLIED_AFTER = TokenSet.create(
            HglTypes.LT, HglTypes.LPAREN, HglTypes.COLONCOLON, HglTypes.DOT);

    /**
     * GEN-14: {@code name} is a generic this file declares ({@code fn}, {@code struct} or
     * {@code operator} with generic parameters) and no enclosing scope binds as a value before
     * the current token. A narrow same-file fact: an imported or qualified name is unknown.
     */
    private static boolean knownGeneric(PsiBuilder b, String name) {
        Set<String> names = b.getUserData(GENERIC_DECLARATIONS);
        if (names == null) {
            names = genericDeclarations(b);
            b.putUserData(GENERIC_DECLARATIONS, names);
        }
        return names.contains(name) && !boundInScope(b, name);
    }

    private static Set<String> genericDeclarations(PsiBuilder b) {
        Set<String> generic = new HashSet<>();
        IElementType before = null;
        for (int i = -b.rawTokenIndex(); ; i++) {
            if ((i & 255) == 0) com.intellij.openapi.progress.ProgressManager.checkCanceled();
            IElementType kind = b.rawLookup(i);
            if (kind == null) break;
            if (kind == HglTypes.NEWLINE || TRIVIA.contains(kind)) continue;
            if (kind == HglTypes.IDENTIFIER && GENERIC_DECLARATION_KEYWORDS.contains(before) &&
                    b.rawLookup(i + 1) == HglTypes.LT) {
                generic.add(rawText(b, i));
            }
            before = kind;
        }
        return generic;
    }

    /**
     * {@code name} is bound as a value in a scope enclosing the current token: a parameter,
     * generic parameter, local, loop variable, injected name, field or top-level constant.
     * Braces open and close scopes. A signature's parameters (after {@code fn}, {@code operator}
     * or {@code struct}, including an {@code fn} or {@code operator} configuration clause before
     * its parameter list, FN-18) belong to the block that follows them, or to the expression body
     * after {@code =>}. A name inside a call's parentheses, such as a named argument's label, binds
     * nothing. Over-approximates, never under.
     */
    private static boolean boundInScope(PsiBuilder b, String name) {
        Deque<Boolean> scopes = new ArrayDeque<>();
        Deque<Boolean> parens = new ArrayDeque<>(); // true for a signature's parameter list
        boolean top = false;
        boolean pending = false; // bound in a signature, waiting for its body
        boolean signature = false;
        boolean callable = false; // the signature is an fn's or operator's, which may take a configuration clause
        int configuration = 0; // brace depth inside a configuration clause
        boolean defaulted = false; // inside a configuration or generic parameter's default expression
        int defaultAngles = 0; // generic arguments nested in that default, such as `Box<i64>(...)`
        IElementType before = null;
        for (int i = -b.rawTokenIndex(); i < 0; i++) {
            if ((i & 255) == 0) com.intellij.openapi.progress.ProgressManager.checkCanceled();
            IElementType kind = b.rawLookup(i);
            if (kind == null) break;
            if (TRIVIA.contains(kind)) continue;
            if (kind == HglTypes.NEWLINE) {
                // A top-level item's parameters end with its line, unless its body or clauses
                // continue on the next (LEX-5). Inside a block they stay until the next brace,
                // and an open signature or configuration clause keeps them across its lines.
                if (parens.isEmpty() && scopes.isEmpty() && !signature && configuration == 0 &&
                        !LINE_CONTINUES.contains(before)) {
                    IElementType next = nextSignificant(b, i);
                    if (!BODY_CONTINUES.contains(next) && !GROUPED_BREAK_BEFORE.contains(next)) pending = false;
                }
                continue;
            }
            boolean signatureLevel = signature && parens.isEmpty();
            if (defaulted && parens.isEmpty() && configuration <= 1) {
                // A default ends at its parameter list's own `,`, `}` or `>`; a `<` touching a name
                // nests generic arguments inside it (as look-ahead counts them).
                if (kind == HglTypes.LT && GENERIC_TYPE_NAMES.contains(b.rawLookup(i - 1))) {
                    defaultAngles++;
                } else if (kind == HglTypes.GT && defaultAngles > 0) {
                    defaultAngles--;
                } else if ((kind == HglTypes.COMMA || kind == HglTypes.GT || kind == HglTypes.RBRACE) &&
                        defaultAngles == 0) {
                    defaulted = false;
                }
            }
            if (SIGNATURE_KEYWORDS.contains(kind)) {
                signature = true;
                callable = kind != HglTypes.STRUCT_KW;
            } else if (kind == HglTypes.EQ && signatureLevel && !defaulted) {
                defaulted = true; // a configuration or generic parameter's default expression
                defaultAngles = 0;
            } else if (kind == HglTypes.LBRACE && (configuration > 0 || (signature && callable && parens.isEmpty()))) {
                configuration++; // FN-18: `{...}` before the parameter list stays in the signature
            } else if (kind == HglTypes.RBRACE && configuration > 0) {
                configuration--;
            } else if (kind == HglTypes.LPAREN) {
                if (defaulted) {
                    parens.push(false); // a call or group in a default, not the parameter list
                } else {
                    parens.push(signature);
                    signature = false;
                }
            } else if (kind == HglTypes.RPAREN) {
                if (!parens.isEmpty()) parens.pop();
            } else if (kind == HglTypes.LBRACE) {
                scopes.push(pending);
                pending = false;
                signature = false;
            } else if (kind == HglTypes.RBRACE) {
                if (!scopes.isEmpty()) scopes.pop();
                pending = false;
            } else if (kind == HglTypes.IDENTIFIER && name.equals(rawText(b, i))) {
                int after = i + 1;
                while (TRIVIA.contains(b.rawLookup(after))) after++;
                IElementType next = b.rawLookup(after);
                boolean binds = next == HglTypes.COLON ||
                        (BINDING_BEFORE.contains(before) && !APPLIED_AFTER.contains(next));
                boolean inParameters = !parens.isEmpty() && parens.peek();
                if (!binds || (!parens.isEmpty() && !inParameters)) {
                    // A use, or a label or use inside a call's or group's parentheses.
                } else if (inParameters || signature) {
                    pending = true;
                } else if (scopes.isEmpty()) {
                    top = true;
                } else {
                    scopes.pop();
                    scopes.push(true);
                }
            }
            before = kind;
        }
        return top || pending || scopes.contains(true);
    }

    private static final TokenSet SIGNATURE_KEYWORDS = TokenSet.create(
            HglTypes.FN_KW, HglTypes.OPERATOR_KW, HglTypes.STRUCT_KW);

    private static final TokenSet BODY_CONTINUES = TokenSet.create(
            HglTypes.LBRACE, HglTypes.ARROW, HglTypes.FAT_ARROW, HglTypes.REQUIRES_KW);

    private static final TokenSet LINE_CONTINUES = TokenSet.orSet(GROUPED_BREAK_AFTER,
            TokenSet.create(HglTypes.ARROW, HglTypes.FAT_ARROW, HglTypes.EQ));

    private static IElementType nextSignificant(PsiBuilder b, int at) {
        int probe = at;
        IElementType kind;
        do {
            probe++;
            kind = b.rawLookup(probe);
        } while (kind == HglTypes.NEWLINE || TRIVIA.contains(kind));
        return kind;
    }

    private static String rawText(PsiBuilder b, int at) {
        return b.getOriginalText().subSequence(b.rawTokenTypeStart(at), b.rawTokenTypeStart(at + 1)).toString();
    }

    /** A forward-only cursor over the raw token stream that skips whitespace and comments. */
    private static final class RawCursor {
        private final PsiBuilder builder;
        private int offset = 0;

        RawCursor(PsiBuilder builder) {
            this.builder = builder;
        }

        boolean followedBy(IElementType token) {
            return builder.rawLookup(offset + 1) == token;
        }

        IElementType type() {
            return builder.rawLookup(offset);
        }

        IElementType rawPrevious() {
            return builder.rawLookup(offset - 1);
        }

        void next() {
            do {
                offset++;
                if ((offset & 255) == 0) com.intellij.openapi.progress.ProgressManager.checkCanceled();
            } while (TRIVIA.contains(builder.rawLookup(offset)));
        }

        /** The first token type after the current run of newlines, without moving. */
        IElementType peekPastNewlines() {
            return builder.rawLookup(pastNewlines());
        }

        int offset() {
            return offset;
        }

        IElementType typeAt(int at) {
            return builder.rawLookup(at);
        }

        /**
         * EXPR-21: the token at {@code at} is the contextual membership operator: an identifier
         * spelled {@code in} between the end of one operand and the start of a collection. An
         * {@code in} after an operator, {@code .} or {@code ::}, or before an operator, is an
         * operand name.
         */
        boolean isMembership(int at) {
            if (builder.rawLookup(at) != HglTypes.IDENTIFIER) return false;
            int start = builder.rawTokenTypeStart(at);
            int end = builder.rawTokenTypeStart(at + 1);
            if (!HglTypes.IN_KW.toString().contentEquals(builder.getOriginalText().subSequence(start, end))) {
                return false;
            }
            return endsOperand(skipLayout(at, -1)) &&
                    MEMBERSHIP_RIGHT.contains(builder.rawLookup(skipLayout(at, 1)));
        }

        private boolean endsOperand(int at) {
            IElementType kind = builder.rawLookup(at);
            return MEMBERSHIP_LEFT.contains(kind) || (HglTokenSets.KEYWORDS.contains(kind) &&
                    builder.rawLookup(skipLayout(at, -1)) == HglTypes.DOT);
        }

        /** The offset of the first token after the current run of newlines, without moving. */
        int pastNewlines() {
            return skipLayout(offset, 1);
        }

        /** The nearest offset from {@code at} in {@code step}'s direction that is not a newline or trivia. */
        private int skipLayout(int at, int step) {
            int probe = at;
            IElementType kind;
            do {
                probe += step;
                kind = builder.rawLookup(probe);
            } while (kind == HglTypes.NEWLINE || TRIVIA.contains(kind));
            return probe;
        }
    }
}
