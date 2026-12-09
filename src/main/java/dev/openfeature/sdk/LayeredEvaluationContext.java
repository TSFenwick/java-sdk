package dev.openfeature.sdk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * LayeredEvaluationContext implements EvaluationContext by layering multiple contexts:
 * API-level, Transaction-level, Client-level, Invocation-level, and Hook-level.
 * The contexts are checked in that order for values, with Hook-level having the highest precedence.
 */
public class LayeredEvaluationContext implements EvaluationContext {
    private final EvaluationContext apiContext;
    private final EvaluationContext transactionContext;
    private final EvaluationContext clientContext;
    private final EvaluationContext invocationContext;

    private ArrayList<EvaluationContext> hookContexts;
    private String targetingKey;
    private Set<String> keySet = null;
    // Lazily computed resolved attribute map for this layered context.
    // This must be invalidated whenever the underlying layers change.
    private Map<String, Value> cachedMap;

    /**
     * Constructor for LayeredEvaluationContext.
     */
    public LayeredEvaluationContext(
            EvaluationContext apiContext,
            EvaluationContext transactionContext,
            EvaluationContext clientContext,
            EvaluationContext invocationContext) {
        this.apiContext = apiContext;
        this.transactionContext = transactionContext;
        this.clientContext = clientContext;
        this.invocationContext = invocationContext;

        if (invocationContext != null && invocationContext.getTargetingKey() != null) {
            this.targetingKey = invocationContext.getTargetingKey();
        } else if (clientContext != null && clientContext.getTargetingKey() != null) {
            this.targetingKey = clientContext.getTargetingKey();
        } else if (transactionContext != null && transactionContext.getTargetingKey() != null) {
            this.targetingKey = transactionContext.getTargetingKey();
        } else if (apiContext != null && apiContext.getTargetingKey() != null) {
            this.targetingKey = apiContext.getTargetingKey();
        } else {
            this.targetingKey = null;
        }
    }

    @Override
    public String getTargetingKey() {
        return targetingKey;
    }

    @Override
    public EvaluationContext merge(EvaluationContext overridingContext) {
        var merged = new LayeredEvaluationContext(apiContext, transactionContext, clientContext, invocationContext);

        if (this.hookContexts == null) {
            merged.hookContexts = new ArrayList<>(1);
        } else {
            merged.hookContexts = new ArrayList<>(this.hookContexts.size() + 1);
            merged.hookContexts.addAll(this.hookContexts);
        }
        merged.hookContexts.add(overridingContext);

        var otherTargetingKey = overridingContext.getTargetingKey();
        if (otherTargetingKey != null) {
            merged.targetingKey = otherTargetingKey;
        }
        return merged;
    }

    @Override
    public boolean isEmpty() {
        return (invocationContext == null || invocationContext.isEmpty())
                && (clientContext == null || clientContext.isEmpty())
                && (transactionContext == null || transactionContext.isEmpty())
                && (apiContext == null || apiContext.isEmpty())
                && areHookContextsEmpty();
    }

    private boolean areHookContextsEmpty() {
        if (hookContexts == null || hookContexts.isEmpty()) {
            return true;
        }

        for (int i = 0; i < hookContexts.size(); i++) {
            var current = hookContexts.get(i);
            if (!current.isEmpty()) {
                return false;
            }
        }

        return true;
    }

    @Override
    public Set<String> keySet() {
        return Collections.unmodifiableSet(ensureKeySet());
    }

    private Set<String> ensureKeySet() {
        if (this.keySet != null) {
            return this.keySet;
        }

        var keys = new HashSet<String>();

        if (hookContexts != null) {
            for (int i = 0; i < hookContexts.size(); i++) {
                var current = hookContexts.get(i);
                keys.addAll(current.keySet());
            }
        }

        if (invocationContext != null) {
            keys.addAll(invocationContext.keySet());
        }
        if (clientContext != null) {
            keys.addAll(clientContext.keySet());
        }
        if (transactionContext != null) {
            keys.addAll(transactionContext.keySet());
        }
        if (apiContext != null) {
            keys.addAll(apiContext.keySet());
        }
        this.keySet = keys;
        return keys;
    }

    private Value getFromContext(EvaluationContext context, String key) {
        if (context != null) {
            return context.getValue(key);
        }
        return null;
    }

