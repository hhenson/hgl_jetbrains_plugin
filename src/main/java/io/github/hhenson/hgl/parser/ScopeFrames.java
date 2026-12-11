package io.github.hhenson.hgl.parser;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * The value bindings in scope while parsing (GEN-14 shadowing): a stack of frames, each of a
 * kind, plus the file's constants. A frame closes through its own kind, so whatever a failed
 * inner rule left open above it closes with it. A constant is pending until its declaration
 * ends kept and without a syntax error; then it binds in its named test's frame, or for the file.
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
        final Set<String> types = new HashSet<>();
        Set<String> parameters;
        String local;

        Frame(int kind) {
            this.kind = kind;
        }
    }

    private final Deque<Frame> frames = new ArrayDeque<>();
    private final Set<String> file = new HashSet<>();

    /** The constant the current declaration declares, until the declaration ends. */
    static final class Pending {
        final String name;
        /** The raw token index after the name; a syntax error at or after it voids the binding. */
        final int start;

        Pending(String name, int start) {
            this.name = name;
            this.start = start;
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

    /** Initializers that contain statements open their own block frame. */
    void declareLocal(String name) {
        frames.peek().local = name;
    }

    void bindLocal() {
        Frame frame = frames.peek();
        if (frame.local != null) frame.names.add(frame.local);
        frame.local = null;
    }

    /** Signature types and defaults see the generics and enclosing scope (UNIT-7/10). */
    void declareParameter(String name) {
        Frame frame = frames.peek();
        if (frame.parameters == null) frame.parameters = new HashSet<>();
        frame.parameters.add(name);
    }

    void bindParameters() {
        Frame frame = frames.peek();
        if (frame.parameters != null) frame.names.addAll(frame.parameters);
        frame.parameters = null;
    }

    /** Start a declaration; returns the enclosing declaration's pending constant. */
    Pending beginDeclaration() {
        Pending enclosing = pending;
        pending = null;
        return enclosing;
    }

    /** The constant name just parsed at raw token {@code start}; {@link #endDeclaration} decides. */
    void declareConstant(String name, int start) {
        pending = new Pending(name, start);
    }

    /**
     * End a declaration: its constant binds when the declaration is {@code kept} and the last
     * syntax error reported in it ({@code lastErrorAt}, a raw token index or -1) precedes the
     * constant, so an incomplete or recovered constant binds nothing.
     */
    void endDeclaration(Pending enclosing, boolean kept, int lastErrorAt) {
        if (kept && pending != null && lastErrorAt < pending.start) bindConstant(pending.name);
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
        return valueBinding(name) != null;
    }

    void bindType(String name) {
        frames.peek().types.add(name);
    }

    /** Whether the nearest binding supplies a value, or null when no binding is recorded. */
    Boolean valueBinding(String name) {
        for (Frame frame : frames) {
            if (frame.names.contains(name)) return true;
            if (frame.types.contains(name)) return false;
        }
        return file.contains(name) ? Boolean.TRUE : null;
    }
}
