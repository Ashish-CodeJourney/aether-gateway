package com.aether.gateway.core.domain;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Gives the fragments of one streamed tool call an index they share with
 * no other call. Most providers number their calls; some leave the index
 * out, or send 0 for every call, and tell calls apart by id alone. Read
 * by index only, the arguments of two such calls run into one.
 *
 * <p>The rule: a fragment with another id at an index in use starts a
 * new call only if it names a function, as the first fragment of a call
 * does, and either the name is another one or the arguments of the call
 * so far are whole. An id seen before returns to its own call. Every
 * other fragment belongs to the call that last used its index: some
 * servers make up an id for each fragment, and some repeat the name with
 * each. Calls that are numbered well keep their numbers.
 *
 * <p>One instance serves one stream, whose fragments arrive one at a
 * time. It is not for use by several threads at once.
 */
public final class ToolCallNumbering {

    private final Map<Integer, Call> callAtIndex = new HashMap<>();
    private final Map<String, Call> callById = new HashMap<>();
    private int next;

    private static final class Call {
        private final int number;
        private final StringBuilder arguments = new StringBuilder();
        private String id;
        private String functionName;

        private Call(int number) {
            this.number = number;
        }

        private void add(ToolCallDelta delta) {
            id = id == null ? known(delta.id()) : id;
            functionName = functionName == null ? known(delta.functionName()) : functionName;
            arguments.append(delta.argumentsFragment() == null ? "" : delta.argumentsFragment());
        }

        /** Whether a fragment that names this function begins another call. */
        private boolean isOverBefore(String nextName) {
            return nextName != null && (functionName != null && !functionName.equals(nextName) || JsonText.isJson(arguments.toString()));
        }
    }

    /** This fragment, with the index of the call it belongs to. */
    public ToolCallDelta numbered(ToolCallDelta delta) {
        Call call = callOf(delta);
        call.add(delta);
        callAtIndex.put(delta.index(), call);
        if (known(delta.id()) != null) {
            callById.put(delta.id(), call);
        }
        next = Math.max(next, call.number + 1);
        return call.number == delta.index() ? delta : new ToolCallDelta(call.number, delta.id(), delta.functionName(), delta.argumentsFragment());
    }

    private Call callOf(ToolCallDelta delta) {
        Call current = callAtIndex.get(delta.index());
        String id = known(delta.id());
        if (current == null) {
            return newCall(delta.index());
        }
        if (id == null || current.id == null || id.equals(current.id)) {
            return current;
        }
        if (callById.containsKey(id)) {
            return callById.get(id);
        }
        return current.isOverBefore(known(delta.functionName())) ? newCall(delta.index()) : current;
    }

    private Call newCall(int wanted) {
        boolean free = Stream.concat(callAtIndex.values().stream(), callById.values().stream()).noneMatch(call -> call.number == wanted);
        return new Call(free ? wanted : next);
    }

    private static String known(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
