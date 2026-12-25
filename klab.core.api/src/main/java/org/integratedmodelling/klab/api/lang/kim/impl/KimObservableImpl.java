package org.integratedmodelling.klab.api.lang.kim.impl;

import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.data.mediation.impl.NumericRangeImpl;
import org.integratedmodelling.klab.api.knowledge.Artifact.Type;
import org.integratedmodelling.klab.api.knowledge.Observable.ResolutionDirective;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;

import java.io.Serial;
import java.util.*;

public class KimObservableImpl extends KimStatementImpl implements KimObservable {

    @Serial
    private static final long serialVersionUID = -727467882879783393L;

    private KimConcept semantics;
    private KimConcept observerSemantics;
    private NumericRangeImpl range;
    private String unit;
    private String currency;
    private String formalName;
    private Object value;
    private Object defaultValue;
    private List<ResolutionDirective> resolutionDirectives = new ArrayList<>();
    private List<Pair<ValueOperator, Object>> valueOperators = new ArrayList<>();
    private String attributeIdentifier;
    private boolean optional;
    private String modelReference;
    private Type nonSemanticType;
    private String codeName;
    private boolean generic;
    private String referenceName;
    private boolean global;
    private boolean exclusive;
    private String urn;
    private Version version;
    private String pattern;
    private Collection<String> patternVariables = new HashSet<>();

    public KimObservableImpl() {}

    /** Deeply detached observable, including its syntax and mutable payloads. */
    public KimObservableImpl(KimObservableImpl other) {
        this(other, null);
    }

    /**
     * Single-pass mapped copy of retained semantic slots. Never serializes a semantic tree or its
     * excluded parent back-reference. A null transform makes an ordinary copy preserving definitions.
     */
    public KimObservableImpl(KimObservableImpl other,
            java.util.function.BiConsumer<List<String>, KimConceptImpl> transform) {
        this(other, List.of(), new KimConceptImpl.SyntaxMapping(
                transform == null ? (path, node) -> {} : transform, transform != null));
    }

    KimObservableImpl(KimObservableImpl other, List<String> path, KimConceptImpl.SyntaxMapping transform) {
        super(other);
        transform.enter(other, path);
        try {
        semantics = (KimConcept) KimConceptImpl.mapValue(other.semantics, KimConceptImpl.childPath(path, "semantics"), transform);
        observerSemantics = (KimConcept) KimConceptImpl.mapValue(other.observerSemantics, KimConceptImpl.childPath(path, "observerSemantics"), transform);
        range = other.range == null ? null : new NumericRangeImpl(other.range);
        unit = other.unit;
        currency = other.currency;
        formalName = other.formalName;
        value = KimConceptImpl.mapValue(other.value, KimConceptImpl.childPath(path, "value"), transform);
        defaultValue = KimConceptImpl.mapValue(other.defaultValue, KimConceptImpl.childPath(path, "defaultValue"), transform);
        resolutionDirectives.addAll(other.resolutionDirectives);
        for (int i = 0; i < other.valueOperators.size(); i++) {
            var operator = other.valueOperators.get(i);
            valueOperators.add(Pair.of(operator.getFirst(), KimConceptImpl.mapValue(operator.getSecond(),
                    KimConceptImpl.childPath(path, "valueOperators", Integer.toString(i), "operand"), transform)));
        }
        attributeIdentifier = other.attributeIdentifier;
        optional = other.optional;
        modelReference = other.modelReference;
        nonSemanticType = other.nonSemanticType;
        codeName = other.codeName;
        generic = other.generic;
        referenceName = other.referenceName;
        global = other.global;
        exclusive = other.exclusive;
        urn = transform.invalidateDefinitions() ? null : other.urn;
        version = KimSyntaxCopy.copy(other.version);
        pattern = other.pattern;
        patternVariables.addAll(other.patternVariables);
        } finally {
            transform.leave(other);
        }
    }

    @Override
    public KimConcept getSemantics() {
        return this.semantics;
    }

    @Override
    public KimConcept getObserverSemantics() {
        return observerSemantics;
    }

    public void setObserverSemantics(KimConcept observerSemantics) {
        this.observerSemantics = observerSemantics;
    }

    @Override
    public NumericRangeImpl getRange() {
        return this.range;
    }

    @Override
    public String getUnit() {
        return this.unit;
    }

    @Override
    public String getCurrency() {
        return this.currency;
    }

    @Override
    public String getFormalName() {
        return this.formalName;
    }

    @Override
    public Object getValue() {
        return this.value;
    }

    @Override
    public Object getDefaultValue() {
        return this.defaultValue;
    }

    @Override
    public Collection<ResolutionDirective> getResolutionExceptions() {
        return this.resolutionDirectives;
    }

    @Override
    public List<Pair<ValueOperator, Object>> getValueOperators() {
        return this.valueOperators;
    }

    @Override
    public String getAttributeIdentifier() {
        return this.attributeIdentifier;
    }

    @Override
    public boolean isOptional() {
        return this.optional;
    }

