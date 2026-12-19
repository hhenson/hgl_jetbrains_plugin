package io.github.hhenson.hgl.parser;

import com.intellij.lang.LighterASTNode;
import com.intellij.lang.PsiBuilder;
import com.intellij.lang.PsiParser;
import com.intellij.lang.WhitespacesAndCommentsBinder;
import com.intellij.lang.WhitespacesBinders;
import com.intellij.lang.parser.GeneratedParserUtilBase;
import com.intellij.openapi.util.Key;
import com.intellij.psi.TokenType;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.TokenSet;
import io.github.hhenson.hgl.psi.HglTokenSets;
import io.github.hhenson.hgl.psi.HglTypes;
import java.util.ArrayDeque;

/**
 * The source rejections the compiler's lexer and tree builder make from the text alone, reported
 * as parse errors as tokens are read (docs/design.md, "Source checks"): a literal's value
 * ({@link HglLiteralValues}), a text block that nothing closes (LEX-25), 2^63 outside a unary
 * minus (LEX-7) and a documentation comment that documents no declaration (SDOC-1).
 *
 * <p>These errors do not go through {@code HglParserUtil.reportError}: they leave the
 * declaration's form whole, so its names still bind (ScopeFramesTest), and Grammar-Kit's own
 * reports are unchanged. Every error here is made by {@link #reportAt} or {@link #reportBefore}.
 */
public final class HglSourceChecks {

    /** The declarations a documentation comment documents (SDOC-1), as the compiler's tree builder takes them. */
    public static final TokenSet DOCUMENTABLE = TokenSet.create(
            HglTypes.MODULE_DECL, HglTypes.FUNCTION_DECL, HglTypes.NATIVE_FUNCTION_DECL, HglTypes.OPERATOR_DECL,
            HglTypes.STRUCT_DECL, HglTypes.STRUCT_MEMBER, HglTypes.ENUM_DECL, HglTypes.ENUM_MEMBER,
            HglTypes.ERROR_CODE, HglTypes.NATIVE_TYPE_DECL, HglTypes.NATIVE_PROPERTY, HglTypes.CONSTANT_DECL,
            HglTypes.TEST_DECL, HglTypes.INTERFACE_DECL, HglTypes.ADAPTOR_DECL, HglTypes.NATIVE_ADAPTOR_DECL);

    static final String UNATTACHED = "documentation comment documents no declaration: `/** ... */` stands directly before a declaration, with only whitespace between (SDOC-1)";
    static final String COMMENT_BETWEEN = "documentation comment documents no declaration: only whitespace may stand between it and its declaration, and this comment follows it (SDOC-1)";
    static final String CONTINUATION_BETWEEN = "documentation comment documents no declaration: only whitespace may stand between it and its declaration, and this line continuation follows it (SDOC-1)";
    static final String REPEATED = "documentation comment repeated: a declaration has one, and the one before this documents nothing (SDOC-1)";
    static final String UNCLOSED_TEXT_BLOCK = "text block has no closing `\"\"\"`: it runs to the end of the file (LEX-2, LEX-25)";

    /** The items {@code documented} is reading, innermost first. */
    private static final Key<ArrayDeque<Item>> DOCUMENTED = Key.create("hgl.documented");
    /** The raw index of a 2^63 literal that is read as the operand of a unary minus. */
    private static final Key<Integer> NEGATED_AT = Key.create("hgl.negated.at");
    /** Set once an unclosed text block has read the rest of the file. */
    private static final Key<Boolean> UNCLOSED_AT_END = Key.create("hgl.unclosed.at.end");

    private static final TokenSet TRIVIA = TokenSet.orSet(TokenSet.create(TokenType.WHITE_SPACE), HglTokenSets.COMMENTS);
    private static final TokenSet LITERALS = TokenSet.create(
            HglTypes.STRING_LITERAL, HglTypes.INT_LITERAL, HglTypes.FLOAT_LITERAL, HglTypes.TEMPORAL_LITERAL);

    private HglSourceChecks() {
    }

    /** Grammar-Kit's builder, checking each token it consumes. */
    static final class CheckingBuilder extends GeneratedParserUtilBase.Builder {
        CheckingBuilder(PsiBuilder builder, GeneratedParserUtilBase.ErrorState state, PsiParser parser) {
            super(builder, state, parser);
        }

