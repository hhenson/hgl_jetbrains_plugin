package io.github.hhenson.hgl.parser;

import com.intellij.lang.ASTNode;
import com.intellij.lang.PsiBuilder;
import com.intellij.lang.PsiBuilderFactory;
import com.intellij.lang.PsiParser;
import com.intellij.openapi.util.Key;
import com.intellij.lang.parser.GeneratedParserUtilBase;
import com.intellij.psi.TokenType;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.TokenSet;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import io.github.hhenson.hgl.lexer.HglLexerAdapter;
import io.github.hhenson.hgl.psi.HglFileElementType;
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
     * the generated priority of {@code comparison_group}; keep it in step with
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
            HglTypes.ANDAND, HglTypes.OROR, HglTypes.BANG, HglTypes.IS_KW, HglTypes.AS_KW);

    private static final TokenSet GENERIC_TYPE_NAMES = TokenSet.create(
            HglTypes.IDENTIFIER, HglTypes.TUPLE_KW, HglTypes.LIST_KW, HglTypes.SET_KW, HglTypes.DICT_KW,
            HglTypes.ROLLING_WINDOW_KW, HglTypes.ATOMIC_KW, HglTypes.ENDPOINT_KW, HglTypes.RESULT_KW, HglTypes.DELTA_KW);

    /** Expression operators that take a line break on either side (the *_op rules, type_test). */
    private static final TokenSet BINARY_OPERATORS = TokenSet.create(
            HglTypes.OROR, HglTypes.ANDAND, HglTypes.EQEQ, HglTypes.NEQ, HglTypes.LT, HglTypes.LE, HglTypes.GE,
            HglTypes.SPACESHIP, HglTypes.PLUS, HglTypes.MINUS, HglTypes.STAR, HglTypes.SLASH, HglTypes.FLOOR_SLASH,
            HglTypes.PERCENT, HglTypes.IS_KW, HglTypes.AS_KW);

    /**
     * LEX-5: inside an angle list a line break after these leaves the argument incomplete: a binary
     * operator, prefix {@code !} (unaryExpression) or a comma. Contextual {@code in} is checked apart.
     */
    private static final TokenSet GROUPED_BREAK_AFTER = TokenSet.orSet(BINARY_OPERATORS,
            TokenSet.create(HglTypes.BANG, HglTypes.COMMA, HglTypes.COLONCOLON));

    private static final TokenSet OPENERS = TokenSet.create(HglTypes.LPAREN, HglTypes.LBRACKET, HglTypes.LBRACE);
    private static final TokenSet CLOSERS = TokenSet.create(HglTypes.RPAREN, HglTypes.RBRACKET, HglTypes.RBRACE);

    /** Outside a nested group these begin or belong to a statement, so no generic argument list holds one. */
    private static final TokenSet NOT_IN_GENERIC_ARGUMENTS = TokenSet.create(
            HglTypes.EQ, HglTypes.LET_KW, HglTypes.RETURN_KW, HglTypes.ASSERT_KW, HglTypes.WHILE_KW, HglTypes.YIELD_KW);

    /** LEX-5: inside an angle list these continue the argument or list after a line break. */
    private static final TokenSet GROUPED_BREAK_BEFORE = TokenSet.orSet(BINARY_OPERATORS,
            TokenSet.create(HglTypes.GT, HglTypes.COMMA, HglTypes.DOT, HglTypes.COLONCOLON));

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
            TokenType.WHITE_SPACE, HglTypes.LINE_COMMENT, HglTypes.EXPECT_ERROR, HglTypes.BLOCK_COMMENT, HglTypes.DOC_COMMENT);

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
            Map.entry("DISPATCH_KW", HglTypes.DISPATCH_KW), Map.entry("MESH_KW", HglTypes.MESH_KW),
            Map.entry("WITH_KW", HglTypes.WITH_KW), Map.entry("KEY_KW", HglTypes.KEY_KW),
            Map.entry("FEED_KW", HglTypes.FEED_KW), Map.entry("SUBSCRIBE_KW", HglTypes.SUBSCRIBE_KW),
            Map.entry("REQUEST_KW", HglTypes.REQUEST_KW), Map.entry("CHANNEL_KW", HglTypes.CHANNEL_KW),
            Map.entry("PUBLISH_KW", HglTypes.PUBLISH_KW),
            Map.entry("ADAPTOR_KW", HglTypes.ADAPTOR_KW), Map.entry("SERVES_KW", HglTypes.SERVES_KW),
            Map.entry("BIND_KW", HglTypes.BIND_KW), Map.entry("AT_KW", HglTypes.AT_KW),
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
        b.remapCurrentTokenAndRestoreOnRollback(keyword);
        b.advanceLexer();
        return true;
    }

    /** Consume the identifier spelled like {@code keyword} and remap it to that token type. */
    public static boolean kw(PsiBuilder b, int level, String keywordToken) {
        IElementType keyword = keywordType(keywordToken);
        if (!isIdentifierWithText(b, keyword)) return false;
        if (keyword == HglTypes.CONST_KW && !isConstDecl(b, level)) return false;
        return remapAndAdvance(b, keyword);
    }

    /** LEX-10: consume a declaration keyword only when a name follows on the same line. */
    public static boolean kwBeforeIdent(PsiBuilder b, int level, String keywordToken) {
        IElementType keyword = keywordType(keywordToken);
        if (!isIdentifierWithText(b, keyword)) return false;
        RawCursor cursor = new RawCursor(b, CommentBreaks.AS_NEWLINE);
        cursor.next();
        if (cursor.type() != HglTypes.IDENTIFIER) return false;
        return remapAndAdvance(b, keyword);
    }

    /** Predicate for top-level recovery at a contextual declaration followed by a name. */
    public static boolean isContextualDecl(PsiBuilder b, int level) {
        if (!isIdentifierWithText(b, HglTypes.FEED_KW) && !isIdentifierWithText(b, HglTypes.SUBSCRIBE_KW) &&
                !isIdentifierWithText(b, HglTypes.DISPATCH_KW) && !isIdentifierWithText(b, HglTypes.MESH_KW) &&
                !isIdentifierWithText(b, HglTypes.REQUEST_KW) && !isIdentifierWithText(b, HglTypes.CHANNEL_KW) &&
                !isIdentifierWithText(b, HglTypes.PUBLISH_KW) &&
                !isIdentifierWithText(b, HglTypes.ADAPTOR_KW)) return false;
        RawCursor cursor = new RawCursor(b, CommentBreaks.AS_NEWLINE);
        cursor.next();
        return cursor.type() == HglTypes.IDENTIFIER;
    }

    /**
     * LEX-10, SVC-11: `bind` begins a bind statement only when a name follows it, directly or
     * after the braces of `bind`'s own options. `bind{limit: 1}(x)` is a call of an ordinary name.
     */
    public static boolean isBindStart(PsiBuilder b, int level) {
        if (!isIdentifierWithText(b, HglTypes.BIND_KW)) return false;
        RawCursor cursor = new RawCursor(b, CommentBreaks.AS_NEWLINE);
        cursor.next();
        if (cursor.type() == HglTypes.IDENTIFIER) return true;
        if (cursor.type() != HglTypes.LBRACE) return false;
        int depth = 1;
        for (cursor.next(); cursor.type() != null; cursor.next()) {
            IElementType kind = cursor.type();
            if (kind == HglTypes.LBRACE) {
                depth++;
            } else if (kind == HglTypes.RBRACE) {
                depth--;
                if (depth == 0) {
                    cursor.next();
                    return cursor.type() == HglTypes.IDENTIFIER;
                }
            }
        }
        return false;
    }

    public static boolean bindKw(PsiBuilder b, int level) {
        if (!isBindStart(b, level)) return false;
        return remapAndAdvance(b, HglTypes.BIND_KW);
    }

    /** Predicate: contextual `const` starts a function or named constant declaration. Consumes nothing. */
    public static boolean isConstDecl(PsiBuilder b, int level) {
        if (!isIdentifierWithText(b, HglTypes.CONST_KW)) return false;
        IElementType next = b.lookAhead(1);
        return next == HglTypes.FN_KW || next == HglTypes.IDENTIFIER;
    }

    /** Consume `const` as a constraint modifier only when a type follows. */
    public static boolean constraintConst(PsiBuilder b, int level) {
        if (!isIdentifierWithText(b, HglTypes.CONST_KW) ||
                !CONSTRAINT_TYPE_START.contains(b.lookAhead(1))) return false;
        return remapAndAdvance(b, HglTypes.CONST_KW);
    }

    /** A named declaration after a logical break, including warning annotations. Consumes nothing. */
    public static boolean namedDeclarationAhead(PsiBuilder b, int level) {
        IElementType token = b.getTokenType();
        if (precedingBreaks(b, true) == 0) return false;
        if (token == HglTypes.AT) return annotatedDeclarationAhead(b);
        if (isIdentifierWithText(b, HglTypes.DISPATCH_KW) || isIdentifierWithText(b, HglTypes.MESH_KW)) {
            // Match kwBeforeIdent: a comment break separates the name from the preceding statement.
            RawCursor cursor = new RawCursor(b, CommentBreaks.AS_NEWLINE);
            cursor.next();
            if (cursor.type() != HglTypes.IDENTIFIER || cursor.isMembership(cursor.offset())) return false;
            cursor.next();
            return cursor.type() == HglTypes.LT || cursor.type() == HglTypes.LPAREN || cursor.type() == HglTypes.LBRACE;
        }
        return namedDeclarationAt(b, new RawCursor(b, CommentBreaks.SKIP));
    }

    private static boolean annotatedDeclarationAhead(PsiBuilder b) {
        RawCursor cursor = new RawCursor(b, CommentBreaks.SKIP);
        do {
            cursor.next();
            if (cursor.type() != HglTypes.IDENTIFIER ||
                    !rawText(b, cursor.offset()).equals(HglTypes.SUPPRESS_WARNING_KW.toString()) ||
                    !cursor.followedBy(HglTypes.LPAREN)) return false;
            cursor.next();
            cursor.next();
            while (cursor.type() == HglTypes.NEWLINE) cursor.next();
            if (cursor.type() != HglTypes.STRING_LITERAL) return false;
            cursor.next();
            while (cursor.type() == HglTypes.NEWLINE) cursor.next();
            if (cursor.type() != HglTypes.RPAREN) return false;
            cursor.next();
            if (cursor.type() != HglTypes.NEWLINE) return false;
            while (cursor.type() == HglTypes.NEWLINE) cursor.next();
        } while (cursor.type() == HglTypes.AT);
        return namedFunctionAt(b, cursor);
    }

    /** Only function_decl owns warning_annotation. */
    private static boolean namedFunctionAt(PsiBuilder b, RawCursor cursor) {
        IElementType token = cursor.type();
        if (token == HglTypes.EXPORT_KW || token == HglTypes.IMPL_KW) {
            cursor.next();
            token = cursor.type();
        }
        if (token == HglTypes.CONST_KW || (token == HglTypes.IDENTIFIER &&
                rawText(b, cursor.offset()).equals(HglTypes.CONST_KW.toString()))) {
            cursor.next();
            token = cursor.type();
        }
        if (token != HglTypes.FN_KW) return false;
        cursor.next();
        return cursor.type() == HglTypes.IDENTIFIER;
    }

    private static boolean namedDeclarationAt(PsiBuilder b, RawCursor cursor) {
        IElementType token = cursor.type();
        if (token == HglTypes.FN_KW) {
            cursor.next();
            return cursor.type() == HglTypes.IDENTIFIER;
        }
        if (DECLARATION_KEYWORDS.contains(token)) return token != HglTypes.AT;
        if (token == HglTypes.IDENTIFIER) {
            String text = rawText(b, cursor.offset());
            if (text.equals(HglTypes.FEED_KW.toString()) || text.equals(HglTypes.SUBSCRIBE_KW.toString()) ||
                    text.equals(HglTypes.CHANNEL_KW.toString()) || text.equals(HglTypes.PUBLISH_KW.toString())) {
                return serviceOrAdaptorAhead(b, cursor, HglTypes.LPAREN, false);
            }
            if (text.equals(HglTypes.REQUEST_KW.toString())) {
                return serviceOrAdaptorAhead(b, cursor, HglTypes.LBRACE, false);
            }
            if (text.equals(HglTypes.ADAPTOR_KW.toString())) {
                return serviceOrAdaptorAhead(b, cursor, HglTypes.LBRACE, true);
            }
            if (text.equals(HglTypes.NATIVE_KW.toString())) {
                cursor.next();
                if (cursor.type() == HglTypes.IDENTIFIER &&
                        rawText(b, cursor.offset()).equals(HglTypes.ADAPTOR_KW.toString())) {
                    return serviceOrAdaptorAhead(b, cursor, HglTypes.LBRACE, true);
                }
                return false;
            }
        }
        if (token != HglTypes.CONST_KW && (token != HglTypes.IDENTIFIER ||
                !rawText(b, cursor.offset()).equals(HglTypes.CONST_KW.toString()))) return false;
        cursor.next();
        if (cursor.type() == HglTypes.FN_KW) {
            cursor.next();
            return cursor.type() == HglTypes.IDENTIFIER;
        }
        if (cursor.type() != HglTypes.IDENTIFIER) return false;
        cursor.next();
        return cursor.type() == HglTypes.COLON;
    }

    private static boolean serviceOrAdaptorAhead(PsiBuilder b, RawCursor cursor, IElementType opener, boolean adaptor) {
        // Match kwBeforeIdent at the boundary between the keyword and the declaration name.
        if (cursor.next(CommentBreaks.AS_NEWLINE) != HglTypes.IDENTIFIER || cursor.isMembership(cursor.offset())) return false;
        cursor.next();
        IElementType next = cursor.type();
        if (next == HglTypes.LT || next == opener) return true;
        if (!adaptor) return false;
        if (next == HglTypes.NEWLINE) {
            cursor.next();
            next = cursor.type();
        }
        return next == HglTypes.SERVES_KW ||
                (next == HglTypes.IDENTIFIER && rawText(b, cursor.offset()).equals(HglTypes.SERVES_KW.toString()));
    }

    /** A named declaration that ends an unclosed statement block. Consumes nothing. */
    public static boolean blockDeclarationAhead(PsiBuilder b, int level) {
        return Boolean.FALSE.equals(b.getUserData(GROUPED)) && namedDeclarationAhead(b, level);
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

    private static final Key<Integer> INDEX_START = Key.create("hgl.index.start");

    public static boolean inIndex(PsiBuilder b, int level, Parser parser) {
        Integer previous = b.getUserData(INDEX_START);
        b.putUserData(INDEX_START, b.rawTokenIndex());
        try {
            return inGroup(b, level, parser);
        } finally {
            b.putUserData(INDEX_START, previous);
        }
    }

    /** EXPR-35.9: leave a value's :: for the slice, but only at the index's own depth. */
    public static boolean sliceSeparator(PsiBuilder b, int level) {
        if (b.getUserData(INDEX_START) == null || b.getTokenType() == null) return false;
        RawCursor cursor = new RawCursor(b, CommentBreaks.SKIP);
        while (cursor.type() == HglTypes.NEWLINE) cursor.next();
        return cursor.type() == HglTypes.COLONCOLON && sliceValue(b, previousName(b));
    }

    private static boolean sliceValue(PsiBuilder b, String name) {
        Integer start = b.getUserData(INDEX_START);
        if (start == null || name == null || insideGroup(b, start)) return false;
        Boolean binding = frames(b).valueBinding(name);
        if (binding == null) return HglGenericDeclarations.known(b, null, name, true);
        return binding || HglGenericDeclarations.inferredValue(b, name);
    }

    private static final TokenSet ASSIGNMENTS = TokenSet.create(HglTypes.EQ, HglTypes.PLUS_EQ, HglTypes.MINUS_EQ,
            HglTypes.STAR_EQ, HglTypes.SLASH_EQ, HglTypes.FLOOR_SLASH_EQ, HglTypes.PERCENT_EQ);

    /** EXPR-35.7: flag the separator itself. Follow only projections of this slice, never an enclosing index. */
    public static boolean checkSlicePlace(PsiBuilder b, int level) {
        if (b.getTokenType() != HglTypes.COLON && b.getTokenType() != HglTypes.COLONCOLON) return false;
        RawCursor cursor = new RawCursor(b, CommentBreaks.SKIP);
        do {
            int depth = 0;
            for (cursor.next(); cursor.type() != null; cursor.next()) {
                if (OPENERS.contains(cursor.type())) depth++;
                if (CLOSERS.contains(cursor.type())) {
                    if (depth == 0) break;
                    depth--;
                }
            }
            if (cursor.type() != HglTypes.RBRACKET) return true;
            cursor.next();
            // field_suffix allows newlines before its dot, but an index must touch its receiver.
            while (cursor.type() == HglTypes.DOT ||
                    (cursor.type() == HglTypes.NEWLINE && cursor.peekPastNewlines() == HglTypes.DOT)) {
                while (cursor.type() == HglTypes.NEWLINE) cursor.next();
                cursor.next();
                cursor.next();
            }
        } while (cursor.type() == HglTypes.LBRACKET);
        if (ASSIGNMENTS.contains(cursor.type())) reportError(b, "a slice cannot be assigned to");
        return true;
    }

    private static final Key<Boolean> GROUPED = Key.create("hgl.layout.grouped");

    public static boolean inGroup(PsiBuilder b, int level, Parser parser) {
        return withLayout(b, level, parser, true);
    }

    private static final Key<Boolean> SWITCH_ARM = Key.create("hgl.switch.arm");

    public static boolean inBlock(PsiBuilder b, int level, Parser parser) {
        return withSwitchArm(b, level, (builder, l) -> scope(builder, l,
                (block, depth) -> withLayout(block, depth, parser, false)), false);
    }

    public static boolean inSwitchArm(PsiBuilder b, int level, Parser parser) {
        return withSwitchArm(b, level, parser, true);
    }

    private static boolean withSwitchArm(PsiBuilder b, int level, Parser parser, boolean inArm) {
        Boolean previous = b.getUserData(SWITCH_ARM);
        b.putUserData(SWITCH_ARM, inArm);
        try {
            return parser.parse(b, level);
        } finally {
            b.putUserData(SWITCH_ARM, previous);
        }
    }

    public static boolean switchLabelAhead(PsiBuilder b, int level, Parser label) {
        return Boolean.TRUE.equals(b.getUserData(SWITCH_ARM)) &&
                (isIdentifierWithText(b, HglTypes.CASE_KW) || isIdentifierWithText(b, HglTypes.DEFAULT_KW)) &&
                probe(b, level, label);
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

    /** Consume expression membership only where a logical break allows it to continue. */
    public static boolean membershipIn(PsiBuilder b, int level) {
        if (!isIdentifierWithText(b, HglTypes.IN_KW) ||
                (!grouped(b, level) && afterCommentBreak(b, level))) return false;
        return remapAndAdvance(b, HglTypes.IN_KW);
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

    /** Keywords that begin a declaration and no expression. */
    private static final TokenSet DECLARATION_KEYWORDS = TokenSet.create(
            HglTypes.USE_KW, HglTypes.OPERATOR_KW, HglTypes.INSTANTIATE_KW, HglTypes.STRUCT_KW, HglTypes.ENUM_KW,
            HglTypes.TEST_KW, HglTypes.EXPORT_KW, HglTypes.IMPL_KW, HglTypes.ABSTRACT_KW, HglTypes.MODULE_KW, HglTypes.AT);

    /** Tokens that continue an expression after a name: an operator, a qualifier, options or a field. */
    private static final TokenSet NAME_CONTINUATIONS = TokenSet.orSet(BINARY_OPERATORS, TokenSet.create(
            HglTypes.GT, HglTypes.COLONCOLON, HglTypes.LBRACE, HglTypes.DOT, HglTypes.RAISES_KW, HglTypes.NEWLINE));

    /** LEX-27: a call's or an index's opening delimiter continues a name only directly after it. */
    private static final TokenSet ADJACENT_SUFFIXES = TokenSet.create(HglTypes.LPAREN, HglTypes.LBRACKET);

    /**
     * FN-20, LEX-5: a bare {@code expect} continues across one logical break, but a line that begins
     * a declaration, or a name nothing continues (the next guard's {@code expect x}), is no condition.
     */
    public static boolean nextClauseAfterBreak(PsiBuilder b, int level) {
        IElementType token = b.getTokenType();
        if (precedingBreaks(b, true) == 0) return false;
        IElementType next = b.lookAhead(1);
        if (token == HglTypes.FN_KW) return next == HglTypes.IDENTIFIER;
        if (DECLARATION_KEYWORDS.contains(token)) return true;
        if (token != HglTypes.IDENTIFIER || next == null) return false;
        // `expect -x` starts a guard unless the parser knows `expect` as a value to subtract from.
        if (next == HglTypes.MINUS && isIdentifierWithText(b, HglTypes.EXPECT_KW)) {
            return !guardOperand(b, b.getTokenText());
        }
        if (NAME_CONTINUATIONS.contains(next)) return false;
        if (ADJACENT_SUFFIXES.contains(next)) return b.rawLookup(1) != next; // `expect (x > 0)` is a guard.
        if (next != HglTypes.IDENTIFIER) return true;
        RawCursor cursor = new RawCursor(b, CommentBreaks.SKIP);
        cursor.next();
        return !cursor.isMembership(cursor.offset()); // EXPR-21: `expect in limits` continues.
    }

    private static final Key<Set<String>> GUARD_FILE_BINDINGS = Key.create("hgl.guard.fileBindings");
    private static final TokenSet CONSTANT_DECLARATIONS = TokenSet.create(HglTypes.CONSTANT_DECL);
    private static final TokenSet IMPORT_DECLARATIONS = TokenSet.create(HglTypes.USE_DECL);
    private static final TokenSet IMPORT_ITEMS = TokenSet.create(HglTypes.IMPORT_ITEM);

    private static boolean guardOperand(PsiBuilder b, String name) {
        Boolean value = frames(b).valueBinding(name);
        if (value != null) return value;
        Set<String> names = b.getUserData(GUARD_FILE_BINDINGS);
        if (names == null) {
            names = guardFileBindings(b, name);
            b.putUserData(GUARD_FILE_BINDINGS, names);
        }
        return names.contains(name);
    }

    /** UNIT-2/6: use the grammar to find file constants in either order and selective imports. */
    private static Set<String> guardFileBindings(PsiBuilder b, String operand) {
        PsiBuilder probe = PsiBuilderFactory.getInstance().createBuilder(
                new HglParserDefinition(), new HglLexerAdapter(), b.getOriginalText());
        // Continue the subtraction in this parse when the operand is unresolved, without another probe.
        probe.putUserData(GUARD_FILE_BINDINGS, Set.of(operand));
        probe.putUserData(HglGenericDeclarations.detached, true);
        ASTNode file = new HglParser().parse(HglFileElementType.INSTANCE, probe);
        Set<String> names = new HashSet<>();
        for (ASTNode constant : file.getChildren(CONSTANT_DECLARATIONS)) addBindingName(names, constant);
        for (ASTNode use : file.getChildren(IMPORT_DECLARATIONS)) {
            ASTNode imports = use.findChildByType(HglTypes.IMPORT_SET);
            if (imports == null) continue;
            for (ASTNode item : imports.getChildren(IMPORT_ITEMS)) addBindingName(names, item);
        }
        return names;
    }

    private static void addBindingName(Set<String> names, ASTNode declaration) {
        ASTNode ident = declaration.findChildByType(HglTypes.IDENT);
        if (ident != null) names.add(ident.getText());
    }

    /** Detect a comment break without looking back across a consumed NEWLINE. */
    public static boolean afterCommentBreakOnLine(PsiBuilder b, int level) {
        b.getTokenType();
        return precedingBreaks(b, false) > 0;
    }

    private static final Key<Integer> FILE_RECOVERY_START = Key.create("hgl.layout.fileRecoveryStart");

    public static boolean startFileItem(PsiBuilder b, int level) {
        b.putUserData(FILE_RECOVERY_START, null);
        return true;
    }

    /** Preserve a comment break after recovery advances, but consume its first invalid token. */
    public static boolean afterFileRecoveryCommentBreak(PsiBuilder b, int level) {
        b.getTokenType();
        Integer start = b.getUserData(FILE_RECOVERY_START);
        if (start == null) {
            b.putUserData(FILE_RECOVERY_START, b.rawTokenIndex());
            return false;
        }
        return b.rawTokenIndex() > start && afterCommentBreakOnLine(b, level);
    }

    private static final Key<ArrayDeque<Integer>> BLOCK_ITEM_STARTS = Key.create("hgl.layout.blockItemStarts");

    public static boolean openBlockItem(PsiBuilder b, int level) {
        ArrayDeque<Integer> starts = b.getUserData(BLOCK_ITEM_STARTS);
        if (starts == null) {
            starts = new ArrayDeque<>();
            b.putUserData(BLOCK_ITEM_STARTS, starts);
        }
        b.getTokenType();
        starts.push(b.rawTokenIndex());
        HglSourceChecks.openItem(b, false);
        return true;
    }

    public static boolean closeBlockItem(PsiBuilder b, int level) {
        b.getUserData(BLOCK_ITEM_STARTS).pop();
        HglSourceChecks.closeItem(b, true);
        return true;
    }

    public static boolean abandonBlockItem(PsiBuilder b, int level) {
        b.getUserData(BLOCK_ITEM_STARTS).pop();
        HglSourceChecks.closeItem(b, false);
        return false;
    }

    /** A comment break ends recovery once the current block item has consumed input. */
    public static boolean afterBlockItemCommentBreak(PsiBuilder b, int level) {
        ArrayDeque<Integer> starts = b.getUserData(BLOCK_ITEM_STARTS);
        Integer start = starts == null ? null : starts.peek();
        return start != null && afterCommentBreakOnLine(b, level) && b.rawTokenIndex() > start;
    }

    /** LEX-5/21: count up to two logical breaks. One multiline comment contributes one. */
    private static int precedingBreaks(PsiBuilder b, boolean countNewlines) {
        int breaks = 0;
        for (int i = -1; breaks < 2; i--) {
            IElementType token = b.rawLookup(i);
            if (token == HglTypes.NEWLINE) {
                if (!countNewlines) break;
                breaks++;
            } else if (commentBreak(b, i, token)) {
                breaks++;
            } else if (token == null || !TRIVIA.contains(token)) {
                break;
            }
        }
        return breaks;
    }

    private static boolean commentBreak(PsiBuilder b, int at, IElementType token) {
        if (token != HglTypes.BLOCK_COMMENT && token != HglTypes.DOC_COMMENT) return false;
        CharSequence source = b.getOriginalText();
        int end = b.rawTokenTypeStart(at + 1);
        for (int i = b.rawTokenTypeStart(at); i < end; i++) {
            if (source.charAt(i) == '\n' || source.charAt(i) == '\r') return true;
        }
        return false;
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

    /**
     * A brace group stands where a header's condition or a body belongs: take it whole as one error, so
     * what follows it is read as it would be after a condition or a body (LEX-5, FN-10 rejections).
     */
    public static boolean braceGroupAsError(PsiBuilder b, int level, String message) {
        if (b.getTokenType() != HglTypes.LBRACE) return false;
        PsiBuilder.Marker error = b.mark();
        int depth = 0;
        do {
            IElementType token = b.getTokenType();
            if (token == HglTypes.LBRACE) depth++;
            else if (token == HglTypes.RBRACE) depth--;
            b.advanceLexer();
        } while (depth > 0 && !b.eof());
        reportErrorOver(b, error, message);
        return true;
    }

    /**
     * A header's brace group followed by the body's own brace across one line break, as in
     * {@code if { ready } { return 1 }}: the group is the error, the body after it stays whole. A lone
     * group is an incomplete header's body and is left to the parser, so editing never swallows it.
     */
    public static boolean braceGroupBeforeBody(PsiBuilder b, int level, String message) {
        if (b.getTokenType() != HglTypes.LBRACE) return false;
        int depth = 0;
        int i = 0;
        for (; ; i++) {
            IElementType token = b.rawLookup(i);
            if (token == null) return false;
            if (token == HglTypes.LBRACE) depth++;
            else if (token == HglTypes.RBRACE && --depth == 0) break;
        }
        int breaks = 0;
        for (i++; ; i++) {
            IElementType token = b.rawLookup(i);
            if (token == HglTypes.NEWLINE) {
                if (++breaks > 1) return false;
            } else if (token == HglTypes.LBRACE) {
                return braceGroupAsError(b, level, message);
            } else if (token == null || !TRIVIA.contains(token)) {
                return false;
            }
        }
    }

    /**
     * GEN-16h, LEX-27: a brace after a name in a `requires` opens the requirement's options only where
     * a `(` directly follows its `}`. Any other opens what follows the `requires`, as the body does in
     * {@code requires stable { return 1 }}. Consumes nothing.
     */
    public static boolean constraintOptionsAhead(PsiBuilder b, int level) {
        if (b.getTokenType() != HglTypes.LBRACE) return false;
        RawCursor cursor = new RawCursor(b, CommentBreaks.SKIP);
        int depth = 1;
        while (depth > 0) {
            cursor.next();
            IElementType token = cursor.type();
            if (token == null) return false;
            if (token == HglTypes.LBRACE) depth++;
            else if (token == HglTypes.RBRACE) depth--;
        }
        return cursor.followedBy(HglTypes.LPAREN);
    }

    /**
     * GEN-2: the operand just read is no constraint without a relation, as {@code Ps[0]} alone. The
     * operand stays in the tree. A relation that is there but unfinished has its own error.
     */
    public static boolean relationExpected(PsiBuilder b, int level) {
        IElementType token = b.getTokenType();
        if (token != HglTypes.EQEQ && token != HglTypes.NEQ && token != HglTypes.IS_KW &&
                !isIdentifierWithText(b, HglTypes.IN_KW)) reportError(b, "'==', '!=', in or is expected");
        return true;
    }

    /** LEX-5: a body one blank line after its header is no body; the group it opens is the error. */
    public static boolean detachedBody(PsiBuilder b, int level) {
        return braceGroupAsError(b, level, "function body expected on the line after its header");
    }

    /** FN-10: an anonymous function is a whole value, never an operand of an operator. */
    public static boolean notBareFunction(PsiBuilder b, int level) {
        return b.getTokenType() != HglTypes.FN_KW;
    }

    /**
     * At a line break that ends the statement being skipped by error recovery. The next line's leading
     * binary operator continues the statement (LEX-5), so a break before one does not end it.
     */
    public static boolean lineEnds(PsiBuilder b, int level) {
        if (b.getTokenType() != HglTypes.NEWLINE) return false;
        for (int i = 1; ; i++) {
            IElementType token = b.rawLookup(i);
            if (token == null || token == HglTypes.NEWLINE) return true;
            if (token == TokenType.WHITE_SPACE) continue;
            return !(BINARY_OPERATORS.contains(token) || token == HglTypes.GT);
        }
    }

    /** CTRL-9: outside a group, a header's first non-operator brace opens the body. */
    public static boolean braceInsideExpression(PsiBuilder b, int level) {
        Integer start = b.getUserData(HEADER_START);
        return start == null || insideGroup(b, start);
    }

    private static boolean insideGroup(PsiBuilder b, int start) {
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
        RawCursor cursor = new RawCursor(b, CommentBreaks.SKIP);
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

    /** Grammar-Kit's builder, with the source checks of each token it reads (HglSourceChecks). */
    public static PsiBuilder adapt_builder_(IElementType root, PsiBuilder builder, PsiParser parser, TokenSet[] extendsSets) {
        return HglSourceChecks.adapt(root, builder, parser, extendsSets);
    }

    /** SDOC-1: an item where a declaration may start; a documentation comment before it waits for what it reads. */
    public static boolean openDocumented(PsiBuilder b, int level) {
        HglSourceChecks.openItem(b, true);
        return true;
    }

    /** The item was read: a documentation comment before it documents it if it is a declaration. */
    public static boolean closeDocumented(PsiBuilder b, int level) {
        HglSourceChecks.closeItem(b, true);
        return true;
    }

    /** No item was read; fail so the enclosing rule goes on. */
    public static boolean abandonDocumented(PsiBuilder b, int level) {
        HglSourceChecks.closeItem(b, false);
        return false;
    }

    /** SDOC-1: the documentation comments that end the file document nothing. */
    public static boolean documentationAtEnd(PsiBuilder b, int level) {
        HglSourceChecks.documentationAtEnd(b);
        return true;
    }

    /** EXPR-1/10: configured unary operators bind above multiplicative operators. */
    public static boolean unaryExpression(PsiBuilder b, int level) {
        if (b.getTokenType() != HglTypes.MINUS && b.getTokenType() != HglTypes.BANG) return false;
        boolean minus = b.getTokenType() == HglTypes.MINUS;
        b.advanceLexer();
        boolean configured = operatorOptions(b, level + 1);
        HglParser.nls(b, level + 1);
        if (b.getTokenType() == HglTypes.FN_KW) reportError(b, "a function is not an operand: parenthesize it");
        // LEX-7: 2^63 is an integer only as the own operand of a minus without configuration
        // (HglSourceChecks).
        boolean operand = minus && !configured
            ? HglSourceChecks.negatedOperand(b, level + 1, 5)
            : HglParser.expr(b, level + 1, 5);
        if (!operand) reportError(b, "operand expected");
        return true;
    }

    /**
     * Report a syntax error at the current token the way Grammar-Kit's own reports do: the
     * enclosing frame records its position, so it reaches the parent frames when its rule is
     * kept and is discarded when the rule rolls back ({@link #lastErrorAt}). Every direct error
     * in this parser goes through here (ScopeFramesTest checks it).
     */
    private static void reportError(PsiBuilder b, String message) {
        b.error(message);
        Frame frame = ErrorState.get(b).currentFrame;
        if (frame != null) frame.errorReportedAt = Math.max(frame.errorReportedAt, b.rawTokenIndex());
    }

    /** {@link #reportError} for the tokens a marker spans, which the error then covers. */
    private static void reportErrorOver(PsiBuilder b, PsiBuilder.Marker over, String message) {
        over.error(message);
        Frame frame = ErrorState.get(b).currentFrame;
        if (frame != null) frame.errorReportedAt = Math.max(frame.errorReportedAt, b.rawTokenIndex());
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
     * position opens an applied struct constructor. In the token scan a
     * nested {@code <} must touch a name that can take generic arguments (bare or
     * {@code ::}-qualified, not a dot-selected member), a
     * parenthesised or bracketed group or key parts are skipped by balance, a newline is admitted
     * as the list's grouped layout admits it (LEX-5): after {@code <}, {@code ,},
     * prefix {@code !} or a binary operator, or before {@code >}, {@code ,},
     * {@code .} or a binary operator, or on either side of an {@code in} that
     * stands between two operands (EXPR-21), never between two operands, nor
     * before an {@code in(} or {@code in[} that can start a statement calling or
     * indexing a name {@code in} (LEX-5) unless a list is already certain. After
     * a visible generic name (GEN-14, {@link #knownGeneric}) the
     * {@code <} opens a list and every break in it continues it. And
     * the closing delimiter precedes call arguments, with or without configuration, or ends a callable argument.
     * Consumes nothing.
     */
    public static boolean appliedConstructorAhead(PsiBuilder b, int level, Parser list) {
        return genericAhead(b, level, Application.CALL, list);
    }

    public static boolean functionReferenceAhead(PsiBuilder b, int level, Parser list) {
        return genericAhead(b, level, Application.REFERENCE, list);
    }

    /**
     * SVC-3a, GEN-14: `quotes{path: "venue.b"}` or `latest<f64>{path: "venue.b"}` passed as an
     * argument (no call parentheses follow the options; a comma or `)` ends the argument).
     */
    public static boolean interfaceReferenceAhead(PsiBuilder b, int level, Parser list) {
        if (b.getTokenType() != HglTypes.IDENTIFIER) return false;
        RawCursor cursor = new RawCursor(b, CommentBreaks.AS_NEWLINE);
        boolean touchesGeneric = cursor.followedBy(HglTypes.LT);
        cursor.next();
        if (cursor.type() == HglTypes.NEWLINE) {
            do {
                cursor.next();
            } while (grouped(b, level) && cursor.type() == HglTypes.NEWLINE);
            if (cursor.type() != HglTypes.COLONCOLON) return false;
        }
        if (cursor.type() == HglTypes.COLONCOLON) {
            cursor.nextNameToken(grouped(b, level));
            if (cursor.type() != HglTypes.IDENTIFIER) return false;
            touchesGeneric = cursor.followedBy(HglTypes.LT);
            cursor.next();
        }
        if (touchesGeneric) {
            return genericAhead(b, level, Application.INTERFACE_REFERENCE, list);
        }
        return optionsEndArgument(cursor);
    }

    private static boolean optionsEndArgument(RawCursor cursor) {
        RawCursor end = configurationEnd(cursor);
        if (end == null) return false;
        end.next();
        IElementType next = end.type();
        if (next == HglTypes.NEWLINE) next = end.peekPastNewlines();
        return next == HglTypes.COMMA || next == HglTypes.RPAREN;
    }

    /** EXPR-10, LEX-27: a call's parenthesis touches the closing brace of its configuration. */
    private static boolean optionsPrecedeArguments(RawCursor cursor) {
        RawCursor end = configurationEnd(cursor);
        return end != null && end.followedBy(HglTypes.LPAREN);
    }

    /**
     * The closing brace of the configuration at {@code cursor}, or null where the brace opens a block or
     * never closes. The label test is operator_configuration's own, which skips comments. Leaves
     * {@code cursor} in place.
     */
    private static RawCursor configurationEnd(RawCursor cursor) {
        if (cursor.type() != HglTypes.LBRACE) return null;
        RawCursor end = cursor.copy(CommentBreaks.SKIP);
        do {
            end.next();
        } while (end.type() == HglTypes.NEWLINE);
        if (end.type() != HglTypes.IDENTIFIER && !HglTokenSets.KEYWORDS.contains(end.type())) return null;
        end.next();
        if (end.type() == HglTypes.RBRACE) return end.followedBy(HglTypes.LPAREN) ? end : null;
        if (end.type() != HglTypes.COLON && end.type() != HglTypes.COMMA) return null;
        int depth = 1;
        for (end.next(); end.type() != null; end.next()) {
            if (end.type() == HglTypes.LBRACE) depth++;
            else if (end.type() == HglTypes.RBRACE && --depth == 0) return end;
        }
        return null;
    }

    /**
     * GEN-14: a visible generic name, touching a {@code <} whose list never closes.
     * The tree records the open list; the compiler reports generic.invalid_application.
     */
    public static boolean unclosedApplicationAhead(PsiBuilder b, int level) {
        return genericAhead(b, level, Application.UNCLOSED, null);
    }

    private enum Application { CALL, REFERENCE, INTERFACE_REFERENCE, TYPE_TEST, UNCLOSED }

    public static boolean appliedTypeAhead(PsiBuilder b, int level, Parser list) {
        return probeApplication(b, level, Application.TYPE_TEST, list);
    }

    /** GEN-14a: let the grammar read a whole argument list, including expressions with blocks.
     * A probe can contain later probes, so reuse the answer at the same place and layout. */
    private static boolean probeApplication(PsiBuilder b, int level, Application application, Parser list) {
        if (!possibleApplicationEnd(b, application)) return false;
        Map<ApplicationProbe, Boolean> answers = b.getUserData(APPLICATIONS);
        if (answers == null) {
            answers = new HashMap<>();
            b.putUserData(APPLICATIONS, answers);
        }
        ApplicationProbe place = new ApplicationProbe(b.rawTokenIndex(), grouped(b, level),
                b.getUserData(HEADER_START), application);
        Boolean answer = answers.get(place);
        if (answer == null) {
            answer = probe(b, level, (builder, l) -> {
                if (!list.parse(builder, l)) return false;
                if (application == Application.CALL && afterCommentBreak(builder, l)) return false;
                builder.getTokenType();
                return followsList(new RawCursor(builder, CommentBreaks.AS_NEWLINE), application);
            });
            answers.put(place, answer);
        }
        return answer;
    }

    private record ApplicationProbe(int at, boolean grouped, Integer header, Application application) {}

    private static final Key<Map<ApplicationProbe, Boolean>> APPLICATIONS = Key.create("hgl.applications");

    /** A touching {@code <} and a possible closing {@code >} outside nested groups. */
    private static boolean possibleApplicationEnd(PsiBuilder b, Application application) {
        if (b.getTokenType() != HglTypes.IDENTIFIER) return false;
        RawCursor cursor = new RawCursor(b, CommentBreaks.AS_NEWLINE);
        while (cursor.type() == HglTypes.IDENTIFIER || cursor.type() == HglTypes.COLONCOLON ||
                cursor.type() == HglTypes.NEWLINE) cursor.next();
        if (cursor.type() != HglTypes.LT || cursor.rawPrevious() != HglTypes.IDENTIFIER) return false;
        int depth = 0;
        boolean closed = false;
        for (cursor.next(); cursor.type() != null; cursor.next()) {
            IElementType kind = cursor.type();
            if (closed && followsList(cursor, application)) return true;
            if (OPENERS.contains(kind)) {
                depth++;
            } else if (CLOSERS.contains(kind)) {
                if (depth-- == 0) return false;
            } else if (depth == 0 && NOT_IN_GENERIC_ARGUMENTS.contains(kind)) {
                return false;
            }
            closed = depth == 0 && kind == HglTypes.GT;
        }
        return false;
    }

    private static boolean followsList(RawCursor cursor, Application application) {
        if (application == Application.INTERFACE_REFERENCE) return optionsEndArgument(cursor);
        IElementType next = cursor.type();
        // LEX-27: the builder skips trivia, but the opening parenthesis must touch the closing angle.
        if (application == Application.CALL) {
            return next == HglTypes.LPAREN ? cursor.rawPrevious() == HglTypes.GT : optionsPrecedeArguments(cursor);
        }
        if (next == HglTypes.NEWLINE) next = cursor.peekPastNewlines();
        if (application == Application.TYPE_TEST) return next == HglTypes.IS_KW;
        return application == Application.REFERENCE && (next == HglTypes.COMMA || next == HglTypes.RPAREN);
    }

    private static boolean genericAhead(PsiBuilder b, int level, Application application, Parser list) {
        if (b.getTokenType() != HglTypes.IDENTIFIER) return false;
        String qualifier = null;
        String name = String.valueOf(b.getTokenText());
        RawCursor cursor = new RawCursor(b, CommentBreaks.AS_NEWLINE);
        boolean touchesGeneric = cursor.followedBy(HglTypes.LT);
        cursor.nextNameToken(grouped(b, level));
        if (cursor.type() == HglTypes.COLONCOLON) {
            if (sliceValue(b, name)) return false;
            qualifier = name;
            cursor.nextNameToken(grouped(b, level));
            if (cursor.type() != HglTypes.IDENTIFIER) return false;
            name = rawText(b, cursor.offset());
            touchesGeneric = cursor.followedBy(HglTypes.LT);
            cursor.next();
        }
        if (!touchesGeneric) return false;

        int depth = 1;
        int parens = 0;
        IElementType previous = HglTypes.LT;
        // The significant token before `previous`: a DOT there makes `previous` a selected member.
        IElementType selector = null;
        int previousAt = cursor.offset();
        // A comma of this list's own level (outside brackets, parentheses and nested generic
        // arguments): no statement holds one, so the tokens are a list.
        boolean listComma = false;
        Boolean known = null;
        for (cursor.next(); cursor.type() != null; cursor.next()) {
            IElementType kind = cursor.type();
            if (cursor.keyPartsAt(cursor.offset())) {
                // TYPE-25: commas in a key belong to the parts, never to the angle list.
                cursor.nextNameToken(true);
                cursor.nextNameToken(true);
                if (!cursor.skipGroup(HglTypes.RBRACE)) break;
                previous = HglTypes.RBRACE;
                previousAt = cursor.offset();
                continue;
            }
            if (kind == HglTypes.LBRACKET) {
                if (!cursor.skipGroup(HglTypes.RBRACKET)) break;
                kind = HglTypes.RBRACKET;
            } else if (kind == HglTypes.RBRACKET) break;
            if (kind == HglTypes.IF_KW || kind == HglTypes.LBRACE || kind == HglTypes.FN_KW) {
                if (application == Application.UNCLOSED) break;
                return probeApplication(b, level, application, list);
            }
            if (parens > 0) {
                if (kind == HglTypes.RBRACE) break;
                if (kind == HglTypes.LPAREN) parens++;
                if (kind == HglTypes.RPAREN) parens--;
                continue;
            }
            if (kind == HglTypes.NEWLINE) {
                if (known == null) known = knownGeneric(b, qualifier, name);
                if (known) continue;
                // LEX-9: a selected word ends an operand, while a type test or cast still needs a type.
                boolean selectedTypeWord = selector == HglTypes.DOT &&
                        (previous == HglTypes.AS_KW || previous == HglTypes.IS_KW);
                if ((!selectedTypeWord && GROUPED_BREAK_AFTER.contains(previous)) || cursor.isMembership(previousAt)) continue;
                int nextAt = cursor.pastNewlines();
                if (GROUPED_BREAK_BEFORE.contains(cursor.typeAt(nextAt)) || cursor.keyPartsAt(nextAt)) continue;
                if (!cursor.isMembership(nextAt)) return false;
                // `in(` or `in[` starting a line can also begin a statement that calls or indexes a
                // name `in` (LEX-5, LEX-27); prefer it unless a list is certain: an enclosing group, a
                // comma already in this list, or an `in[...]` that no single index expression fills.
                IElementType touching = cursor.typeAt(nextAt + 1);
                if (touching != HglTypes.LPAREN && touching != HglTypes.LBRACKET) continue;
                if (grouped(b, level) || listComma) continue;
                if (touching == HglTypes.LBRACKET && !indexFills(b, level, nextAt + 1)) continue;
                return false;
            }
            if (!GENERIC_ARGUMENT_TOKENS.contains(kind) &&
                    !(previous == HglTypes.DOT && HglTokenSets.KEYWORDS.contains(kind))) break;
            if (kind == HglTypes.COMMA && depth == 1) {
                listComma = true;
            }
            if (kind == HglTypes.LPAREN) {
                parens++;
            } else if (kind == HglTypes.RPAREN) {
                break;
            } else if (kind == HglTypes.LT && GENERIC_TYPE_NAMES.contains(cursor.rawPrevious()) &&
                    selector != HglTypes.DOT) {
                // Only a bare or `::`-qualified name takes generic arguments (qualified_name); after a
                // dot-selected member, `<` is a comparison however it is spaced.
                depth++;
            } else if (kind == HglTypes.GT) {
                depth--;
                if (depth == 0) {
                    cursor.next();
                    return followsList(cursor, application);
                }
            }
            selector = previous;
            previous = kind;
            previousAt = cursor.offset();
        }
        return application == Application.UNCLOSED && knownGeneric(b, qualifier, name);
    }

    /**
     * The bracket at raw offset {@code open} holds one clean expression or slice reaching its {@code ]}:
     * an index (index_suffix). A comma belongs to the production that owns it, so
     * {@code [idx<1, 2>()]} is an index and {@code [1, 2]} and {@code [2,]} are not. Consumes nothing.
     */
    private static boolean indexFills(PsiBuilder b, int level, int open) {
        int inside = b.rawTokenIndex() + open + 1;
        return probe(b, level, (builder, l) -> {
            while (builder.getTokenType() != null && builder.rawTokenIndex() < inside) builder.advanceLexer();
            if (builder.getTokenType() == null) return false;
            HglParser.nls(builder, l + 1);
            if (!inIndex(builder, l, HglParser::index_content)) return false;
            HglParser.nls(builder, l + 1);
            return builder.getTokenType() == HglTypes.RBRACKET;
        });
    }

    /**
     * Whether {@code parser} accepts what follows; consumes nothing. Its own scope frame keeps a probe's
     * bindings (an anonymous function's parameters) out, and the enclosing rule does not take over the
     * errors the probe met, which would silence its own.
     */
    public static boolean probe(PsiBuilder b, int level, Parser parser) {
        Boolean speculative = b.getUserData(SPECULATIVE);
        Frame enclosing = ErrorState.get(b).currentFrame;
        int errorAt = enclosing == null ? -1 : enclosing.errorReportedAt;
        int variantAt = enclosing == null ? -1 : enclosing.lastVariantAt;
        b.putUserData(SPECULATIVE, true);
        PsiBuilder.Marker marker = enter_section_(b, level, _AND_);
        boolean result = false;
        try {
            result = scope(b, level + 1, parser);
        } finally {
            exit_section_(b, level, marker, result, false, null);
            if (enclosing != null) {
                enclosing.errorReportedAt = errorAt;
                enclosing.lastVariantAt = variantAt;
            }
            b.putUserData(SPECULATIVE, speculative);
        }
        return result;
    }

    private static boolean knownGeneric(PsiBuilder b, String qualifier, String name) {
        return !isBound(b, qualifier != null ? qualifier : name) && HglGenericDeclarations.known(b, qualifier, name, false);
    }

    /**
     * Value bindings in scope while parsing ({@link ScopeFrames}): one frame per declaration,
     * unnamed test-context member, named test body, anonymous function, block and look-ahead
     * probe; the grammar's {@code ident <<bound>>} adds to the innermost and a complete, kept
     * constant to its named test or the file. Frames follow the real parse, so a call's labels,
     * a default's contents and a neighbouring declaration never bind here.
     */
    private static final Key<ScopeFrames> SCOPES = Key.create("hgl.scope.frames");

    private static ScopeFrames frames(PsiBuilder b) {
        ScopeFrames frames = b.getUserData(SCOPES);
        if (frames == null) {
            frames = new ScopeFrames();
            b.putUserData(SCOPES, frames);
        }
        return frames;
    }

    public static boolean scope(PsiBuilder b, int level, Parser parser) {
        ScopeFrames frames = frames(b);
        int depth = frames.depth();
        frames.open(ScopeFrames.SCOPE);
        try {
            return parser.parse(b, level);
        } finally {
            frames.truncate(depth); // with anything an inner rule left open
        }
    }

    /** FN-14: open an anonymous function's frame inside fn_expr, which keeps its accessors. */
    public static boolean openScope(PsiBuilder b, int level) {
        frames(b).open(ScopeFrames.FUNCTION);
        return true;
    }

    /** Close the anonymous function's frame; fn_expr pins on {@code fn}, so this always runs. */
    public static boolean closeScope(PsiBuilder b, int level) {
        frames(b).close(ScopeFrames.FUNCTION);
        return true;
    }

    /**
     * A declaration's scope. A constant it declares binds only when the declaration is kept and
     * no syntax error was reported from the constant's name on, including one a pinned type or
     * initializer recovered from. {@code parser} includes the boundary a named test's
     * declaration loop checks, so a declaration that loop rolls back binds nothing.
     */
    public static boolean declarationScope(PsiBuilder b, int level, Parser parser) {
        ScopeFrames frames = frames(b);
        ScopeFrames.Pending enclosing = frames.beginDeclaration();
        boolean kept = false;
        try {
            kept = scope(b, level, parser);
            return kept;
        } finally {
            frames.endDeclaration(enclosing, kept, lastErrorAt(b)); // after scope closed its frame
        }
    }

    /**
     * The raw token index of the last syntax error reported in the enclosing rule, or -1. A
     * finished rule passes its errors up to its parent's frame and a rolled-back rule's errors
     * are discarded (GeneratedParserUtilBase), so this covers every kept rule inside it.
     */
    private static int lastErrorAt(PsiBuilder b) {
        Frame frame = ErrorState.get(b).currentFrame;
        return frame == null ? -1 : frame.errorReportedAt;
    }

    /** A named test's body is one frame (TST-1); it closes on every outcome of the body. */
    public static boolean testScope(PsiBuilder b, int level, Parser parser) {
        ScopeFrames frames = frames(b);
        int depth = frames.depth();
        frames.open(ScopeFrames.TEST);
        try {
            return parser.parse(b, level);
        } finally {
            frames.truncate(depth);
        }
    }

    /** Open an unnamed test-context member's frame before its declaration choice. */
    public static boolean openMemberScope(PsiBuilder b, int level) {
        frames(b).open(ScopeFrames.MEMBER);
        return true;
    }

    /** Close the member's frame after a declaration. */
    public static boolean closeMemberScope(PsiBuilder b, int level) {
        frames(b).close(ScopeFrames.MEMBER);
        return true;
    }

    /** Close the member's frame when no declaration matched, and fail so recovery takes over. */
    public static boolean abandonMemberScope(PsiBuilder b, int level) {
        frames(b).close(ScopeFrames.MEMBER);
        return false;
    }

    /** The name just parsed (the grammar's {@code ident <<bound>>}) binds in the innermost scope. */
    public static boolean bound(PsiBuilder b, int level) {
        String text = previousName(b);
        if (text != null) frames(b).bind(text);
        return true;
    }

    public static boolean localName(PsiBuilder b, int level) {
        frames(b).declareLocal(previousName(b));
        return true;
    }

    public static boolean bindLocal(PsiBuilder b, int level) {
        frames(b).bindLocal();
        return true;
    }

    public static boolean parameterName(PsiBuilder b, int level) {
        String name = previousName(b);
        if (name != null) frames(b).declareParameter(name);
        return true;
    }

    public static boolean bindParameters(PsiBuilder b, int level) {
        frames(b).bindParameters();
        return true;
    }

    /** The constant name just parsed; it binds when its declaration ends ({@link #declarationScope}). */
    public static boolean declareConstant(PsiBuilder b, int level) {
        String text = previousName(b);
        if (text != null) frames(b).declareConstant(text, b.rawTokenIndex());
        return true;
    }

    /** The identifier just consumed, skipping the whitespace and comments after it. */
    private static String previousName(PsiBuilder b) {
        b.getTokenType(); // Position past trailing whitespace before looking back.
        int at = -1;
        while (TRIVIA.contains(b.rawLookup(at))) at--;
        return b.rawLookup(at) == HglTypes.IDENTIFIER ? rawText(b, at) : null;
    }

    private static boolean isBound(PsiBuilder b, String name) {
        return frames(b).isBound(name);
    }

    /** Type parameters and packs shadow generic names but supply no operand to a guard. */
    public static boolean boundType(PsiBuilder b, int level) {
        String text = previousName(b);
        if (text != null) frames(b).bindType(text);
        return true;
    }

    private static String rawText(PsiBuilder b, int at) {
        return b.getOriginalText().subSequence(b.rawTokenTypeStart(at), b.rawTokenTypeStart(at + 1)).toString();
    }

    private enum CommentBreaks { SKIP, AS_NEWLINE }

    /** Grammar lookahead skips comments. Generic disambiguation needs their LEX-21 line breaks. */
    private static final class RawCursor {
        private final PsiBuilder builder;
        private final CommentBreaks commentBreaks;
        private int offset = 0;

        RawCursor(PsiBuilder builder, CommentBreaks commentBreaks) {
            this.builder = builder;
            this.commentBreaks = commentBreaks;
        }

        RawCursor copy(CommentBreaks breaks) {
            RawCursor copy = new RawCursor(builder, breaks);
            copy.offset = offset;
            return copy;
        }

        boolean followedBy(IElementType token) {
            return builder.rawLookup(offset + 1) == token;
        }

        IElementType type() {
            return type(commentBreaks);
        }

        private IElementType type(CommentBreaks breaks) {
            IElementType kind = builder.rawLookup(offset);
            if (breaks == CommentBreaks.AS_NEWLINE && commentBreak(builder, offset, kind)) return HglTypes.NEWLINE;
            return kind;
        }

        IElementType rawPrevious() {
            return builder.rawLookup(offset - 1);
        }

        void next() {
            next(commentBreaks);
        }

        IElementType next(CommentBreaks breaks) {
            IElementType token;
            do {
                offset++;
                if ((offset & 255) == 0) com.intellij.openapi.progress.ProgressManager.checkCanceled();
                token = type(breaks);
            } while (TRIVIA.contains(token));
            return token;
        }

        boolean keyPartsAt(int at) {
            if (typeAt(at) != HglTypes.IDENTIFIER || !rawText(builder, at).equals("with")) return false;
            int key = skipLayout(at, 1);
            return typeAt(key) == HglTypes.IDENTIFIER && rawText(builder, key).equals("key") &&
                    typeAt(skipLayout(key, 1)) == HglTypes.LBRACE;
        }

        /** GEN-14c: skip a whole group, including any nested blocks and comparisons. */
        boolean skipGroup(IElementType close) {
            ArrayDeque<IElementType> expected = new ArrayDeque<>();
            expected.push(close);
            for (next(); type() != null; next()) {
                IElementType token = type();
                if (token == HglTypes.LBRACKET) expected.push(HglTypes.RBRACKET);
                else if (token == HglTypes.LPAREN) expected.push(HglTypes.RPAREN);
                else if (token == HglTypes.LBRACE) expected.push(HglTypes.RBRACE);
                else if (CLOSERS.contains(token)) {
                    if (token != expected.pop()) return false;
                    if (expected.isEmpty()) return true;
                }
            }
            return false;
        }

        /** Match the grammar's continuation_gap on either side of a qualified name's ::. */
        void nextNameToken(boolean grouped) {
            next();
            if (type() == HglTypes.NEWLINE) {
                do {
                    next();
                } while (grouped && type() == HglTypes.NEWLINE);
            }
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