    @Override
    public String getModelReference() {
        return this.modelReference;
    }

    @Override
    public Type getNonSemanticType() {
        return this.nonSemanticType;
    }

    @Override
    public String getCodeName() {
        return this.codeName;
    }

    @Override
    public boolean isGeneric() {
        return this.generic;
    }

    @Override
    public boolean isGlobal() {
        return this.global;
    }

    @Override
    public boolean isExclusive() {
        return this.exclusive;
    }

    @Override
    public Set<String> namespaces() {
        var namespaces = new LinkedHashSet<String>();
        collectNamespaces(this, namespaces);
        return namespaces;
    }

    private static void collectNamespaces(Object source, Set<String> namespaces) {
        if (source instanceof KimObservable observable) {
            collectNamespaces(observable.getSemantics(), namespaces);
            collectNamespaces(observable.getObserverSemantics(), namespaces);
            for (var op : observable.getValueOperators()) collectNamespaces(op.getSecond(), namespaces);
        } else if (source instanceof KimConcept concept) {
            ValueOperatorGuard.visit(concept, "semantics", (node, path) -> {
                String name = node.getName();
                if (name != null && name.indexOf(':') > 0 && !name.contains(":["))
                    namespaces.add(name.substring(0, name.indexOf(':')));
                for (var op : node.getValueOperators()) collectNamespaces(op.getSecond(), namespaces);
                return false;
            });
        }
    }

    public void setSemantics(KimConcept semantics) {
        this.semantics = semantics;
    }

    public void setRange(NumericRangeImpl range) {
        this.range = range;
    }

    public void setUnit(String unit) {
        this.unit = unit;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public void setFormalName(String formalName) {
        this.formalName = formalName;
    }

    public void setValue(Object value) {
        this.value = value;
    }

    public void setDefaultValue(Object defaultValue) {
        this.defaultValue = defaultValue;
    }

    public void setResolutionExceptions(List<ResolutionDirective> resolutionDirectives) {
        this.resolutionDirectives = resolutionDirectives;
    }

    public void setValueOperators(List<Pair<ValueOperator, Object>> valueOperators) {
        this.valueOperators = valueOperators;
    }

    public void setAttributeIdentifier(String attributeIdentifier) {
        this.attributeIdentifier = attributeIdentifier;
    }

    public void setOptional(boolean optional) {
        this.optional = optional;
    }

    public void setModelReference(String modelReference) {
        this.modelReference = modelReference;
    }

    public void setNonSemanticType(Type nonSemanticType) {
        this.nonSemanticType = nonSemanticType;
    }

    public void setCodeName(String codeName) {
        this.codeName = codeName;
    }

    public void setGeneric(boolean generic) {
        this.generic = generic;
    }

    public void setGlobal(boolean global) {
        this.global = global;
    }

    public void setExclusive(boolean exclusive) {
        this.exclusive = exclusive;
    }

    @Override
    public String toString() {
        return this.urn;
    }

    public String getUrn() {
        return urn;
    }

    public void setUrn(String urn) {
        this.urn = urn;
    }

    public Version getVersion() {
        return version;
    }

    public void setVersion(Version version) {
        this.version = version;
    }

    @Override
    public String getReferenceName() {
        return referenceName;
    }

    public void setReferenceName(String referenceName) {
        this.referenceName = referenceName;
    }

    @Override
    public String getPattern() {
        return pattern;
    }

    public void setPattern(String pattern) {
        this.pattern = pattern;
    }

    @Override
    public int hashCode() {
        return Objects.hash(pattern == null ? urn : pattern);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj)
            return true;
        if (obj == null)
            return false;
        if (getClass() != obj.getClass())
            return false;
        KimObservableImpl other = (KimObservableImpl) obj;
        return Objects.equals(urn, other.urn);
    }

    @Override
    public Collection<String> getPatternVariables() {
        return patternVariables;
    }

    public void setPatternVariables(Collection<String> patternVariables) {
        this.patternVariables = patternVariables;
    }

    @Override
    public <T> T format(CodeAppender<T> appender) {
        this.semantics.format(appender);
        if (unit != null || currency != null) {
            appender.append("in", LexicalRole.KEYWORD);
            if (unit != null) appender.append(unit, LexicalRole.UNIT);
            else appender.append(currency, LexicalRole.CURRENCY);
        } else if (range != null) {
            appender.append(String.valueOf(range.getLowerBound()), LexicalRole.NUMBER);
            appender.append("to", LexicalRole.KEYWORD);
            appender.append(String.valueOf(range.getUpperBound()), LexicalRole.NUMBER);
        }
        if (optional) appender.append("optional", LexicalRole.KEYWORD);
        if (observerSemantics != null) {
            appender.append("observed as", LexicalRole.KEYWORD);
            observerSemantics.format(appender);
        }
        if (formalName != null) {
            appender.append("named", LexicalRole.KEYWORD);
            appender.append(formalName, LexicalRole.EXPRESSION_CODE);
        }
        return appender.output();
    }
}