        @Override
        public void advanceLexer() {
            IElementType type = getTokenType();
            if (type == null) {
                super.advanceLexer();
                return;
            }
            documentationBefore(this, type);
            if (type == HglTypes.STRING_LITERAL && unpairedTextBlock(this)) {
                // LEX-25: the compiler reads the block to the end of the file, as one string. The lexer
                // reads an empty string and an unclosed one, which HglQuoteHandler relies on while typing.
                reportAt(this, UNCLOSED_TEXT_BLOCK);
                PsiBuilder.Marker block = mark();
                while (getTokenType() != null) super.advanceLexer();
                block.collapse(HglTypes.STRING_LITERAL);
                // The block takes the whitespace and comments the lexer finds at its end: they are its text.
                block.setCustomEdgeTokenBinders(null, WhitespacesBinders.GREEDY_RIGHT_BINDER);
                putUserData(UNCLOSED_AT_END, true);
                return;
            }
            if (LITERALS.contains(type)) {
                String text = String.valueOf(getTokenText());
                String problem = HglLiteralValues.problem(type, text);
                if (problem == null && type == HglTypes.INT_LITERAL && HglLiteralValues.isLeastMagnitude(text)
                        && !Integer.valueOf(rawTokenIndex()).equals(getUserData(NEGATED_AT))) {
                    problem = leastMagnitude(text);
                }
                if (problem != null) reportAt(this, problem);
            }
            super.advanceLexer();
        }
    }

    /** Grammar-Kit's {@code adapt_builder_}, with the checking builder. */
    static PsiBuilder adapt(IElementType root, PsiBuilder builder, PsiParser parser, TokenSet[] extendsSets) {
        GeneratedParserUtilBase.ErrorState state = new GeneratedParserUtilBase.ErrorState();
        GeneratedParserUtilBase.ErrorState.initState(state, builder, root, extendsSets);
        return new CheckingBuilder(builder, state, parser);
    }

    private static String leastMagnitude(String text) {
        return "integer literal `" + text + "` is outside the i64 domain: 2^63 is an integer only as the direct operand of a unary minus (LEX-7)";
    }

    /** Whether the current `""` and the string directly after it are a `"""` that no `"""` closes. */
    private static boolean unpairedTextBlock(PsiBuilder b) {
        if (b.rawLookup(1) != HglTypes.STRING_LITERAL) return false;
        int start = b.rawTokenTypeStart(0);
        return b.rawTokenTypeStart(1) - start == 2 && "\"\"".contentEquals(b.getTokenText());
    }

    // ---- Documentation comments (SDOC-1) ---------------------------------------

    /**
     * Reports the documentation comments that the token about to be consumed shows document
     * nothing. A comment documents the declaration that starts at the first source after it, with
     * only spaces, tabs and line breaks between. Where that source is another comment the error
     * stands before it; where it is this token, the token's error, unless {@code documented} is
     * reading a declaration here and decides.
     */
    private static void documentationBefore(PsiBuilder b, IElementType type) {
        commentsAfterDocumentation(b);
        if (type != HglTypes.NEWLINE && documentationAt(b, -1) && !documentedAt(b, b.rawTokenIndex())) {
            reportAt(b, UNATTACHED);
        }
    }

    /**
     * The comments and line continuations directly before the current token that stand first after
     * a documentation comment.
     */
    private static void commentsAfterDocumentation(PsiBuilder b) {
        int first = 0;
        while (TRIVIA.contains(b.rawLookup(first - 1))) first--;
        for (int at = first; at < 0; at++) {
            IElementType trivia = b.rawLookup(at);
            if (blank(b, at) || !documentationAt(b, at - 1)) continue;
            if (trivia == TokenType.WHITE_SPACE) {
                // A line continuation is not source: the error stands at the source after it.
                reportAt(b, CONTINUATION_BETWEEN);
            } else {
                reportBefore(b, -at, trivia == HglTypes.DOC_COMMENT ? REPEATED : COMMENT_BETWEEN);
            }
        }
    }

    /** Whether a documentation comment ends at raw offset {@code at}, after spaces, tabs and line breaks. */
    private static boolean documentationAt(PsiBuilder b, int at) {
        while (blank(b, at)) at--;
        return b.rawLookup(at) == HglTypes.DOC_COMMENT;
    }

