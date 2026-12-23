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
import java.util.ArrayList;
import java.util.List;

/**
 * The source rejections the compiler's lexer and tree builder make from the text alone, reported
 * as parse errors as tokens are read (docs/design.md, "Source checks"): a literal's value
 * ({@link HglLiteralValues}), a text block that nothing closes (LEX-25), 2^63 outside a unary
 * minus (LEX-7) and a documentation comment that documents no declaration (SDOC-1).
 *
 * <p>These errors do not go through {@code HglParserUtil.reportError}: they leave the
 * declaration's form whole, so its names still bind (ScopeFramesTest), and Grammar-Kit's own
 * reports are unchanged. Every error here is made by {@link #reportAt} or {@link #reportBefore}.
 * A detached parse ({@code HglGenericDeclarations.detached}) reads the declarations alone and
 * makes none: a constant with an error in its value still shadows a generic name there.
 */
public final class HglSourceChecks {

    /** The declarations a documentation comment documents (SDOC-1), as the compiler's tree builder takes them. */
    public static final TokenSet DOCUMENTABLE = TokenSet.create(
            HglTypes.MODULE_DECL, HglTypes.APPLICATION_DECL, HglTypes.FUNCTION_DECL, HglTypes.NATIVE_FUNCTION_DECL, HglTypes.OPERATOR_DECL,
            HglTypes.STRUCT_DECL, HglTypes.STRUCT_MEMBER, HglTypes.ENUM_DECL, HglTypes.ENUM_MEMBER,
            HglTypes.ERROR_CODE, HglTypes.NATIVE_TYPE_DECL, HglTypes.NATIVE_PROPERTY, HglTypes.CONSTANT_DECL,
            HglTypes.TEST_DECL, HglTypes.INTERFACE_DECL, HglTypes.ADAPTOR_DECL, HglTypes.NATIVE_ADAPTOR_DECL);

    static final String UNATTACHED = "documentation comment documents no declaration: `/** ... */` stands directly before a declaration, with only whitespace between (SDOC-1)";
    static final String COMMENT_BETWEEN = "documentation comment documents no declaration: only whitespace may stand between it and its declaration, and this comment follows it (SDOC-1)";
    static final String CONTINUATION_BETWEEN = "documentation comment documents no declaration: only whitespace may stand between it and its declaration, and this line continuation follows it (SDOC-1)";
    static final String REPEATED = "documentation comment repeated: a declaration has one, and the one before this documents nothing (SDOC-1)";
    static final String UNCLOSED_COMMENT = "comment has no closing `*/`: it runs to the end of the file (LEX-2)";
    static final String UNCLOSED_TEXT_BLOCK = "text block has no closing `\"\"\"`: it runs to the end of the file (LEX-2, LEX-25)";