    private Value getFromContext(ArrayList<EvaluationContext> context, String key) {
        if (context == null) {
            return null;
        }

        for (int i = context.size() - 1; i >= 0; i--) {
            var current = context.get(i);
            var value = getFromContext(current, key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    @Override
    public Value getValue(String key) {
        var hookValue = getFromContext(hookContexts, key);
        if (hookValue != null) {
            return hookValue;
        }
        var invocationValue = getFromContext(invocationContext, key);
        if (invocationValue != null) {
            return invocationValue;
        }
        var clientValue = getFromContext(clientContext, key);
        if (clientValue != null) {
            return clientValue;
        }
        var transactionValue = getFromContext(transactionContext, key);
        if (transactionValue != null) {
            return transactionValue;
        }
        return getFromContext(apiContext, key);
    }

    private Map<String, Value> getResolvedMap() {
        if (cachedMap != null) {
            return cachedMap;
        }

        if (keySet != null && keySet.isEmpty()) {
            cachedMap = Collections.emptyMap();
            return cachedMap;
        }

        HashMap<String, Value> map;
        if (keySet != null) {
            // use helper to size the map based on expected entries
            map = HashMapUtils.forEntries(keySet.size());
        } else {
            map = new HashMap<>();
        }

        if (apiContext != null) {
            putLayer(map, apiContext);
        }
        if (transactionContext != null) {
            putLayer(map, transactionContext);
        }
        if (clientContext != null) {
            putLayer(map, clientContext);
        }
        if (invocationContext != null) {
            putLayer(map, invocationContext);
        }
        if (hookContexts != null) {
            for (int i = 0; i < hookContexts.size(); i++) {
                EvaluationContext hookContext = hookContexts.get(i);
                putLayer(map, hookContext);
            }
        }

        cachedMap = Collections.unmodifiableMap(map);
        return cachedMap;
    }

    // An ImmutableContext copied its values when it was built, so the merged map shares them.
    // A value that holds a list or a mutable structure is copied, because a caller can change it.
    // Other layers are merged from asMap().
    private static void putLayer(Map<String, Value> map, EvaluationContext layer) {
        if (!(layer instanceof ImmutableContext)) {
            map.putAll(layer.asMap());
            return;
        }
        layer.asUnmodifiableMap()
                .forEach((key, value) -> map.put(key, value != null && canChange(value) ? deepCopy(value) : value));
    }

    // Value.asList() returns the stored list, and a MutableStructure has setters, so a caller can change either one.
    // An ImmutableStructure can hold either one. A structure of another type is shared, because a copy would change
    // its type. Value.clone() also shares it in a list. The other types that Value holds can't be changed, except
    // a mutable Number such as AtomicLong, which Value.clone() shares too.
    private static boolean canChange(Value value) {
        if (value.isList()) {
            return true;
        }
        if (!value.isStructure()) {
            return false;
        }
        Structure structure = value.asStructure();
        if (structure instanceof MutableStructure) {
            return true;
        }
        if (!(structure instanceof ImmutableStructure)) {
            return false;
        }
        // Read the attributes directly, because asUnmodifiableMap() allocates a wrapper on every call.
        for (Value nested : ((ImmutableStructure) structure).attributes.values()) {
            if (nested != null && canChange(nested)) {
                return true;
            }
        }
        return false;
    }

    // Copies each value that canChange() accepts, at any depth, and shares the other values.
    // Value.clone() is not enough, because it shares what a list holds.
    private static Value deepCopy(Value value) {
        if (value.isList()) {
            List<Value> list = value.asList();
            List<Value> copy = new ArrayList<>(list.size());
            for (Value element : list) {
                copy.add(canChange(element) ? deepCopy(element) : element);
            }
            return new Value(copy);
        }
        Structure structure = value.asStructure();
        Map<String, Value> attributes = structure.asUnmodifiableMap();
        Map<String, Value> copy = HashMapUtils.forEntries(attributes.size());
        attributes.forEach(
                (key, nested) -> copy.put(key, nested != null && canChange(nested) ? deepCopy(nested) : nested));
        if (structure instanceof MutableStructure) {
            return new Value(new MutableStructure(copy));
        }
        return new Value(ImmutableStructure.withoutCloning(copy));
    }

    @Override
    public Map<String, Value> asMap() {
        // Return a defensive copy so callers can't mutate our cached map.
        return new HashMap<>(getResolvedMap());
    }

    @Override
    public Map<String, Value> asUnmodifiableMap() {
        if (keySet != null && keySet.isEmpty()) {
            return Collections.emptyMap();
        }

        return getResolvedMap();
    }

    @Override
    public Map<String, Object> asObjectMap() {
        if (keySet != null && keySet.isEmpty()) {
            return new HashMap<>(0);
        }

        HashMap<String, Object> map;
        if (keySet != null) {
            // use helper to size the map based on expected entries
            map = HashMapUtils.forEntries(keySet.size());
        } else {
            map = new HashMap<>();
        }

        if (apiContext != null) {
            map.putAll(apiContext.asObjectMap());
        }
        if (transactionContext != null) {
            map.putAll(transactionContext.asObjectMap());
        }
        if (clientContext != null) {
            map.putAll(clientContext.asObjectMap());
        }
        if (invocationContext != null) {
            map.putAll(invocationContext.asObjectMap());
        }
        if (hookContexts != null) {
            for (int i = 0; i < hookContexts.size(); i++) {
                EvaluationContext hookContext = hookContexts.get(i);
                map.putAll(hookContext.asObjectMap());
            }
        }

        return map;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof EvaluationContext)) {
            return false;
        }

        EvaluationContext that = (EvaluationContext) o;

        if (that instanceof LayeredEvaluationContext) {
            return this.getResolvedMap().equals(((LayeredEvaluationContext) that).getResolvedMap());
        }

        return this.getResolvedMap().equals(that.asUnmodifiableMap());
    }

    @Override
    public int hashCode() {
        return getResolvedMap().hashCode();
    }

    void putHookContext(EvaluationContext context) {
        if (context == null || context.isEmpty()) {
            return;
        }

        var targetingKey = context.getTargetingKey();
        if (targetingKey != null) {
            this.targetingKey = targetingKey;
        }
        if (this.hookContexts == null) {
            this.hookContexts = new ArrayList<>();
        }
        this.hookContexts.add(context);
        this.keySet = null;
        this.cachedMap = null;
    }
}