    /**
     * Whether the raw token at {@code at} is spaces, tabs or a line break, as the compiler's tree
     * builder takes them: a line continuation, which the lexer reads as whitespace, is not (LEX-26).
     */
    private static boolean blank(PsiBuilder b, int at) {
        IElementType type = b.rawLookup(at);
        if (type == HglTypes.NEWLINE) return true;
        if (type != TokenType.WHITE_SPACE) return false;
        int start = b.rawTokenTypeStart(at);
        return start >= b.getOriginalText().length() || b.getOriginalText().charAt(start) != '\\';
    }

    /** At the end of the file, the documentation comments that nothing follows. */
    static void documentationAtEnd(PsiBuilder b) {
        // The comments after an unclosed text block are its text.
        if (Boolean.TRUE.equals(b.getUserData(UNCLOSED_AT_END))) return;
        commentsAfterDocumentation(b);
        if (documentationAt(b, -1)) reportAt(b, UNATTACHED);
    }

    /** An item that {@code documented} reads, from its first token. */
    private record Item(int at, int start, PsiBuilder.Marker mark) {
    }

    /**
     * Starts an item where a declaration may start (the grammar's {@code documented}). A
     * documentation comment before it documents what is read there if that is a declaration;
     * anything else, a statement, an import or a test context, takes the error.
     */
    static void openDocumented(PsiBuilder b) {
        ArrayDeque<Item> items = b.getUserData(DOCUMENTED);
        if (items == null) {
            items = new ArrayDeque<>();
            b.putUserData(DOCUMENTED, items);
        }
        boolean documentation = b.getTokenType() != null && documentationAt(b, -1);
        items.push(new Item(b.rawTokenIndex(), b.getCurrentOffset(), documentation ? b.mark() : null));
    }

    /** Ends the item {@link #openDocumented} started; {@code read} says whether it was read. */
    static void closeDocumented(PsiBuilder b, boolean read) {
        Item item = b.getUserData(DOCUMENTED).pop();
        if (item.mark() == null) return;
        if (read && b.rawTokenIndex() > item.at() && !startsAt(b.getLatestDoneMarker(), item.start(), DOCUMENTABLE)) {
            reportBefore(item.mark(), UNATTACHED);
        }
        item.mark().drop();
    }

    /** Whether {@code documented} is reading an item from raw token {@code at}. */
    private static boolean documentedAt(PsiBuilder b, int at) {
        ArrayDeque<Item> items = b.getUserData(DOCUMENTED);
        if (items == null) return false;
        for (Item item : items) {
            if (item.at() == at) return true;
        }
        return false;
    }

    /**
     * Reads the operand of a unary minus (LEX-7). A 2^63 literal is in the i64 domain only as the
     * operand itself, not under a call, an index or a member of it.
     */
    static boolean negatedOperand(PsiBuilder b, int level, int priority) {
        if (b.getTokenType() != HglTypes.INT_LITERAL || !HglLiteralValues.isLeastMagnitude(String.valueOf(b.getTokenText()))) {
            return HglParser.expr(b, level, priority);
        }
        String text = String.valueOf(b.getTokenText());
        int start = b.getCurrentOffset();
        PsiBuilder.Marker mark = b.mark();
        Integer outer = b.getUserData(NEGATED_AT);
        b.putUserData(NEGATED_AT, b.rawTokenIndex());
        boolean result;
        try {
            result = HglParser.expr(b, level, priority);
        } finally {
            b.putUserData(NEGATED_AT, outer);
        }
        if (result && !startsAt(b.getLatestDoneMarker(), start, TokenSet.create(HglTypes.LITERAL_EXPR))) {
            reportBefore(mark, leastMagnitude(text));
        }
        mark.drop();
        return result;
    }

    private static boolean startsAt(LighterASTNode node, int offset, TokenSet types) {
        return node != null && node.getStartOffset() == offset && types.contains(node.getTokenType());
    }

    // ---- Reports ---------------------------------------------------------------

    /** An error at the current token. */
    private static void reportAt(PsiBuilder b, String message) {
        b.mark().error(message);
    }

    /** An error at the current token, placed before the trivia token {@code back} tokens before it. */
    private static void reportBefore(PsiBuilder b, int back, String message) {
        PsiBuilder.Marker error = b.mark();
        error.error(message);
        WhitespacesAndCommentsBinder binder = (tokens, atStreamEdge, getter) -> Math.max(0, tokens.size() - back);
        error.setCustomEdgeTokenBinders(binder, binder);
    }

    /** An error where {@code at} starts, once what follows it has been read. */
    private static void reportBefore(PsiBuilder.Marker at, String message) {
        at.precede().errorBefore(message, at);
    }
}