    /** The items {@code documented} and the block items are reading, innermost first. */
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
            unattachedBefore(this, type);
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
     * Reports what the token about to be consumed shows documents nothing. A documentation comment
     * documents the declaration that starts at the first source after it, with only spaces, tabs
     * and line breaks between. The comments and continuations after one take their errors here
     * unless an item read from this token reports them ({@link #closeItem}); a documentation comment
     * directly before the token takes the token's error, unless {@code documented} is reading a
     * declaration here and decides.
     */
    private static void unattachedBefore(PsiBuilder b, IElementType type) {
        int at = b.rawTokenIndex();
        if (!reportedAt(b, at)) {
            for (Problem problem : commentsAfterDocumentation(b)) reportBefore(b, problem.back(), problem.message());
        }
        if (type != HglTypes.NEWLINE && documentationAt(b, -1) && !documentedAt(b, at)) {
            reportAt(b, UNATTACHED);
        }
    }

    /** A comment or line continuation {@code back} tokens before the current one, and its error. */
    private record Problem(int back, String message) {
    }

    /**
     * The comments and line continuations directly before the current token that stand first after
     * a documentation comment, which therefore documents nothing. Each error stands before its
     * comment or continuation.
     */
    private static List<Problem> commentsAfterDocumentation(PsiBuilder b) {
        List<Problem> problems = new ArrayList<>();
        int first = 0;
        while (TRIVIA.contains(b.rawLookup(first - 1))) first--;
        for (int at = first; at < 0; at++) {
            IElementType trivia = b.rawLookup(at);
            if (blank(b, at) || !documentationAt(b, at - 1)) continue;
            String message = trivia == HglTypes.DOC_COMMENT ? REPEATED
                    : trivia == TokenType.WHITE_SPACE ? CONTINUATION_BETWEEN : COMMENT_BETWEEN;
            problems.add(new Problem(-at, message));
        }
        return problems;
    }

    /** Whether a documentation comment ends at raw offset {@code at}, after spaces, tabs and line breaks. */
    private static boolean documentationAt(PsiBuilder b, int at) {
        while (blank(b, at)) at--;
        return b.rawLookup(at) == HglTypes.DOC_COMMENT;
    }

    /**
     * Whether the last raw token, a comment the lexer reads as trivia, has no closing delimiter and so
     * runs to the end of the file (LEX-2). A closed comment is at least four characters: `/*` and `/**`
     * followed by the closer, so `/*` plus a lone slash is still open.
     */
    private static boolean unclosedLastComment(PsiBuilder b) {
        IElementType type = b.rawLookup(-1);
        if (type != HglTypes.BLOCK_COMMENT && type != HglTypes.DOC_COMMENT) return false;
        CharSequence text = b.getOriginalText();
        if (b.rawTokenTypeStart(0) < text.length()) return false;
        CharSequence comment = text.subSequence(b.rawTokenTypeStart(-1), text.length());
        int length = comment.length();
        return length < 4 || comment.charAt(length - 2) != '*' || comment.charAt(length - 1) != '/';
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
        for (Problem problem : commentsAfterDocumentation(b)) reportBefore(b, problem.back(), problem.message());
        // After the others: its trivia boundary is the last token, which would trap theirs at the comment.
        if (unclosedLastComment(b)) reportBefore(b, 1, UNCLOSED_COMMENT);
        if (documentationAt(b, -1)) reportAt(b, UNATTACHED);
    }

    /**
     * An item read from raw token {@code at}: a declaration where one may start ({@code documented}
     * in the grammar), or a block item. {@code mark} stands before the item's node, where its errors
     * are placed; there is one when there is something to report: the comments before it that
     * follow a documentation comment, or, for a declaration, a documentation comment before it.
     */
    private record Item(int at, int start, boolean declaration, boolean documentation, List<Problem> problems,
            PsiBuilder.Marker mark) {
    }

    /**
     * Starts an item. A documentation comment before a declaration item documents what is read
     * there if that is a declaration; anything else, a statement, an import or a test context, takes
     * the error.
     */
    static void openItem(PsiBuilder b, boolean declaration) {
        ArrayDeque<Item> items = b.getUserData(DOCUMENTED);
        if (items == null) {
            items = new ArrayDeque<>();
            b.putUserData(DOCUMENTED, items);
        }
        boolean token = b.getTokenType() != null;
        int at = b.rawTokenIndex();
        // An item already open at this token reports its comments, outside this one.
        List<Problem> problems = token && !reportedAt(b, at) ? commentsAfterDocumentation(b) : List.of();
        boolean documentation = token && declaration && documentationAt(b, -1);
        PsiBuilder.Marker mark = documentation || !problems.isEmpty() ? b.mark() : null;
        items.push(new Item(at, b.getCurrentOffset(), declaration, documentation, problems, mark));
    }

    /**
     * Ends the item {@link #openItem} started; {@code read} says whether it was read. Its errors are
     * reported once it has read a token: until then the parse may go back before it.
     */
    static void closeItem(PsiBuilder b, boolean read) {
        Item item = b.getUserData(DOCUMENTED).pop();
        if (item.mark() == null) return;
        if (b.rawTokenIndex() > item.at()) {
            for (Problem problem : item.problems()) reportBefore(b, item.mark(), problem.back(), problem.message());
            if (read && item.documentation() && !startsAt(b.getLatestDoneMarker(), item.start(), DOCUMENTABLE)) {
                reportBefore(b, item.mark(), 0, UNATTACHED);
            }
        }
        item.mark().drop();
    }

    /** Whether a declaration item is being read from raw token {@code at}. */
    private static boolean documentedAt(PsiBuilder b, int at) {
        ArrayDeque<Item> items = b.getUserData(DOCUMENTED);
        if (items == null) return false;
        for (Item item : items) {
            if (item.at() == at && item.declaration()) return true;
        }
        return false;
    }

    /** Whether an item being read from raw token {@code at} reports the comments before it. */
    private static boolean reportedAt(PsiBuilder b, int at) {
        ArrayDeque<Item> items = b.getUserData(DOCUMENTED);
        if (items == null) return false;
        for (Item item : items) {
            if (item.at() == at && !item.problems().isEmpty()) return true;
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
            reportBefore(b, mark, 0, leastMagnitude(text));
        }
        mark.drop();
        return result;
    }

    private static boolean startsAt(LighterASTNode node, int offset, TokenSet types) {
        return node != null && node.getStartOffset() == offset && types.contains(node.getTokenType());
    }

    // ---- Reports ---------------------------------------------------------------

    /** Whether this parse reports: a detached parse reads declarations only (HglGenericDeclarations). */
    private static boolean reporting(PsiBuilder b) {
        return !Boolean.TRUE.equals(b.getUserData(HglGenericDeclarations.detached));
    }

    /** An error at the current token. */
    private static void reportAt(PsiBuilder b, String message) {
        if (reporting(b)) b.mark().error(message);
    }

    /** An error at the current token, placed before the trivia token {@code back} tokens before it. */
    private static void reportBefore(PsiBuilder b, int back, String message) {
        if (!reporting(b)) return;
        PsiBuilder.Marker error = b.mark();
        error.error(message);
        WhitespacesAndCommentsBinder binder = (tokens, atStreamEdge, getter) -> Math.max(0, tokens.size() - back);
        error.setCustomEdgeTokenBinders(binder, binder);
    }

    /**
     * An error where {@code at} starts, once what follows it has been read, placed before the trivia
     * token {@code back} tokens before it.
     */
    private static void reportBefore(PsiBuilder b, PsiBuilder.Marker at, int back, String message) {
        if (!reporting(b)) return;
        PsiBuilder.Marker error = at.precede();
        error.errorBefore(message, at);
        if (back > 0) {
            WhitespacesAndCommentsBinder binder = (tokens, atStreamEdge, getter) -> Math.max(0, tokens.size() - back);
            error.setCustomEdgeTokenBinders(binder, binder);
        }
    }
}
