package com.aether.gateway.core.domain;

import java.util.HashMap;
import java.util.Map;

/**
 * Gives the fragments of one streamed tool call an index they share with
 * no other call. Most providers number their calls; some leave the index
 * out, or send 0 for every call, and tell calls apart by id alone. Read
 * by index only, the arguments of two such calls run into one.
 *
 * <p>The rule: an id at an index that another id is using starts a new
 * call, and fragments without an id belong to the call that last used
 * their index. Calls that are numbered well keep their numbers.
 *
 * <p>One instance serves one stream, whose fragments arrive one at a
 * time. It is not for use by several threads at once.
 */
public final class ToolCallNumbering {

    private final Map<Integer, Call> callAtIndex = new HashMap<>();
    private final Map<String, Call> callById = new HashMap<>();
    private int next;

    private record Call(int number, String id) {
    }

    /** This fragment, with the index of the call it belongs to. */
    public ToolCallDelta numbered(ToolCallDelta delta) {
        int number = callOf(delta).number();
        return number == delta.index() ? delta : new ToolCallDelta(number, delta.id(), delta.functionName(), delta.argumentsFragment());
    }

    private Call callOf(ToolCallDelta delta) {
        Call current = callAtIndex.get(delta.index());
        String id = delta.id() == null || delta.id().isBlank() ? null : delta.id();
        if (current != null && (id == null || id.equals(current.id()))) {
            return current;
        }
        if (current != null && current.id() == null) {
            return use(delta.index(), new Call(current.number(), id));
        }
        if (current != null && callById.containsKey(id)) {
            return use(delta.index(), callById.get(id));
        }
        boolean free = callAtIndex.values().stream().noneMatch(call -> call.number() == delta.index())
                && callById.values().stream().noneMatch(call -> call.number() == delta.index());
        return use(delta.index(), new Call(free ? delta.index() : next, id));
    }

    private Call use(int index, Call call) {
        callAtIndex.put(index, call);
        if (call.id() != null) {
            callById.put(call.id(), call);
        }
        next = Math.max(next, call.number() + 1);
        return call;
    }
}
