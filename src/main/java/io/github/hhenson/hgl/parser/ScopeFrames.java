package io.github.hhenson.hgl.parser;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

/**
 * The value bindings in scope while parsing (GEN-14 shadowing): a stack of frames, each of a
 * kind, plus the file's constants. A frame closes through its own kind, so whatever a failed
 * inner rule left open above it closes with it.
 */
final class ScopeFrames {
    /** A declaration, block or look-ahead probe: opened and closed around a parse. */
    static final int SCOPE = 0;
    /** An unnamed test-context member. */
    static final int MEMBER = 1;
    /** An anonymous function (FN-14). */
    static final int FUNCTION = 2;

    private static final class Frame {
        final int kind;
        final Set<String> names = new HashSet<>();
        final Set<String> types = new HashSet<>();

        Frame(int kind) {
            this.kind = kind;
        }
    }

    private final Deque<Frame> frames = new ArrayDeque<>();
    private final Set<String> file = new HashSet<>();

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

    void bindFile(String name) {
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
