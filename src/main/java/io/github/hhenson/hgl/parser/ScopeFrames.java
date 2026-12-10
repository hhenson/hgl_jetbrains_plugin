package io.github.hhenson.hgl.parser;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * The value bindings in scope while parsing (GEN-14 shadowing): a stack of frames, each of a
 * kind, plus the file's constants. A frame closes through its own kind, so whatever a failed
 * inner rule left open above it closes with it. A constant is pending until its declaration
 * is kept; then it binds in its named test's frame, or for the file.
 */
final class ScopeFrames {
    /** A declaration, block or look-ahead probe: opened and closed around a parse. */
    static final int SCOPE = 0;
    /** An unnamed test-context member. */
    static final int MEMBER = 1;
    /** An anonymous function (FN-14). */
    static final int FUNCTION = 2;
    /** A named test's body (TST-1): its constants end with it. */
    static final int TEST = 3;

    private static final class Frame {
        final int kind;
        final Set<String> names = new HashSet<>();

        Frame(int kind) {
            this.kind = kind;
        }
    }

    private final Deque<Frame> frames = new ArrayDeque<>();
    private final Set<String> file = new HashSet<>();

    /** The constant the current declaration declares, until the declaration ends. */
    static final class Pending {
        final String name;
        boolean complete = true;

        Pending(String name) {
            this.name = name;
        }
    }

    private Pending pending;

    int depth() {
        return frames.size();
    }

    void open(int kind) {
        frames.push(new Frame(kind));
    }

    /** Close the innermost frame of {@code kind} and every frame above it; nothing if none is open. */
    void close(int kind) {
        boolean open = false;
        for (Frame frame : frames) {
            if (frame.kind == kind) {
                open = true;
                break;
            }
        }
        while (open && !frames.isEmpty()) {
            if (frames.pop().kind == kind) return;
        }
    }

    /** Close every frame above {@code depth}. */
    void truncate(int depth) {
        while (frames.size() > depth) frames.pop();
    }

    void bind(String name) {
        if (frames.isEmpty()) file.add(name);
        else frames.peek().names.add(name);
    }

    /** Start a declaration; returns the enclosing declaration's pending constant. */
    Pending beginDeclaration() {
        Pending enclosing = pending;
        pending = null;
        return enclosing;
    }

    /** The constant name just parsed; it binds only if {@link #endDeclaration} keeps it. */
    void declareConstant(String name) {
        pending = new Pending(name);
    }

    /** A part of the pending constant is missing. */
    void incompleteConstant() {
        if (pending != null) pending.complete = false;
    }

    /** End a declaration: a complete constant binds when the declaration is {@code kept}. */
    void endDeclaration(Pending enclosing, boolean kept) {
        if (kept && pending != null && pending.complete) bindConstant(pending.name);
        pending = enclosing;
    }

    /** A constant binds for the innermost named test, or for the file outside one. */
    void bindConstant(String name) {
        for (Frame frame : frames) {
            if (frame.kind == TEST) {
                frame.names.add(name);
                return;
            }
        }
        file.add(name);
    }

    boolean isBound(String name) {
        if (file.contains(name)) return true;
        for (Frame frame : frames) {
            if (frame.names.contains(name)) return true;
        }
        return false;
    }
}
